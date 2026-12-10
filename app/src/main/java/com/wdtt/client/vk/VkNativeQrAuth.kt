package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

internal enum class VkQrFailureReason {
    INVALID_QR, INVALID_REPLY, EXPIRED, CANCELLED, CHALLENGE, LIMITED, DENIED, NETWORK, ACCOUNT_MISMATCH,
}

internal class VkQrFailure(
    val reason: VkQrFailureReason,
    cause: Throwable? = null,
) : IllegalStateException(
    when (reason) {
        VkQrFailureReason.INVALID_QR -> "Это не QR входа VK. Откройте QR внутри своего аккаунта VK на компьютере."
        VkQrFailureReason.INVALID_REPLY -> "VK не подтвердил вход. Прежний вход и личные хеши не изменены."
        VkQrFailureReason.EXPIRED -> "Срок действия QR или входа VK истёк. Откройте новый QR и повторите."
        VkQrFailureReason.CANCELLED -> "Вход отменён на другом устройстве. Прежний вход сохранён."
        VkQrFailureReason.CHALLENGE -> "VK требует дополнительного подтверждения. Завершите его в VK или обновите вход обычным способом."
        VkQrFailureReason.LIMITED -> "VK временно ограничил попытки. Подождите и повторите позже."
        VkQrFailureReason.DENIED -> "VK не разрешил обновить вход. Прежний вход и личные хеши сохранены."
        VkQrFailureReason.NETWORK -> "Нет ответа VK. Вход не обновлён; прежние данные сохранены."
        VkQrFailureReason.ACCOUNT_MISMATCH -> "Подтверждён другой аккаунт VK. Выберите тот же профиль — прежний вход и хеши не изменены."
    },
    cause,
)

internal data class VkQrReply(
    val status: Int? = null,
    val token: String? = null,
    val userID: String? = null,
    val expiresInSeconds: Double? = null,
    val pollingDelaySeconds: Double? = null,
)

internal interface VkQrTransport {
    suspend fun request(endpoint: VkQrEndpoint, values: Map<String, String> = emptyMap()): VkQrReply
}

internal enum class VkQrEndpoint(val path: String) {
    ANONYMOUS("oauth/get_anonym_token"),
    START("method/auth.setAuthCodeStatus"),
    POLL("method/auth.getAuthCodeStatus"),
}

