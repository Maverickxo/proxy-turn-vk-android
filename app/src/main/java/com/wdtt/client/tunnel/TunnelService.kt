package com.wdtt.client

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.LinkProperties
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import java.net.InetSocketAddress
import java.net.Socket

private const val TUNNEL_NOTIFICATION_CHANNEL_ID = NotificationHelper.TUNNEL_CHANNEL_ID
private const val TUNNEL_NOTIFICATION_ID = 1
private const val EXTRA_NOTIFICATION_SESSION = "notification_session"

class TunnelService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var updateJob: Job? = null
    private var preparationJob: Job? = null
    private var accessHeartbeatJob: Job? = null
    private var cardObserverJob: Job? = null
    /** Rebuild only when visible content/state/counters change; chronometer runs in SystemUI. */
    private var lastNotificationKey: String? = null
    /** Changes for every manual/restore session so delayed old actions cannot stop a new one. */
    @Volatile private var notificationSessionToken = 0L
    @Volatile private var cardRuntime = VpnCardRuntime()
    
    // Network Monitoring
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkRecoveryJob: Job? = null
    private var lastNetworkRecoveryAttemptMs = 0L
    private var screenStateReceiver: BroadcastReceiver? = null
    private var wakeRecoveryJob: Job? = null
    private var wakeGraceUntilMs = 0L
    private var screenOffAtMs = 0L
    private var deviceWasInteractive = true
    private val activeNetworks = mutableSetOf<Network>()
    private val networkFingerprints = mutableMapOf<Network, String>()
    private var lastUnderlyingFingerprint = ""
    private var isTunnelPaused = false
    private var recoveringFromNetworkLoss = false
    private var lastVpnReconnectAttemptMs = 0L
    private var wasOnWifi = false
    private var rawVpnServiceBound = false
    private var keepRawVpnServiceBound = false
    private val rawVpnServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            rawVpnServiceBound = true
            Log.i("TunnelService", "RawTunVpnService привязан к foreground-службе")
        }

        override fun onNullBinding(name: ComponentName?) {
            // VpnService may deliberately expose no application binder. The
            // lifecycle binding is still active and is all we need here.
            rawVpnServiceBound = true
            Log.i("TunnelService", "RawTunVpnService привязан (null binder)")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            rawVpnServiceBound = false
            if (keepRawVpnServiceBound) ensureRawVpnServiceBound()
        }

        override fun onBindingDied(name: ComponentName?) {
            rawVpnServiceBound = false
            if (keepRawVpnServiceBound) {
                runCatching { unbindService(this) }
                ensureRawVpnServiceBound()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureTunnelChannel(this)
        createNotificationChannel()
        // Сразу берем лок при создании
        acquireWakeLock()
        setupNetworkCallback()
        setupScreenStateReceiver()
        observeCardAppearance()
    }

    private fun observeCardAppearance() {
        val store = SettingsStore(applicationContext)
        cardObserverJob?.cancel()
        cardObserverJob = TunnelManager.scope.launch {
            combine(
                store.vpnCardAppearance,
                store.darkMatterColor,
                store.currentProfileName,
                store.connectionMode,
            ) { appearance, darkMatterPalette, profileName, connectionMode ->
                VpnCardRuntime(appearance, darkMatterPalette, profileName, connectionMode)
            }.collectLatest { next ->
                cardRuntime = next
                lastNotificationKey = null
                if (TunnelManager.running.value || TunnelManager.isConnecting.value) {
                    updateNotification(buildTunnelNotificationText())
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            ensureNotificationSession()
            restoreTunnel()
            return START_STICKY
        }

        // A notification action from an earlier foreground session must not
        // tear down a newly started tunnel. Direct app commands without the
        // extra remain supported and are intentionally treated as current.
        if ((intent.action == "STOP" || intent.action == "DEPLOY_CANCEL") &&
            !isCurrentNotificationAction(intent)
        ) {
            // If Android created a fresh service only to deliver a stale
            // action, do not leave an empty sticky service behind. When a
            // newer session is active, simply ignore the old action.
            if (notificationSessionToken == 0L) stopSelfResult(startId)
            return if (notificationSessionToken == 0L) START_NOT_STICKY else START_STICKY
        }

        when (intent.action) {
            "START", "START_FORCED", "START_SAVED" -> {
                if (TunnelManager.running.value) return START_STICKY
                ensureNotificationSession()
                val notification = createNotification(
                    "Запуск...",
                    phaseOverride = VpnNotificationPhase.PREPARING,
                )
                startPersistentForeground(notification)

                val appContext = applicationContext
                preparationJob?.cancel()
                preparationJob = TunnelManager.scope.launch {
                    try {
                        val store = SettingsStore(appContext)
                        SettingsStore.awaitMigrations(appContext)
                        // An imported profile is the source of truth for a connection.  Older
                        // builds copied profile values into SettingsStore one field at a time;
                        // a start between those writes (or a stale encrypted password) could
                        // combine credentials from one profile with the address of another.
                        // Keep SettingsStore only as a fallback for the manual, profile-less UI.
                        val profilesStore = ProfilesStore(appContext)
                        val manualPeer = intent.getStringExtra("peer")?.takeIf { it.isNotBlank() }
                        val manualPassword = intent.getStringExtra("connection_password")?.takeIf { it.isNotEmpty() }
                        var activeProfile = store.currentProfileId.first()
                            .takeIf { it.isNotBlank() }
                            ?.let { profilesStore.getProfileOnce(it) }
                            ?.takeIf { profile ->
                                (manualPeer == null || PeerAddress.host(manualPeer).equals(PeerAddress.host(profile.peer), true)) &&
                                    (manualPassword == null || manualPassword == profile.password)
                            }
                        activeProfile = activeProfile?.let { profile ->
                            if (profile.vkHashSource.requiresManagedServerStep()) {
                                ManagedVkPolicyResolver.refresh(appContext, profilesStore, profile)
                            } else profile
                        }
                        activeProfile = activeProfile?.let { profile ->
                            ProfileSyncCoordinator.beforeConnect(appContext, profilesStore, profile)
                        }
                        val globalHashes = store.globalVkHashes.first()
                        activeProfile?.connectionValidationIssue(
                            globalHashes,
                            managedPolicyAlreadySynced = true,
                        )?.let { throw IllegalStateException(it) }
                        val serverVK = activeProfile?.serverVK?.takeIf {
                            activeProfile?.vkHashSource == VKHashSource.SERVER &&
                            it.hashList().isNotEmpty() && it.hashList().size <= it.effectiveRoomPoolLimit() &&
                                ServerVKClient.managedEndpoint(it.endpoint, activeProfile.peer) != null &&
                                runCatching { java.util.UUID.fromString(it.deviceId) }.isSuccess
                        }
                        val profileHashes = activeProfile?.let { profile ->
                            profile.effectiveVkHashes(globalHashes)
                        }
                        val basePeer = manualPeer
                            ?: activeProfile?.peer
                            ?: store.peer.first()
                        val password = manualPassword
                            ?: activeProfile?.password
                            ?: store.connectionPassword.first()
                        // Manual starts can override the saved profile's peer or password.
                        val owner = activeProfile?.takeIf {
                            it.password == password && PeerAddress.ensurePort(it.peer, 56000) == PeerAddress.ensurePort(basePeer, 56000)
                        }
                        val accessHeartbeat = owner?.let { AccessHeartbeatConfig.fromProfile(appContext, it) }
                        val hasManagedProfilePorts = activeProfile?.let {
                            it.serverWgPort > 0 || it.serverRawPort > 0 || it.serverDirectPort > 0
                        } == true
                        val manualPortsEnabled = hasManagedProfilePorts || store.manualPortsEnabled.first()
                        val connectionMode = SettingsStore.normalizeConnectionMode(
                            intent.getStringExtra("connection_mode")?.takeIf { it.isNotEmpty() }
                                ?: store.connectionMode.first()
                        )
                        val isRawTun = connectionMode == SettingsStore.CONNECTION_MODE_RAWTUN
                        val serverDtlsPort = when {
                            hasManagedProfilePorts -> PeerAddress.port(activeProfile!!.peer) ?: 56000
                            manualPortsEnabled -> store.serverDtlsPort.first()
                            else -> 56000
                        }
                        // Raw и так всегда без DTLS (инвариант архитектуры, не опция) — если этот
                        // переключатель читать безусловно, сохранённое значение от классического
                        // VPN-режима "утекает" в rawtun: лишний -notls в cmd и лишняя плашка
                        // "[СЕТЬ] Транспорт: без DTLS" на экране логов при активном Raw.
                        val noDtlsEnabled = !isRawTun && store.noDtlsEnabled.first()
                        val serverDirectPort = when {
                            activeProfile?.serverDirectPort?.let { it > 0 } == true -> activeProfile.serverDirectPort
                            manualPortsEnabled -> store.serverDirectPort.first()
                            else -> 56002
                        }
                        val serverRawPort = when {
                            activeProfile?.serverRawPort?.let { it > 0 } == true -> activeProfile.serverRawPort
                            manualPortsEnabled -> store.serverRawPort.first()
                            else -> 56003
                        }
                        val effectiveServerPort = when {
                            isRawTun -> serverRawPort
                            noDtlsEnabled -> serverDirectPort
                            else -> serverDtlsPort
                        }
                        val peerWithPort = if (basePeer.isBlank()) basePeer
                            else if (isRawTun || noDtlsEnabled) PeerAddress.withPort(basePeer, effectiveServerPort)
                            else PeerAddress.ensurePort(basePeer, effectiveServerPort)
                        val vkAnonPath = SettingsStore.normalizeVkAnonPath(
                            intent.getStringExtra("vk_anon_path")?.takeIf { it.isNotEmpty() }
                                ?: store.vkAnonPath.first()
                        )
                        val goDnsArg = intent.getStringExtra("go_dns_arg")?.takeIf { it.isNotEmpty() }
                            ?: store.resolveGoDnsArg()
                        val obfsMode = SettingsStore.normalizeObfsMode(
                            intent.getStringExtra("obfs_mode")?.takeIf { it.isNotEmpty() }
                                ?: store.obfsMode.first()
                        )
                        val socksPort = SettingsStore.normalizeSocksPort(
                            intent.getIntExtra("socks_port", 0).takeIf { it > 0 }
                                ?: store.socksPort.first()
                        )
                        val socksAuthEnabled = if (intent.hasExtra("socks_auth_enabled")) {
                            intent.getBooleanExtra("socks_auth_enabled", false)
                        } else {
                            store.socksAuthEnabled.first()
                        }
                        val socksUsername = intent.getStringExtra("socks_username")
                            ?: store.socksUsername.first()
                        val socksPassword = intent.getStringExtra("socks_password")
                            ?: store.socksPassword.first()
                        
                        val params = TunnelParams(
                            profileId = owner?.id.orEmpty(),
                            peer = peerWithPort,
                            vkHashes = intent.getStringExtra("vk_hashes")?.takeIf { it.isNotEmpty() }
                                ?: profileHashes
                                ?: store.vkHashes.first(),
                            secondaryVkHash = intent.getStringExtra("secondary_vk_hash")?.takeIf { it.isNotEmpty() } ?: store.secondaryVkHash.first(),
                            workersPerHash = intent.getIntExtra("workers_per_hash", 0).takeIf { it > 0 }
                                ?: activeProfile?.workersPerHash
                                ?: store.workersPerHash.first(),
                            port = intent.getIntExtra("port", 0).takeIf { it > 0 }
                                ?: activeProfile?.listenPort
                                ?: store.listenPort.first(),
                            sni = intent.getStringExtra("sni")?.takeIf { it.isNotEmpty() } ?: store.sni.first(),
                            connectionPassword = password,
                            protocol = intent.getStringExtra("protocol")?.takeIf { it.isNotEmpty() } ?: store.protocol.first(),
                            captchaMode = sanitizeCaptchaMode(intent.getStringExtra("captcha_mode")?.takeIf { it.isNotEmpty() } ?: store.captchaMode.first()),
                            captchaSolveMethod = intent.getStringExtra("captcha_solve_method")?.takeIf { it.isNotEmpty() } ?: store.captchaSolveMethod.first(),
                            vkAuthMode = intent.getStringExtra("vk_auth_mode")?.takeIf { it.isNotEmpty() }
                                ?: if (VkSelectedCredential.hasStored(this@TunnelService)) {
                                    VKAuthorizationMode.AUTHORIZED.storedValue
                                } else {
                                    VKAuthorizationMode.AUTOMATIC.storedValue
                                },
                            vkSource = activeProfile?.vkHashSource?.storedValue.orEmpty(),
                            workspaceCallLink = activeProfile?.workspaceCallLink.orEmpty(),
                            vkAnonPath = vkAnonPath,
                            goDnsArg = goDnsArg,
                            obfsMode = obfsMode,
                            connectionMode = connectionMode,
                            socksPort = socksPort,
                            socksAuthEnabled = socksAuthEnabled,
                            socksUsername = socksUsername,
                            socksPassword = socksPassword,
                            noDtls = noDtlsEnabled,
                            turnTransport = store.turnTransport.first(),
                            turnHosts = store.turnHosts.first(),
                            detailedLogs = store.detailedLogs.first(),
                            diagKey = activeProfile?.diagKey?.takeIf { it.isNotBlank() }
                                ?: store.diagKey.first(),
                            deviceId = serverVK?.deviceId.orEmpty(),
                            serverVkConfigJson = serverVK?.let {
                                val cached = ManagedVkSnapshotStore.recent(appContext, activeProfile!!.id)?.turnsFor(it).orEmpty()
                                ServerVKConnection(basePeer, it.endpoint, activeProfile.password, it.deviceId, it.hashList(), cached).coreJson()
                            }.orEmpty(),
                            diagPorts = diagPortsArg(basePeer, serverDtlsPort, serverDirectPort, serverRawPort)
                        )
                        launch(Dispatchers.Main) {
                            startTunnel(
                                params,
                                accessHeartbeat = accessHeartbeat,
                                forceStart = intent.action == "START_FORCED" || intent.action == "START_SAVED"
                            )
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val message = e.message?.takeIf { it.isNotBlank() }
                            ?: "Не удалось подготовить подключение."
                        launch(Dispatchers.Main) { failStartup(message) }
                    }
                }
            }
            "STOP" -> stopTunnel()
            "SWITCH_MODE" -> switchMode(intent.getStringExtra("connection_mode"))
            "DEPLOY_START" -> {
                ensureNotificationSession()
                val notification = createNotification(
                    "Установка на сервер...",
                    actionName = "DEPLOY_CANCEL",
                    actionTitle = getString(R.string.notification_action_deploy_cancel),
                )
                startPersistentForeground(notification)
                acquireWakeLock()
            }
            "DEPLOY_CANCEL" -> {
                DeployManager.writeError("[!] ❌ Установка отменена пользователем")
                DeployManager.stopDeploy("error: Отменена пользователем")
                stopForeground(STOP_FOREGROUND_REMOVE)
                clearNotificationSession()
            }
            "DEPLOY_STOP" -> {
                if (!TunnelManager.running.value) {
                    stopTunnel()
                } else {
                    rotateNotificationSession()
                    updateNotification("Туннель активен")
                }
            }
        }
        return START_STICKY
    }

    private fun restoreTunnel() {
        ensureNotificationSession()
        val notification = createNotification(
            "Восстановление соединения...",
            phaseOverride = VpnNotificationPhase.RESTORING,
        )
        startPersistentForeground(notification)
        
        val appContext = applicationContext
        preparationJob?.cancel()
        preparationJob = TunnelManager.scope.launch {
            try {
                val store = SettingsStore(appContext)
                SettingsStore.awaitMigrations(appContext)
                val profilesStore = ProfilesStore(appContext)
                var activeProfile = store.currentProfileId.first().takeIf { it.isNotBlank() }
                    ?.let { profilesStore.getProfileOnce(it) }
                activeProfile = activeProfile?.let {
                    if (it.vkHashSource.requiresManagedServerStep()) {
                        ManagedVkPolicyResolver.refresh(appContext, profilesStore, it)
                    } else it
                }
                activeProfile = activeProfile?.let {
                    ProfileSyncCoordinator.beforeConnect(appContext, profilesStore, it)
                }
                val globalHashes = store.globalVkHashes.first()
                activeProfile?.connectionValidationIssue(
                    globalHashes,
                    managedPolicyAlreadySynced = true,
                )?.let { throw IllegalStateException(it) }
                val serverVK = activeProfile?.serverVK?.takeIf {
                    activeProfile?.vkHashSource == VKHashSource.SERVER &&
                        it.hashList().isNotEmpty() && it.hashList().size <= it.effectiveRoomPoolLimit() &&
                            ServerVKClient.managedEndpoint(it.endpoint, activeProfile.peer) != null &&
                        runCatching { java.util.UUID.fromString(it.deviceId) }.isSuccess
                }
                val accessHeartbeat = activeProfile?.let {
                    AccessHeartbeatConfig.fromProfile(appContext, it)
                }
                val basePeer = activeProfile?.peer ?: store.peer.first()
                val hasManagedProfilePorts = activeProfile?.let {
                    it.serverWgPort > 0 || it.serverRawPort > 0 || it.serverDirectPort > 0
                } == true
                val manualPortsEnabled = hasManagedProfilePorts || store.manualPortsEnabled.first()
                val connectionModeRestore = SettingsStore.normalizeConnectionMode(store.connectionMode.first())
                val isRawTunRestore = connectionModeRestore == SettingsStore.CONNECTION_MODE_RAWTUN
                val serverDtlsPort = when {
                    hasManagedProfilePorts -> PeerAddress.port(activeProfile!!.peer) ?: 56000
                    manualPortsEnabled -> store.serverDtlsPort.first()
                    else -> 56000
                }
                val noDtlsEnabled = !isRawTunRestore && store.noDtlsEnabled.first()
                val serverDirectPort = when {
                    activeProfile?.serverDirectPort?.let { it > 0 } == true -> activeProfile.serverDirectPort
                    manualPortsEnabled -> store.serverDirectPort.first()
                    else -> 56002
                }
                val serverRawPort = when {
                    activeProfile?.serverRawPort?.let { it > 0 } == true -> activeProfile.serverRawPort
                    manualPortsEnabled -> store.serverRawPort.first()
                    else -> 56003
                }
                val effectiveServerPort = when {
                    isRawTunRestore -> serverRawPort
                    noDtlsEnabled -> serverDirectPort
                    else -> serverDtlsPort
                }
                val peerWithPort = if (basePeer.isBlank()) basePeer
                    else if (isRawTunRestore || noDtlsEnabled) PeerAddress.withPort(basePeer, effectiveServerPort)
                    else PeerAddress.ensurePort(basePeer, effectiveServerPort)
                val params = TunnelParams(
                    profileId = activeProfile?.id.orEmpty(),
                    peer = peerWithPort,
                    vkHashes = activeProfile?.effectiveVkHashes(globalHashes) ?: store.vkHashes.first(),
                    secondaryVkHash = store.secondaryVkHash.first(),
                    workersPerHash = activeProfile?.workersPerHash ?: store.workersPerHash.first(),
                    port = activeProfile?.listenPort ?: store.listenPort.first(),
                    sni = store.sni.first(),
                    connectionPassword = activeProfile?.password ?: store.connectionPassword.first(),
                    captchaMode = sanitizeCaptchaMode(store.captchaMode.first()),
                    captchaSolveMethod = store.captchaSolveMethod.first(),
                    vkAuthMode = if (VkSelectedCredential.hasStored(this@TunnelService)) {
                        VKAuthorizationMode.AUTHORIZED.storedValue
                    } else {
                        VKAuthorizationMode.AUTOMATIC.storedValue
                    },
                    vkSource = activeProfile?.vkHashSource?.storedValue.orEmpty(),
                    workspaceCallLink = activeProfile?.workspaceCallLink.orEmpty(),
                    vkAnonPath = SettingsStore.normalizeVkAnonPath(store.vkAnonPath.first()),
                    goDnsArg = store.resolveGoDnsArg(),
                    obfsMode = SettingsStore.normalizeObfsMode(store.obfsMode.first()),
                    connectionMode = SettingsStore.normalizeConnectionMode(store.connectionMode.first()),
                    socksPort = SettingsStore.normalizeSocksPort(store.socksPort.first()),
                    socksAuthEnabled = store.socksAuthEnabled.first(),
                    socksUsername = store.socksUsername.first(),
                    socksPassword = store.socksPassword.first(),
                    noDtls = noDtlsEnabled,
                    turnTransport = store.turnTransport.first(),
                    turnHosts = store.turnHosts.first(),
                    detailedLogs = store.detailedLogs.first(),
                    diagKey = activeProfile?.diagKey?.takeIf { it.isNotBlank() } ?: store.diagKey.first(),
                    diagPorts = diagPortsArg(basePeer, serverDtlsPort, serverDirectPort, serverRawPort),
                    deviceId = serverVK?.deviceId.orEmpty(),
                    serverVkConfigJson = serverVK?.let {
                        val cached = ManagedVkSnapshotStore.recent(appContext, activeProfile!!.id)?.turnsFor(it).orEmpty()
                        ServerVKConnection(basePeer, it.endpoint, activeProfile.password, it.deviceId, it.hashList(), cached).coreJson()
                    }.orEmpty(),
                )
                if (params.peer.isNotEmpty() && params.vkHashes.isNotEmpty()) {
                    launch(Dispatchers.Main) {
                        startTunnel(params, accessHeartbeat = accessHeartbeat)
                    }
                } else {
                    launch(Dispatchers.Main) { failStartup("В подключении отсутствуют адрес сервера или VK-хеши.") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message?.takeIf { it.isNotBlank() }
                    ?: "Не удалось восстановить подключение."
                launch(Dispatchers.Main) { failStartup(message) }
            }
        }
    }

    private fun startTunnel(
        params: TunnelParams,
        accessHeartbeat: AccessHeartbeatConfig? = null,
        forceStart: Boolean = false,
    ) {
        // Учитываем и невалидированный Wi‑Fi: иначе через секунду VALIDATED
        // выглядит как «переход на Wi‑Fi» и стоп по опции убивает ручной старт.
        wasOnWifi = isUnderlyingWifiActive() || isUnderlyingWifiPresent()
        ensureNotificationSession()
        updateNotification("Подключение...", phaseOverride = VpnNotificationPhase.CONNECTING)
        acquireWakeLock()
        acquireWifiLock()

        // RawTunVpnService owns the real Android TUN. Keeping it bound to this
        // foreground service prevents Xiaomi/MIUI from stopping only the TUN
        // holder while leaving the controller and its notification alive.
        if (!params.isSocksMode) {
            keepRawVpnServiceBound = true
            ensureRawVpnServiceBound()
        }

        // Подготавливаем CaptchaWebViewManager (не создаёт WebView — просто сохраняет контекст)
        // Вызываем всегда — дёшево, а WebView создаётся на лету при каждом запросе капчи
        CaptchaWebViewManager.onTunnelStart(applicationContext)

        if (!TunnelManager.start(this, params, isSwitching = false, forceStart = forceStart)) return
        startAccessHeartbeat(accessHeartbeat)
        startStatsUpdater()
    }

    private fun startAccessHeartbeat(config: AccessHeartbeatConfig?) {
        accessHeartbeatJob?.cancel()
        accessHeartbeatJob = null
        if (config == null) return
        // Service commands and the final stop run on Main. Network and store
        // operations suspend so a replacement can cancel this exact session.
        accessHeartbeatJob = TunnelManager.scope.launch(Dispatchers.Main) {
            // iOS starts only after the TUN is attached. Do the same here so a
            // failed/cancelled connection never reports itself as an active client.
            while (isActive && TunnelManager.isConnecting.value && !TunnelManager.running.value) {
                delay(250)
            }
            if (!isActive || !TunnelManager.running.value) return@launch
            val denial = AccessHeartbeatClient.monitor(
                sessionActive = {
                    TunnelManager.running.value || TunnelManager.isConnecting.value ||
                        TunnelManager.isReconnecting.value
                },
                request = { AccessHeartbeatClient.check(config) },
            ) ?: return@launch
            AccessHeartbeatClient.applyDenial(
                config, denial,
                persist = { owner, result, job ->
                    ProfilesStore(applicationContext).recordAccessDenial(owner, result, job)
                },
                stop = ::handleAccessHeartbeatDenial,
            )
        }
    }

    private fun stopAccessHeartbeat() {
        accessHeartbeatJob?.cancel()
        accessHeartbeatJob = null
    }

    private fun handleAccessHeartbeatDenial(message: String) {
        stopAccessHeartbeat()
        TunnelManager.addNetworkLog("[ДОСТУП] $message")
        TunnelManager.handleServerAccessDenied(message)
        updateJob?.cancel()
        releaseWakeLock()
        releaseWifiLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(TUNNEL_NOTIFICATION_ID)
        clearNotificationSession()
        TunnelWidgetProvider.updateWidgetState(applicationContext, false, message)
        QuickToggleTileService.requestTileUpdate(applicationContext)
        AppShortcuts.refreshAsync(applicationContext)
        stopSelf()
    }

    private fun failStartup(message: String) {
        stopAccessHeartbeat()
        TunnelManager.failStartup(message)
        updateJob?.cancel()
        releaseWakeLock()
        releaseWifiLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(TUNNEL_NOTIFICATION_ID)
        clearNotificationSession()
        TunnelWidgetProvider.updateWidgetState(applicationContext, false, "Ошибка подключения")
        QuickToggleTileService.requestTileUpdate(applicationContext)
        AppShortcuts.refreshAsync(applicationContext)
        stopSelf()
    }

    /**
     * Смена режима (WG ↔ Raw) при включённом туннеле: сервис остаётся в
     * foreground, туннель останавливается и сразу поднимается заново с
     * сохранёнными настройками — как «Остановить» → «Подключить», но одним
     * нажатием. SOCKS5 сюда не попадает: ему не нужен VPN, а обратному
     * переходу нужно разрешение VPN — это делается обычной кнопкой.
     */
    private fun switchMode(rawMode: String?) {
        val mode = SettingsStore.normalizeConnectionMode(rawMode ?: return)
        if (mode == SettingsStore.CONNECTION_MODE_SOCKS) return
        val current = TunnelManager.currentConnectionMode()
        if (current == null || current == SettingsStore.CONNECTION_MODE_SOCKS) return
        if (current == mode) return
        val appContext = applicationContext
        TunnelManager.scope.launch {
            SettingsStore(appContext).saveConnectionMode(mode)
            launch(Dispatchers.Main) {
                val title = if (mode == SettingsStore.CONNECTION_MODE_RAWTUN) "Raw" else "WG"
                updateJob?.cancel()
                stopAccessHeartbeat()
                TunnelManager.stop(force = true)
                TunnelManager.beginConnecting("Переключаемся на $title…")
                rotateNotificationSession()
                updateNotification(
                    "Переключаемся на $title…",
                    phaseOverride = VpnNotificationPhase.CONNECTING,
                )
                onStartCommand(Intent(appContext, TunnelService::class.java).apply { action = "START_SAVED" }, 0, 0)
            }
        }
    }

    private fun stopTunnel() {
        preparationJob?.cancel()
        preparationJob = null
        updateJob?.cancel()
        stopAccessHeartbeat()

        // Уничтожаем текущий WebView (если капча решается) и чистим контекст
        CaptchaWebViewManager.onTunnelStop()

        TunnelManager.stop()
        releaseRawVpnServiceBinding()
        releaseWakeLock()
        releaseWifiLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(TUNNEL_NOTIFICATION_ID)
        clearNotificationSession()
        TunnelWidgetProvider.updateWidgetState(applicationContext, false, "Нажмите для подключения")
        QuickToggleTileService.requestTileUpdate(applicationContext)
        AppShortcuts.refreshAsync(applicationContext)
        stopSelf()
    }

    /**
     * Порты сервера для диагностики (go_client -diag-ports). Порт WG берём из
     * адреса профиля, если он там есть (ссылки бота кладут реальный порт),
     * иначе из настроек.
     */
    private fun diagPortsArg(basePeer: String, dtlsPort: Int, directPort: Int, rawPort: Int): String {
        val dtls = PeerAddress.port(basePeer) ?: dtlsPort
        return "dtls=$dtls,direct=$directPort,raw=$rawPort"
    }

    private fun setupNetworkCallback() {
        connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        activeNetworks.clear()
        
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                val wasEmpty = activeNetworks.isEmpty()
                activeNetworks.add(network)
                rememberNetworkFingerprint(network)
                checkWifiStopOnTransition()
                if (wasEmpty) {
                    if (isTunnelPaused) {
                        isTunnelPaused = false
                        Log.d("TunnelService", "Сеть появилась, возобновляем туннель")
                        recoveringFromNetworkLoss = true
                        updateNotification("Ожидание сети...")
                        scheduleNetworkReturnRecovery()
                    } else {
                        noteUnderlyingNetworkChange()
                    }
                } else {
                    noteUnderlyingNetworkChange()
                }
            }

            override fun onLost(network: Network) {
                super.onLost(network)
                activeNetworks.remove(network)
                networkFingerprints.remove(network)
                checkWifiStopOnTransition()
                if (activeNetworks.isEmpty() && TunnelManager.running.value && !isTunnelPaused) {
                    isTunnelPaused = true
                    recoveringFromNetworkLoss = true
                    lastUnderlyingFingerprint = ""
                    Log.d("TunnelService", "Сеть потеряна, приостанавливаем туннель")
                    if (!TunnelManager.pauseForNetworkLoss()) {
                        TunnelManager.addNetworkLog("[СЕТЬ] Core недоступен при потере сети; восстановим транспорт после возврата сети.")
                    }
                    updateNotification("Ожидание сети...")
                } else {
                    noteUnderlyingNetworkChange()
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                super.onCapabilitiesChanged(network, networkCapabilities)
                if (network !in activeNetworks) return
                val prev = networkFingerprints[network]
                val next = rememberNetworkFingerprint(network)
                checkWifiStopOnTransition()
                if (prev != null && prev != next) {
                    noteUnderlyingNetworkChange()
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                super.onLinkPropertiesChanged(network, linkProperties)
                if (network !in activeNetworks) return
                checkWifiStopOnTransition()
                noteUnderlyingNetworkChange()
            }
        }

        // ВАЖНО: Слушаем только реальные (не VPN) сети с доступом в интернет.
        // Иначе интерфейс VPN (tun0) считается активной сетью, и при "Режиме полёта" activeNetworks не падает до 0.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
            
        connectivityManager?.registerNetworkCallback(request, networkCallback!!)
        wasOnWifi = isUnderlyingWifiPresent()
    }

    /**
     * Wi‑Fi для stop-on-Wi‑Fi: только валидированная сеть.
     * Иначе на OnePlus Wi‑Fi уже в activeNetworks до переключения трафика.
     */
    private fun isUnderlyingWifiActive(): Boolean {
        val cm = connectivityManager ?: return false
        return activeNetworks.any { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@any false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }

    /** Wi‑Fi уже всплыл, но ещё может быть без VALIDATED (момент перед стопом). */
    private fun isUnderlyingWifiPresent(): Boolean {
        val cm = connectivityManager ?: return false
        return activeNetworks.any { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@any false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    private fun networkCapabilityFingerprint(caps: NetworkCapabilities): String {
        val transports = buildList {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cell")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("eth")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
        }.joinToString("+")
        // VALIDATED and link properties can flap several times without an
        // actual handover (especially on MIUI). Restart only when the physical
        // transport changes, not when Android re-validates the same network.
        return transports
    }

    private fun rememberNetworkFingerprint(network: Network): String {
        val cm = connectivityManager ?: return ""
        val caps = cm.getNetworkCapabilities(network) ?: return ""
        val fingerprint = networkCapabilityFingerprint(caps)
        networkFingerprints[network] = fingerprint
        return fingerprint
    }

    private fun activeUnderlyingFingerprint(): String {
        val cm = connectivityManager ?: return ""
        return activeNetworks.mapNotNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return@mapNotNull null
            networkCapabilityFingerprint(caps).takeIf { it.isNotBlank() }
        }.distinct().sorted().joinToString("|")
    }

    private fun noteUnderlyingNetworkChange() {
        val fingerprint = activeUnderlyingFingerprint()
        if (fingerprint.isEmpty()) return
        if (lastUnderlyingFingerprint.isEmpty()) {
            lastUnderlyingFingerprint = fingerprint
            return
        }
        if (fingerprint == lastUnderlyingFingerprint) return
        lastUnderlyingFingerprint = fingerprint
        handleNetworkChange()
    }

    private fun checkWifiStopOnTransition() {
        val nowOnWifi = isUnderlyingWifiPresent()
        val transitionedToWifi = nowOnWifi && !wasOnWifi
        wasOnWifi = nowOnWifi
        if (!transitionedToWifi || !TunnelManager.running.value) return

        TunnelManager.scope.launch {
            if (!SettingsStore(applicationContext).stopOnWifi.first()) return@launch
            Log.d("TunnelService", "Подключились к Wi‑Fi — отключаем туннель по настройке")
            TunnelManager.addNetworkLog("[СЕТЬ] Wi‑Fi: туннель отключён (опция «Отключать на Wi‑Fi»)")
            launch(Dispatchers.Main) { stopTunnel() }
        }
    }

    private fun handleNetworkChange() {
        TunnelManager.scope.launch {
            if (recoveringFromNetworkLoss) {
                scheduleNetworkReturnRecovery()
            } else {
                scheduleNetworkRecovery()
            }
        }
    }

    private fun scheduleNetworkReturnRecovery() {
        networkRecoveryJob?.cancel()
        networkRecoveryJob = TunnelManager.scope.launch {
            if (!TunnelManager.running.value || isTunnelPaused) return@launch
            TunnelManager.addNetworkLog("[СЕТЬ] Сеть появилась. Ждём подтверждения и стабилизации.")
            delay(5_000)
            val validationDeadline = System.currentTimeMillis() + 25_000L
            while (!hasValidatedUnderlyingNetwork() && System.currentTimeMillis() < validationDeadline) {
                if (!TunnelManager.running.value || isTunnelPaused) return@launch
                delay(1_000)
            }
            if (!TunnelManager.running.value || isTunnelPaused || !hasValidatedUnderlyingNetwork()) return@launch
            recoveringFromNetworkLoss = false
            wasOnWifi = isUnderlyingWifiActive()
            resumeAfterNetworkLoss()
            BypassRoutes.requestRefresh(networkChanged = true)
        }
    }

    private fun scheduleNetworkRecovery() {
        networkRecoveryJob?.cancel()
        networkRecoveryJob = TunnelManager.scope.launch {
            if (!TunnelManager.running.value || isTunnelPaused) return@launch
            TunnelManager.addNetworkLog("[СЕТЬ] Сеть изменилась. Ждём стабилизации и переподключаемся.")
            delay(4_000)
            if (!TunnelManager.running.value || isTunnelPaused ||
                System.currentTimeMillis() < wakeGraceUntilMs || !hasValidatedUnderlyingNetwork()) return@launch
            applyNetworkPathChange()
            BypassRoutes.requestRefresh(networkChanged = true)
        }
    }

    private fun applyNetworkPathChange() {
        if (!TunnelManager.running.value || isTunnelPaused || !hasValidatedUnderlyingNetwork()) return
        lastNetworkRecoveryAttemptMs = System.currentTimeMillis()
        TunnelManager.addNetworkLog("[СЕТЬ] Физический путь изменился. Обновляем TURN-потоки без остановки VPN.")
        if (!TunnelManager.notifyNetworkPathChanged()) {
            TunnelManager.addNetworkLog("[СЕТЬ] Core не принял смену пути. Мягко перезапускаем транспорт с сохранением VPN.")
            TunnelManager.restartTransport("смена сети", force = true)
        }
    }

    private fun resumeAfterNetworkLoss() {
        if (!TunnelManager.running.value || isTunnelPaused || !hasValidatedUnderlyingNetwork()) return
        lastNetworkRecoveryAttemptMs = System.currentTimeMillis()
        TunnelManager.addNetworkLog("[СЕТЬ] Сеть вернулась. Возобновляем TURN-потоки без остановки VPN.")
        if (!TunnelManager.resumeAfterNetworkLoss()) {
            TunnelManager.addNetworkLog("[СЕТЬ] Core не принял возобновление. Мягко перезапускаем транспорт с сохранением VPN.")
            TunnelManager.restartTransport("сеть появилась", force = true)
        }
    }

    private fun hasValidatedUnderlyingNetwork(): Boolean {
        val cm = connectivityManager ?: return false
        return activeNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
    }

    private fun setupScreenStateReceiver() {
        deviceWasInteractive = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        TunnelManager.setScreenOn(deviceWasInteractive)
        if (!deviceWasInteractive) screenOffAtMs = System.currentTimeMillis()
        screenStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        deviceWasInteractive = false
                        TunnelManager.setScreenOn(false)
                        screenOffAtMs = System.currentTimeMillis()
                        wakeRecoveryJob?.cancel()
                        wakeRecoveryJob = null
                        wakeGraceUntilMs = 0L
                        TunnelManager.addNetworkLog("[СОН] Экран выключен. Не перезапускаем VPN из-за фоновых событий сети.")
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        deviceWasInteractive = true
                        TunnelManager.setScreenOn(true)
                        val now = System.currentTimeMillis()
                        val screenOffDurationMs = if (screenOffAtMs > 0L) now - screenOffAtMs else 0L
                        screenOffAtMs = 0L
                        scheduleWakeRecovery(screenOffDurationMs)
                    }
                }
            }
        }
        registerReceiver(screenStateReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
    }

    /**
     * После пробуждения потоки сами проверяют себя (go_client/liveness.go):
     * при включении экрана каждый сразу шлёт keepalive, мёртвые снимаются
     * за несколько секунд и переподнимаются, живые остаются. Поэтому здесь
     * только страховка: если через 25 с не ожило ничего — перезапускаем
     * транспорт. Раньше Raw после минуты сна перезапускался всегда, а это
     * ~6 с без связи и пачка запросов кредов к VK на каждое включение экрана.
     */
    private fun scheduleWakeRecovery(screenOffDurationMs: Long) {
        wakeRecoveryJob?.cancel()
        wakeGraceUntilMs = System.currentTimeMillis() + 30_000L
        wakeRecoveryJob = TunnelManager.scope.launch {
            if (!TunnelManager.running.value || isTunnelPaused) return@launch
            TunnelManager.addNetworkLog(
                "[СОН] Устройство проснулось (экран был выключен ${screenOffDurationMs / 1000} с); потоки проверяют себя сами."
            )
            delay(25_000)
            if (!deviceWasInteractive || !TunnelManager.running.value || isTunnelPaused || !hasValidatedUnderlyingNetwork()) return@launch
            if (TunnelManager.hasRecentTransportActivity(45_000L)) {
                TunnelManager.addNetworkLog("[СОН] Туннель работает после пробуждения.")
                return@launch
            }
            val now = System.currentTimeMillis()
            if (now - lastNetworkRecoveryAttemptMs < 120_000L) return@launch
            lastNetworkRecoveryAttemptMs = now
            updateNotification("Восстановление после сна...")
            TunnelManager.addNetworkLog("[СОН] Туннель не ожил после пробуждения. Перезапускаем транспорт.")
            TunnelManager.restartTransport("пробуждение после сна", force = true)
        }
    }

    private fun sanitizeCaptchaMode(mode: String?): String {
        return when (mode?.lowercase()) {
            "auto" -> "auto"
            "rjs" -> "rjs"
            "wv" -> "wv"
            else -> "auto"
        }
    }


    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "wdtt:tunnel_cpu"
        ).apply { 
            setReferenceCounted(false)
            acquire() 
        }
    }

    private fun ensureRawVpnServiceBound() {
        if (rawVpnServiceBound || !keepRawVpnServiceBound) return
        val intent = Intent(this, RawTunVpnService::class.java).apply {
            action = android.net.VpnService.SERVICE_INTERFACE
        }
        rawVpnServiceBound = runCatching {
            bindService(intent, rawVpnServiceConnection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        }.onFailure {
            Log.w("TunnelService", "Не удалось привязать RawTunVpnService", it)
            TunnelManager.addNetworkLog("[RAW] Не удалось закрепить VPN-службу: ${it.message}")
        }.getOrDefault(false)
    }

    private fun releaseRawVpnServiceBinding() {
        keepRawVpnServiceBound = false
        if (!rawVpnServiceBound) return
        runCatching { unbindService(rawVpnServiceConnection) }
        rawVpnServiceBound = false
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        
        // Используем WIFI_MODE_FULL_LOW_LATENCY для Android 10+, 
        // это предотвращает отключение радиомодуля при выключенном экране
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        
        wifiLock = wm.createWifiLock(mode, "wdtt:wifi_perf").apply { 
            setReferenceCounted(false)
            acquire() 
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        wakeLock = null
    }

    private fun releaseWifiLock() {
        if (wifiLock?.isHeld == true) {
            wifiLock?.release()
        }
        wifiLock = null
    }

    private fun startStatsUpdater() {
        updateJob?.cancel()
        updateJob = TunnelManager.scope.launch(Dispatchers.Main) {
            // Сторож следит за пропажей уже поднятого VPN-интерфейса, а не за его
            // отсутствием во время подключения (капча, VK-креды и т.д.).
            val wireGuard by lazy { WireGuardHelper(applicationContext) }
            var wasEverUp = false
            var lastInternetProbeAt = -10_000L
            var internetProbe: Job? = null
            delay(1000)

            val reconnectObserver = launch {
                TunnelManager.isReconnecting.collectLatest { reconnecting ->
                    if (reconnecting && TunnelManager.running.value && !isTunnelPaused) {
                        updateNotification("Переподключение...")
                    }
                }
            }

            try {
                while (isActive) {
                    if (!TunnelManager.running.value && !isTunnelPaused) {
                        if (TunnelManager.isReconnecting.value || TunnelManager.transportRestartInProgress) {
                            delay(2000)
                            continue
                        }
                        // Старт ещё идёт (вход по аккаунту VK, DNS, капча…) — FGS нельзя убивать,
                        // иначе Android снимает уведомление и усыпляет приложение.
                        if (TunnelManager.isConnecting.value) {
                            val connectingText = TunnelManager.stats.value.trim().ifEmpty { "Подключение..." }
                            updateNotification(connectingText)
                            delay(2000)
                            continue
                        }
                        // Туннель полностью остановлен (не на паузе) — убиваем сервис
                        stopSelf()
                        break
                    }
                    if (TunnelManager.running.value && !isTunnelPaused && !TunnelManager.isSocksModeActive()) {
                        // RawTunVpnService reports revoke/loss directly. Its fd is not
                        // registered with GoBackend, so querying that backend always says DOWN.
                        if (TunnelManager.isRawTunModeActive()) {
                            wasEverUp = false
                        } else {
                            BypassRoutes.requestRefresh()
                            when (wireGuard.watchdogState()) {
                                WireGuardHelper.WatchdogState.UP -> wasEverUp = true
                                WireGuardHelper.WatchdogState.DISABLED_BY_EMPTY_WHITELIST -> Unit
                                WireGuardHelper.WatchdogState.DOWN -> {
                                    if (wasEverUp) {
                                        val now = System.currentTimeMillis()
                                        if (now - lastVpnReconnectAttemptMs >= 15_000) {
                                            lastVpnReconnectAttemptMs = now
                                            Log.w(
                                                "TunnelService",
                                                "VPN-интерфейс пропал — пробуем переподключение"
                                            )
                                            updateNotification("Переподключение VPN...")
                                            TunnelManager.reconnectAll("пропал VPN-интерфейс")
                                            wasEverUp = false
                                        }
                                    }
                                }
                            }
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (TunnelManager.detailedStatsVisible && deviceWasInteractive &&
                            internetProbe?.isActive != true && now - lastInternetProbeAt >= 10_000L
                        ) {
                            lastInternetProbeAt = now
                            internetProbe = launch {
                                val session = TunnelManager.connectedSinceMs.value
                                val measured = measureInternetRtt()
                                if (TunnelManager.detailedStatsVisible && deviceWasInteractive && !isTunnelPaused &&
                                    TunnelManager.running.value && TunnelManager.connectedSinceMs.value == session
                                ) {
                                    TunnelManager.liveStats.update { it.copy(internetRttMs = measured) }
                                }
                            }
                        }
                    }
                    if (!isTunnelPaused && !TunnelManager.isReconnecting.value) {
                        updateNotification(buildTunnelNotificationText())
                    }
                    delay(2000)
                }
            } finally {
                internetProbe?.cancel()
                reconnectObserver.cancel()
            }
        }
    }

    private fun buildTunnelNotificationText(): String {
        val socks = TunnelManager.activeSocksListenAddress()
        if (socks != null) {
            val statsText = TunnelManager.stats.value.trim()
            return when {
                statsText.isEmpty() || statsText == "Ожидание данных..." || statsText.startsWith("SOCKS") ->
                    "SOCKS $socks"
                else -> "$statsText · $socks"
            }
        }
        val statsText = TunnelManager.stats.value.trim()
        return when {
            statsText.isEmpty() -> "Туннель активен"
            statsText == "Ожидание данных..." -> "Туннель активен"
            else -> statsText
        }
    }

    private suspend fun measureInternetRtt(): Double = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("1.1.1.1", 443), 2_500)
            }
            (System.nanoTime() - started) / 1_000_000.0
        }.getOrDefault(0.0)
    }

    private fun createNotificationChannel() {
        NotificationHelper.ensureTunnelChannel(this)
    }

    private fun rotateNotificationSession() {
        notificationSessionToken = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
        lastNotificationKey = null
    }

    private fun ensureNotificationSession() {
        if (notificationSessionToken == 0L) rotateNotificationSession()
    }

    private fun clearNotificationSession() {
        notificationSessionToken = 0L
        lastNotificationKey = null
    }

    private fun isCurrentNotificationAction(intent: Intent): Boolean {
        if (!intent.hasExtra(EXTRA_NOTIFICATION_SESSION)) return true
        val received = intent.getLongExtra(EXTRA_NOTIFICATION_SESSION, 0L)
        return received != 0L && received == notificationSessionToken
    }

    private fun titleForNotification(phase: VpnNotificationPhase): String = when (phase) {
        VpnNotificationPhase.PREPARING -> getString(R.string.notification_title_preparing)
        VpnNotificationPhase.CONNECTING -> getString(R.string.notification_title_connecting)
        VpnNotificationPhase.CONNECTED -> getString(R.string.notification_title_connected)
        VpnNotificationPhase.RESTORING -> getString(R.string.notification_title_restoring)
        VpnNotificationPhase.DISCONNECTING -> getString(R.string.notification_title_disconnecting)
        VpnNotificationPhase.ERROR -> getString(R.string.notification_title_error)
    }

    private fun createNotification(
        text: String,
        actionName: String? = null,
        actionTitle: String? = null,
        phaseOverride: VpnNotificationPhase? = null,
    ): Notification {
        val isDeployment = actionName == "DEPLOY_CANCEL"
        val phase = phaseOverride ?: VpnNotificationContent.phaseFor(
            statusText = text,
            running = TunnelManager.running.value,
            connecting = TunnelManager.isConnecting.value,
            reconnecting = TunnelManager.isReconnecting.value,
        )
        val profileName = if (isDeployment) {
            ""
        } else {
            VpnNotificationContent.cleanProfileName(cardRuntime.profileName)
        }
        val contentText = when {
            isDeployment -> ""
            phase == VpnNotificationPhase.ERROR -> VpnNotificationContent.cleanProfileName(text)
            else -> profileName
        }
        val live = TunnelManager.liveStats.value
        val showTimer = !isDeployment &&
            phase in setOf(VpnNotificationPhase.CONNECTED, VpnNotificationPhase.RESTORING) &&
            TunnelManager.connectedSinceMs.value > 0L
        val sessionStart = if (showTimer) {
            VpnNotificationContent.wallClockStartMs(TunnelManager.connectedSinceMs.value)
        } else {
            0L
        }

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_CURRENT_CONNECTION
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val resolvedActionName = actionName ?: when (phase) {
            VpnNotificationPhase.PREPARING,
            VpnNotificationPhase.CONNECTING,
            VpnNotificationPhase.CONNECTED,
            VpnNotificationPhase.RESTORING -> "STOP"
            VpnNotificationPhase.DISCONNECTING,
            VpnNotificationPhase.ERROR -> null
        }
        val resolvedActionTitle = actionTitle ?: when {
            resolvedActionName == "DEPLOY_CANCEL" -> getString(R.string.notification_action_deploy_cancel)
            phase == VpnNotificationPhase.PREPARING || phase == VpnNotificationPhase.CONNECTING ->
                getString(R.string.notification_action_cancel)
            else -> getString(R.string.notification_action_disconnect)
        }
        val actionPendingIntent = resolvedActionName?.let { name ->
            ensureNotificationSession()
            val token = notificationSessionToken
            val requestCode = ((token xor (token ushr 32)).toInt() and 0x7fffffff)
                .coerceAtLeast(1)
            PendingIntent.getService(
                this,
                requestCode,
                Intent(this, TunnelService::class.java).apply {
                    action = name
                    putExtra(EXTRA_NOTIFICATION_SESSION, token)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        val expandedParts = if (!isDeployment &&
            phase in setOf(VpnNotificationPhase.CONNECTED, VpnNotificationPhase.RESTORING)
        ) {
            buildList {
                if (profileName.isNotBlank()) add(profileName)
                if (VpnNotificationContent.hasTraffic(live)) {
                    add(
                        getString(
                            R.string.notification_stats,
                            VpnNotificationContent.formatBytes(live.rxBytes),
                            VpnNotificationContent.formatBytes(live.txBytes),
                        )
                    )
                }
            }
        } else {
            emptyList()
        }

        val builder = NotificationCompat.Builder(this, TUNNEL_NOTIFICATION_CHANNEL_ID)
            .setContentTitle(if (isDeployment) text else titleForNotification(phase))
            .setSmallIcon(R.drawable.ic_stat_connected)
            .setOngoing(true)
            .setLocalOnly(true)
            .setContentIntent(openIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFAULT)
            // Preserve the existing lock-screen privacy policy and channel behavior.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(showTimer)
            .setUsesChronometer(showTimer)
            .setWhen(sessionStart)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        // The standard template owns text metrics, line height, icon placement,
        // radii and padding. No RemoteViews/custom background is supplied.
        if (contentText.isNotBlank()) {
            builder.setContentText(contentText)
        }
        if (actionPendingIntent != null) {
            builder.addAction(R.drawable.ic_stop, resolvedActionTitle, actionPendingIntent)
        }
        if (expandedParts.isNotEmpty()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(expandedParts.joinToString("\n")))
        }
        return builder.build()
    }

    private fun notificationKey(text: String, phaseOverride: VpnNotificationPhase?): String {
        val phase = phaseOverride ?: VpnNotificationContent.phaseFor(
            statusText = text,
            running = TunnelManager.running.value,
            connecting = TunnelManager.isConnecting.value,
            reconnecting = TunnelManager.isReconnecting.value,
        )
        val profile = VpnNotificationContent.cleanProfileName(cardRuntime.profileName)
        val live = TunnelManager.liveStats.value
        return listOf(
            text,
            phase.name,
            profile,
            TunnelManager.connectedSinceMs.value,
            live.rxBytes,
            live.txBytes,
            notificationSessionToken,
        ).joinToString("|")
    }

    private fun startPersistentForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(TUNNEL_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(TUNNEL_NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(
        text: String,
        phaseOverride: VpnNotificationPhase? = null,
    ) {
        ensureNotificationSession()
        val key = notificationKey(text, phaseOverride)
        if (lastNotificationKey == key) return
        lastNotificationKey = key
        val notification = createNotification(text, phaseOverride = phaseOverride)
        // Update the same foreground ID; SystemUI's chronometer keeps ticking
        // without an Android-side rebuild every second.
        startPersistentForeground(notification)
        TunnelWidgetProvider.updateWidgetState(applicationContext, TunnelManager.running.value, text)
        QuickToggleTileService.requestTileUpdate(applicationContext)
        AppShortcuts.refreshAsync(applicationContext)
    }

    /*
     * The old implementation used to build a custom RemoteViews card here.
     * It intentionally remains absent: Samsung SystemUI clipped its second
     * line because DecoratedCustomViewStyle measured the fixed-height card as
     * a single-row notification.
     */
    /*
    private fun createNotificationLegacy(...) = ...
    */

    override fun onDestroy() {
        networkRecoveryJob?.cancel()
        wakeRecoveryJob?.cancel()
        cardObserverJob?.cancel()
        screenStateReceiver?.let { unregisterReceiver(it) }
        networkCallback?.let {
            connectivityManager?.unregisterNetworkCallback(it)
        }
        stopTunnel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
