package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

object VkCallHashGenerator {
    private const val API_VERSION = "5.276"
    private val API_HOSTS = listOf("api.vk.ru", "api.vk.com")

    suspend fun generateHashes(context: Context, count: Int = 1): Result<List<String>> = withContext(Dispatchers.IO) {
        val apiSession = if (VkApiSessionStore(context).load() != null) {
            try {
                VkSessionRenewal.ensureFresh(context)
            } catch (failure: Exception) {
                return@withContext Result.failure(
                    IllegalStateException(
                        VkSessionRenewal.userMessage(failure),
                        failure,
                    ),
                )
            }
        } else null
        if (apiSession != null && !apiSession.isUsable()) {
            return@withContext Result.failure(IllegalStateException("Сессия VK завершена. Войдите в VK повторно"))
        }
        val tokenStore = VkSessionStore(context)
        val cachedToken = if (apiSession == null) tokenStore.validCallToken() else null
        var token = apiSession?.token ?: cachedToken ?: run {
            if (!VkAuthWebViewManager.hasVkSessionCookie()) {
                return@withContext Result.failure(IllegalStateException("Сначала войдите в аккаунт VK"))
            }
            obtainAccessToken(context)
                ?: return@withContext Result.failure(
                    IllegalStateException("Не удалось получить токен VK. Перелогиньтесь в аккаунт VK.")
                )
        }
        var usingCachedToken = cachedToken != null
        val usingTypedAPI = apiSession != null
        var forcedRenewAttempted = false

        val hashes = mutableListOf<String>()
        val total = count.coerceIn(1, SettingsStore.MAX_VK_HASHES)
        repeat(total) { index ->
            if (index > 0) delay(2_000)
            val joinLink = try {
                startCall(token)
            } catch (failure: VkCallApiFailure) {
                if (usingTypedAPI) {
                    if (VkSessionRenewalPolicy.shouldForceRefreshAfterCallError(failure.code, forcedRenewAttempted) &&
                        apiSession?.commonToken != null
                    ) {
                        forcedRenewAttempted = true
                        val refreshed = try {
                            VkSessionRenewal.ensureFresh(context, force = true)
                        } catch (refreshFailure: Exception) {
                            throw IllegalStateException(
                                "Сессия VK завершена. Войдите в VK повторно",
                                refreshFailure,
                            )
                        }
                        token = refreshed?.token?.takeIf(String::isNotBlank)
                            ?: throw IllegalStateException("Сессия VK завершена. Войдите в VK повторно")
                        startCall(token)
                    } else if (failure.code in setOf(5, 10, 27, 28, 1117)) {
                        throw IllegalStateException("Сессия VK завершена. Войдите в VK повторно")
                    } else {
                        throw failure
                    }
                }
                if (failure.code == 10) {
                    // VK uses code 10 for a token/session pair that may still
                    // look locally valid. Force the next user action through
                    // one clean WebView login instead of reusing it forever.
                    VkAuthWebViewManager.clearVkAuthCookies()
                    throw IllegalStateException(
                        "Сессия VK требует обновления. Войдите в VK повторно"
                    )
                }
                if (failure.code == 5 || failure.code == 1117) tokenStore.clearCallToken()
                if (usingCachedToken && index == 0 && (failure.code == 5 || failure.code == 1117)) {
                    token = obtainAccessToken(context)
                        ?: return@withContext Result.failure(
                            IllegalStateException("Сессия VK завершена. Войдите в VK повторно")
                        )
                    usingCachedToken = false
                    startCall(token)
                } else {
                    throw failure
                }
            }
                ?: return@withContext Result.failure(
                    IllegalStateException("Не удалось создать звонок VK (${index + 1}/$total)")
                )
            val hash = stripVkUrlStatic(joinLink)
            if (hash.length < 16) {
                return@withContext Result.failure(
                    IllegalStateException("VK вернул некорректную ссылку на звонок")
                )
            }
            hashes.add(hash)
        }
        Result.success(hashes)
    }

    private suspend fun obtainAccessToken(context: Context): String? {
        val store = VkSessionStore(context)
        store.validCallToken()?.let { return it }
        // Match the working iOS flow: a new calls permission is granted only
        // in the visible VK page. Cookie-only HTTP redirects can return a
        // token that VK later rejects for calls.start.
        val token = VkAuthWebViewManager.obtainAccessToken(context).getOrNull() ?: return null
        // Same flow as iOS: profile identity is resolved from the short-lived
        // calls token. Failure to resolve a display name must never invalidate
        // the independently stored remixsid+p session.
        VkAccountIdentityClient.resolve(context, token)
        return token
    }

    internal data class OAuthToken(val token: String, val expiresIn: String?)

    internal fun extractOAuthToken(url: String): OAuthToken? {
        if (!url.contains("access_token=")) return null
        val part = when {
            url.contains('#') -> url.substringAfter('#')
            url.contains('?') -> url.substringAfter('?')
            else -> url
        }
        val values = part.split('&').mapNotNull { item ->
            val pair = item.split('=', limit = 2)
            if (pair.size != 2) null else pair[0] to URLDecoder.decode(pair[1], Charsets.UTF_8.name())
        }.toMap()
        val token = values["access_token"]?.takeIf(String::isNotBlank) ?: return null
        return OAuthToken(token, values["expires_in"])
    }

    internal fun extractAccessToken(url: String): String? = extractOAuthToken(url)?.token

    private fun startCall(accessToken: String): String? {
        val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        var transportFailed = false
        for (host in API_HOSTS) {
            val url = HttpUrl.Builder()
                .scheme("https")
                .host(host)
                .addPathSegments("method/calls.start")
                .build()
            val form = FormBody.Builder()
                .add("v", API_VERSION)
                .add("access_token", accessToken)
                .build()
            val body = try {
                client.newCall(Request.Builder().url(url).post(form).build()).execute().use { response ->
                    val bytes = response.body?.bytes() ?: ByteArray(0)
                    if (response.code != 200 || bytes.size > 256 * 1024) {
                        throw IllegalStateException("VK вернул неожиданный ответ")
                    }
                    bytes.toString(Charsets.UTF_8)
                }
            } catch (_: Exception) {
                transportFailed = true
                continue
            }
            if (body.isBlank()) {
                transportFailed = true
                continue
            }
            val json = runCatching { JSONObject(body) }.getOrElse {
                throw IllegalStateException("VK вернул неожиданный ответ")
            }
            if (json.has("error")) {
                val err = json.getJSONObject("error")
                val code = err.optInt("error_code", -1)
                throw VkCallApiFailure(code)
            }
            return json.optJSONObject("response")?.optString("join_link")
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("VK не вернул ссылку на звонок")
        }
        if (transportFailed) throw IllegalStateException("VK не ответил. Канал мог быть создан; повторите позже.")
        return null
    }

    private class VkCallApiFailure(val code: Int) :
        IllegalStateException("VK не разрешил создание звонка (ошибка $code)")
}
