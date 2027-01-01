package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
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
internal class AccessHeartbeatConfig private constructor(
    val url: URL,
    val deviceId: String,
    profile: ConnectionProfile,
) {
    val profileId = profile.id
    val password = profile.password
    private val peer = profile.peer
    private val invitationId = profile.invitationId
    private val subId = profile.managedSubId
    private val endpoint = profile.serverVK.endpoint
    private val storedDeviceId = profile.serverVK.deviceId

    // Called inside the profile store's transaction. Keep concurrent edits and
    // ignore responses for deleted profiles or replaced access credentials.
    fun deniedSettings(current: ConnectionProfile?, denial: AccessHeartbeatClient.Denial, now: Long): ServerVKSettings? {
        if (current == null || current.id != profileId || current.peer != peer ||
            current.password != password || current.invitationId != invitationId ||
            current.managedSubId != subId || current.serverVK.endpoint != endpoint ||
            current.serverVK.deviceId != storedDeviceId) return null
        return current.serverVK.copy(deniedCode = denial.code, deniedMessage = denial.message, deniedAt = now)
    }

    companion object {
        fun fromProfile(context: Context, profile: ConnectionProfile): AccessHeartbeatConfig? =
            fromProfile(profile) { DeviceIdentity.stableUuid(context) }

        internal fun fromProfile(profile: ConnectionProfile, fallbackDeviceId: () -> String): AccessHeartbeatConfig? {
            if (profile.id.isBlank() || profile.password.length !in 1..128) return null
            val url = ServerVKClient.managedEndpoint(profile.serverVK.endpoint, profile.peer) ?: return null
            val deviceId = profile.serverVK.deviceId
                .takeIf { runCatching { UUID.fromString(it) }.isSuccess }
                ?: fallbackDeviceId()
            if (runCatching { UUID.fromString(deviceId) }.isFailure) return null
            return AccessHeartbeatConfig(url, deviceId.lowercase(), profile)
        }
    }
}

internal object AccessHeartbeatClient {
    private const val MAX_REPLY_BYTES = 4_096
    private val retryDelaysMs = longArrayOf(30_000, 60_000, 120_000, 240_000, 300_000)

    sealed interface Outcome
    object Success : Outcome
    object Retry : Outcome
    data class Denial(val code: String, val message: String) : Outcome

    // The first check is immediate. The retry index belongs only to this VPN session.
    suspend fun monitor(
        sessionActive: () -> Boolean,
        request: suspend () -> Outcome,
        waitMillis: suspend (Long) -> Unit = { delay(it) },
    ): Denial? {
        var retryIndex = 0
        while (sessionActive()) {
            currentCoroutineContext().ensureActive()
            val result = request()
            currentCoroutineContext().ensureActive()
            if (!sessionActive()) return null
            when (result) {
                is Denial -> return result
                Success -> {
                    retryIndex = 0
                    waitMillis(60_000)
                }
                Retry -> {
                    waitMillis(retryDelaysMs[retryIndex])
                    if (retryIndex < retryDelaysMs.lastIndex) retryIndex++
                }
            }
        }
        return null
    }

    // Every service start owns a separate Job, even for the same profile.
    // Never detach a late write or stop from that Job.
    internal suspend fun applyDenial(
        config: AccessHeartbeatConfig,
        denial: Denial,
        persist: suspend (AccessHeartbeatConfig, Denial, Job) -> Unit,
        stop: (String) -> Unit,
    ) {
        val session = currentCoroutineContext().job
        session.ensureActive()
        try {
            persist(config, denial, session)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A storage failure cannot extend a session denied by the server.
        }
        session.ensureActive()
        stop(denial.message)
    }

    // As on iOS, only 2xx resets the schedule. An unrecognised 403 is retryable.
    internal fun outcome(status: Int, body: String?): Outcome = when {
        status in 200..299 -> Success
        status == HttpURLConnection.HTTP_FORBIDDEN && body != null -> denialDetails(status, body) ?: Retry
        else -> Retry
    }

    suspend fun check(config: AccessHeartbeatConfig): Outcome = withContext(Dispatchers.IO) {
        val connection = try {
            config.url.openConnection() as? HttpsURLConnection
        } catch (_: java.io.IOException) {
            null
        } ?: return@withContext Retry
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
            val reply = if (status == HttpURLConnection.HTTP_FORBIDDEN) {
                connection.errorStream?.use(::readBounded)?.decodeToString(throwOnInvalidSequence = true)
            } else null
            outcome(status, reply)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Retry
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
        if (status != HttpURLConnection.HTTP_FORBIDDEN || body.length > MAX_REPLY_BYTES ||
            body.toByteArray(Charsets.UTF_8).size > MAX_REPLY_BYTES) return null
        val reply = runCatching {
            val input = JSONTokener(body)
            JSONObject(input).takeIf { input.nextClean() == '\u0000' }
        }.getOrNull() ?: return null
        // optBoolean coerces strings and treats a missing flag as false.
        if (reply.opt("heartbeatSupported") != true || reply.opt("ok") != false) return null
        val code = reply.opt("code") as? String ?: return null
        val message = when (code) {
            "access_disabled" -> "Доступ приостановлен администратором. VPN отключён."
            "unauthorized" -> "Сервер отклонил доступ. VPN отключён."
            "device_bound" -> "Привязка этого устройства больше не действует. VPN отключён."
            "access_expired" -> "Срок доступа истёк. VPN отключён."
            "traffic_limit" -> "Лимит трафика исчерпан. VPN отключён."
            else -> null
        } ?: return null
        return Denial(code, message)
    }
}
