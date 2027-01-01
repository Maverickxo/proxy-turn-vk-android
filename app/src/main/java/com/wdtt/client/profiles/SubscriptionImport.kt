package com.wdtt.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class ParsedRemoteSubscription(
    val profiles: List<ConnectionProfile>,
    val subscriptionName: String? = null,
    val description: String = "",
    val trafficUsedMb: Double = 0.0,
    val trafficLimitMb: Double = 0.0,
    val updatedAt: String = "",
    val version: Int = 0
)

/** Ordinary invitations select personal VK, but only local setup or encrypted
 * device enrollment can supply the user's own rooms. Clear vkHashes too,
 * since older profiles use it when the dedicated personal pool is empty. */
internal fun VKHashSource.importedRoomHashes(raw: String): String =
    if (this == VKHashSource.PERSONAL) "" else raw

object SubscriptionImport {
    internal const val INCOMPLETE_INVITATION =
        "Приглашение неполное или повреждено. Запросите новую ссылку у администратора."

    internal const val UNAVAILABLE =
        "Не удалось обновить подписку. Повторите попытку позже или обратитесь к администратору."

    /** Keep subscription parsing bounded so a truncated/malicious response can
     * never be treated as a valid partial profile set. */
    internal const val MAX_BODY_BYTES = 1_048_576
    internal const val MAX_PROFILES = 100