/** State machine which never treats displaying/scanning a QR as successful authorization. */
internal class VkNativeQrFlow(
    private val transport: VkQrTransport,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    data class Waiting(val nextPollMillis: Long, val expiresAtMillis: Long)
    sealed interface Step {
        data class Pending(val waiting: Waiting) : Step
        data class Candidate(val token: String, val userID: String, val expiresAtSeconds: Double?) : Step
    }

    private val mutex = Mutex()
    private var generation = UUID.randomUUID()
    private var code: String? = null
    private var anonymous: String? = null
    private var waiting: Waiting? = null
    private var intervalMillis = 1_000L

    suspend fun start(raw: String): Step = mutex.withLock {
        resetLocked()
        val authCode = parseQr(raw) ?: throw VkQrFailure(VkQrFailureReason.INVALID_QR)
        val attempt = generation
        try {
            val auth = transport.request(VkQrEndpoint.ANONYMOUS)
            ensureCurrent(attempt)
            val anonymousToken = auth.token?.takeIf(::validSecret)
                ?: throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
            val started = transport.request(
                VkQrEndpoint.START,
                mapOf("auth_code" to authCode, "access_token" to anonymousToken),
            )
            ensureCurrent(attempt)
            if (started.status != 1) throw VkQrFailure(VkQrFailureReason.DENIED)
            intervalMillis = (seconds(started.pollingDelaySeconds).coerceIn(1.0, 10.0) * 1_000).toLong()
            val lifetime = seconds(started.expiresInSeconds).takeIf { it > 0.0 } ?: 120.0
            val now = nowMillis()
            val pending = Waiting(now + intervalMillis, now + min(lifetime, 120.0).times(1_000).toLong())
            code = authCode
            anonymous = anonymousToken
            waiting = pending
            Step.Pending(pending)
        } catch (failure: Throwable) {
            if (attempt == generation) resetLocked()
            throw failure
        }
    }

    suspend fun poll(): Step = mutex.withLock {
        val pending = waiting ?: throw VkQrFailure(VkQrFailureReason.EXPIRED)
        val authCode = code ?: throw VkQrFailure(VkQrFailureReason.EXPIRED)
        val anonymousToken = anonymous ?: throw VkQrFailure(VkQrFailureReason.EXPIRED)
        val attempt = generation
        val now = nowMillis()
        if (now >= pending.expiresAtMillis) {
            resetLocked()
            throw VkQrFailure(VkQrFailureReason.EXPIRED)
        }
        if (now < pending.nextPollMillis) return@withLock Step.Pending(pending)
        try {
            val reply = transport.request(
                VkQrEndpoint.POLL,
                mapOf("auth_code" to authCode, "access_token" to anonymousToken),
            )
            ensureCurrent(attempt)
            when (reply.status) {
                1 -> {
                    val updated = Waiting(nowMillis() + intervalMillis, pending.expiresAtMillis)
                    waiting = updated
                    Step.Pending(updated)
                }
                2 -> {
                    val token = reply.token?.takeIf(::validSecret)
                        ?: throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
                    val userID = reply.userID?.takeIf(::validUserID) ?: "0"
                    val lifetime = reply.expiresInSeconds?.let(::seconds)?.takeIf { it > 0.0 }
                    val expiry = lifetime?.let { nowMillis() / 1_000.0 + it }
                    resetLocked()
                    Step.Candidate(token, userID, expiry)
                }
                3 -> throw VkQrFailure(VkQrFailureReason.CANCELLED)
                else -> throw VkQrFailure(VkQrFailureReason.EXPIRED)
            }
        } catch (failure: Throwable) {
            if (failure is VkQrFailure && failure.reason == VkQrFailureReason.NETWORK) {
                waiting = Waiting(nowMillis() + intervalMillis, pending.expiresAtMillis)
            } else if (attempt == generation) {
                resetLocked()
            }
            throw failure
        }
    }

    suspend fun cancel() = mutex.withLock { resetLocked() }

    private fun resetLocked() {
        generation = UUID.randomUUID()
        code = null
        anonymous = null
        waiting = null
        intervalMillis = 1_000L
    }

    private fun ensureCurrent(attempt: UUID) {
        if (attempt != generation) throw java.util.concurrent.CancellationException()
    }

    companion object {
        internal fun parseQr(raw: String): String? {
            if (raw.length !in 1..4_096 || raw != raw.trim()) return null
            val url = raw.toHttpUrlOrNull() ?: return null
            if (url.scheme != "https" || url.host != "qr.vk.com" || url.port != 443 ||
                url.encodedPath != "/w2a" || url.fragment != null || url.querySize != 1 ||
                url.queryParameterName(0) != "q"
            ) return null
            return url.queryParameterValue(0)?.takeIf {
                it.isNotBlank() && it.toByteArray().size <= 2_048 && it.none { char -> char.isWhitespace() || char.isISOControl() }
            }
        }

        internal fun validSecret(value: String): Boolean =
            value.isNotBlank() && value != "null" && value.toByteArray().size <= 16_384 &&
                value.none { it.isWhitespace() || it.isISOControl() }

        internal fun validUserID(value: String): Boolean =
            value.length in 1..20 && value.all(Char::isDigit) && value.toULongOrNull()?.let { it > 0u } == true

        private fun seconds(value: Double?): Double =
            value?.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(31_536_000.0) ?: 0.0
    }
}

internal data class VkQrIdentity(val userID: String, val displayName: String)
internal data class VkCommonToken(val token: String, val userID: String)
internal data class VkRefreshedToken(val token: String, val userID: String, val expiresInSeconds: Double)

