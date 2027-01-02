package com.wdtt.client

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Last-known-good copy of the optional RU IPv4 split-routing list.
 *
 * The remote file is only an input for routing.  It never enables split
 * routing by itself, and a failed refresh must not delete a previously
 * validated copy.  The cache contains no credentials or user data.
 */
internal object RussianBypassRouteStore {
    private const val TAG = "RussianBypassRoutes"
    private const val PREFS = "shadow_link_russian_bypass_routes"
    private const val CACHE_KEY = "validated_cache_v1"
    private const val LAST_ATTEMPT_KEY = "last_attempt_v1"
    private const val ROUTE_URL =
        "https://raw.githubusercontent.com/lib4u/amnezia-tunneling-ru/main/amnezia-ip-lite.json"

    const val MINIMUM_ROUTES = 256
    const val MAXIMUM_ROUTES = 4_096
    const val MAXIMUM_RESPONSE_BYTES = 512 * 1_024
    const val SUCCESS_REFRESH_INTERVAL_MS = 12 * 60 * 60 * 1_000L
    const val FAILURE_RETRY_INTERVAL_MS = 15 * 60 * 1_000L

    data class Snapshot(val routes: List<String>, val confirmedAtMillis: Long)

    enum class RefreshOutcome { UPDATED, NOT_DUE, FAILED }

    private const val REVALIDATED_AT = "revalidated_at"
    private const val LAST_FAILED = "last_failed"
    private val lock = Any()

    data class Status(
        val saved: Int,
        val updatedAt: Long,
        val checkedAt: Long,
        val checking: Boolean,
        val failed: Boolean,
        val nextAt: Long?,
    )

    private data class Schedule(val owner: Any, val checking: Boolean, val nextAt: Long?)
    private val schedule = MutableStateFlow<Schedule?>(null)

    // Read the large cache on IO only on entry or a change in the monitor.
    // The engine reports its own applied count separately after acknowledgement.
    fun status(context: Context) = schedule.map { active ->
        val meta = context.getSharedPreferences(PREFS + "_metadata", Context.MODE_PRIVATE)
        val snapshot = load(context)
        val updated = snapshot?.confirmedAtMillis ?: 0L
        val checked = if (snapshot == null) 0L else maxOf(updated, meta.getLong(REVALIDATED_AT, 0L))
        Status(snapshot?.routes?.size ?: 0, updated, checked, active?.checking == true,
            meta.getLong(LAST_FAILED, 0L) > checked, active?.nextAt)
    }.flowOn(Dispatchers.IO)

    private var refreshing = false
    private var refreshingDomains = false

    internal fun remaining(now: Long, confirmed: Long, attempt: Long): Long {
        fun wait(stamp: Long, interval: Long): Long {
            if (stamp <= 0 || stamp > now) return 0L
            return (interval - (now - stamp)).coerceAtLeast(0L)
        }
        return maxOf(wait(confirmed, SUCCESS_REFRESH_INTERVAL_MS), wait(attempt, FAILURE_RETRY_INTERVAL_MS))
    }

    // One retry per failure cycle. A reconnect uses the persisted timestamps,
    // so it cannot turn a temporary GitHub outage into a busy loop.
    internal suspend fun watch(
        waitMillis: () -> Long,
        refresh: suspend () -> RefreshOutcome,
        onChange: suspend () -> Unit = {},
        wait: suspend (Long) -> Unit = { delay(it) },
    ) {
        var retry = false
        while (true) {
            wait(waitMillis())
            currentCoroutineContext().ensureActive()
            val outcome = refresh()
            currentCoroutineContext().ensureActive()
            when (outcome) {
                RefreshOutcome.FAILED -> {
                    wait(if (retry) SUCCESS_REFRESH_INTERVAL_MS else FAILURE_RETRY_INTERVAL_MS)
                    retry = !retry
                }
                RefreshOutcome.UPDATED -> {
                    retry = false
                    onChange()
                }
                RefreshOutcome.NOT_DUE -> {
                    retry = false
                    // A previous session may still be completing a download.
                    if (waitMillis() == 0L) wait(FAILURE_RETRY_INTERVAL_MS)
                }
            }
        }
    }

    suspend fun monitor(context: Context, onRoutesChanged: suspend () -> Unit) = coroutineScope {
        val app = context.applicationContext
        val metadata = app.getSharedPreferences(PREFS + "_metadata", Context.MODE_PRIVATE)
        val domains = app.getSharedPreferences(PREFS + "_domains", Context.MODE_PRIVATE)
        launch {
            watch({
                val checked = if (preset(app) == null) 0L else domains.getLong("checked", 0L)
                remaining(System.currentTimeMillis(), checked, domains.getLong("attempt", 0L))
            }, { refreshPreset(app) })
        }
        val owner = Any()
        try {
            watch({
                val checked = load(app)?.let { maxOf(it.confirmedAtMillis, metadata.getLong(REVALIDATED_AT, 0L)) }
                remaining(System.currentTimeMillis(), checked ?: 0L, metadata.getLong(LAST_ATTEMPT_KEY, 0L))
            }, {
                schedule.value = Schedule(owner, checking = true, nextAt = null)
                refreshIfDue(app)
            }, onRoutesChanged, wait = { ms ->
                if (ms > 0) {
                    schedule.value = Schedule(owner, checking = false, nextAt = System.currentTimeMillis() + ms)
                    delay(ms)
                }
            })
        } finally {
            schedule.update { if (it?.owner === owner) null else it }
        }
    }

