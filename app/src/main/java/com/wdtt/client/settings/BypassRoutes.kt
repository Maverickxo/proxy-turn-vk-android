package com.wdtt.client

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Правила обхода VPN: IP / CIDR / wildcard IP / домены.
 * На выходе — AllowedIPs = 0.0.0.0/0 минус исключённые префиксы.
 *
 * Примеры строк:
 *   1.2.3.4
 *   10.0.0.0/8
 *   111.222.*.*
 *   ozon.ru
 *   *.ozon.ru   (резолвит ozon.ru и www.ozon.ru)
 *
 * Домены резолвятся несколькими DNS (настройка + CF/Google), иначе браузер
 * может получить другие A-записи и сайт всё равно пойдёт через VPN.
 */
object BypassRoutes {
    private const val TAG = "BypassRoutes"
    /**
     * Макс. число правил (доменов/IP/CIDR) в списке обхода.
     * ~100 доменов → обычно 150–300 /32; компактный AllowedIPs остаётся в лимите Binder.
     */
    const val MAX_RULES = 100
    /** Макс. число IP/сетей-дыр после DNS (несколько A на домен). */
    private const val MAX_EXCLUDE_PREFIXES = 400
    /** Лимит префиксов AllowedIPs после вычитания. Больше → Binder/TransactionTooLarge. */
    private const val MAX_ALLOWED_PREFIXES = 2000
    private const val MAX_PARALLEL_DNS_RULES = 12

    /** Тот же набор известных российских сервисов, что используется iOS Shadow Link. */
    internal val RUSSIAN_PRESET_DOMAINS = listOf(
        "ru", "su", "xn--p1ai", "ozon.com", "ozon.app", "ozon.travel", "ozonusercontent.com",
        "yandex", "yandex.com", "yandex.net", "yandex.cloud", "yandexcloud.net",
        "yandexgo.com", "yastatic.net", "yastat.net", "yadi.sk",
        "wbcontent.net", "wbstatic.net", "paywb.com", "wibes.com",
        "vk.com", "vk.me", "vk.cc", "userapi.com", "cdn-vk.net", "vk-portal.net",
        "vk-cdn.net", "vkuser.net", "vkuseraudio.net", "vkuseraudio.com",
        "vkuservideo.net", "vkuservideo.com",
    )

    internal val RUSSIAN_PRESET_SEED_HOSTS = listOf(
        "yandex.ru", "ya.ru", "vk.ru", "mail.ru", "ok.ru",
        "ozon.ru", "wildberries.ru", "avito.ru", "dzen.ru", "rutube.ru",
        "gosuslugi.ru", "rbc.ru", "sberbank.ru", "tbank.ru",
    )

    private val resolveCache = ConcurrentHashMap<String, Pair<Long, Set<Ipv4Cidr>>>()
    private const val RESOLVE_TTL_MS = 5 * 60 * 1000L

    /** Как часто переспрашивать DNS доменов, пока VPN поднят. */
    const val AUTO_REFRESH_INTERVAL_MS = 20 * 60 * 1000L

    @Volatile
    private var lastAppliedAllowedIps: String? = null
    private var autoRefreshJob: Job? = null
    @Volatile private var refreshEvents: Channel<Unit>? = null
    @Volatile private var nextRefreshMs = Long.MAX_VALUE

