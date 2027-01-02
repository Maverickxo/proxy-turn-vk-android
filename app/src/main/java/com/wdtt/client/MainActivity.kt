package com.wdtt.client

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.launch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.platform.LocalContext
import com.wdtt.client.ui.AppUpdateDialog
import com.wdtt.client.ui.ProfilesTab
import com.wdtt.client.ui.LogsTab
import com.wdtt.client.ui.ServersTab
import com.wdtt.client.ui.DeployScreen
import com.wdtt.client.ui.ExceptionsTab
import com.wdtt.client.ui.ShadowLinkHome
import com.wdtt.client.ui.ShadowLinkSettingsMenu
import com.wdtt.client.ui.ShadowLinkColors
import com.wdtt.client.ui.ShadowLinkDetailFrame
import com.wdtt.client.ui.ShadowLinkConnections
import com.wdtt.client.ui.ShadowAccountScreen
import com.wdtt.client.ui.ShadowSpeedScreen
import com.wdtt.client.ui.ShadowDiagnosticsScreen
import com.wdtt.client.ui.ShadowStatsScreen
import com.wdtt.client.ui.ShadowNetworkActivityScreen
import com.wdtt.client.ui.ShadowVisualizationScreen
import com.wdtt.client.ui.ShadowCardScreen
import com.wdtt.client.ui.ShadowVpnParametersScreen
import com.wdtt.client.ui.ShadowDataScreen
import com.wdtt.client.ui.ShadowAdvancedScreen
import com.wdtt.client.ui.ShadowAboutScreen
import com.wdtt.client.ui.ShadowBackgroundScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.draw.drawWithContent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private var profileSyncJob: kotlinx.coroutines.Job? = null

    private val batteryLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Диалог оптимизации батареи закрыт — VPN-разрешение запрашиваем только при подключении.
    }

    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        checkAndRequestBattery()
    }

    /**
     * VPN consent живёт на Activity, а не во вкладке Settings:
     * иначе при auto-switch на «Логи» launcher снимается и после «Разрешить» старт зависает.
     */
    @Volatile
    private var pendingAfterVpnGranted: (() -> Unit)? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val cont = pendingAfterVpnGranted
        pendingAfterVpnGranted = null
        if (cont == null) return@registerForActivityResult
        if (android.net.VpnService.prepare(this) == null) {
            cont()
        } else {
            TunnelManager.cancelConnectingIfNeeded()
            Toast.makeText(this, "VPN-разрешение не выдано", Toast.LENGTH_SHORT).show()
        }
    }

    private var preparingProfile: kotlinx.coroutines.Job? = null

    /** Both the home button and profile detail use this foreground-only flow.
     * Reconnects, notification actions and service restarts never open VK. */
    internal fun connectSelectedProfile(request: ConnectionProfile) {
        if (preparingProfile?.isActive == true || pendingAfterVpnGranted != null) return
        val profiles = ProfilesStore(applicationContext)
        val settings = SettingsStore(applicationContext)
        suspend fun stillSelected(): Boolean = settings.currentProfileId.first() == request.id &&
            request.matchesConnectionRequest(profiles.getProfileOnce(request.id))
        fun changed() = Toast.makeText(this, "Подключение изменилось. Повторите попытку.", Toast.LENGTH_LONG).show()
        preparingProfile = lifecycleScope.launch {
            if (!stillSelected()) return@launch changed()
            try {
                ProfileSyncCoordinator.activateSelected(applicationContext, profiles, request)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(this@MainActivity, "Не удалось подготовить профиль. Повторите попытку.", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!stillSelected()) return@launch changed()
            if (request.needsFirstVKLogin(VkSelectedCredential.hasStored(applicationContext))) {
                try {
                    ProfileSyncCoordinator.withSessionEditing(this@MainActivity, request.id) {
                        if (!stillSelected()) return@withSessionEditing
                        if (!VkSelectedCredential.hasStored(applicationContext)) {
                            VkAuthWebViewManager.loginOnly(this@MainActivity).getOrThrow()
                            check(VkAuthWebViewManager.hasVkAuthorization())
                        }
                    }
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    Toast.makeText(this@MainActivity, "Время входа в VK истекло.", Toast.LENGTH_LONG).show()
                    return@launch
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Вход в VK не завершён. VPN не запущен.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (!stillSelected()) return@launch changed()
            }
            prepareVpnThen {
                lifecycleScope.launch {
                    if (stillSelected()) TunnelControl.startFromSavedSettings(applicationContext, request.id) else changed()
                }
            }
        }
    }

    fun prepareVpnThen(onGranted: () -> Unit) {
        val vpnIntent = android.net.VpnService.prepare(this)
        if (vpnIntent != null) {
            pendingAfterVpnGranted = onGranted
            vpnPermissionLauncher.launch(vpnIntent)
        } else {
            onGranted()
        }
    }

    companion object {
        const val ACTION_OPEN_CURRENT_CONNECTION = "net.shadowlink.client.OPEN_CURRENT_CONNECTION"
        var activeActivities = 0
        var isForeground: Boolean
            get() = activeActivities > 0
            set(value) {}

        // Статическая ссылка на текущую Activity
        var currentActivity: MainActivity? = null

        // URI файла .qwdtt, ожидающего импорта
        val pendingFileUri = mutableStateOf<Uri?>(null)

        // Notification body clicks always return to the current VPN screen,
        // even when the singleTask activity was sitting on another tab.
        val openCurrentConnectionRequest = mutableStateOf(0L)

    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_OPEN_CURRENT_CONNECTION -> {
                openCurrentConnectionRequest.value = System.currentTimeMillis()
            }
            AppShortcuts.ACTION_START_TUNNEL -> startTunnelFromShortcut()
            AppShortcuts.ACTION_STOP_TUNNEL -> TunnelControl.stop(applicationContext)
            AppShortcuts.ACTION_START_TRAFFIC_CAPTURE -> TunnelManager.requestTrafficCapture("start")
            Intent.ACTION_VIEW -> {
                val uri = intent.data
                if (uri != null) {
                    pendingFileUri.value = uri
                }
            }
        }
    }

    private fun startTunnelFromShortcut() {
        if (TunnelManager.running.value || TunnelManager.isConnecting.value) return
        prepareVpnThen { TunnelControl.startFromSavedSettings(applicationContext) }
    }

    private val uiVisible = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val displayReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            updateVisibility()
        }
    }

    private fun updateVisibility() {
        uiVisible.value = getSystemService(android.os.PowerManager::class.java).isInteractive &&
            !getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        if (!uiVisible.value) {
            TunnelManager.setUiDemand(false, false)
            profileSyncJob?.cancel()
        } else if (profileSyncJob?.isActive != true) {
            startProfileSync()
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(displayReceiver, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        updateVisibility()
        activeActivities++
        currentActivity = this
        ManlCaptchaWebViewManager.checkAndShowPendingCaptcha(this)
        VkAuthWebViewManager.checkAndShowPendingAuth(this)
    }

    private fun startProfileSync() {
        profileSyncJob = lifecycleScope.launch {
            var failureDelayMs: Long? = null
            while (isActive) {
                val succeeded = runCatching {
                    ProfileSyncCoordinator.synchronizeActive(applicationContext)
                }.isSuccess
                val delayMs = ProfileSyncScheduler.nextDelayMs(
                    previousFailureDelayMs = failureDelayMs,
                    succeeded = succeeded,
                    jitterMs = if (succeeded) 0L else ProfileSyncScheduler.jitter(),
                )
                failureDelayMs = if (succeeded) null else delayMs.coerceAtMost(ProfileSyncScheduler.MAX_DELAY_MS)
                delay(delayMs)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateVisibility()
        // Continue automatically after the user grants "install unknown apps".
        UpdateInstaller.resumePendingInstall(this)
    }

    override fun onStop() {
        unregisterReceiver(displayReceiver)
        uiVisible.value = false
        if (currentActivity === this) TunnelManager.setUiDemand(false, false)
        ProfileSyncCoordinator.captureOnBackground(applicationContext)
        profileSyncJob?.cancel()
        profileSyncJob = null
        super.onStop()
        activeActivities--
        if (currentActivity == this) {
            currentActivity = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableShadowLinkEdgeToEdge()

        // Do not ask for notifications or battery exemptions on first launch.
        // Android permissions are requested from the connection/settings flow,
        // where the user has enough context for the system dialog.
        NotificationHelper.ensureTunnelChannel(this)

        // A recreation retains the original launch intent even after the
        // user dismissed the import. Only a fresh delivery may open it again.
        if (savedInstanceState == null) handleIncomingIntent(intent)

        setContent {
            val settingsStore = remember { SettingsStore(this) }
            WDTTTheme {
                CompositionLocalProvider(LocalUiVisibility provides uiVisible) {
                    MainScreen(settingsStore)
                    ProfileSyncConflictDialog()
                }
            }
        }
    }

    private fun checkAndRequestNotifications() {
        NotificationHelper.ensureTunnelChannel(this)
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                checkAndRequestBattery()
            }
        } else {
            checkAndRequestBattery()
        }
    }

    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            checkAndRequestBattery()
        }
    }

    fun isBatteryOptimizationDisabled(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    fun requestBatteryOptimizationExemption() {
        checkAndRequestBattery()
    }

    fun openBatteryOptimizationSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.recoverCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            })
        }
    }

    fun openNotificationSettings() {
        NotificationHelper.openAppNotificationSettings(this)
    }

    private fun checkAndRequestBattery() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                batteryLauncher.launch(intent)
            } catch (_: Exception) {
                // Не удалось показать диалог — пропускаем.
            }
        }
    }
}