/** Cookie-free VK transport. Tokens and QR contents are intentionally never logged. */
internal class VkQrHttpTransport(
    private val configuration: Configuration,
    private val client: OkHttpClient = defaultClient(),
) : VkQrTransport {
    data class Configuration(val clientID: String, val clientSecret: String, val deviceID: String)

    override suspend fun request(endpoint: VkQrEndpoint, values: Map<String, String>): VkQrReply {
        val fields = values.toMutableMap().apply {
            put("device_id", configuration.deviceID)
            put("v", "5.274")
            put("api_id", configuration.clientID)
            put("lang", "ru")
        }
        val builder = Request.Builder().header("Accept", "application/json")
            .header("User-Agent", userAgent(endpoint))
        if (endpoint == VkQrEndpoint.ANONYMOUS) {
            fields["client_id"] = configuration.clientID
            fields["client_secret"] = configuration.clientSecret
            fields["https"] = "1"
            val url = HttpUrl.Builder().scheme("https").host("api.vk.com")
                .addPathSegments(endpoint.path).apply {
                    fields.toSortedMap().forEach { (name, value) -> addQueryParameter(name, value) }
                }.build()
            builder.url(url).get()
        } else {
            val form = FormBody.Builder().apply {
                fields.toSortedMap().forEach { (name, value) -> add(name, value) }
            }.build()
            builder.url("https://api.vk.com/${endpoint.path}").post(form)
        }
        return execute(builder.build()) { decodeReply(it, endpoint) }
    }

    suspend fun verifyCalls(candidate: VkNativeQrFlow.Step.Candidate): VkQrIdentity {
        if (candidate.expiresAtSeconds?.let { it <= System.currentTimeMillis() / 1_000.0 + 30.0 } == true) {
            throw VkQrFailure(VkQrFailureReason.EXPIRED)
        }
        val users = method("users.get", candidate.token)
        val profile = users.optJSONArray("response")?.optJSONObject(0)
            ?: throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        if (profile.has("deactivated")) throw VkQrFailure(VkQrFailureReason.DENIED)
        val id = profile.optLong("id", 0L).takeIf { it > 0L }?.toString()
            ?: throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        if (candidate.userID != "0" && candidate.userID != id) throw VkQrFailure(VkQrFailureReason.DENIED)
        val displayName = listOf(profile.optString("first_name"), profile.optString("last_name"))
            .filter(String::isNotBlank).joinToString(" ").ifBlank { "Аккаунт VK" }
        if (displayName.length !in 2..120 || displayName.any(Char::isISOControl)) {
            throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        }
        val settings = method("calls.getSettings", candidate.token).optJSONObject("response")
        if (settings == null || settings.length() == 0) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        val callToken = method("messages.getCallToken", candidate.token)
            .optJSONObject("response")?.optString("token").orEmpty()
        if (!VkNativeQrFlow.validSecret(callToken)) throw VkQrFailure(VkQrFailureReason.DENIED)
        return VkQrIdentity(id, displayName)
    }

    suspend fun exchangeCommonToken(accessToken: String): VkCommonToken {
        val root = formMethod("auth.getExchangeToken", mapOf(
            "create_common_token" to "1", "create_tier_tokens" to "0",
            "api_id" to configuration.clientID, "access_token" to accessToken,
            "device_id" to configuration.deviceID, "lang" to "ru", "v" to "5.215",
        ))
        val payload = root.optJSONObject("response") ?: root
        val source = payload.optJSONArray("users_exchange_tokens")?.optJSONObject(0) ?: payload
        val token = source.optString("common_token").ifBlank { source.optString("token") }
            .ifBlank { payload.optString("common_token") }.ifBlank { payload.optString("token") }
        if (!VkNativeQrFlow.validSecret(token)) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        val userID = positiveID(source.opt("user_id")) ?: positiveID(payload.opt("user_id")) ?: "0"
        return VkCommonToken(token, userID)
    }

    suspend fun refresh(commonToken: String, expectedUserID: String): VkRefreshedToken {
        if (!VkNativeQrFlow.validSecret(commonToken) || !VkNativeQrFlow.validUserID(expectedUserID)) {
            throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        }
        val root = formMethod("auth.refreshTokens", mapOf(
            "client_id" to configuration.clientID, "client_secret" to configuration.clientSecret,
            "exchange_tokens" to commonToken, "scope" to "all", "initiator" to "expired_token",
            "active_index" to "0", "device_id" to configuration.deviceID, "lang" to "ru", "v" to "5.215",
        ))
        val payload = root.optJSONObject("response") ?: root
        val successes = payload.optJSONArray("success")
        val errors = payload.optJSONArray("errors")
        if ((successes?.length() ?: 0) > 1 || (errors?.length() ?: 0) > 1 ||
            successes?.length() == 1 && errors?.length() == 1
        ) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        if ((successes?.length() ?: 0) == 0 && (errors?.length() ?: 0) == 1) {
            throw mapProviderError(errors!!.getJSONObject(0))
        }
        val success = successes?.optJSONObject(0) ?: payload
        if (success.optBoolean("banned") || success.optBoolean("deactivated")) {
            throw VkQrFailure(VkQrFailureReason.DENIED)
        }
        val access = success.optJSONObject("access_token") ?: payload.optJSONObject("access_token")
        if (access == null) {
            if (success.has("silent_token")) throw VkQrFailure(VkQrFailureReason.CHALLENGE)
            throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        }
        val token = access.optString("token")
        if (!VkNativeQrFlow.validSecret(token)) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        val userID = positiveID(access.opt("user_id")) ?: positiveID(success.opt("user_id")) ?: expectedUserID
        if (userID != expectedUserID) throw VkQrFailure(VkQrFailureReason.ACCOUNT_MISMATCH)
        val expires = number(access.opt("expires_in"))?.takeIf { it >= 0.0 } ?: 0.0
        return VkRefreshedToken(token, userID, expires)
    }

    private suspend fun method(name: String, accessToken: String): JSONObject {
        val form = FormBody.Builder().add("v", "5.280").add("env", "production").build()
        val request = Request.Builder().url("https://api.vk.ru/method/$name").post(form)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $accessToken")
            .header("User-Agent", userAgent(null)).build()
        return execute(request, ::decodeRoot)
    }

    private suspend fun formMethod(name: String, fields: Map<String, String>): JSONObject {
        val form = FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
        val request = Request.Builder().url("https://api.vk.com/method/$name").post(form)
            .header("Accept", "application/json").header("User-Agent", userAgent(null)).build()
        return execute(request, ::decodeRoot)
    }

    private suspend fun <T> execute(request: Request, decode: (String) -> T): T =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code == 429) throw VkQrFailure(VkQrFailureReason.LIMITED)
                    if (!response.isSuccessful) throw VkQrFailure(VkQrFailureReason.NETWORK)
                    val bytes = response.body?.bytes() ?: ByteArray(0)
                    if (bytes.isEmpty() || bytes.size > 256 * 1024) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
                    decode(bytes.toString(Charsets.UTF_8))
                }
            } catch (failure: VkQrFailure) {
                throw failure
            } catch (failure: IOException) {
                throw VkQrFailure(VkQrFailureReason.NETWORK, failure)
            }
        }

    private fun decodeRoot(text: String): JSONObject {
        val root = runCatching { JSONObject(text) }.getOrElse { throw VkQrFailure(VkQrFailureReason.INVALID_REPLY) }
        root.optJSONObject("error")?.let { throw mapProviderError(it) }
        return root
    }

    companion object {
        // Public mobile-app credentials verified by the working iOS native QR flow.
        private const val CLIENT_ID = "2274003"
        private const val CLIENT_SECRET = "hHbZxrka2uZ6jB1inYsH"
        private const val DEVICE_PREFS = "vk_native_qr_v1"
        private const val DEVICE_ID = "device_id"

        fun forContext(context: Context): VkQrHttpTransport {
            val prefs = context.applicationContext.getSharedPreferences(DEVICE_PREFS, Context.MODE_PRIVATE)
            val device = prefs.getString(DEVICE_ID, null)?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString().also {
                if (!prefs.edit().putString(DEVICE_ID, it).commit()) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
            }
            return VkQrHttpTransport(Configuration(CLIENT_ID, CLIENT_SECRET, device))
        }

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES).build()

        private fun userAgent(endpoint: VkQrEndpoint?): String = if (endpoint == VkQrEndpoint.ANONYMOUS) {
            "VKAndroidApp/8.183-54468 (Android 15; SDK 35; arm64-v8a; SM-S928B; ru; 420dpi)"
        } else {
            "VKAndroidApp/6.52-9185 (Android 15; SDK 35; arm64-v8a; SM-S928B; ru; 420dpi)"
        }

        internal fun decodeReply(text: String, endpoint: VkQrEndpoint): VkQrReply {
            val root = runCatching { JSONObject(text) }.getOrElse { throw VkQrFailure(VkQrFailureReason.INVALID_REPLY) }
            val payload = root.optJSONObject("response") ?: root
            (root.optJSONObject("error") ?: payload.optJSONObject("error"))?.let { throw mapProviderError(it) }
            fun value(name: String): Double? = number(payload.opt(name))?.takeIf { it >= 0.0 }
            val userID = positiveID(payload.opt("user_id"))
            return VkQrReply(
                status = payload.opt("status").let { (it as? Number)?.toInt() ?: (it as? String)?.toIntOrNull() },
                token = payload.optString(if (endpoint == VkQrEndpoint.ANONYMOUS) "token" else "access_token").takeIf(String::isNotBlank),
                userID = userID,
                expiresInSeconds = value("expires_in"),
                pollingDelaySeconds = value("polling_delay"),
            )
        }

        private fun mapProviderError(error: JSONObject): VkQrFailure {
            val code = error.optInt("error_code", error.optInt("code", 0))
            return when {
                code in setOf(6, 9, 29) -> VkQrFailure(VkQrFailureReason.LIMITED)
                code in setOf(14, 17) || error.has("phone_validation_info") || error.has("profile_extension_info") ->
                    VkQrFailure(VkQrFailureReason.CHALLENGE)
                code in setOf(5, 27, 28, 1117) -> VkQrFailure(VkQrFailureReason.EXPIRED)
                else -> VkQrFailure(VkQrFailureReason.DENIED)
            }
        }

        private fun positiveID(value: Any?): String? = when (value) {
            is Number -> value.toLong().takeIf { it > 0L }?.toString()
            is String -> value.takeIf(VkNativeQrFlow::validUserID)
            else -> null
        }

        private fun number(value: Any?): Double? = when (value) {
            is Number -> value.toDouble().takeIf(Double::isFinite)
            is String -> value.toDoubleOrNull()?.takeIf(Double::isFinite)
            else -> null
        }
    }
}