    // Use the service watchdog as the fallback clock. Network callbacks only
    // signal a settled physical change, never transient link-property events.
    @Synchronized
    fun requestRefresh(networkChanged: Boolean = false) {
        val events = refreshEvents ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!networkChanged && now < nextRefreshMs) return
        if (networkChanged) clearResolveCache()
        nextRefreshMs = now + AUTO_REFRESH_INTERVAL_MS
        events.trySend(Unit)
    }

    data class BuildResult(
        val allowedIps: String,
        val excludeCount: Int,
        val unresolved: List<String>,
        val truncated: Boolean,
        /** Краткие строки «host → ip, ip» для подсказки в UI. */
        val resolvedPreview: List<String> = emptyList(),
        val direct: List<Ipv4Cidr> = emptyList(),
    )

    fun parseRules(raw: String): List<String> {
        return raw.lineSequence()
            .map { it.substringBefore('#').trim() }
            .map { normalizeRuleInput(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    /** Обрезает список до [MAX_RULES] (сохранение / импорт). */
    fun limitRules(rules: List<String>): List<String> = rules.take(MAX_RULES)

    /** https://whoer.net/ru → whoer.net */
    fun normalizeRuleInput(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return s
        if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
            s = runCatching { java.net.URI(s).host.orEmpty() }.getOrDefault("")
            if (s.isEmpty()) return raw.trim()
        } else if ('/' in s && parseIpv4(s.substringBefore('/')) == null) {
            s = s.substringBefore('/').trim()
        }
        return s.trim().trimEnd('.').lowercase(Locale.ROOT)
    }

    internal fun effectiveRules(raw: String, russianSitesDirect: Boolean, preset: RussianBypassRouteStore.Preset? = null): List<String> {
        val manual = limitRules(parseRules(raw))
        if (!russianSitesDirect) return manual
        // Warm up known hosts. The shared core also learns other matching hosts during the session.
        val presetHosts = ((preset?.seeds ?: RUSSIAN_PRESET_SEED_HOSTS) +
            (preset?.domains ?: RUSSIAN_PRESET_DOMAINS) + listOf("lezhitli.ru", "reg.ru", "2ip.ru", "2ip.io"))
            .filter(::isDomainName)
        return (manual + presetHosts).distinct()
    }

    fun hasDomainRules(raw: String, russianSitesDirect: Boolean = false): Boolean {
        return effectiveRules(raw, russianSitesDirect)
            .any { parseRule(it) == null && domainLookupHosts(it) != null }
    }

    fun noteAppliedAllowedIps(allowedIps: String) {
        lastAppliedAllowedIps = allowedIps
    }

    fun clearResolveCache() {
        resolveCache.clear()
    }

    /**
     * Пока VPN активен — раз в [AUTO_REFRESH_INTERVAL_MS] заново резолвит домены
     * (если в настройках включён автоперерезолв).
     * Если набор IP изменился, вызывает [onIpsChanged] (обычно reload WireGuard).
     */
    @Synchronized
    fun startAutoRefresh(
        scope: CoroutineScope,
        appContext: Context,
        onIpsChanged: suspend () -> Unit
    ) {
        stopAutoRefresh()
        val app = appContext.applicationContext
        val events = Channel<Unit>(Channel.CONFLATED)
        refreshEvents = events
        nextRefreshMs = android.os.SystemClock.elapsedRealtime() + AUTO_REFRESH_INTERVAL_MS
        autoRefreshJob = scope.launch(Dispatchers.IO) {
            val store = SettingsStore(app)
            if (!store.bypassAutoRefresh.first()) {
                Log.d(TAG, "auto-refresh skipped (disabled in settings)")
                return@launch
            }
            Log.d(TAG, "auto-refresh started every ${AUTO_REFRESH_INTERVAL_MS / 1000}s")
            for (event in events) {
                try {
                    if (!store.bypassAutoRefresh.first()) {
                        Log.d(TAG, "auto-refresh stopped (disabled in settings)")
                        break
                    }
                    val raw = store.bypassRoutes.first()
                    val russianSitesDirect = store.russianSitesDirect.first()
                    if (!hasDomainRules(raw, russianSitesDirect)) continue
                    val result = buildAllowedIps(raw, app, russianSitesDirect)
                    val previous = lastAppliedAllowedIps
                    if (previous != null && result.allowedIps == previous) {
                        Log.d(TAG, "auto-refresh: IPs unchanged (${result.excludeCount} excludes)")
                        continue
                    }
                    Log.i(
                        TAG,
                        "auto-refresh: IPs changed (excludes=${result.excludeCount}), reloading WG"
                    )
                    onIpsChanged()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "auto-refresh failed: ${e.message}")
                }
            }
        }.also { job ->
            job.invokeOnCompletion {
                synchronized(this@BypassRoutes) {
                    if (refreshEvents === events) refreshEvents = null
                }
            }
        }
    }

    @Synchronized
    fun stopAutoRefresh() {
        refreshEvents?.close()
        refreshEvents = null
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    fun buildAllowedIps(
        rawRules: String,
        context: Context,
        russianSitesDirect: Boolean = false,
        protectedDns: Collection<String> = emptyList(),
    ): BuildResult = prepare(rawRules, context, russianSitesDirect, protectedDns).build(native = false)

    internal fun preview(raw: String, context: Context, russian: Boolean): BuildResult =
        prepare(raw, context, russian, emptyList()).build(native = android.os.Build.VERSION.SDK_INT >= 33)

    internal data class Plan(
        val manual: List<Ipv4Cidr>,
        val seeds: List<Ipv4Cidr>,
        val snapshot: List<Ipv4Cidr>,
        val protected: List<Ipv4Cidr>,
        val suffixes: List<String>,
        val unresolved: List<String> = emptyList(),
        val preview: List<String> = emptyList(),
    ) {
        fun platformRoutes(native: Boolean, live: Boolean): BuildResult =
            (if (live) copy(snapshot = emptyList()) else this).build(native)

        fun build(native: Boolean): BuildResult {
            // Fixed priority matters on Android 9–12 and legacy WireGuard where only
            // the complement fits. No automatic exclusion may capture VPN DNS.
            val excludes = (manual + seeds + snapshot).distinct().filter { route ->
                route.prefixLen > 0 && protected.none { route.contains(it) }
            }
            if (excludes.isEmpty()) return BuildResult("0.0.0.0/0", 0, unresolved, false, preview)
            if (native) {
                val direct = compact(excludes)
                if (direct == listOf(Ipv4Cidr.ALL)) return BuildResult("0.0.0.0/0", 0, unresolved, true, preview)
                return BuildResult("0.0.0.0/0", direct.size, unresolved, false, preview, direct)
            }
            return legacy(excludes, unresolved, preview)
        }
    }

    private fun compact(routes: List<Ipv4Cidr>): List<Ipv4Cidr> {
        val result = mutableListOf<Ipv4Cidr>()
        for (r in routes.sortedWith(compareBy({ it.network }, { it.prefixLen }))) {
            if (result.lastOrNull()?.contains(r) == true) continue
            var next = r
            while (result.isNotEmpty()) {
                val parent = result.last().tryMerge(next) ?: break
                result.removeAt(result.lastIndex)
                next = parent
            }
            result.add(next)
        }
        return result
    }

    internal fun suffixes(raw: String, russian: Boolean, preset: RussianBypassRouteStore.Preset? = null): List<String> {
        val manual = limitRules(parseRules(raw)).filter { it.startsWith("*.") }
            .map { it.drop(2) }.filter(::isDomainName)
        return if (!russian) manual else manual + (preset?.domains ?: RUSSIAN_PRESET_DOMAINS).map { "domain:$it" }
    }

    internal fun domainPlan(
        raw: String, russian: Boolean, preset: RussianBypassRouteStore.Preset?, dynamic: Boolean,
    ): Pair<List<String>, List<String>> {
        val rules = effectiveRules(raw, russian, preset)
            .filterNot { dynamic && it.startsWith("*.") && isDomainName(it.drop(2)) }
        return rules to if (dynamic) suffixes(raw, russian, preset) else emptyList()
    }

    internal fun prepare(
        rawRules: String, context: Context, russianSitesDirect: Boolean, protectedDns: Collection<String>,
        dynamic: Boolean = false,
    ): Plan {
        val manualRules = limitRules(parseRules(rawRules)).toSet()
        val preset = if (russianSitesDirect) RussianBypassRouteStore.preset(context) else null
        val (rules, suffixes) = domainPlan(rawRules, russianSitesDirect, preset, dynamic)
        val russianPresetRules = if (russianSitesDirect) {
            effectiveRules("", true, preset).toSet()
        } else {
            emptySet()
        }
        val protected = protectedDns.mapNotNull(::parseIpv4).map { Ipv4Cidr(it, 32) }
        // A wildcard-only configuration has no static addresses but still
        // needs a domain observer even when the Russian preset is off.
        if (rules.isEmpty()) return Plan(emptyList(), emptyList(), emptyList(), protected, suffixes)

        val app = context.applicationContext
        val goDnsArg = runBlocking(Dispatchers.IO) {
            SettingsStore(app).resolveGoDnsArg()
        }

        // Параллельный резолв всех доменных правил
        data class RuleResult(
            val rule: String,
            val cidrs: List<Ipv4Cidr>?,  // null = не домен / не резолвится
            val isDomain: Boolean,
        )

        val ruleResults: List<RuleResult> = runBlocking(Dispatchers.IO) {
            coroutineScope {
                val semaphore = Semaphore(MAX_PARALLEL_DNS_RULES)
                rules.map { rule ->
                    async {
                        val parsed = parseRule(rule)
                        if (parsed != null) {
                            return@async RuleResult(rule, parsed, false)
                        }
                        val hosts = if (rule in russianPresetRules) {
                            // Встроенные правила работают как доменные суффиксы в iOS.
                            // Для статической таблицы Android заранее получаем как apex,
                            // так и самый частый вариант перенаправления на www.
                            listOf(rule, "www.$rule")
                        } else {
                            domainLookupHosts(rule)
                                ?: return@async RuleResult(rule, null, false)
                        }
                        val resolved = semaphore.withPermit {
                            resolveHosts(goDnsArg, hosts)
                        }
                        RuleResult(rule, resolved.toList().ifEmpty { null }, true)
                    }
                }.awaitAll()
            }
        }

        val manual = linkedSetOf<Ipv4Cidr>()
        val seeds = linkedSetOf<Ipv4Cidr>()
        val unresolved = mutableListOf<String>()
        val preview = mutableListOf<String>()
        for (r in ruleResults) {
            val userRule = r.rule in manualRules
            val usable = r.cidrs.orEmpty().filter {
                it.prefixLen > 0 && protected.none(it::contains) &&
                    (!r.isDomain || !RussianBypassRouteStore.overlapsUnsafeLocalSpace(it))
            }
            if (usable.isEmpty() && userRule) unresolved.add(r.rule)
            if (userRule) manual.addAll(usable) else seeds.addAll(usable)
            if (r.isDomain && usable.isNotEmpty() && preview.size < 4) {
                preview.add("${r.rule} → ${usable.take(4).joinToString()}")
            }
        }
        // The shared engine reads its replaceable copy exactly once at FD
        // handoff, including when a transport restart reuses the platform TUN.
        val snapshot = if (russianSitesDirect && !dynamic) RussianBypassRouteStore.snapshot(app, protectedDns)
            .mapNotNull(RussianBypassRouteStore::parseCanonicalCidr) else emptyList()
        return Plan(manual.toList(), seeds.toList(), snapshot, protected,
            suffixes, unresolved, preview)
    }

    private fun legacy(
        excludes: List<Ipv4Cidr>, unresolved: List<String>, resolvedPreview: List<String>,
    ): BuildResult {
        var truncated = false
        val capped = excludes.take(MAX_EXCLUDE_PREFIXES)
        if (excludes.size > capped.size) truncated = true

        // Компактный комплемент: 0.0.0.0/0 минус все дыры сразу.
        // Старое поштучное subtract раздувало AllowedIPs до лимита
        // и отбрасывало хвост списка (ya.ru и т.п.).
        var allowed = complementCidrs(capped)
        var appliedExcludes = capped.size
        if (allowed.size > MAX_ALLOWED_PREFIXES) {
            truncated = true
            // Подбираем максимальное число excludes, которое влезает в лимит
            var lo = 0
            var hi = capped.size
            var best = emptyList<Ipv4Cidr>()
            var bestN = 0
            while (lo <= hi) {
                val mid = (lo + hi) / 2
                val candidate = complementCidrs(capped.take(mid))
                if (candidate.size <= MAX_ALLOWED_PREFIXES) {
                    best = candidate
                    bestN = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            allowed = best
            appliedExcludes = bestN
        }

        if (allowed.isEmpty()) {
            return BuildResult("0.0.0.0/0", 0, unresolved, true)
        }

        return BuildResult(
            allowedIps = allowed.joinToString(", ") { it.toString() },
            excludeCount = appliedExcludes,
            unresolved = unresolved,
            truncated = truncated,
            resolvedPreview = resolvedPreview,
        )
    }

    private fun parseRule(rule: String): List<Ipv4Cidr>? {
        parseCidr(rule)?.let { return listOf(it) }
        parseIpWildcard(rule)?.let { return listOf(it) }
        return null
    }

    /** Домен или *.domain → список хостов для DNS. */
    private fun domainLookupHosts(rule: String): List<String>? {
        var host = normalizeRuleInput(rule).lowercase(Locale.US)
        if (host.startsWith("*.")) {
            host = host.removePrefix("*.")
            if (!isDomainName(host)) return null
            // Явный wildcard: apex + www
            return listOf(host, "www.$host")
        }
        if (!isDomainName(host)) return null
        // Только то, что написал пользователь — иначе www.* раздувает AllowedIPs
        return listOf(host)
    }

    private fun isDomainName(host: String): Boolean {
        if (host.length !in 1..253) return false
        if (host.startsWith(".") || host.endsWith(".") || ".." in host) return false
        if (!host.contains('.')) return false
        val labels = host.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return false
        if (labels.any { !it.matches(Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$")) }) return false
        val tld = labels.last()
        return tld.any { it.isLetter() }
    }

    private fun resolveHosts(goDnsArg: String, hosts: List<String>): Set<Ipv4Cidr> {
        val now = System.currentTimeMillis()
        val out = linkedSetOf<Ipv4Cidr>()
        for (host in hosts) {
            val cacheKey = "$goDnsArg|$host"
            val cached = resolveCache[cacheKey]
            if (cached != null && now - cached.first < RESOLVE_TTL_MS && cached.second.isNotEmpty()) {
                out.addAll(cached.second)
                continue
            }
            val addrs = runCatching {
                AppDnsResolver.lookupAForBypass(goDnsArg, host)
            }.getOrElse {
                Log.w(TAG, "bypass DNS resolve failed for $host: ${it.message}")
                emptySet()
            }
            val effective = if (addrs.isNotEmpty()) {
                addrs
            } else {
                // при сбое DNS (часто при уже поднятом VPN) оставляем прошлые IP
                val stale = cached?.second.orEmpty()
                if (stale.isEmpty()) {
                    Log.w(TAG, "bypass DNS empty for $host, no stale cache")
                } else {
                    Log.w(TAG, "bypass DNS empty for $host, keep ${stale.size} stale IP(s)")
                }
                stale
            }
            if (effective.isNotEmpty()) {
                resolveCache[cacheKey] = now to effective
                out.addAll(effective)
            }
        }
        return out
    }

    private fun parseCidr(raw: String): Ipv4Cidr? {
        val s = raw.trim()
        val slash = s.indexOf('/')
        if (slash < 0) {
            val ip = parseIpv4(s) ?: return null
            return Ipv4Cidr(ip, 32)
        }
        val ip = parseIpv4(s.substring(0, slash)) ?: return null
        val prefix = s.substring(slash + 1).toIntOrNull() ?: return null
        if (prefix !in 0..32) return null
        return Ipv4Cidr(ip, prefix).networkCidr()
    }

    private fun parseIpWildcard(raw: String): Ipv4Cidr? {
        val parts = raw.trim().split('.')
        if (parts.size != 4) return null
        if (parts.none { it == "*" }) return null
        var network = 0L
        var prefix = 0
        var seenStar = false
        for (i in 0..3) {
            val p = parts[i]
            if (p == "*") {
                seenStar = true
                continue
            }
            if (seenStar) return null
            val o = p.toIntOrNull() ?: return null
            if (o !in 0..255) return null
            network = network or (o.toLong() shl (24 - 8 * i))
            prefix = (i + 1) * 8
        }
        return Ipv4Cidr(network, prefix).networkCidr()
    }

    private fun parseIpv4(s: String): Long? {
        val parts = s.split('.')
        if (parts.size != 4) return null
        var ip = 0L
        for (i in 0..3) {
            val o = parts[i].toIntOrNull() ?: return null
            if (o !in 0..255) return null
            ip = ip or (o.toLong() shl (24 - 8 * i))
        }
        return ip
    }

    /**
     * 0.0.0.0/0 минус [holes] → компактный список CIDR для AllowedIPs.
     * Гораздо меньше префиксов, чем поштучный subtract+split.
     */
    private fun complementCidrs(holes: Collection<Ipv4Cidr>): List<Ipv4Cidr> {
        if (holes.isEmpty()) return listOf(Ipv4Cidr.ALL)

        // Сводим дыры к непересекающимся диапазонам [start, end]
        val ranges = holes.map { h ->
            val n = h.networkCidr()
            val start = n.network
            val hostBits = 32 - n.prefixLen
            val size = if (hostBits >= 32) 0x1_0000_0000L else (1L shl hostBits)
            start to (start + size - 1)
        }.sortedBy { it.first }

        val merged = ArrayList<Pair<Long, Long>>(ranges.size)
        for ((start, end) in ranges) {
            if (merged.isEmpty() || start > merged.last().second + 1) {
                merged.add(start to end)
            } else {
                val prev = merged.removeAt(merged.lastIndex)
                merged.add(prev.first to maxOf(prev.second, end))
            }
        }

        val out = ArrayList<Ipv4Cidr>(merged.size * 2 + 2)
        var cursor = 0L
        for ((start, end) in merged) {
            if (cursor < start) {
                out.addAll(rangeToCidrs(cursor, start - 1))
            }
            cursor = end + 1
            if (cursor > 0xFFFF_FFFFL) break
        }
        if (cursor <= 0xFFFF_FFFFL) {
            out.addAll(rangeToCidrs(cursor, 0xFFFF_FFFFL))
        }
        return out
    }

    /** Максимальные CIDR, покрывающие включительный диапазон IP. */
    private fun rangeToCidrs(start: Long, end: Long): List<Ipv4Cidr> {
        if (start > end) return emptyList()
        // Полное пространство
        if (start == 0L && end == 0xFFFF_FFFFL) return listOf(Ipv4Cidr.ALL)

        val out = ArrayList<Ipv4Cidr>(8)
        var cur = start
        while (cur <= end) {
            val remaining = end - cur + 1
            // Крупнейший блок-степень-двойки, выровненный по cur и ≤ remaining.
            // Нельзя делать 1L shl 32 — у Long сдвиг маскируется до 6 бит.
            val alignBits = when {
                cur == 0L -> 31
                else -> cur.countTrailingZeroBits().coerceAtMost(31)
            }
            var lenBits = 0
            while (lenBits < alignBits) {
                val nextSize = 1L shl (lenBits + 1)
                if (nextSize > remaining) break
                lenBits++
            }
            val block = 1L shl lenBits
            out.add(Ipv4Cidr(cur, 32 - lenBits))
            cur += block
        }
        return out
    }


}

/** IPv4 CIDR as network address (host bits zeroed) + prefix length. */
data class Ipv4Cidr(val network: Long, val prefixLen: Int) {
    init {
        require(prefixLen in 0..32)
        require(network in 0..0xFFFF_FFFFL)
    }

    fun networkCidr(): Ipv4Cidr = Ipv4Cidr(network and mask(), prefixLen)

    fun mask(): Long = if (prefixLen == 0) 0L else (-1L shl (32 - prefixLen)) and 0xFFFF_FFFFL

    fun contains(other: Ipv4Cidr): Boolean {
        if (prefixLen > other.prefixLen) return false
        return (other.network and mask()) == network
    }

    fun overlaps(other: Ipv4Cidr): Boolean = contains(other) || other.contains(this)

    fun subtract(hole: Ipv4Cidr): List<Ipv4Cidr> {
        val self = networkCidr()
        val h = hole.networkCidr()
        if (!self.overlaps(h)) return listOf(self)
        if (h.contains(self)) return emptyList()
        // Split self until hole is carved out.
        val result = ArrayList<Ipv4Cidr>(8)
        val queue = ArrayDeque<Ipv4Cidr>()
        queue.add(self)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!cur.overlaps(h)) {
                result.add(cur)
                continue
            }
            if (h.contains(cur)) continue
            if (cur.prefixLen >= 32) continue
            val (left, right) = cur.split()
            queue.add(left)
            queue.add(right)
        }
        return result
    }

    fun split(): Pair<Ipv4Cidr, Ipv4Cidr> {
        require(prefixLen < 32)
        val bit = 1L shl (31 - prefixLen)
        val left = Ipv4Cidr(network, prefixLen + 1)
        val right = Ipv4Cidr(network or bit, prefixLen + 1)
        return left to right
    }

    fun tryMerge(other: Ipv4Cidr): Ipv4Cidr? {
        if (prefixLen != other.prefixLen || prefixLen == 0) return null
        val parentLen = prefixLen - 1
        val parentMask = if (parentLen == 0) 0L else (-1L shl (32 - parentLen)) and 0xFFFF_FFFFL
        if ((network and parentMask) != (other.network and parentMask)) return null
        val bit = 1L shl (31 - parentLen)
        if ((network xor other.network) != bit) return null
        return Ipv4Cidr(network and parentMask, parentLen)
    }

    override fun toString(): String {
        val a = ((network ushr 24) and 0xff).toInt()
        val b = ((network ushr 16) and 0xff).toInt()
        val c = ((network ushr 8) and 0xff).toInt()
        val d = (network and 0xff).toInt()
        return "$a.$b.$c.$d/$prefixLen"
    }

    companion object {
        val ALL = Ipv4Cidr(0, 0)

        fun fromAddress(bytes: ByteArray): Ipv4Cidr {
            require(bytes.size == 4)
            var ip = 0L
            for (i in 0..3) {
                ip = ip or ((bytes[i].toLong() and 0xff) shl (24 - 8 * i))
            }
            return Ipv4Cidr(ip, 32)
        }
    }
}