    /** Returns the validated copy, excluding routes that would bypass VPN DNS. */
    fun snapshot(context: Context, protectedDns: Collection<String> = emptyList()): List<String> {
        val cached = load(context) ?: return emptyList()
        val protected = protectedDns.mapNotNull(::parseIpv4Address)
        if (protected.isEmpty()) return cached.routes
        return cached.routes.filter { raw ->
            val route = parseCanonicalCidr(raw) ?: return@filter false
            protected.none { address -> route.contains(Ipv4Cidr(address, 32)) }
        }
    }

    fun load(context: Context): Snapshot? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(CACHE_KEY, null)
            ?: return null
        return decodeCache(raw)
    }

    /**
     * Fetches only from the fixed HTTPS endpoint, without following a
     * redirect.  Call this after the VPN is already connected so a slow
     * network request cannot block tunnel startup.
     */
    suspend fun refreshIfDue(context: Context, force: Boolean = false): RefreshOutcome =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // SharedPreferences rewrites the entire XML file even for one timestamp.
            val metadata = app.getSharedPreferences(PREFS + "_metadata", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val shouldRefresh = synchronized(lock) {
                if (refreshing) {
                    false
                } else {
                    val confirmedAt = load(prefs.getString(CACHE_KEY, null))?.let {
                        maxOf(it.confirmedAtMillis, metadata.getLong(REVALIDATED_AT, 0L))
                    }
                    val lastAttempt = metadata.getLong(LAST_ATTEMPT_KEY, 0L)
                    if (!force && remaining(now, confirmedAt ?: 0L, lastAttempt) > 0) {
                        false
                    } else {
                        refreshing = true
                        metadata.edit().putLong(LAST_ATTEMPT_KEY, now).apply()
                        true
                    }
                }
            }
            if (!shouldRefresh) return@withContext RefreshOutcome.NOT_DUE

            try {
                val payload = download()
                currentCoroutineContext().ensureActive()
                val routes = decodeAmnezia(payload) ?: throw IllegalArgumentException("invalid route list")
                if (load(prefs.getString(CACHE_KEY, null))?.routes == routes) {
                    // Keep the large validated payload intact; only advance its freshness.
                    metadata.edit().putLong(REVALIDATED_AT, now).remove(LAST_FAILED).apply()
                    return@withContext RefreshOutcome.NOT_DUE
                }
                val encoded = encodeCache(Snapshot(routes, now))
                // The old value is replaced only after the complete payload has
                // passed all structural, CIDR and unsafe-space checks.
                prefs.edit().putString(CACHE_KEY, encoded).apply()
                metadata.edit().remove(REVALIDATED_AT).remove(LAST_FAILED).apply()
                Log.i(TAG, "validated RU route list updated: ${routes.size} routes")
                RefreshOutcome.UPDATED
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                metadata.edit().putLong(LAST_FAILED, now).apply()
                Log.w(TAG, "RU route refresh failed; retaining last-known-good copy: ${e.message}")
                RefreshOutcome.FAILED
            } finally {
                synchronized(lock) { refreshing = false }
            }
        }

    /** Pure decoder used by production and JVM tests. */
    internal fun decodeAmnezia(payload: String, minimumRoutes: Int = MINIMUM_ROUTES): List<String>? {
        return runCatching {
            val entries = JSONArray(payload)
            if (entries.length() !in minimumRoutes..MAXIMUM_ROUTES) return@runCatching null
            val routes = linkedSetOf<String>()
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: return@runCatching null
                if (!entry.has("ip") || entry.optString("ip") != "") {
                    return@runCatching null
                }
                val raw = entry.optString("hostname", "")
                val route = parseCanonicalCidr(raw)
                    ?: return@runCatching null
                if (route.prefixLen == 0 || overlapsUnsafeLocalSpace(route)) {
                    return@runCatching null
                }
                routes += route.toString()
            }
            if (routes.size < minimumRoutes) null else routes.sorted()
        }.getOrNull()
    }

    internal fun encodeCache(snapshot: Snapshot): String {
        val routes = JSONArray()
        snapshot.routes.forEach(routes::put)
        return JSONObject()
            .put("routes", routes)
            .put("confirmedAt", snapshot.confirmedAtMillis)
            .toString()
    }

    internal fun decodeCache(raw: String?, minimumRoutes: Int = MINIMUM_ROUTES): Snapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val objectValue = JSONObject(raw)
            val routeArray = objectValue.optJSONArray("routes") ?: return@runCatching null
            val confirmedAt = objectValue.optLong("confirmedAt", 0L)
            if (confirmedAt <= 0L || routeArray.length() !in minimumRoutes..MAXIMUM_ROUTES) {
                return@runCatching null
            }
            val routes = linkedSetOf<String>()
            for (index in 0 until routeArray.length()) {
                val rawRoute = routeArray.optString(index, "")
                val parsed = parseCanonicalCidr(rawRoute)
                    ?: return@runCatching null
                if (parsed.prefixLen == 0 || overlapsUnsafeLocalSpace(parsed)) {
                    return@runCatching null
                }
                routes += parsed.toString()
            }
            if (routes.size < minimumRoutes) null else Snapshot(routes.sorted(), confirmedAt)
        }.getOrNull()
    }

    internal fun parseCanonicalCidr(raw: String): Ipv4Cidr? {
        val parts = raw.trim().split('/', limit = 2)
        if (parts.size != 2) return null
        val address = parseIpv4Address(parts[0]) ?: return null
        val prefix = parts[1].toIntOrNull() ?: return null
        if (prefix !in 1..32) return null
        val route = Ipv4Cidr(address, prefix).networkCidr()
        return if (route.network == address && route.toString() == raw.trim()) route else null
    }

    private fun load(raw: String?): Snapshot? = decodeCache(raw)

    // Same versioned domains and seed hosts as iOS. Never wait for GitHub
    // during bootstrap or change the suffix policy of an existing session.
    internal data class Preset(val version: Long, val domains: List<String>, val seeds: List<String>)

    private const val PRESET_URL =
        "https://raw.githubusercontent.com/Maverickxo/shadow-link-updates/main/ru-bypass.json"
    private const val PRESET_BYTES = 32 * 1024
    private val domainLabel = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

    internal fun decodePreset(raw: String?): Preset? = runCatching {
        require(!raw.isNullOrBlank() && raw.toByteArray().size <= PRESET_BYTES)
        val root = JSONObject(raw)
        require(root.get("schema") == 1)
        val version = root.get("version")
        require(version is Int || version is Long)
        require((version as Number).toLong() > 0)
        fun domains(key: String, limit: Int, allowZones: Boolean): List<String> {
            val values = root.getJSONArray(key)
            require(values.length() in 1..limit)
            return List(values.length()) { i ->
                val host = (values.get(i) as String).trim().trim('.').lowercase(java.util.Locale.ROOT)
                require(host.length in 1..253 && host.split('.').all(domainLabel::matches))
                require(host.substringAfterLast('.').any { it in 'a'..'z' })
                // A preset update cannot add an unrelated entire top-level zone.
                require('.' in host || (allowZones && host in BypassRoutes.RUSSIAN_PRESET_DOMAINS))
                host
            }.distinct()
        }
        Preset(version.toLong(), domains("domains", 128, true), domains("seed_hosts", 64, false))
    }.getOrNull()

    fun preset(context: Context): Preset? = decodePreset(
        context.getSharedPreferences(PREFS + "_domains", Context.MODE_PRIVATE).getString("preset", null)
    )

    suspend fun refreshPreset(context: Context): RefreshOutcome = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS + "_domains", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val previous = preset(context)
        synchronized(lock) {
            val checked = if (previous != null) prefs.getLong("checked", 0L) else 0L
            if (refreshingDomains || remaining(now, checked, prefs.getLong("attempt", 0L)) > 0) {
                return@withContext RefreshOutcome.NOT_DUE
            }
            refreshingDomains = true
            prefs.edit().putLong("attempt", now).apply()
        }
        try {
            val raw = download(PRESET_URL, PRESET_BYTES)
            currentCoroutineContext().ensureActive()
            val next = requireNotNull(decodePreset(raw))
            require(next.version >= (previous?.version ?: 1L))
            prefs.edit().putString("preset", raw).putLong("checked", now).apply()
            if (previous == next) RefreshOutcome.NOT_DUE else RefreshOutcome.UPDATED
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Log.w(TAG, "RU domains unavailable, keeping previous preset")
            RefreshOutcome.FAILED
        } finally {
            synchronized(lock) { refreshingDomains = false }
        }
    }

    private fun download(source: String = ROUTE_URL, limit: Int = MAXIMUM_RESPONSE_BYTES): String {
        val connection = (URL(source).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 8_000
            readTimeout = 8_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
            useCaches = false
        }
        return try {
            connection.connect()
            if (connection.responseCode != HttpURLConnection.HTTP_OK || connection.url.toString() != source) {
                throw IllegalStateException("unexpected route response ${connection.responseCode}")
            }
            connection.inputStream.use { stream -> readBounded(stream, limit).toString(Charsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(stream: java.io.InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1_024)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw IllegalArgumentException("route response too large")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun parseIpv4Address(raw: String): Long? {
        val parts = raw.trim().split('.')
        if (parts.size != 4) return null
        var address = 0L
        for (part in parts) {
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            address = (address shl 8) or octet.toLong()
        }
        return address
    }

    private val forbidden = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
        "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24",
        "192.168.0.0/16", "198.18.0.0/15", "224.0.0.0/3"
    ).mapNotNull { parseCanonicalCidr(it) }

    internal fun overlapsUnsafeLocalSpace(route: Ipv4Cidr): Boolean = forbidden.any(route::overlaps)
}