@Composable
private fun ProfileSyncConflictDialog() {
    val context = LocalContext.current
    val conflicts by ProfileSyncCoordinator.conflicts.collectAsStateWithLifecycle()
    val conflict = conflicts.values.firstOrNull() ?: return
    val roomsOnly = conflict.localRoomCount != null
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (roomsOnly) "Выберите личные хеши" else "Изменения на двух устройствах") },
        text = {
            if (roomsOnly) {
                Text("«${conflict.profileName}». На этом устройстве хешей — ${conflict.localRoomCount}, на связанном — ${conflict.remoteRoomCount}. Выбранный набор станет общим. Звонок WorkSpace сохранится.")
            } else Text("Профиль «${conflict.profileName}» изменён на двух устройствах. Выберите данные, которые нужно сохранить для связанных устройств.")
        },
        confirmButton = {
            TextButton(onClick = {
                ProfileSyncCoordinator.resolveConflict(context, conflict.profileID, useLocal = true)
            }) { Text(if (roomsOnly) "Хеши этого устройства" else "Использовать данные этого устройства") }
        },
        dismissButton = {
            TextButton(onClick = {
                ProfileSyncCoordinator.resolveConflict(context, conflict.profileID, useLocal = false)
            }) { Text(if (roomsOnly) "Хеши другого устройства" else "Получить с другого устройства") }
        },
    )
}

