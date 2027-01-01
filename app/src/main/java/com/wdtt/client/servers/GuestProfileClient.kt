package com.wdtt.client

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class GuestSelfStats(
    val name: String,
    val active: Boolean,
    val online: Boolean,
    val expiresAt: Long,
    val maxDevices: Int,
    val devicesBound: Int,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val trafficLimitBytes: Long,
    val updatedAt: Long,
)

data class ManagedProfileConfig(
    val endpointHost: String,
    val dtlsPort: Int,
    val rawPort: Int,
    val hashes: String,
    val workers: Int,
    val subId: String,
    val configRevision: Int,
    val vkHashSource: VKHashSource,
    val serverVkUrl: String = "",
    val workspaceCallLink: String = "",
)

object GuestProfileClient {
    private const val PORT = 2862
    private const val PROTOCOL = 2
    private val random = SecureRandom()
    private val tokenPattern = Regex("^[A-Za-z0-9_-]{32,128}$")
    private val subIdPattern = Regex("^[A-Za-z0-9_-]{8,128}$")
    private val domainPattern = Regex("^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    suspend fun fetchStats(context: Context, profile: ConnectionProfile): GuestSelfStats {
        require(runCatching { UUID.fromString(profile.invitationId) }.isSuccess) { "Приглашение повреждено" }
        require(tokenPattern.matches(profile.guestStatsToken)) { "Токен статистики повреждён" }
        val reply = exchange(context, profile, profile.guestStatsToken, "stats", JSONObject().apply {
            put("invitationID", profile.invitationId.lowercase())
        })
        require(reply.optBoolean("ok")) { readable(reply.optString("error")) }
        return GuestSelfStats(
            name = reply.optString("name"),
            active = reply.optBoolean("active"),
            online = reply.optBoolean("online"),
            expiresAt = reply.optLong("expiresAt"),
            maxDevices = reply.optInt("maxDevices"),
            devicesBound = reply.optInt("devicesBound"),
            uploadBytes = reply.optLong("uploadBytes"),
            downloadBytes = reply.optLong("downloadBytes"),
            trafficLimitBytes = reply.optLong("trafficLimitBytes"),
            updatedAt = reply.optLong("updatedAt"),
        )
    }

    internal suspend fun sync(
        context: Context,
        profile: ConnectionProfile,
        subscription: Boolean,
    ): ConnectionProfile {
        require(profile.password.isNotEmpty() && profile.password.length <= 128) { "Профиль не поддерживает синхронизацию" }
        require(runCatching { UUID.fromString(profile.invitationId) }.isSuccess) { "Приглашение повреждено" }
        val reply = exchange(context, profile, profile.password, "sync", JSONObject().apply {
            put("invitationID", profile.invitationId.lowercase())
        })
        return applySyncReply(profile, reply, subscription)
    }

    internal fun applySyncReply(profile: ConnectionProfile, reply: JSONObject, subscription: Boolean): ConnectionProfile {
        if (!reply.optBoolean("ok")) {
            val code = reply.optString("error")
            if (code in setOf("unauthorized", "inactive", "access_disabled", "access_expired", "traffic_limit", "device_bound", "device_limit")) {
                throw ServerVKFailure(code)
            }
            throw IllegalArgumentException(readable(code))
        }
        // A subscription checks access, but its transport settings come
        // exclusively from the feed. VK rooms have their own broker request.
        if (subscription) return profile
        return merge(profile, parseConfig(profile, reply))
    }

    private fun parseConfig(profile: ConnectionProfile, reply: JSONObject): ManagedProfileConfig {
        val host = reply.optString("endpointHost").trim().lowercase().trimEnd('.')
        require(isValidHost(host)) { "Сервер прислал неверный адрес" }
        val dtls = reply.optInt("dtlsPort")
        val raw = reply.optInt("rawPort")
        val subId = reply.optString("subID")
        require(dtls in 1..65535 && (raw == 0 || raw in 1..65535) && subIdPattern.matches(subId)) {
            "Сервер прислал неверную конфигурацию"
        }
        val hashes = VkRoomPool.parseJson(reply.optJSONArray("hashes")).joinToString(",")
        val source = VKHashSource.fromStored(reply.optString("vkSource"))
        val serverVkUrl = reply.optionalSourceField("serverVKURL")
        val rawWorkspaceCallLink = reply.workspaceRoomValue()
        val workspaceCallLink = if (source == VKHashSource.WORKSPACE) {
            require(hashes.isBlank() && serverVkUrl.isBlank()) { "Нельзя смешивать WorkSpace и другие источники VK" }
            WorkspaceCallLink.imported(rawWorkspaceCallLink, profile.invitationId, profile.guestStatsToken)
                ?: throw IllegalArgumentException("Сервер прислал недействительную ссылку WorkSpace")
        } else rawWorkspaceCallLink
        if (serverVkUrl.isNotEmpty()) require(ServerVKClient.managedEndpoint(serverVkUrl, host) != null) {
            "Сервер прислал неверный адрес VK"
        }
        Log.i("GuestProfileClient", "Managed profile synced: source=${source.storedValue.ifBlank { "legacy" }}, hashes=${hashes.split(',').count { it.isNotBlank() }}, revision=${reply.optInt("configRevision")}")
        return ManagedProfileConfig(
            endpointHost = host,
            dtlsPort = dtls,
            rawPort = raw,
            hashes = hashes,
            workers = reply.optInt("workers", 30).coerceIn(1, 128),
            subId = subId,
            configRevision = reply.optInt("configRevision"),
            vkHashSource = source,
            serverVkUrl = serverVkUrl,
            workspaceCallLink = workspaceCallLink,
        )
    }

