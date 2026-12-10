package com.wdtt.client

import android.content.Context
import java.security.MessageDigest

/** The only VK cookies accepted by the native cookie-auth path. */
internal object VkCookieHeader {
    private val requiredNames = listOf("remixsid", "p")

    fun fromCookieStrings(values: Iterable<String?>): String? {
        val found = linkedMapOf<String, String>()
        values.filterNotNull().forEach { raw ->
            raw.split(';').forEach { item ->
                val parts = item.trim().split('=', limit = 2)
                if (parts.size == 2 && parts[0] in requiredNames && parts[1].isNotBlank()) {
                    found.putIfAbsent(parts[0], parts[1])
                }
            }
        }
        return if (requiredNames.all { !found[it].isNullOrBlank() }) {
            "remixsid=${found.getValue("remixsid")}; p=${found.getValue("p")}"
        } else {
            null
        }
    }

    fun isComplete(header: String?): Boolean = fromCookieStrings(listOf(header)) != null
}

/**
 * Device-local VK session. SharedPreferences contains ciphertext only; the
 * AES-GCM key used by [SecureStringStore] lives in Android Keystore.
 */
class VkSessionStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val secureStore = SecureStringStore(appContext)

    fun cookieHeader(): String {
        val expiry = prefs.getLong(KEY_COOKIE_EXPIRY, 0L)
        if (expiry > 0L && expiry <= System.currentTimeMillis()) {
            clear()
            return ""
        }
        val decrypted = secureStore.decrypt(prefs.getString(KEY_COOKIE_HEADER, null))
        return VkCookieHeader.fromCookieStrings(listOf(decrypted)).orEmpty()
    }

    fun hasSession(): Boolean = cookieHeader().isNotBlank()

    fun saveCookieHeader(header: String, expiresAtSeconds: Long = 0L): Boolean {
        val normalized = VkCookieHeader.fromCookieStrings(listOf(header)) ?: return false
        val apiStore = VkApiSessionStore(appContext)
        val previousApi = apiStore.load()
        val editor = prefs.edit().putString(KEY_COOKIE_HEADER, secureStore.encrypt(normalized))
        if (expiresAtSeconds > 0L) editor.putLong(KEY_COOKIE_EXPIRY, expiresAtSeconds * 1_000L)
        else editor.remove(KEY_COOKIE_EXPIRY)
        if (normalized != cookieHeader()) {
            editor.remove(KEY_CALL_TOKEN)
                .remove(KEY_CALL_TOKEN_EXPIRY)
                .remove(KEY_CALL_TOKEN_COOKIE)
                .remove(LEGACY_CALL_TOKEN)
                .remove(LEGACY_CALL_TOKEN_EXPIRY)
                .remove(LEGACY_CALL_TOKEN_COOKIE)
                .remove(KEY_ACCOUNT_LABEL)
                .remove(KEY_ACCOUNT_ID)
                .remove(KEY_ACCOUNT_COOKIE)
        }
        if (!apiStore.clear(notify = false)) return false
        val saved = editor.commit()
        if (saved) {
            // A cookie login is an explicit credential selection. Never keep
            // a typed API credential alongside it where fallback could select
            // a different VK account.
            ProfileSyncCoordinator.captureSessionChange(appContext)
        } else if (previousApi != null) {
            apiStore.save(previousApi, notify = false)
        }
        return saved
    }

    data class TransferredCallToken(val token: String, val expiresAtSeconds: Long)

    /** A conservative expiry is used for legacy WebView sessions whose cookie jar omitted Expires. */
    fun exportCookieExpirySeconds(nowMillis: Long = System.currentTimeMillis()): Long? {
        if (cookieHeader().isBlank()) return null
        val stored = prefs.getLong(KEY_COOKIE_EXPIRY, 0L)
        return if (stored - nowMillis > TOKEN_SAFETY_MILLIS) stored / 1_000L
        else (nowMillis + LEGACY_COOKIE_TRANSFER_LIFETIME_MILLIS) / 1_000L
    }

    fun exportCallToken(nowMillis: Long = System.currentTimeMillis()): TransferredCallToken? {
        val token = validCallToken(nowMillis) ?: return null
        val expiry = prefs.getLong(KEY_CALL_TOKEN_EXPIRY, 0L)
        return TransferredCallToken(token, expiry / 1_000L)
    }

    /** Stores a transferred session in one SharedPreferences transaction. */
    fun restoreTransferred(
        cookieHeader: String,
        cookieExpiresAtSeconds: Long,
        callToken: String?,
        callTokenExpiresAtSeconds: Long?,
        accountLabel: String?,
        accountId: Long?,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean = runCatching {
        val normalized = VkCookieHeader.fromCookieStrings(listOf(cookieHeader)) ?: return false
        require(cookieExpiresAtSeconds * 1_000L - nowMillis > TOKEN_SAFETY_MILLIS)
        val fingerprint = cookieFingerprint(normalized) ?: return false
        val label = accountLabel?.trim()?.takeIf(String::isNotBlank)
        require(label == null || label.length in 2..120)
        require(accountId == null || accountId > 0L)
        val tokenExpiry = callTokenExpiresAtSeconds?.times(1_000L)
        require((callToken == null) == (tokenExpiry == null))
        if (callToken != null) {
            require(callToken.isNotBlank() && callToken.toByteArray().size <= 16_384)
            require(tokenExpiry!! - nowMillis > TOKEN_SAFETY_MILLIS)
        }
        val editor = prefs.edit()
            .putString(KEY_COOKIE_HEADER, secureStore.encrypt(normalized))
            .putLong(KEY_COOKIE_EXPIRY, cookieExpiresAtSeconds * 1_000L)
            .remove(LEGACY_CALL_TOKEN)
            .remove(LEGACY_CALL_TOKEN_EXPIRY)
            .remove(LEGACY_CALL_TOKEN_COOKIE)
        if (callToken != null) {
            editor.putString(KEY_CALL_TOKEN, secureStore.encrypt(callToken))
                .putLong(KEY_CALL_TOKEN_EXPIRY, tokenExpiry!!)
                .putString(KEY_CALL_TOKEN_COOKIE, fingerprint)
        } else {
            editor.remove(KEY_CALL_TOKEN).remove(KEY_CALL_TOKEN_EXPIRY).remove(KEY_CALL_TOKEN_COOKIE)
        }
        if (label != null) {
            editor.putString(KEY_ACCOUNT_LABEL, secureStore.encrypt(label))
                .putString(KEY_ACCOUNT_COOKIE, fingerprint)
            if (accountId != null) editor.putLong(KEY_ACCOUNT_ID, accountId) else editor.remove(KEY_ACCOUNT_ID)
        } else {
            editor.remove(KEY_ACCOUNT_LABEL).remove(KEY_ACCOUNT_ID).remove(KEY_ACCOUNT_COOKIE)
        }
        val apiStore = VkApiSessionStore(appContext)
        val previousApi = apiStore.load()
        if (!apiStore.clear(notify = false)) return false
        editor.commit().also { saved ->
            if (saved) {
                ProfileSyncCoordinator.captureSessionChange(appContext)
            } else if (previousApi != null) {
                apiStore.save(previousApi, notify = false)
            }
        }
    }.getOrDefault(false)

    /** Human-readable identity bound to the exact encrypted cookie session. */
    fun accountLabel(): String? {
        val savedCookie = prefs.getString(KEY_ACCOUNT_COOKIE, null)
        val currentCookie = cookieFingerprint(cookieHeader())
        if (savedCookie == null || currentCookie == null || savedCookie != currentCookie) return null
        return secureStore.decrypt(prefs.getString(KEY_ACCOUNT_LABEL, null))
            ?.trim()
            ?.takeIf(String::isNotBlank)
    }

    fun accountId(): Long? {
        val savedCookie = prefs.getString(KEY_ACCOUNT_COOKIE, null)
        val currentCookie = cookieFingerprint(cookieHeader())
        if (savedCookie == null || currentCookie == null || savedCookie != currentCookie) return null
        return prefs.getLong(KEY_ACCOUNT_ID, 0L).takeIf { it > 0L }
    }

    fun saveAccountIdentity(id: Long?, label: String): Boolean {
        val cookie = cookieFingerprint(cookieHeader()) ?: return false
        val cleanLabel = label.trim().takeIf(String::isNotBlank) ?: return false
        val editor = prefs.edit()
            .putString(KEY_ACCOUNT_LABEL, secureStore.encrypt(cleanLabel))
            .putString(KEY_ACCOUNT_COOKIE, cookie)
        if (id != null && id > 0L) editor.putLong(KEY_ACCOUNT_ID, id) else editor.remove(KEY_ACCOUNT_ID)
        editor.apply()
        ProfileSyncCoordinator.captureSessionChange(appContext)
        return true
    }

    /** Atomically commit a verified replacement browser login. */
    fun replaceLogin(cookieHeader: String, accountId: Long, accountLabel: String): Boolean {
        val normalized = VkCookieHeader.fromCookieStrings(listOf(cookieHeader)) ?: return false
        val label = accountLabel.trim().takeIf { it.length in 2..120 } ?: return false
        if (accountId <= 0L) return false
        val fingerprint = cookieFingerprint(normalized) ?: return false
        val apiStore = VkApiSessionStore(appContext)
        val previousApi = apiStore.load()
        if (!apiStore.clear(notify = false)) return false
        val saved = prefs.edit()
            .putString(KEY_COOKIE_HEADER, secureStore.encrypt(normalized))
            .remove(KEY_COOKIE_EXPIRY)
            .remove(KEY_CALL_TOKEN).remove(KEY_CALL_TOKEN_EXPIRY).remove(KEY_CALL_TOKEN_COOKIE)
            .remove(LEGACY_CALL_TOKEN).remove(LEGACY_CALL_TOKEN_EXPIRY).remove(LEGACY_CALL_TOKEN_COOKIE)
            .putString(KEY_ACCOUNT_LABEL, secureStore.encrypt(label))
            .putLong(KEY_ACCOUNT_ID, accountId)
            .putString(KEY_ACCOUNT_COOKIE, fingerprint)
            .commit()
        if (!saved) {
            previousApi?.let { apiStore.save(it, notify = false) }
            return false
        }
        ProfileSyncCoordinator.captureSessionChange(appContext)
        return true
    }

    /** A calls.start token is bound to the exact local VK cookie session. */
    fun validCallToken(nowMillis: Long = System.currentTimeMillis()): String? {
        val token = secureStore.decrypt(prefs.getString(KEY_CALL_TOKEN, null)).orEmpty()
        val expiry = prefs.getLong(KEY_CALL_TOKEN_EXPIRY, 0L)
        val savedCookie = prefs.getString(KEY_CALL_TOKEN_COOKIE, null)
        val currentCookie = cookieFingerprint(cookieHeader())
        if (token.isBlank() || expiry - nowMillis <= TOKEN_SAFETY_MILLIS ||
            currentCookie == null || savedCookie != currentCookie
        ) {
            clearCallToken()
            return null
        }
        return token
    }

    fun saveCallToken(
        token: String,
        expiresIn: String?,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val lifetime = callTokenLifetimeMillis(expiresIn) ?: run {
            clearCallToken()
            return false
        }
        val cookie = cookieFingerprint(cookieHeader()) ?: run {
            clearCallToken()
            return false
        }
        if (token.isBlank()) {
            clearCallToken()
            return false
        }
        prefs.edit()
            .putString(KEY_CALL_TOKEN, secureStore.encrypt(token))
            .putLong(KEY_CALL_TOKEN_EXPIRY, nowMillis + lifetime)
            .putString(KEY_CALL_TOKEN_COOKIE, cookie)
            .apply()
        ProfileSyncCoordinator.captureSessionChange(appContext)
        return true
    }

    fun clearCallToken() {
        prefs.edit()
            .remove(KEY_CALL_TOKEN)
            .remove(KEY_CALL_TOKEN_EXPIRY)
            .remove(KEY_CALL_TOKEN_COOKIE)
            .remove(LEGACY_CALL_TOKEN)
            .remove(LEGACY_CALL_TOKEN_EXPIRY)
            .remove(LEGACY_CALL_TOKEN_COOKIE)
            .apply()
    }

    fun clear(notify: Boolean = true): Boolean {
        val saved = prefs.edit()
            .remove(KEY_COOKIE_HEADER)
            .remove(KEY_COOKIE_EXPIRY)
            .remove(KEY_CALL_TOKEN)
            .remove(KEY_CALL_TOKEN_EXPIRY)
            .remove(KEY_CALL_TOKEN_COOKIE)
            .remove(LEGACY_CALL_TOKEN)
            .remove(LEGACY_CALL_TOKEN_EXPIRY)
            .remove(LEGACY_CALL_TOKEN_COOKIE)
            .remove(KEY_ACCOUNT_LABEL)
            .remove(KEY_ACCOUNT_ID)
            .remove(KEY_ACCOUNT_COOKIE)
            .commit()
        if (saved && notify) ProfileSyncCoordinator.captureSessionChange(appContext)
        return saved
    }

    private fun cookieFingerprint(cookie: String): String? {
        if (cookie.isBlank()) return null
        return MessageDigest.getInstance("SHA-256")
            .digest(cookie.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MAX_TOKEN_LIFETIME_MILLIS = 86_400_000L
        private const val TOKEN_SAFETY_MILLIS = 30_000L
        const val PREFS = "vk_session_secure"
        const val KEY_COOKIE_HEADER = "cookie_header_enc"
        const val KEY_COOKIE_EXPIRY = "cookie_expiry"
        // v2 deliberately invalidates tokens acquired by the old silent HTTP
        // flow, which VK could accept at OAuth and reject at calls.start.
        const val KEY_CALL_TOKEN = "call_token_v2_enc"
        const val KEY_CALL_TOKEN_EXPIRY = "call_token_v2_expiry"
        const val KEY_CALL_TOKEN_COOKIE = "call_token_v2_cookie"
        const val KEY_ACCOUNT_LABEL = "account_label_enc"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_ACCOUNT_COOKIE = "account_cookie"
        private const val LEGACY_CALL_TOKEN = "call_token_enc"
        private const val LEGACY_CALL_TOKEN_EXPIRY = "call_token_expiry"
        private const val LEGACY_CALL_TOKEN_COOKIE = "call_token_cookie"
        private const val LEGACY_COOKIE_TRANSFER_LIFETIME_MILLIS = 86_400_000L

        internal fun callTokenLifetimeMillis(expiresIn: String?): Long? {
            val seconds = expiresIn?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                ?: return null
            val limitedSeconds = if (seconds == 0.0) 86_400.0 else minOf(seconds, 86_400.0)
            val millis = (limitedSeconds * 1_000.0).toLong()
            return millis.takeIf { it > TOKEN_SAFETY_MILLIS }
                ?.coerceAtMost(MAX_TOKEN_LIFETIME_MILLIS)
        }
    }
}
