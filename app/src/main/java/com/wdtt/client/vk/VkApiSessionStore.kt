package com.wdtt.client

import android.content.Context

/** Typed VK API credential produced by native QR authorization. */
internal data class VkApiSession(
    val token: String,
    /** Device-bound rotation credential. It is never sent to Shadow Link servers. */
    val commonToken: String? = null,
    val userID: String,
    val displayName: String,
    val expiresAtSeconds: Double?,
    val verifiedAtSeconds: Double,
) {
    fun hasValidStructure(): Boolean {
        return token.isNotBlank() && token.toByteArray().size <= 16_384 && token.none(Char::isWhitespace) &&
            (commonToken == null || commonToken.isNotBlank() && commonToken.toByteArray().size <= 32_768 &&
                commonToken.none(Char::isWhitespace)) &&
            userID.toLongOrNull()?.let { it > 0L } == true &&
            displayName.length in 2..120 && verifiedAtSeconds.isFinite() &&
            (expiresAtSeconds == null || expiresAtSeconds.isFinite() && expiresAtSeconds > 0.0)
    }

    fun isUsable(nowSeconds: Long = System.currentTimeMillis() / 1_000L): Boolean =
        hasValidStructure() && (expiresAtSeconds == null || expiresAtSeconds > nowSeconds.toDouble() + 30.0)
}

/**
 * Keystore-backed store for the selected typed API credential. The token is
 * never copied into browser cookies and an expired session is retained only
 * so sync/renewal can reconcile it; [usable] will not return it.
 */
internal class VkApiSessionStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val secureStore = SecureStringStore(appContext)

    fun load(): VkApiSession? {
        val token = secureStore.decrypt(prefs.getString(KEY_TOKEN, null)).orEmpty()
        val commonToken = secureStore.decrypt(prefs.getString(KEY_COMMON_TOKEN, null))
            ?.takeIf(String::isNotBlank)
        val userID = prefs.getString(KEY_USER_ID, null).orEmpty()
        val displayName = secureStore.decrypt(prefs.getString(KEY_DISPLAY_NAME, null)).orEmpty()
        val verifiedAt = prefs.getString(KEY_VERIFIED_AT, null)?.toDoubleOrNull() ?: 0.0
        val expiresAt = prefs.getString(KEY_EXPIRES_AT, null)?.toDoubleOrNull()
        if (token.isBlank() && userID.isBlank() && displayName.isBlank() && verifiedAt == 0.0) return null
        val value = VkApiSession(token, commonToken, userID, displayName, expiresAt, verifiedAt)
        if (!value.hasValidStructure()) {
            clear(notify = false)
            return null
        }
        return value
    }

    fun usable(nowSeconds: Long = System.currentTimeMillis() / 1_000L): VkApiSession? =
        load()?.takeIf { it.isUsable(nowSeconds) }

    fun save(session: VkApiSession?, notify: Boolean = true): Boolean {
        if (session == null) return clear(notify)
        if (!session.hasValidStructure()) return false
        val editor = prefs.edit()
            .putString(KEY_TOKEN, secureStore.encrypt(session.token))
            .putString(KEY_USER_ID, session.userID)
            .putString(KEY_DISPLAY_NAME, secureStore.encrypt(session.displayName))
            .putString(KEY_VERIFIED_AT, session.verifiedAtSeconds.toString())
        session.commonToken?.let { editor.putString(KEY_COMMON_TOKEN, secureStore.encrypt(it)) }
            ?: editor.remove(KEY_COMMON_TOKEN)
        session.expiresAtSeconds?.let { editor.putString(KEY_EXPIRES_AT, it.toString()) } ?: editor.remove(KEY_EXPIRES_AT)
        val saved = editor.commit()
        if (saved && notify) ProfileSyncCoordinator.captureSessionChange(appContext)
        return saved
    }

    fun clear(notify: Boolean = true): Boolean {
        val hadValue = prefs.contains(KEY_TOKEN) || prefs.contains(KEY_USER_ID) ||
            prefs.contains(KEY_DISPLAY_NAME) || prefs.contains(KEY_VERIFIED_AT)
        val saved = prefs.edit().clear().commit()
        if (saved && hadValue && notify) ProfileSyncCoordinator.captureSessionChange(appContext)
        return saved
    }

    companion object {
        private const val PREFS = "vk_api_session_secure_v1"
        private const val KEY_TOKEN = "token_enc"
        private const val KEY_COMMON_TOKEN = "common_token_enc"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_DISPLAY_NAME = "display_name_enc"
        private const val KEY_EXPIRES_AT = "expires_at_seconds"
        private const val KEY_VERIFIED_AT = "verified_at_seconds"
    }
}

internal sealed interface VkSelectedCredential {
    data class Api(val session: VkApiSession) : VkSelectedCredential
    data class Cookie(val header: String) : VkSelectedCredential

    companion object {
        /** Presence of an API session blocks fallback to any stale cookie. */
        fun usable(context: Context, nowSeconds: Long = System.currentTimeMillis() / 1_000L): VkSelectedCredential? {
            val apiStore = VkApiSessionStore(context)
            val api = apiStore.load()
            // A stored API identity always owns the selection. Do not
            // silently resurrect an older browser cookie when its token is
            // expired or rejected; the user must renew this same account.
            if (api != null) return api.takeIf { it.isUsable(nowSeconds) }?.let(::Api)
            return VkSessionStore(context).cookieHeader().takeIf(String::isNotBlank)?.let(::Cookie)
        }

        fun hasStored(context: Context): Boolean =
            VkApiSessionStore(context).load() != null || VkSessionStore(context).hasSession()

        fun logout(context: Context): Boolean {
            val api = VkApiSessionStore(context).clear(notify = false)
            val cookie = VkSessionStore(context).clear()
            return api && cookie
        }
    }
}
