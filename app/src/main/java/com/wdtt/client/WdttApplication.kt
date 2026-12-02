package com.wdtt.client

import android.app.Application
import android.content.Context
import com.wdtt.client.support.DiagnosticJournal
import com.wireguard.android.backend.GoBackend

class WdttApplication : Application() {
    companion object {
        lateinit var appContext: Context
            private set
    }
    @Volatile
    private var backendInstance: GoBackend? = null

    val backend: GoBackend
        get() = getBackend(this)

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
        DiagnosticJournal.init(this)
        NotificationHelper.ensureTunnelChannel(this)
        DeployManager.init(this)
        AppShortcuts.refreshAsync(this)
    }

    fun getBackend(context: Context): GoBackend {
        return backendInstance ?: synchronized(this) {
            backendInstance ?: GoBackend(context.applicationContext).also { backendInstance = it }
        }
    }
}