// ═══ Навигация ═══

private data class NavItem(
    val id: Int,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

private val navItems = listOf(
    NavItem(0, "Главная", Icons.Filled.Security, Icons.Outlined.Security),
    NavItem(1, "Подключения", Icons.Filled.Link, Icons.Outlined.Link),
    NavItem(2, "Мои VPS", Icons.Filled.Storage, Icons.Outlined.Storage),
    NavItem(3, "Настройки", Icons.Filled.Settings, Icons.Outlined.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(settingsStore: SettingsStore) {
    val unreadErrors by TunnelManager.unreadErrorCount.collectAsStateWithLifecycle()
    val tunnelRunning by TunnelManager.running.collectAsStateWithLifecycle()
    val openAppSettingsRequest by TunnelManager.openAppSettingsRequest.collectAsStateWithLifecycle()
    val openCurrentConnectionRequest = MainActivity.openCurrentConnectionRequest.value
    val view = LocalView.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var settingsPage by rememberSaveable { mutableIntStateOf(0) }
    val detailedStats = selectedTab == 3 && settingsPage == 8
    val cardStats by settingsStore.vpnCardStats.collectAsStateWithLifecycle(initialValue = true)
    val routeAnimation by settingsStore.darkMatterRoutes.collectAsStateWithLifecycle(initialValue = true)
    val liveStats = detailedStats || (selectedTab == 0 && (cardStats || routeAnimation))
    VisibleEffect(liveStats, detailedStats) {
        TunnelManager.setUiDemand(liveStats, detailedStats)
    }
    var invitationToOpen by rememberSaveable { mutableStateOf<String?>(null) }
    var connectionsManager by rememberSaveable { mutableStateOf(false) }
    var showNewVpsWizard by rememberSaveable { mutableStateOf(false) }
    var requestCreateProfile by remember { mutableStateOf(false) }
    var dragTargetIndex by remember { mutableIntStateOf(-1) }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    val updateCheckIntervalHours by settingsStore.updateCheckIntervalHours.collectAsStateWithLifecycle(
        initialValue = DEFAULT_UPDATE_CHECK_INTERVAL_HOURS
    )
    val includeBetaUpdates by settingsStore.includeBetaUpdates.collectAsStateWithLifecycle(initialValue = false)
    val autoSwitchToLogs by settingsStore.autoSwitchToLogs.collectAsStateWithLifecycle(initialValue = true)
    val dockAccentMode by settingsStore.dockAccentMode.collectAsStateWithLifecycle(initialValue = "ice")
    val darkMatterColor by settingsStore.darkMatterColor.collectAsStateWithLifecycle(initialValue = "iceBlue")
    var pendingSwitchToLogs by remember { mutableStateOf(false) }
    val serversStore = remember { ServersStore(context) }
    val managedServers by serversStore.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    // Only the private VPS setup library grants owner/admin UI. Imported
    // connection profiles live in ProfilesStore and must never expose it.
    val managedVpsAccess = remember(managedServers) {
        ManagedVpsAccess.fromServerIds(managedServers.map { it.id })
    }
    val hasManagedVps = managedVpsAccess.hasAdminFeatures

    // Preserve genuine owner setups from pre-multiserver builds. This is the
    // only automatic migration into the private VPS library; profile imports
    // and ordinary app backups never write to it.
    LaunchedEffect(serversStore) {
        serversStore.migrateLegacyServerIfNeeded()
    }
    val activeNavItems = remember(hasManagedVps) {
        if (hasManagedVps) navItems else navItems.filterNot { it.id == 2 }
    }
    var pendingRelease by remember { mutableStateOf<AppReleaseInfo?>(null) }
    val currentVersion = remember { "v${BuildConfig.VERSION_NAME.removePrefix("v")}" }
    val safeBottomInset = with(density) { WindowInsets.safeDrawing.getBottom(density).toDp() }
    val navOverlayReserve = safeBottomInset + 96.dp

    LaunchedEffect(selectedTab) {
        if (selectedTab == 3 && settingsPage == 4) TunnelManager.clearUnreadErrors()
    }

    LaunchedEffect(pendingSwitchToLogs, autoSwitchToLogs) {
        if (pendingSwitchToLogs && autoSwitchToLogs) {
            pendingSwitchToLogs = false
            settingsPage = 4
            selectedTab = 3
        }
    }

    LaunchedEffect(activeNavItems, selectedTab, settingsPage, hasManagedVps) {
        if (!hasManagedVps && settingsPage == 2) settingsPage = 0
        if (activeNavItems.none { it.id == selectedTab }) {
            selectedTab = if (selectedTab == 2) 1 else activeNavItems.firstOrNull()?.id ?: 0
        }
    }

    LaunchedEffect(openAppSettingsRequest) {
        if (openAppSettingsRequest > 0L) {
            selectedTab = 0
        }
    }

    LaunchedEffect(openCurrentConnectionRequest) {
        if (openCurrentConnectionRequest > 0L) {
            selectedTab = 0
            settingsPage = 0
            connectionsManager = false
        }
    }

    val pendingFileUri = MainActivity.pendingFileUri.value
    LaunchedEffect(pendingFileUri) {
        if (pendingFileUri != null) {
            requestCreateProfile = true
            connectionsManager = true
            selectedTab = 1
        }
    }

    // Тихое автообновление подписок при открытии (не во время туннеля).
    LaunchedEffect(Unit) {
        val intervalHours = settingsStore.subscriptionAutoRefreshHours.first()
        if (intervalHours == SettingsStore.SUB_AUTO_REFRESH_NEVER) return@LaunchedEffect
        if (TunnelManager.running.value) return@LaunchedEffect

        val profilesStore = ProfilesStore(context)
        val result = runCatching {
            profilesStore.autoRefreshSubscriptionsIfDue(intervalHours)
        }.getOrElse {
            Log.w("WDTT", "Subscription auto-refresh failed: ${it.message}")
            null
        } ?: return@LaunchedEffect

        if (result.refreshedOk == 0 && result.failed == 0) return@LaunchedEffect

        Log.i(
            "WDTT",
            "Subscription auto-refresh: ok=${result.refreshedOk} fail=${result.failed} skipped=${result.skippedFresh}"
        )
        when {
            result.failed > 0 && result.refreshedOk == 0 -> {
                Toast.makeText(
                    context,
                    if (result.failed == 1) SubscriptionImport.UNAVAILABLE
                    else "Не удалось обновить подписки. Повторите попытку позже или обратитесь к администратору.",
                    Toast.LENGTH_LONG
                ).show()
            }
            result.failed > 0 -> {
                Toast.makeText(
                    context,
                    "Подписки: обновлено ${result.refreshedOk}, ошибок ${result.failed}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            result.refreshedOk > 0 -> {
                Toast.makeText(
                    context,
                    "Подписки обновлены (${result.refreshedOk})",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    var startupChecked by remember { mutableStateOf(false) }
    VisibleEffect(updateCheckIntervalHours, includeBetaUpdates) {
        if (updateCheckIntervalHours == UPDATE_CHECK_NEVER) return@VisibleEffect

        val intervalMillis = updateIntervalHoursToMillis(updateCheckIntervalHours)
            ?: updateIntervalHoursToMillis(DEFAULT_UPDATE_CHECK_INTERVAL_HOURS)
            ?: 12L * 60L * 60L * 1000L

        suspend fun runUpdateCheck(reason: String) {
            val checkedAt = System.currentTimeMillis()
            val includeBeta = settingsStore.includeBetaUpdates.first()
            val release = fetchLatestReleaseInfo(currentVersion, includeBeta)
            settingsStore.saveUpdateState(
                lastCheckAt = checkedAt,
                latestVersion = release?.versionTag ?: "",
                error = if (release == null) "Не удалось проверить" else ""
            )

            if (release == null) {
                Log.w("WDTT", "[WARN] Update check: no release info, local=$currentVersion reason=$reason")
                return
            }

            val hasUpdate = isNewerVersion(currentVersion, release.versionTag, includeBeta)
            val postponeVer = settingsStore.updatePostponeVersion.first()
            val postponeUntil = settingsStore.updatePostponeUntil.first()
            val isPostponed = postponeVer == release.versionTag && checkedAt < postponeUntil
            Log.i(
                "WDTT",
                "Update check: local=$currentVersion remote=${release.versionTag} newer=$hasUpdate postponed=$isPostponed reason=$reason"
            )

            if (hasUpdate && !isPostponed) {
                pendingRelease = release
            }
        }

        if (!startupChecked) {
            runUpdateCheck("startup")
            startupChecked = true
        }

        while (isActive) {
            val now = System.currentTimeMillis()
            val lastCheck = settingsStore.updateLastCheckAt.first()
            val nextCheckAt = lastCheck + intervalMillis
            val waitMs = (nextCheckAt - now).coerceAtLeast(1_000L)
            delay(waitMs)
            if (isActive) {
                runUpdateCheck("periodic")
            }
        }
    }

    BackHandler(enabled = selectedTab == 3 && settingsPage != 0) {
        settingsPage = 0
    }
    BackHandler(enabled = selectedTab == 1 && connectionsManager) {
        connectionsManager = false
    }
    BackHandler(enabled = showNewVpsWizard) {
        showNewVpsWizard = false
    }

    val drawUi by LocalUiVisibility.current.collectAsState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithContent { if (drawUi) drawContent() }
            .background(if (selectedTab == 0) ShadowLinkColors.Base else MaterialTheme.colorScheme.background)
    ) {

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
            containerColor = Color.Transparent,
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .pointerInput(selectedTab, activeNavItems) {
                        var totalDrag = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                totalDrag = 0f
                                dragTargetIndex = -1
                                dragProgress = 0f
                            },
                            onDragCancel = {
                                dragTargetIndex = -1
                                dragProgress = 0f
                            },
                            onDragEnd = {
                                if (dragTargetIndex in activeNavItems.indices && dragProgress >= 0.5f) {
                                    selectedTab = activeNavItems[dragTargetIndex].id
                                    if (selectedTab == 3 && settingsPage == 4) TunnelManager.clearUnreadErrors()
                                }
                                dragTargetIndex = -1
                                dragProgress = 0f
                            }
                        ) { change, dragAmount ->
                            change.consume()
                            totalDrag += dragAmount
                            if (abs(totalDrag) < 12f) {
                                dragTargetIndex = -1
                                dragProgress = 0f
                                return@detectHorizontalDragGestures
                            }

                            val currentActiveIndex = activeNavItems.indexOfFirst { it.id == selectedTab }
                            val candidate = if (totalDrag < 0f) currentActiveIndex + 1 else currentActiveIndex - 1
                            if (candidate !in activeNavItems.indices) {
                                dragTargetIndex = -1
                                dragProgress = 0f
                                return@detectHorizontalDragGestures
                            }

                            dragTargetIndex = candidate
                            dragProgress = (abs(totalDrag) / 180f).coerceIn(0f, 1f)
                        }
                    }
            ) {
                androidx.compose.animation.Crossfade(
                    targetState = selectedTab,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = navOverlayReserve),
                    label = "tab_content"
                ) { tab ->
                    when (tab) {
                        0 -> ShadowLinkHome(
                            settingsStore = settingsStore,
                            onConnect = { profile -> (context as? MainActivity)?.connectSelectedProfile(profile) },
                            onDisconnect = { TunnelControl.stop(context) },
                            onOpenConnections = {
                                requestCreateProfile = true
                                connectionsManager = true
                                selectedTab = 1
                            },
                            onChooseConnection = {
                                requestCreateProfile = false
                                connectionsManager = false
                                selectedTab = 1
                            },
                        )
                        1 -> if (connectionsManager) {
                            ShadowLinkDetailFrame("Управление подключениями", { connectionsManager = false }) {
                                ProfilesTab(
                                    onProfileApplied = { connectionsManager = false; selectedTab = 0 },
                                    importFileUri = MainActivity.pendingFileUri.value,
                                    onImportHandled = { MainActivity.pendingFileUri.value = null },
                                    requestCreateProfile = requestCreateProfile,
                                    onCreateProfileHandled = { requestCreateProfile = false },
                                    onCreateFlowFinished = { connectionsManager = false },
                                    onExistingInvitation = { id ->
                                        invitationToOpen = id
                                        connectionsManager = false
                                    },
                                    onCreateVps = {
                                        connectionsManager = false
                                        showNewVpsWizard = true
                                    },
                                )
                            }
                        } else {
                            ShadowLinkConnections(
                                settingsStore = settingsStore,
                                invitationToOpen = invitationToOpen,
                                onInvitationOpened = { invitationToOpen = null },
                                onAdd = { requestCreateProfile = true; connectionsManager = true },
                                onOpenVps = { if (hasManagedVps) selectedTab = 2 },
                                onProfileApplied = { selectedTab = 0 },
                            )
                        }
                        2 -> if (hasManagedVps) {
                            ServersTab(onAddServerRequested = { showNewVpsWizard = true })
                        } else {
                            // Defensive fallback for restored/deep navigation state.
                            // The effect above immediately returns the user to Connections.
                            Box(Modifier.fillMaxSize())
                        }
                        3 -> when (settingsPage) {
                            1 -> ShadowLinkDetailFrame("Параметры VPN", { settingsPage = 0 }) { ShadowVpnParametersScreen(settingsStore) }
                            3 -> ShadowLinkDetailFrame("Маршрутизация", { settingsPage = 0 }) {
                                ExceptionsTab(showTitle = false, onOpenNetworkActivity = { settingsPage = 14 })
                            }
                            4 -> ShadowLinkDetailFrame("Технический журнал", { settingsPage = 0 }) { LogsTab(showTitle = false) }
                            5 -> ShadowLinkDetailFrame("Аккаунты VK", { settingsPage = 0 }) { ShadowAccountScreen(settingsStore) }
                            6 -> ShadowLinkDetailFrame("Тест скорости", { settingsPage = 0 }) { ShadowSpeedScreen(settingsStore) }
                            7 -> ShadowLinkDetailFrame("Диагностика VPN", { settingsPage = 0 }) { ShadowDiagnosticsScreen() }
                            8 -> ShadowLinkDetailFrame("Статистика VPN", { settingsPage = 0 }) { ShadowStatsScreen() }
                            9 -> ShadowLinkDetailFrame("Визуализация VPN", { settingsPage = 0 }) { ShadowVisualizationScreen(settingsStore) }
                            10 -> ShadowLinkDetailFrame("Карточка VPN и уведомление", { settingsPage = 0 }) { ShadowCardScreen(settingsStore) }
                            11 -> ShadowLinkDetailFrame("Данные приложения", { settingsPage = 0 }) {
                                ShadowDataScreen(settingsStore) { settingsPage = 0; selectedTab = 1; connectionsManager = false }
                            }
                            12 -> ShadowAdvancedScreen(
                                    settingsStore,
                                    onBack = { settingsPage = 0 },
                                    onOpenDetailed = { settingsPage = 1 },
                                    onOpenLogs = { settingsPage = 4; TunnelManager.clearUnreadErrors() },
                                    onOpenBackground = { settingsPage = 15 },
                                )
                            13 -> ShadowLinkDetailFrame("О приложении и версиях", { settingsPage = 0 }) {
                                ShadowAboutScreen(settingsStore, onUpdateFound = { pendingRelease = it })
                            }
                            14 -> ShadowLinkDetailFrame("Сетевые обращения", { settingsPage = 0 }) { ShadowNetworkActivityScreen(settingsStore) }
                            15 -> ShadowBackgroundScreen { settingsPage = 0 }
                            else -> ShadowLinkSettingsMenu(
                                onOpenPage = { page ->
                                    settingsPage = page
                                    if (page == 4) TunnelManager.clearUnreadErrors()
                                },
                            )
                        }
                    }
                }

                ProxyNavigationBar(
                    navItems = activeNavItems,
                    selectedTab = selectedTab,
                    dragTargetIndex = dragTargetIndex,
                    dragProgress = dragProgress,
                    unreadErrors = unreadErrors,
                    tunnelRunning = tunnelRunning,
                    syncAccent = dockAccentMode == "sync",
                    darkMatterColor = darkMatterColor,
                    darkScene = selectedTab == 0,
                    onTabSelected = { visualIndex ->
                        val tabId = activeNavItems.getOrNull(visualIndex)?.id ?: return@ProxyNavigationBar
                        if (selectedTab != tabId) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            selectedTab = tabId
                            if (tabId == 3 && settingsPage == 4) TunnelManager.clearUnreadErrors()
                        }
                        dragTargetIndex = -1
                        dragProgress = 0f
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )

                if (showNewVpsWizard) {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        DeployScreen(
                            initialServerId = null,
                            onBack = { showNewVpsWizard = false },
                            onFinished = {
                                showNewVpsWizard = false
                                selectedTab = 2
                            },
                        )
                    }
                }
            }
        }

    }

    pendingRelease?.let { release ->
        AppUpdateDialog(
            release = release,
            onPostpone = {
                pendingRelease = null
                Toast.makeText(context, "Обновление отложено на 24 часа.", Toast.LENGTH_SHORT).show()
                scope.launch {
                    val now = System.currentTimeMillis()
                    settingsStore.saveUpdatePostpone(
                        version = release.versionTag,
                        until = now + 24L * 60L * 60L * 1000L
                    )
                }
            },
            onOpenRelease = {
                pendingRelease = null
                scope.launch {
                    openReleaseUrl(context, release.releaseUrl)
                }
            },
            onInstallStarted = { result ->
                pendingRelease = null
                val message = if (result == InstallRequestResult.PermissionRequested) {
                    "Разрешите установку — затем установщик откроется автоматически"
                } else {
                    "APK проверен. Подтвердите обновление в системном установщике"
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            },
        )
    }

}

@SuppressLint("UnusedBoxWithConstraintsScope")
@Composable
private fun ProxyNavigationBar(
    navItems: List<NavItem>,
    selectedTab: Int,
    dragTargetIndex: Int,
    dragProgress: Float,
    unreadErrors: Int,
    tunnelRunning: Boolean,
    syncAccent: Boolean,
    darkMatterColor: String,
    darkScene: Boolean,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedColor = if (syncAccent) {
        when (darkMatterColor) {
            "emerald" -> Color(0xFF62EFC6)
            "violet" -> Color(0xFFB290FF)
            "silver" -> Color(0xFFD7E4F5)
            else -> Color(0xFF82BEFF)
        }
    } else Color(0xFF82BEFF)
    val unselectedColor = if (darkScene) ShadowLinkColors.Secondary else MaterialTheme.colorScheme.onSurfaceVariant
    val dockBackground = if (darkScene) ShadowLinkColors.Base else MaterialTheme.colorScheme.background
    val dockLine = if (darkScene) Color(0xFF33495E) else MaterialTheme.colorScheme.outlineVariant
    val indicatorIndex = remember { Animatable(0f) }
    val selectedVisualIndex = navItems.indexOfFirst { it.id == selectedTab }.coerceAtLeast(0)
    val dragVisualIndex = indicatorIndex.value
    LaunchedEffect(selectedVisualIndex, navItems) {
        if (dragTargetIndex !in navItems.indices) {
            indicatorIndex.animateTo(
                targetValue = selectedVisualIndex.toFloat(),
                animationSpec = tween(
                    durationMillis = 240,
                    easing = CubicBezierEasing(0.2f, 0.9f, 0.24f, 1f)
                )
            )
        }
    }

    LaunchedEffect(selectedVisualIndex, dragTargetIndex, dragProgress, navItems) {
        if (dragTargetIndex in navItems.indices) {
            val target = selectedVisualIndex.toFloat() + (dragTargetIndex - selectedVisualIndex) * dragProgress
            indicatorIndex.snapTo(target)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(dockBackground.copy(alpha = .90f), dockBackground)
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(vertical = 4.dp)
    ) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val baseStyle = MaterialTheme.typography.labelSmall.copy(
            fontSize = 10.5.sp, letterSpacing = 0.1.sp, lineHeight = 1.33.em,
        )
        val (labelStyle, minimums) = remember(navItems, maxWidth, density, measurer, baseStyle) {
            // Reserve both weights so selection and swiping never move the tabs.
            fun widthsFor(style: TextStyle) = navItems.map { item ->
                val px = listOf(FontWeight.Normal, FontWeight.SemiBold).maxOf { weight ->
                    measurer.measure(item.label, style.copy(fontWeight = weight), softWrap = false).size.width
                }
                maxOf(48.dp, with(density) { px.toDp() } + 8.dp)
            }
            var style = baseStyle
            var widths = widthsFor(style)
            // Use the entire row before reducing the common label size.
            while (widths.sumOf { it.value.toDouble() } > maxWidth.value && style.fontSize > 4.sp) {
                val ratio = maxWidth.value / widths.sumOf { it.value.toDouble() }.toFloat()
                style = style.copy(fontSize = style.fontSize * ratio.coerceIn(.75f, .98f))
                widths = widthsFor(style)
            }
            style to widths
        }
        val spare = (maxWidth - minimums.reduce { a, b -> a + b }).coerceAtLeast(0.dp)
        val inset = minOf(18.dp, spare / 2)
        val equal = (maxWidth - inset * 2) / navItems.size
        val extra = (spare - inset * 2) / navItems.size
        val widths = if (minimums.all { it <= equal }) List(navItems.size) { equal }
            else minimums.map { it + extra }
        val centers = widths.runningFold(0.dp) { x, width -> x + width }
            .zip(widths) { x, width -> x + width / 2 }
        val selectedCenter = centers[selectedVisualIndex]
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = inset)) {
            Box(
                modifier = Modifier
                    .width(centers.last() - centers.first())
                    .offset(x = centers.first(), y = 5.dp)
                    .height(.65.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(dockLine, if (darkScene) Color(0xFF526B84) else MaterialTheme.colorScheme.outline, dockLine)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .width(54.dp)
                    .offset(x = selectedCenter - 27.dp, y = 4.5.dp)
                    .height(1.5.dp)
                    .background(
                        Brush.horizontalGradient(listOf(Color.Transparent, selectedColor, Color.Transparent)),
                        RoundedCornerShape(50),
                    )
            )
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .offset(x = selectedCenter - 2.5.dp, y = 3.dp)
                    .background(Color(0xFFE1F3FF), androidx.compose.foundation.shape.CircleShape)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 21.dp)
            ) {
                navItems.forEachIndexed { index, item ->
                    val emphasis = (1f - abs(index - dragVisualIndex)).coerceIn(0f, 1f)
                    val iconColor = lerp(unselectedColor, selectedColor, emphasis)

                    Column(
                        modifier = Modifier
                            .weight(widths[index].value)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onTabSelected(index) }
                            .padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = item.unselectedIcon,
                            contentDescription = item.label,
                            modifier = Modifier
                                .size(24.dp)
                                .then(if (item.id == 1) Modifier.rotate(-45f) else Modifier),
                            tint = iconColor
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = item.label,
                            style = labelStyle,
                            softWrap = false,
                            fontWeight = if (emphasis > 0.55f) FontWeight.SemiBold else FontWeight.Normal,
                            color = iconColor,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

private fun openReleaseUrl(context: Context, url: String) {
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
    }
}

private fun android16OrbShape(points: Int, innerRatio: Float): Shape = GenericShape { size, _ ->
    val centerX = size.width / 2f
    val centerY = size.height / 2f
    val outerRadius = min(size.width, size.height) / 2f
    val innerRadius = outerRadius * innerRatio

    for (i in 0 until points * 2) {
        val angle = (-PI / 2.0) + (i * PI / points)
        val radius = if (i % 2 == 0) outerRadius else innerRadius
        val x = centerX + (radius * cos(angle)).toFloat()
        val y = centerY + (radius * sin(angle)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private val Android16OrbLarge: Shape = android16OrbShape(points = 18, innerRatio = 0.90f)
private val Android16OrbMedium: Shape = android16OrbShape(points = 20, innerRatio = 0.92f)
private val Android16OrbSmall: Shape = android16OrbShape(points = 16, innerRatio = 0.88f)

@Composable
private fun AppBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.22f
    val baseBrush = remember(colors.background, colors.surface, colors.surfaceVariant) {
        Brush.verticalGradient(
            colors = if (isDark) {
                listOf(
                    lerp(colors.background, colors.surface, 0.18f),
                    colors.background,
                    lerp(colors.surfaceVariant, colors.background, 0.72f)
                )
            } else {
                listOf(
                    lerp(colors.background, colors.surface, 0.78f),
                    colors.background,
                    lerp(colors.surfaceVariant, colors.background, 0.30f)
                )
            }
        )
    }
    val topGlow = colors.primary.copy(alpha = if (isDark) 0.04f else 0.065f)
    val leftGlow = if (isDark) {
        colors.tertiary.copy(alpha = 0.03f)
    } else {
        lerp(colors.tertiary, colors.secondaryContainer, 0.74f).copy(alpha = 0.16f)
    }
    val bottomGlow = if (isDark) {
        colors.primary.copy(alpha = 0.028f)
    } else {
        lerp(colors.secondary, colors.primaryContainer, 0.70f).copy(alpha = 0.14f)
    }
    val lightOrbOutline = colors.outlineVariant.copy(alpha = 0.18f)
    val topOrbGlow = if (isDark) {
        topGlow
    } else {
        lerp(colors.primary, colors.primaryContainer, 0.72f).copy(alpha = 0.22f)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(baseBrush)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = (-86).dp, y = (-126).dp)
                .size(258.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(topOrbGlow)
                .then(
                    if (isDark) Modifier else Modifier.border(1.dp, lightOrbOutline, androidx.compose.foundation.shape.CircleShape)
                )
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = (-44).dp, y = 28.dp)
                .size(146.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(leftGlow)
                .then(
                    if (isDark) Modifier else Modifier.border(1.dp, lightOrbOutline.copy(alpha = 0.22f), androidx.compose.foundation.shape.CircleShape)
                )
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 62.dp, y = (-208).dp)
                .size(198.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(bottomGlow)
                .then(
                    if (isDark) Modifier else Modifier.border(1.dp, lightOrbOutline.copy(alpha = 0.20f), androidx.compose.foundation.shape.CircleShape)
                )
        )
    }
}

internal val LocalUiVisibility = staticCompositionLocalOf<kotlinx.coroutines.flow.StateFlow<Boolean>> {
    error("Missing activity visibility")
}

// Lifecycle can pause Compose frames before a recomposition sees ON_STOP.
// Cancel the work directly from the visibility flow, independent of rendering.
@Composable
internal fun VisibleEffect(vararg keys: Any?, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
    val visibility = LocalUiVisibility.current
    val currentBlock by rememberUpdatedState(block)
    LaunchedEffect(visibility, *keys) {
        visibility.collectLatest { visible ->
            if (visible) kotlinx.coroutines.coroutineScope { currentBlock() }
        }
    }
}
