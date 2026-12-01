package com.wdtt.client

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews

data class VpnCardRuntime(
    val appearance: VpnCardAppearance = VpnCardAppearance(),
    val darkMatterPalette: String = "iceBlue",
    val profileName: String = "",
    val connectionMode: String = SettingsStore.CONNECTION_MODE_VPN,
)

object VpnCardNotification {
    fun create(
        context: Context,
        runtime: VpnCardRuntime,
        statusText: String,
        running: Boolean,
        connectedSinceMs: Long,
        live: ShadowLiveStats,
    ): RemoteViews {
        val appearance = runtime.appearance
        val palette = if (appearance.syncPalette) runtime.darkMatterPalette else appearance.palette
        val accent = paletteColor(palette)
        val views = RemoteViews(context.packageName, R.layout.notification_vpn_card)
        views.setInt(R.id.vpn_card_root, "setBackgroundResource", background(appearance.style))
        views.setTextColor(R.id.vpn_card_status, if (running) accent else Color.rgb(255, 187, 92))
        views.setTextViewText(R.id.vpn_card_status, if (running) "VPN подключён" else statusText)

        val profile = runtime.profileName.trim().ifBlank { "Shadow Link" }
        views.setTextViewText(R.id.vpn_card_name, profile)
        views.setViewVisibility(R.id.vpn_card_name, if (appearance.showName) View.VISIBLE else View.GONE)

        val showTimer = appearance.showTimer && running && connectedSinceMs > 0L
        views.setViewVisibility(R.id.vpn_card_timer, if (showTimer) View.VISIBLE else View.GONE)
        if (showTimer) {
            val elapsed = (System.currentTimeMillis() - connectedSinceMs).coerceAtLeast(0L)
            views.setChronometer(R.id.vpn_card_timer, SystemClock.elapsedRealtime() - elapsed, null, true)
        }

        views.setTextViewText(R.id.vpn_card_route, routeLabel(runtime.connectionMode))
        views.setViewVisibility(R.id.vpn_card_route, if (appearance.showRoute) View.VISIBLE else View.GONE)

        views.setTextViewText(
            R.id.vpn_card_stats,
            "↓ ${formatBytes(live.rxBytes)}   ↑ ${formatBytes(live.txBytes)}",
        )
        views.setViewVisibility(R.id.vpn_card_stats, if (appearance.showStats && running) View.VISIBLE else View.GONE)
        return views
    }

    private fun background(style: String): Int = when (style) {
        "matter" -> R.drawable.notification_card_matter
        "glass" -> R.drawable.notification_card_glass
        "deep" -> R.drawable.notification_card_deep
        "flow" -> R.drawable.notification_card_flow
        else -> R.drawable.notification_card_classic
    }

    internal fun paletteColor(palette: String): Int = when (palette) {
        "emerald" -> Color.rgb(98, 239, 198)
        "violet" -> Color.rgb(178, 144, 255)
        "silver" -> Color.rgb(215, 228, 245)
        else -> Color.rgb(130, 190, 255)
    }

    private fun routeLabel(mode: String): String = when (mode) {
        SettingsStore.CONNECTION_MODE_SOCKS -> "Локальный SOCKS-прокси"
        SettingsStore.CONNECTION_MODE_RAWTUN -> "Весь трафик через VPN · RAW"
        else -> "Весь трафик через VPN"
    }

    internal fun formatBytes(value: Long): String = when {
        value >= 1_073_741_824L -> "%.1f ГБ".format(value / 1_073_741_824.0)
        value >= 1_048_576L -> "%.1f МБ".format(value / 1_048_576.0)
        value >= 1024L -> "%.1f КБ".format(value / 1024.0)
        else -> "$value Б"
    }
}