    suspend fun fetch(url: String): Result<ParsedRemoteSubscription> = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("Адрес подписки должен начинаться с http:// или https://"))
        }

        // Shadow Link keeps the public subscription URL compatible with legacy
        // WDTT/iOS clients and exposes the Android JSON contract explicitly.
        // Try that representation first, then retain compatibility with generic
        // qWDTT subscription servers that already return JSON at the original URL.
        val candidates = listOf(qwdttFormatUrl(trimmed), trimmed).distinct()
        var lastError: Exception = IllegalArgumentException("Неверный формат подписки")
        for (candidate in candidates) {
            try {
                val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 20_000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/json, text/plain, */*")
                    setRequestProperty("User-Agent", "qWDTT-Subscription/1.0")
                }
                val body = try {
                    if (conn.responseCode !in 200..299) throw IOException(UNAVAILABLE)
                    conn.inputStream.use(::readBoundedUtf8)
                } finally {
                    conn.disconnect()
                }
                val parsed = parsePayload(body)
                    ?: throw IllegalArgumentException("Неверный формат подписки")
                if (parsed.profiles.isEmpty()) {
                    throw IllegalArgumentException("В подписке нет профилей")
                }
                return@withContext Result.success(parsed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // Do not display or persist a URL containing a private subscription identifier.
                lastError = IOException(UNAVAILABLE)
            } catch (e: Exception) {
                lastError = e
            }
        }
        Result.failure(lastError)
    }

    internal fun qwdttFormatUrl(url: String): String {
        if (Regex("(?:^|[?&])format=", RegexOption.IGNORE_CASE).containsMatchIn(url)) return url
        val fragmentAt = url.indexOf('#').let { if (it < 0) url.length else it }
        val base = url.substring(0, fragmentAt)
        val fragment = url.substring(fragmentAt)
        val separator = if ('?' in base) '&' else '?'
        return "$base${separator}format=qwdtt$fragment"
    }

    fun parsePayload(rawText: String): ParsedRemoteSubscription? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null

        var jsonStr = trimmed
        if (!trimmed.startsWith("[") && !trimmed.startsWith("{") &&
            !trimmed.startsWith("qwdtt:") && !trimmed.startsWith("wdtt://")) {
            try {
                val decoded = android.util.Base64.decode(trimmed, android.util.Base64.DEFAULT)
                jsonStr = String(decoded, Charsets.UTF_8).trim()
            } catch (_: Exception) {
            }
        }

        if (jsonStr.startsWith("qwdtt://config") || jsonStr.startsWith("qwdtt:config")) {
            val single = parseQwdttUri(jsonStr) ?: return null
            return ParsedRemoteSubscription(profiles = listOf(single), subscriptionName = single.name)
        }
        if (jsonStr.startsWith("wdtt://")) {
            val single = parseWdttJsonUri(jsonStr) ?: return null
            return ParsedRemoteSubscription(profiles = listOf(single), subscriptionName = single.name)
        }

        var description = ""
        var trafficUsed = 0.0
        var trafficLimit = 0.0
        var updatedAt = ""
        var version = 0
        var suggestedName: String? = null

        if (jsonStr.startsWith("{")) {
            try {
                val root = JSONObject(jsonStr)
                suggestedName = root.optString("subscriptionName", root.optString("groupName", "")).ifBlank { null }
                description = root.optString("description", root.optString("info", ""))
                trafficUsed = root.optDouble("trafficUsedMb", root.optDouble("trafficMb", 0.0))
                trafficLimit = root.optDouble("trafficLimitMb", root.optDouble("trafficLimit", 0.0))
                updatedAt = root.optString("updatedAt", root.optString("updated", ""))
                version = root.optInt("version", root.optInt("schema", 0))

                val array = root.optJSONArray("profiles") ?: root.optJSONArray("servers")
                // iOS exports a single .qwdtt file as a bare JSON object.
                if (array == null && root.has("peer") && !root.has("profiles") && !root.has("servers")) {
                    val single = parseProfileObject(root) ?: return null
                    return ParsedRemoteSubscription(listOf(single), suggestedName ?: single.name)
                }
                if (array != null) {
                    val profiles = parseProfileArray(array, suggestedName)
                    if (profiles.isNotEmpty()) {
                        return ParsedRemoteSubscription(
                            profiles = profiles,
                            subscriptionName = suggestedName,
                            description = description,
                            trafficUsedMb = trafficUsed,
                            trafficLimitMb = trafficLimit,
                            updatedAt = updatedAt,
                            version = version
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (jsonStr.startsWith("[")) {
            try {
                val array = JSONArray(jsonStr)
                if (array.length() > 0) {
                    val first = array.optJSONObject(0)
                    val gName = first?.optString("groupName", "") ?: ""
                    if (gName.isNotBlank()) suggestedName = gName
                }
                val profiles = parseProfileArray(array, suggestedName)
                if (profiles.isNotEmpty()) {
                    return ParsedRemoteSubscription(
                        profiles = profiles,
                        subscriptionName = suggestedName,
                        description = description,
                        trafficUsedMb = trafficUsed,
                        trafficLimitMb = trafficLimit,
                        updatedAt = updatedAt,
                        version = version
                    )
                }
            } catch (_: Exception) {
            }
        }

        return null
    }

    private fun parseProfileArray(array: JSONArray, fallbackGroupName: String?): List<ConnectionProfile> {
        require(array.length() in 1..MAX_PROFILES) { "Неверное количество профилей в подписке" }
        val list = ArrayList<ConnectionProfile>(array.length())
        for (i in 0 until array.length()) {
            val jsonObj = array.optJSONObject(i)
                ?: throw IllegalArgumentException("Профиль подписки повреждён")
            list += parseProfileObject(jsonObj)
                ?: throw IllegalArgumentException("Профиль подписки неполный")
        }
        require(list.isNotEmpty()) { "В подписке нет профилей" }
        return list
    }

    private data class Identity(val invitation: String, val account: String)

    private fun identity(fields: Sequence<Pair<String, Any?>>): Identity? {
        var invitation = ""
        var account = ""
        for ((key, raw) in fields) {
            val name = key.lowercase()
            if (name != "invitationid" && name != "managedsubid" && name != "subid") continue
            // Never round an account number through Double or use a boolean as an ID.
            if (raw == null || raw === JSONObject.NULL) continue
            val value = when (raw) {
                is String -> raw.trim()
                is Int, is Long -> raw.toString()
                else -> return null
            }
            if (value.isEmpty() || value.equals("null", true)) continue
            if (value.any(Char::isISOControl)) return null
            if (name == "invitationid") {
                val uuid = runCatching { UUID.fromString(value) }.getOrNull() ?: return null
                if (!uuid.toString().equals(value, true) ||
                    (invitation.isNotEmpty() && !invitation.equals(value, true))) return null
                invitation = value
            } else {
                if (account.isNotEmpty() && account != value) return null
                account = value
            }
        }
        return Identity(invitation, account)
    }

    // Shared by native links, QR, .qwdtt files and all entries of a subscription.
    // A personal pool or a deferred WorkSpace room is created by the recipient.
    private fun completeProfile(
        peer: String, password: String, source: VKHashSource, broker: String, hashes: String,
    ): Boolean {
        if (peer.isBlank() || password.isBlank()) return false
        if (broker.isNotEmpty() && ServerVKClient.managedEndpoint(broker, peer) == null) return false
        return when (source) {
            VKHashSource.SERVER -> broker.isNotEmpty()
            VKHashSource.CATALOG -> broker.isNotEmpty() &&
                VkRoomPool.isValid(VkRoomPool.parse(hashes), allowEmpty = false)
            else -> true
        }
    }

    private fun parseProfileObject(jsonObj: JSONObject): ConnectionProfile? {
        val identity = identity(jsonObj.keys().asSequence().map { it to jsonObj.opt(it) }) ?: return null
        val name = jsonObj.optString("name", "Imported")
        val peer = jsonObj.optionalSourceField("peer")
        if (peer.isBlank()) return null
        val hashesValue = if (jsonObj.has("hashes")) jsonObj.opt("hashes") else jsonObj.opt("vkHashes")
        val hashes = when (hashesValue) {
            is JSONArray -> (0 until hashesValue.length())
                .map { hashesValue.optString(it).trim() }
                .filter { it.isNotEmpty() }
                .joinToString(",")
            is String -> hashesValue
            else -> ""
        }
        val workers = jsonObj.optInt("workers", jsonObj.optInt("workersPerHash", 9))
        val port = jsonObj.optInt("port", jsonObj.optInt("listenPort", 9000))
        if (workers !in 1..128 || port !in 1..65535) return null
        val pass = if (jsonObj.isNull("password")) {
            if (jsonObj.isNull("pass")) return null else jsonObj.getString("pass")
        } else jsonObj.getString("password")
        if (pass.isBlank()) return null
        val traffic = jsonObj.optDouble("trafficMb", jsonObj.optDouble("trafficUsedMb", 0.0)).takeIf { it.isFinite() } ?: 0.0
        val vkSource = VKHashSource.fromStored(jsonObj.optString("vkSource"))
        val serverVkUrl = jsonObj.optionalSourceField("serverVKURL")
        if (!completeProfile(peer, pass, vkSource, serverVkUrl, hashes)) return null
        if (vkSource == VKHashSource.CATALOG && hashesValue is JSONArray &&
            (0 until hashesValue.length()).any { hashesValue.opt(it) !is String }) return null
        val rawWorkspaceCallLink = jsonObj.workspaceRoomValue()
        val workspaceCallLink = if (vkSource == VKHashSource.WORKSPACE) {
            // Match iOS import semantics: WorkSpace is a standalone source,
            // so malformed links and mixed VK room hashes must be rejected at
            // the boundary instead of being persisted for a later failure.
            if (hashes.isNotBlank() || serverVkUrl.isNotBlank() || jsonObj.optString("mode").equals("raw", true) ||
                jsonObj.optBoolean("raw")) return null
            WorkspaceCallLink.imported(rawWorkspaceCallLink, identity.invitation, jsonObj.optString("statsToken"))
                ?: return null
        } else rawWorkspaceCallLink
        return ConnectionProfile(
            id = UUID.randomUUID().toString(),
            name = name,
            peer = peer,
            vkHashes = vkSource.importedRoomHashes(hashes),
            workersPerHash = workers,
            listenPort = port,
            password = pass,
            trafficMb = traffic.coerceAtLeast(0.0),
            groupId = "",
            useGlobalHashes = hashes.isBlank() && vkSource != VKHashSource.PERSONAL && vkSource != VKHashSource.WORKSPACE,
            diagKey = jsonObj.optString("diagKey", jsonObj.optString("dk", "")).trim(),
            serverWgPort = jsonObj.optInt("wgPort", 0).takeIf { it in 1..65535 } ?: 0,
            serverRawPort = jsonObj.optInt("rawPort", 0).takeIf { it in 1..65535 } ?: 0,
            serverDirectPort = jsonObj.optInt("directPort", 0).takeIf { it in 1..65535 } ?: 0,
            invitationId = identity.invitation,
            guestStatsToken = jsonObj.optionalSourceField("statsToken"),
            managedSubId = identity.account,
            managedConfigRevision = jsonObj.optInt("configRevision", 0),
            vkHashSource = vkSource,
            workspaceCallLink = workspaceCallLink,
            serverVK = ServerVKSettings(endpoint = serverVkUrl.takeIf { ServerVKClient.endpoint(it) != null }.orEmpty()),
        )
    }

    private fun readBoundedUtf8(input: java.io.InputStream): String {
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (bytes.size() + count > MAX_BODY_BYTES) {
                throw IllegalArgumentException("Ответ подписки слишком большой или обрезан")
            }
            bytes.write(buffer, 0, count)
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private fun parseQwdttUri(trimmed: String): ConnectionProfile? {
        return try {
            fun decode(value: String) = java.net.URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
            val identity = identity(trimmed.substringAfter('?', "").substringBefore('#').splitToSequence('&').map {
                decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
            }) ?: return null
            val name = queryValue(trimmed, "name") ?: "QR Профиль"
            val peer = queryValue(trimmed, "peer") ?: return null
            val hashes = queryValue(trimmed, "hashes") ?: ""
            val workers = queryValue(trimmed, "workers")?.toIntOrNull() ?: 9
            val port = queryValue(trimmed, "port")?.toIntOrNull() ?: 9000
            // Server-generated qWDTT links put an unescaped password last, so
            // it may legitimately contain '&'. iOS invitation links use a
            // percent-encoded password and append invitationID/statsToken.
            // Prefer Android's bounded query value whenever fields follow the
            // password; otherwise preserve the server's raw trailing value.
            val passKey = when {
                queryValue(trimmed, "pass") != null -> "pass"
                queryValue(trimmed, "password") != null -> "password"
                else -> return null
            }
            if (queryValue(trimmed, passKey).isNullOrBlank()) return null
            val pass = qwdttPassword(trimmed.substringBefore('#'), passKey) ?: return null
            val vkSource = VKHashSource.fromStored(queryValue(trimmed, "vkSource"))
            val serverVkUrl = queryValue(trimmed, "serverVKURL").orEmpty().trim()
            if (!completeProfile(peer, pass, vkSource, serverVkUrl, hashes)) return null
            val rawWorkspaceCallLink = (queryValue(trimmed, "workspaceCallLink") ?: queryValue(trimmed, "callLink")).orEmpty().trim()
            val workspaceCallLink = if (vkSource == VKHashSource.WORKSPACE) {
                if (hashes.isNotBlank() || serverVkUrl.isNotBlank() ||
                    queryValue(trimmed, "mode").equals("raw", true) ||
                    queryValue(trimmed, "raw")?.lowercase() in setOf("true", "1", "yes")) return null
                WorkspaceCallLink.imported(rawWorkspaceCallLink, identity.invitation,
                    queryValue(trimmed, "statsToken").orEmpty()) ?: return null
            } else rawWorkspaceCallLink
            ConnectionProfile(
                id = UUID.randomUUID().toString(),
                name = name,
                peer = peer,
                vkHashes = vkSource.importedRoomHashes(hashes),
                workersPerHash = workers,
                listenPort = port,
                password = pass,
                useGlobalHashes = hashes.isBlank() && vkSource != VKHashSource.PERSONAL && vkSource != VKHashSource.WORKSPACE,
                diagKey = queryValue(trimmed, "dk").orEmpty().trim(),
                serverWgPort = queryValue(trimmed, "wg")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                serverRawPort = (queryValue(trimmed, "raw") ?: queryValue(trimmed, "rawPort"))?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                serverDirectPort = (queryValue(trimmed, "direct") ?: queryValue(trimmed, "directPort"))?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                invitationId = identity.invitation,
                guestStatsToken = queryValue(trimmed, "statsToken").orEmpty().trim(),
                managedSubId = identity.account,
                managedConfigRevision = queryValue(trimmed, "configRevision")?.toIntOrNull() ?: 0,
                vkHashSource = vkSource,
                workspaceCallLink = workspaceCallLink,
                serverVK = ServerVKSettings(endpoint = serverVkUrl.takeIf { ServerVKClient.endpoint(it) != null }.orEmpty()),
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun queryValue(uri: String, key: String): String? {
        val query = uri.substringAfter('?', "").substringBefore('#')
        val raw = query.split('&').firstOrNull { it.substringBefore('=') == key }?.substringAfter('=', "") ?: return null
        return java.net.URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8.name())
    }

    internal fun trailingRawQueryValue(uri: String, key: String): String? {
        val raw = rawQueryTail(uri, key) ?: return null
        // URLDecoder normally turns '+' into a space; in the raw trailing
        // password it is a literal character because the server did not use
        // form encoding.  Protect it while decoding any percent escapes.
        return java.net.URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8.name())
    }

    internal fun qwdttPassword(uri: String, key: String = "pass"): String? {
        val raw = rawQueryTail(uri, key) ?: return null
        // These fields are appended by the iOS invitation exporter after its
        // percent-encoded password. Server links omit them and intentionally
        // leave pass last so literal ampersands remain part of the password.
        val suffix = Regex(
            "&(?:invitationID|statsToken|managedSubID|managedSubId|subID|subId|configRevision|vkSource|serverVKURL|mode|rawPort|workspaceCallLink|callLink|dk)=",
            RegexOption.IGNORE_CASE
        ).find(raw)
        val bounded = if (suffix == null) raw else raw.substring(0, suffix.range.first)
        return java.net.URLDecoder.decode(bounded.replace("+", "%2B"), Charsets.UTF_8.name())
    }

    private fun rawQueryTail(uri: String, key: String): String? {
        val markers = listOf("&$key=", "?$key=")
        val match = markers
            .map { marker -> uri.lastIndexOf(marker) to marker }
            .filter { it.first >= 0 }
            .maxByOrNull { it.first }
            ?: return null
        return uri.substring(match.first + match.second.length)
    }

    /** Only the original colon-delimited WDTT syntax has a separate local parser.
     * Never retry a rejected qWDTT link or JSON file under less strict rules. */
    internal fun parseLocalPayload(text: String): ParsedRemoteSubscription? {
        val raw = text.trim()
        if (!raw.startsWith("wdtt://") || ':' !in raw.removePrefix("wdtt://")) return parsePayload(raw)
        val fields = raw.removePrefix("wdtt://").split(':', limit = 6)
        if (fields.size != 6 || fields[0].isBlank() || fields[4].isBlank()) return null
        val dtls = fields[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val profile = ConnectionProfile(
            id = UUID.randomUUID().toString(), name = "WDTT ${fields[0]}",
            peer = "${fields[0]}:$dtls", vkHashes = fields[5], workersPerHash = 9,
            listenPort = fields[3].toIntOrNull() ?: 9000, password = fields[4],
        )
        return ParsedRemoteSubscription(listOf(profile), profile.name)
    }

    /** Canonical Shadow Link/WDTT link: wdtt:// + base64(JSON). */
    private fun parseWdttJsonUri(trimmed: String): ConnectionProfile? {
        return try {
            val encoded = trimmed.removePrefix("wdtt://").trim()
            // Colon links are handled by parseLocalPayload.
            if (':' in encoded) return null
            val decoded = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
            val root = JSONObject(String(decoded, Charsets.UTF_8))
            val host = root.optString("ip", root.optString("add", "")).trim()
            val dtls = root.optInt("dtls", 56000).takeIf { it in 1..65535 } ?: 56000
            val password = root.optString("pass", root.optString("id", ""))
            if (host.isBlank() || password.isBlank()) return null
            val peerHost = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
            val name = root.optString("name", root.optString("ps", "Shadow Link")).ifBlank { "Shadow Link" }
            ConnectionProfile(
                id = UUID.randomUUID().toString(),
                name = name,
                peer = "$peerHost:$dtls",
                vkHashes = root.optString("hash", ""),
                workersPerHash = 30,
                listenPort = 9000,
                password = password,
                useGlobalHashes = root.optString("hash", "").isBlank(),
                serverWgPort = (dtls + 1).coerceAtMost(65535),
                serverRawPort = root.optInt("raw", 0).takeIf { it in 1..65535 } ?: 0,
                serverDirectPort = (dtls + 2).coerceAtMost(65535),
            )
        } catch (_: Exception) {
            null
        }
    }
}
