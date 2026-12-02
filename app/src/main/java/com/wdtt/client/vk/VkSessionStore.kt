package com.wdtt.client

import android.content.Context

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
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val secureStore = SecureStringStore(context.applicationContext)

    fun cookieHeader(): String {
        val decrypted = secureStore.decrypt(prefs.getString(KEY_COOKIE_HEADER, null))
        return VkCookieHeader.fromCookieStrings(listOf(decrypted)).orEmpty()
    }

    fun hasSession(): Boolean = cookieHeader().isNotBlank()

    fun saveCookieHeader(header: String): Boolean {
        val normalized = VkCookieHeader.fromCookieStrings(listOf(header)) ?: return false
        prefs.edit().putString(KEY_COOKIE_HEADER, secureStore.encrypt(normalized)).apply()
        return true
    }

    fun clear() {
        prefs.edit().remove(KEY_COOKIE_HEADER).apply()
    }

    private companion object {
        const val PREFS = "vk_session_secure"
        const val KEY_COOKIE_HEADER = "cookie_header_enc"
    }
}