    /**
     * Applies a managed update without ever treating an empty personal pool as
     * permission to reuse the previously supplied server hashes.
     */
    internal fun merge(profile: ConnectionProfile, remote: ManagedProfileConfig): ConnectionProfile {
        val personalHashes = profile.personalVkHashes.ifBlank {
            profile.vkHashes.takeIf { profile.vkHashSource == VKHashSource.PERSONAL }.orEmpty()
        }
        // A user-selected Personal VK or WorkSpace source is a local override.
        // Refreshing the managed assignment must update the server marker and
        // assigned payload, but must not silently switch the next connection.
        val effectiveSource = ManagedVkPolicyResolver.resolveRequestedSource(profile.vkHashSource, remote.vkHashSource)
        val hashes = when (effectiveSource) {
            VKHashSource.PERSONAL -> personalHashes
            VKHashSource.SERVER, VKHashSource.WORKSPACE -> ""
            else -> if (remote.vkHashSource == VKHashSource.UNSPECIFIED) remote.hashes.ifBlank { profile.vkHashes } else remote.hashes
        }
        val host = if (remote.endpointHost.contains(':')) "[${remote.endpointHost}]" else remote.endpointHost
        val peer = "$host:${remote.dtlsPort}"
        val endpoint = remote.serverVkUrl.ifBlank {
            profile.serverVK.endpoint.takeIf { ServerVKClient.managedEndpoint(it, peer) != null }.orEmpty()
        }
        val broker = profile.serverVK.takeIf { it.endpoint == endpoint } ?: ServerVKSettings(endpoint = endpoint)
        return profile.copy(
            peer = peer,
            vkHashes = hashes,
            useGlobalHashes = if (remote.vkHashSource == VKHashSource.UNSPECIFIED) {
                profile.useGlobalHashes
            } else false,
            workersPerHash = remote.workers,
            serverRawPort = remote.rawPort.takeIf { it > 0 } ?: profile.serverRawPort,
            managedSubId = remote.subId,
            managedConfigRevision = remote.configRevision,
            vkHashSource = effectiveSource,
            vkAuthorizationMode = if (effectiveSource == VKHashSource.CATALOG) {
                VKAuthorizationMode.AUTHORIZED
            } else profile.vkAuthorizationMode,
            personalVkHashes = personalHashes,
            serverVK = broker.copy(
                enabled = effectiveSource == VKHashSource.SERVER && broker.enabled,
                catalogHashes = if (remote.vkHashSource == VKHashSource.CATALOG) remote.hashes else broker.catalogHashes,
                managedSource = remote.vkHashSource.storedValue.ifBlank { broker.managedSource },
                providedHashes = when (remote.vkHashSource) {
                    VKHashSource.PROVIDED -> validatedProvidedHashes(remote.hashes)
                    VKHashSource.UNSPECIFIED -> broker.providedHashes
                    else -> ""
                },
            ),
            workspaceCallLink = when {
                profile.vkHashSource == VKHashSource.WORKSPACE && WorkspaceCallLink.validated(profile.workspaceCallLink) != null -> profile.workspaceCallLink
                effectiveSource == VKHashSource.WORKSPACE && remote.workspaceCallLink.isNotBlank() -> remote.workspaceCallLink
                else -> profile.workspaceCallLink
            },
        )
    }

    private suspend fun exchange(
        context: Context,
        profile: ConnectionProfile,
        secret: String,
        operation: String,
        request: JSONObject,
    ): JSONObject = withTimeout(8_000) {
        // The app UID is intentionally outside the VPN so its transport cannot loop back
        // into the TUN. Use the profile's public endpoint and authenticate without sending
        // either the invitation token or the VPN password over the network.
        @Suppress("UNUSED_VARIABLE") val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            val invitation = profile.invitationId.lowercase()
            val timestamp = System.currentTimeMillis() / 1_000L
            val nonceBytes = ByteArray(18).also(random::nextBytes)
            val nonce = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes)
            val signed = "shadowlink-guest-v2\n$operation\n$invitation\n$timestamp\n$nonce"
            request.put("protocol", PROTOCOL)
            request.put("operation", operation)
            request.put("timestamp", timestamp)
            request.put("nonce", nonce)
            request.put("proof", hmacHex(secret, signed))

            val host = endpointHost(profile.peer)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, PORT), 5_000)
                socket.soTimeout = 5_000
                OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8).use { output ->
                    output.write(request.toString())
                    output.write("\n")
                    output.flush()
                    val body = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readLine()
                        ?: error("Сервер статистики закрыл соединение")
                    require(body.length <= 8_192) { "Ответ сервера слишком большой" }
                    JSONObject(body)
                }
            }
        }
    }

    private fun endpointHost(peer: String): String {
        val value = peer.trim()
        if (value.startsWith("[")) return value.substringAfter('[').substringBefore(']')
        val lastColon = value.lastIndexOf(':')
        return if (lastColon > 0 && value.substring(lastColon + 1).toIntOrNull() != null) {
            value.substring(0, lastColon)
        } else value
    }

    private fun hmacHex(secret: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun isValidHost(value: String): Boolean {
        if (domainPattern.matches(value)) return true
        val parts = value.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    private fun readable(error: String): String = when (error) {
        "unauthorized" -> "Сервер не принял приглашение"
        "inactive" -> "Доступ отключён или истёк"
        else -> "Сервер статистики временно недоступен"
    }
}
