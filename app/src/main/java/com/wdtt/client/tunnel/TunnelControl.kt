package com.wdtt.client

import android.content.Context
import android.content.Intent
import android.os.Build

object TunnelControl {
    internal const val EXTRA_PROFILE_ID = "requested_profile_id"

    fun stop(context: Context) {
        val stopIntent = Intent(context, TunnelService::class.java).apply { action = "STOP" }
        context.startService(stopIntent)
    }

    fun startFromSavedSettings(context: Context, profileId: String? = null) {
        val appContext = context.applicationContext
        TunnelManager.beginConnecting("Проверяем источник VK…")
        val startIntent = Intent(appContext, TunnelService::class.java).apply {
            action = "START_SAVED"
            if (profileId != null) putExtra(EXTRA_PROFILE_ID, profileId)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            appContext.startForegroundService(startIntent)
        } else {
            appContext.startService(startIntent)
        }
    }
}
