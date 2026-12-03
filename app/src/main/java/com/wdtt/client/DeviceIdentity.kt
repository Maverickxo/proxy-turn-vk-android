package com.wdtt.client

import android.content.Context
import android.provider.Settings
import java.util.UUID

/**
 * One identity for every server-facing Android operation.
 *
 * Legacy builds sent the 16-character ANDROID_ID to the VPN core while the
 * Server VK screen generated a second random UUID. That consumed two device
 * slots for one phone. Deriving one RFC-4122 UUID from the app-scoped
 * ANDROID_ID keeps VPN, diagnostics, device management and Server VK aligned,
 * including after an ordinary reinstall signed with the same key.
 */
object DeviceIdentity {
    private const val NAMESPACE = "shadow-link-android-device\u0000"
    private const val FALLBACK_PREFS = "shadow_link_device_identity"
    private const val FALLBACK_KEY = "fallback_uuid"

    fun stableUuid(context: Context): String {
        val androidId = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID,
        ).orEmpty().trim()
        if (androidId.isNotBlank()) return fromAndroidId(androidId)
        return synchronized(this) {
            val preferences = context.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
            preferences.getString(FALLBACK_KEY, null)
                ?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
                ?: UUID.randomUUID().toString().also {
                    preferences.edit().putString(FALLBACK_KEY, it).commit()
                }
        }
    }

    internal fun fromAndroidId(androidId: String): String = UUID.nameUUIDFromBytes(
        (NAMESPACE + androidId.trim().lowercase()).toByteArray(Charsets.UTF_8),
    ).toString()
}