internal object VkNativeQrAuthorization {
    suspend fun authorize(
        context: Context,
        rawQr: String,
        expectedUserID: String,
        onWaiting: (String) -> Unit = {},
    ): VkApiSession {
        val transport = VkQrHttpTransport.forContext(context)
        val flow = VkNativeQrFlow(transport)
        var step = flow.start(rawQr)
        while (step is VkNativeQrFlow.Step.Pending) {
            onWaiting("QR принят. Подтвердите вход в приложении VK — Shadow Link продолжает ожидание.")
            delay(max(1L, step.waiting.nextPollMillis - System.currentTimeMillis()))
            step = flow.poll()
        }
        val candidate = step as VkNativeQrFlow.Step.Candidate
        onWaiting("Вход подтверждён VK. Проверяем профиль и доступ к звонкам…")
        val identity = transport.verifyCalls(candidate)
        if (identity.userID != expectedUserID) throw VkQrFailure(VkQrFailureReason.ACCOUNT_MISMATCH)

        var bearer = candidate.token
        var expiry = candidate.expiresAtSeconds
        var commonToken: String? = null
        try {
            val common = transport.exchangeCommonToken(candidate.token)
            if (common.userID != "0" && common.userID != identity.userID) {
                throw VkQrFailure(VkQrFailureReason.ACCOUNT_MISMATCH)
            }
            commonToken = common.token
            val refreshed = transport.refresh(common.token, identity.userID)
            bearer = refreshed.token
            if (refreshed.expiresInSeconds > 0.0) {
                expiry = System.currentTimeMillis() / 1_000.0 + refreshed.expiresInSeconds
            }
        } catch (failure: VkQrFailure) {
            if (failure.reason == VkQrFailureReason.ACCOUNT_MISMATCH) throw failure
            // The verified short-lived bearer is still a valid update. A saved
            // common token, when obtained, lets the next connection retry rotation.
        }
        return VkApiSession(
            token = bearer,
            commonToken = commonToken,
            userID = identity.userID,
            displayName = identity.displayName,
            expiresAtSeconds = expiry,
            verifiedAtSeconds = System.currentTimeMillis() / 1_000.0,
        ).also { if (!it.hasValidStructure()) throw VkQrFailure(VkQrFailureReason.INVALID_REPLY) }
    }
}
