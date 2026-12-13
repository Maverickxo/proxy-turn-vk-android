package com.wdtt.client

import android.os.SystemClock
import java.text.NumberFormat
import java.util.Locale

/**
 * States used by the foreground VPN notification.  They intentionally mirror
 * the existing TunnelManager state rather than introducing a second VPN state
 * machine.
 */
enum class VpnNotificationPhase {
    PREPARING,
    CONNECTING,
    CONNECTED,
    RESTORING,
    DISCONNECTING,
    ERROR,
}

/** Pure formatting/state helpers kept outside the Android notification builder. */
object VpnNotificationContent {
    private val whitespace = Regex("\\s+")

    fun cleanProfileName(value: String): String = value
        .replace(whitespace, " ")
        .trim()

    /**
     * Resolve the notification phase from the actual TunnelManager flags and
     * the status text already used by the service.
     */
    fun phaseFor(
        statusText: String,
        running: Boolean,
        connecting: Boolean,
        reconnecting: Boolean,
    ): VpnNotificationPhase {
        val status = statusText.trim().lowercase(Locale.ROOT)
        if (reconnecting || status.contains("восстанов") ||
            status.contains("переподключ") || status.contains("ожидание сети")
        ) {
            return VpnNotificationPhase.RESTORING
        }
        if (status.contains("ошиб") || status.contains("недоступ") ||
            status.contains("не удалось")
        ) {
            return VpnNotificationPhase.ERROR
        }
        if (running) return VpnNotificationPhase.CONNECTED
        if (connecting) return VpnNotificationPhase.CONNECTING
        return VpnNotificationPhase.PREPARING
    }

    fun hasTraffic(live: ShadowLiveStats): Boolean =
        live.rxBytes > 0L || live.txBytes > 0L

    /** Format a byte count with the user's locale, without demo/placeholder data. */
    fun formatBytes(value: Long, locale: Locale = Locale.getDefault()): String {
        val safeValue = value.coerceAtLeast(0L)
        val (divisor, unit) = when {
            safeValue >= 1_073_741_824L -> 1_073_741_824.0 to "ГБ"
            safeValue >= 1_048_576L -> 1_048_576.0 to "МБ"
            safeValue >= 1024L -> 1024.0 to "КБ"
            else -> 1.0 to "Б"
        }
        val number = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 0
            maximumFractionDigits = 1
        }.format(safeValue / divisor)
        return "$number $unit"
    }

    /**
     * Convert either epoch milliseconds or elapsedRealtime milliseconds to the
     * wall-clock value expected by NotificationCompat.setWhen().
     */
    fun wallClockStartMs(
        rawStartMs: Long,
        nowWallClockMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Long {
        if (rawStartMs <= 0L) return 0L
        // Current epoch values are ~1e12; elapsedRealtime is normally below
        // 1e10 even on devices that have been running for months.
        return if (rawStartMs >= 100_000_000_000L) {
            rawStartMs
        } else {
            (nowWallClockMs - (nowElapsedMs - rawStartMs)).coerceAtLeast(0L)
        }
    }
}
