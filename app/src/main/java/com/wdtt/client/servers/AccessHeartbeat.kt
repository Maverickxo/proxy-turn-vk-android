package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/**
 * Device-bound server heartbeat, matching iOS AccessHeartbeat.
 *
 * Version metadata is diagnostic only. Network failures, redirects, malformed
 * replies and old servers are never interpreted as an administrator revoking
 * access. Only the explicit heartbeat contract may stop a working VPN.
 */
internal data class AccessHeartbeatConfig(
    val url: URL,
    val password: String,
    val deviceId: String,
) {
    companion object {
        fun fromProfile(context: Context, profile: ConnectionProfile): AccessHeartbeatConfig? {
            val url = ServerVKClient.endpoint(profile.serverVK.endpoint) ?: return null
            val password = profile.password.takeIf { it.isNotEmpty() && it.length <= 128 } ?: return null
            val deviceId = profile.serverVK.deviceId
                .takeIf { runCatching { UUID.fromString(it) }.isSuccess }
                ?: DeviceIdentity.stableUuid(context)
            if (runCatching { UUID.fromString(deviceId) }.isFailure) return null
            return AccessHeartbeatConfig(url, password, deviceId.lowercase())
        }
    }
}

internal object AccessHeartbeatClient {
    private const val MAX_REPLY_BYTES = 4_096

    internal data class Denial(val code: String, val message: String)

    /** Returns a user-facing terminal denial, or null for success/non-authoritative failures. */
    suspend fun check(config: AccessHeartbeatConfig): String? = checkDetailed(config)?.message

    suspend fun checkDetailed(config: AccessHeartbeatConfig): Denial? = withContext(Dispatchers.IO) {
        val connection = (config.url.openConnection() as? HttpsURLConnection) ?: return@withContext null
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("X-ShadowLink-Platform", "android")
            connection.setRequestProperty("X-ShadowLink-App", "qWDTT")
            connection.setRequestProperty("X-ShadowLink-Version", BuildConfig.VERSION_NAME)
            connection.setRequestProperty("X-ShadowLink-Build", BuildConfig.VERSION_CODE.toString())
            // Never inherit a process-wide CookieHandler or the user's VK session.
            connection.setRequestProperty("Cookie", "")
            val body = JSONObject().apply {
                put("password", config.password)
                put("deviceID", config.deviceId)
                put("operation", "heartbeat")
                put("requestID", UUID.randomUUID().toString().lowercase())
            }.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_FORBIDDEN) return@withContext null
            val stream = connection.errorStream ?: return@withContext null
            val bytes = stream.use(::readBounded) ?: return@withContext null
            val reply = String(bytes, Charsets.UTF_8)
            denialDetails(status, reply)
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: InputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1_024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_REPLY_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    internal fun denial(status: Int, body: String): String? {
        return denialDetails(status, body)?.message
    }

    internal fun denialDetails(status: Int, body: String): Denial? {
        if (status != HttpURLConnection.HTTP_FORBIDDEN || body.length > MAX_REPLY_BYTES) return null
        val reply = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (!reply.optBoolean("heartbeatSupported") || reply.optBoolean("ok")) return null
        val code = reply.optString("code")
        val message = when (code) {
            "access_disabled", "unauthorized" -> "Доступ отозван администратором. VPN отключён."
            "device_bound" -> "Привязка этого устройства больше не действует. VPN отключён."
            "access_expired" -> "Срок доступа истёк. VPN отключён."
            "traffic_limit" -> "Лимит трафика исчерпан. VPN отключён."
            "device_limit" -> "Достигнут лимит устройств. VPN отключён."
            "sync_conflict" -> "Профиль изменён на другом устройстве. VPN отключён до синхронизации."
            else -> null
        } ?: return null
        return Denial(code, message)
    }
}
