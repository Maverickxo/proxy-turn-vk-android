package com.wdtt.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class VkAccountIdentity(val id: Long, val label: String)

/** Resolves the harmless display identity from the short-lived calls token. */
object VkAccountIdentityClient {
    private const val API_VERSION = "5.199"
    private const val WEB_APP_ID = "6287487"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun resolve(context: android.content.Context, accessToken: String): Result<VkAccountIdentity> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(accessToken.isNotBlank()) { "Пустой токен VK" }
                val url = HttpUrl.Builder()
                    .scheme("https")
                    .host("api.vk.com")
                    .addPathSegments("method/users.get")
                    .addQueryParameter("access_token", accessToken)
                    .addQueryParameter("v", API_VERSION)
                    .build()
                val text = client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    check(response.isSuccessful && body.isNotBlank()) { "VK не ответил (${response.code})" }
                    body
                }
                val json = JSONObject(text)
                json.optJSONObject("error")?.let { error ->
                    throw IllegalStateException("VK не подтвердил профиль (код ${error.optInt("error_code", -1)})")
                }
                val profile = json.optJSONArray("response")?.optJSONObject(0)
                    ?: throw IllegalStateException("VK не вернул данные профиля")
                val id = profile.optLong("id", 0L)
                val name = listOf(profile.optString("first_name"), profile.optString("last_name"))
                    .filter(String::isNotBlank)
                    .joinToString(" ")
                    .ifBlank { "Аккаунт VK" }
                check(id > 0L) { "VK не вернул ID профиля" }
                check(VkSessionStore(context).saveAccountIdentity(id, name)) {
                    "Не удалось сохранить профиль VK"
                }
                VkAccountIdentity(id, name)
            }
        }

    /**
     * Resolves the harmless display identity for an already saved VK session.
     * The temporary web token is kept in memory only. A lookup failure never
     * clears the independently valid cookie session used by the VPN engine.
     */
    suspend fun refreshFromSavedSession(context: android.content.Context): Result<VkAccountIdentity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cookie = VkSessionStore(context).cookieHeader()
                check(cookie.isNotBlank()) { "Сохранённая сессия VK не найдена" }
                resolveCookieInternal(context, cookie, persist = true)
            }
        }

    /** Resolve a staged WebView login without replacing the selected credential. */
    suspend fun resolveCookie(
        context: android.content.Context,
        cookieHeader: String,
    ): Result<VkAccountIdentity> = withContext(Dispatchers.IO) {
        runCatching { resolveCookieInternal(context, cookieHeader, persist = false) }
    }

    private suspend fun resolveCookieInternal(
        context: android.content.Context,
        cookie: String,
        persist: Boolean,
    ): VkAccountIdentity {
        var token: String? = null
        var userId: Long? = null
        var lastFailure: Throwable? = null
        for (attempt in 0 until 3) {
            try {
                val payload = requestWebToken(cookie)
                token = payload.findString("access_token")?.takeIf(String::isNotBlank)
                userId = payload.findPositiveLong("user_id", "userId", "uid")
                if (!token.isNullOrBlank()) break
            } catch (failure: Throwable) {
                lastFailure = failure
            }
            if (attempt < 2) delay(900L)
        }
        val accessToken = token ?: throw IllegalStateException(
            "VK не подтвердил профиль сохранённой сессии",
            lastFailure,
        )
        return resolveProfile(context, accessToken, userId, persist)
    }

    private fun requestWebToken(cookie: String): JSONObject {
        var lastFailure: Throwable? = null
        for (host in listOf("vk.ru", "vk.com")) {
            val request = Request.Builder()
                .url("https://login.$host/?act=web_token")
                .post(
                    FormBody.Builder()
                        .add("version", "1")
                        .add("app_id", WEB_APP_ID)
                        .build(),
                )
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*")
                .header("Origin", "https://$host")
                .header("Referer", "https://$host/")
                .header("Cookie", cookie)
                .build()
            try {
                val payload = client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    check(response.isSuccessful && body.isNotBlank()) {
                        "VK не ответил (${response.code})"
                    }
                    JSONObject(body)
                }
                if (!payload.findString("access_token").isNullOrBlank()) return payload
                lastFailure = IllegalStateException("VK не вернул временный токен")
            } catch (failure: Throwable) {
                lastFailure = failure
            }
        }
        throw IllegalStateException("Не удалось подтвердить сессию VK", lastFailure)
    }

    private fun resolveProfile(
        context: android.content.Context,
        accessToken: String,
        userId: Long?,
        persist: Boolean = true,
    ): VkAccountIdentity {
        var lastFailure: Throwable? = null
        for (host in listOf("api.vk.com", "api.vk.ru")) {
            try {
                val url = HttpUrl.Builder()
                    .scheme("https")
                    .host(host)
                    .addPathSegments("method/users.get")
                    .addQueryParameter("access_token", accessToken)
                    .addQueryParameter("v", API_VERSION)
                    .apply { if (userId != null) addQueryParameter("user_ids", userId.toString()) }
                    .build()
                val json = client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    check(response.isSuccessful && body.isNotBlank()) { "VK не ответил (${response.code})" }
                    JSONObject(body)
                }
                json.optJSONObject("error")?.let { error ->
                    throw IllegalStateException(
                        "VK не подтвердил профиль (код ${error.optInt("error_code", -1)})",
                    )
                }
                val profile = json.optJSONArray("response")?.optJSONObject(0)
                    ?: throw IllegalStateException("VK не вернул данные профиля")
                val id = profile.optLong("id", 0L)
                val name = listOf(profile.optString("first_name"), profile.optString("last_name"))
                    .filter(String::isNotBlank)
                    .joinToString(" ")
                    .ifBlank { "Аккаунт VK" }
                check(id > 0L) { "VK не вернул ID профиля" }
                if (persist) {
                    check(VkSessionStore(context).saveAccountIdentity(id, name)) {
                        "Не удалось сохранить профиль VK"
                    }
                }
                return VkAccountIdentity(id, name)
            } catch (failure: Throwable) {
                lastFailure = failure
            }
        }
        throw IllegalStateException(lastFailure?.message ?: "VK не вернул данные профиля")
    }

    private fun JSONObject.findString(key: String): String? {
        if (has(key) && !isNull(key)) return optString(key).takeIf(String::isNotBlank)
        keys().forEach { childKey ->
            when (val child = opt(childKey)) {
                is JSONObject -> child.findString(key)?.let { return it }
                is JSONArray -> child.findString(key)?.let { return it }
            }
        }
        return null
    }

    private fun JSONArray.findString(key: String): String? {
        for (index in 0 until length()) {
            when (val child = opt(index)) {
                is JSONObject -> child.findString(key)?.let { return it }
                is JSONArray -> child.findString(key)?.let { return it }
            }
        }
        return null
    }

    private fun JSONObject.findPositiveLong(vararg keys: String): Long? {
        for (key in keys) {
            if (has(key)) optLong(key, 0L).takeIf { it > 0L }?.let { return it }
        }
        this.keys().forEach { childKey ->
            when (val child = opt(childKey)) {
                is JSONObject -> child.findPositiveLong(*keys)?.let { return it }
                is JSONArray -> child.findPositiveLong(*keys)?.let { return it }
            }
        }
        return null
    }

    private fun JSONArray.findPositiveLong(vararg keys: String): Long? {
        for (index in 0 until length()) {
            when (val child = opt(index)) {
                is JSONObject -> child.findPositiveLong(*keys)?.let { return it }
                is JSONArray -> child.findPositiveLong(*keys)?.let { return it }
            }
        }
        return null
    }
}
