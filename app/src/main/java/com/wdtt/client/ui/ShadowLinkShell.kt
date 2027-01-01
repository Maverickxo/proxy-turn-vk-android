package com.wdtt.client.ui

import android.os.SystemClock
import android.graphics.Paint as AndroidPaint
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Pattern
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.BuildConfig
import com.wdtt.client.SettingsStore
import com.wdtt.client.ProfilesStore
import com.wdtt.client.TunnelManager
import com.wdtt.client.needsWorkspaceRoom
import com.wdtt.client.MainActivity
import com.wdtt.client.ConnectionProfile
import com.wdtt.client.DeviceIdentity
import com.wdtt.client.VKHashSource
import com.wdtt.client.VKAuthorizationMode
import com.wdtt.client.connectionValidationIssue
import com.wdtt.client.effectiveVkHashes
import com.wdtt.client.assignmentForLocalChoice
import com.wdtt.client.selectProvidedLinks
import com.wdtt.client.needsPersonalRooms
import com.wdtt.client.ProfileGroup
import com.wdtt.client.ProfileSubscription
import com.wdtt.client.subscriptionIn
import com.wdtt.client.ServersStore
import com.wdtt.client.ManagedVpsAccess
import com.wdtt.client.ManagedVkPolicyResolver
import com.wdtt.client.ConnectionRole
import com.wdtt.client.HashCheckHelper
import com.wdtt.client.HashCheckResult
import com.wdtt.client.VkAuthWebViewManager
import com.wdtt.client.VkCallHashGenerator
import com.wdtt.client.GuestProfileClient
import com.wdtt.client.ServerVKClient
import com.wdtt.client.ServerVKConnection
import com.wdtt.client.VKCreatedRoomSync
import com.wdtt.client.VKLocalRoomArchive
import com.wdtt.client.VkRoomPool
import com.wdtt.client.PeerAddress
import com.wdtt.client.ProfileSyncCoordinator
import com.wdtt.client.selectWorkspace
import com.wdtt.client.WorkspaceCallCreator
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.roundToInt

object ShadowLinkColors {
    val Base = GraphiteIce.background
    val SceneTop = Color(0xFF192028)
    val SceneMiddle = Color(0xFF101924)
    val Card = GraphiteIce.surface
    val Raised = GraphiteIce.raised
    val Stroke = GraphiteIce.border
    val Primary = GraphiteIce.text
    val Secondary = GraphiteIce.muted
    val Accent = GraphiteIce.ice
    val Success = GraphiteIce.success
    val Warning = GraphiteIce.warning
    val Danger = GraphiteIce.error
    val Ice = GraphiteIce.ice
}

@Composable
fun ShadowLinkDetailFrame(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 16.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 56.dp),
            )
            IconButton(
                onClick = onBack,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 1.dp).size(46.dp),
            ) {
                Icon(
                    Icons.Outlined.ChevronLeft,
                    contentDescription = "Назад",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(27.dp),
                )
            }
        }
        Box(Modifier.fillMaxSize()) { content() }
    }
}

internal fun vkSourceTitle(raw: String): String = when (raw.trim().lowercase()) {
    "server" -> "VK сервера"
    "catalog" -> "Хеши из базы · личный VK"
    "personal" -> "Личный VK"
    "workspace" -> "VK WorkSpace"
    "provided" -> "Готовое подключение"
    else -> "Не определён"
}

private fun activeHashSourceTitle(raw: String): String = when (raw.trim().lowercase()) {
    VKHashSource.PERSONAL.storedValue -> "Личный VK"
    VKHashSource.SERVER.storedValue -> "VK сервера"
    VKHashSource.CATALOG.storedValue -> "Хеши из базы · личный VK"
    VKHashSource.WORKSPACE.storedValue -> "VK WorkSpace"
    VKHashSource.PROVIDED.storedValue -> "Готовое подключение"
    else -> "Источник не определён"
}

@Composable
fun ShadowLinkHome(
    settingsStore: SettingsStore,
    onConnect: (ConnectionProfile) -> Unit,
    onDisconnect: () -> Unit,
    onOpenConnections: () -> Unit,
    onChooseConnection: () -> Unit,
) {
    val context = LocalContext.current
    val profilesStore = remember { ProfilesStore(context) }
    val profiles by profilesStore.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentProfileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val globalVkHashes by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val activeVkSource by TunnelManager.activeVkSource.collectAsStateWithLifecycle()
    val connecting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val reconnecting by TunnelManager.isReconnecting.collectAsStateWithLifecycle()
    val fatalError by TunnelManager.lastFatalError.collectAsStateWithLifecycle()
    val connectedSince by TunnelManager.connectedSinceMs.collectAsStateWithLifecycle()
    val stats by TunnelManager.stats.collectAsStateWithLifecycle()
    val darkMatterStyle by settingsStore.darkMatterStyle.collectAsStateWithLifecycle(initialValue = "secureEdition")
    val darkMatterColor by settingsStore.darkMatterColor.collectAsStateWithLifecycle(initialValue = "iceBlue")
    val darkMatterMotion by settingsStore.darkMatterMotionMode.collectAsStateWithLifecycle(initialValue = "full")
    val darkMatterQuality by settingsStore.darkMatterQuality.collectAsStateWithLifecycle(initialValue = "automatic")
    val darkMatterRoutes by settingsStore.darkMatterRoutes.collectAsStateWithLifecycle(initialValue = true)
    val darkMatterShield by settingsStore.darkMatterShield.collectAsStateWithLifecycle(initialValue = true)
    val showTimer by settingsStore.vpnCardTimer.collectAsStateWithLifecycle(initialValue = true)
    val showStats by settingsStore.vpnCardStats.collectAsStateWithLifecycle(initialValue = true)
    val currentProfile = profiles.firstOrNull { it.id == currentProfileId }
    val setupWorkspace = currentProfile?.needsWorkspaceRoom == true
    val setupPersonal = currentProfile?.needsPersonalRooms == true
    var showPersonal by rememberSaveable(currentProfileId) { androidx.compose.runtime.mutableStateOf(false) }
    if (showPersonal && currentProfile != null) {
        ShadowPersonalVkScreen(settingsStore, currentProfile, profilesStore, onBack = { showPersonal = false })
        return
    }
    var showWorkspace by rememberSaveable(currentProfileId) { androidx.compose.runtime.mutableStateOf(false) }
    if (showWorkspace && currentProfile != null) {
        ShadowWorkspaceScreen(currentProfile, profilesStore, onBack = { showWorkspace = false })
        return
    }
    val configIssue = if (currentProfile == null) {
        "Добавьте подключение."
    } else {
        currentProfile.connectionValidationIssue(globalVkHashes)
    }
    val sessionProfileId by TunnelManager.activeProfileId.collectAsStateWithLifecycle()
    LaunchedEffect(running, sessionProfileId, connectedSince) {
        if (!running || sessionProfileId.isBlank()) return@LaunchedEffect
        val profile = profilesStore.getProfileOnce(sessionProfileId) ?: return@LaunchedEffect
        if (profilesStore.belongsToSubscription(profile)) return@LaunchedEffect
        if (profile.serverRawPort > 0 || profile.diagKey.isNotBlank() || profile.invitationId.isNotBlank()) {
            runCatching { GuestProfileClient.sync(context, profile, subscription = false) }.onSuccess { updated ->
                if (updated != profile && TunnelManager.activeProfileId.value == profile.id &&
                    !profilesStore.belongsToSubscription(profile)) {
                    profilesStore.saveIfUnchanged(profile, updated)
                }
            }
        }
    }

    if (currentProfile == null && !running && !connecting && !reconnecting) {
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    colors = listOf(ShadowLinkColors.SceneTop, ShadowLinkColors.SceneMiddle, ShadowLinkColors.Base),
                    radius = 1150f,
                )
            ),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(10.dp))
                Text("Shadow Link", color = Color(0xFFEDF3FF), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text(
                    "${BuildConfig.VERSION_NAME.removePrefix("v").substringBefore('-')} · сборка ${BuildConfig.VERSION_CODE}",
                    color = ShadowLinkColors.Secondary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(24.dp))
                SLCard(hero = true, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(Icons.Outlined.Storage, null, tint = ShadowLinkColors.Accent, modifier = Modifier.size(38.dp))
                        val hasSaved = profiles.isNotEmpty()
                        Text(if (hasSaved) "Подключение не выбрано" else "Нет подключений", color = ShadowLinkColors.Primary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (hasSaved) "Выберите сохранённое подключение для запуска VPN."
                            else "Добавьте свой сервер или импортируйте готовое подключение.",
                            color = ShadowLinkColors.Secondary,
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                        if (hasSaved) SLPrimaryButton("Выбрать подключение", onChooseConnection)
                        else SLPrimaryButton("Добавить подключение", onOpenConnections)
                    }
                }
            }
        }
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(ShadowLinkColors.SceneTop, ShadowLinkColors.SceneMiddle, ShadowLinkColors.Base),
                    radius = 1150f,
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Shadow Link",
                color = Color(0xFFEDF3FF),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 2.sp,
            )
            Text(
                "${BuildConfig.VERSION_NAME.removePrefix("v").substringBefore('-')} · сборка ${BuildConfig.VERSION_CODE}",
                color = ShadowLinkColors.Secondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )

            Spacer(Modifier.height(22.dp))
            DarkMatterOrb(
                active = running,
                busy = connecting || reconnecting,
                failed = fatalError != null && !running,
                style = darkMatterStyle,
                colorMode = darkMatterColor,
                motionMode = darkMatterMotion,
                quality = darkMatterQuality,
                routesEnabled = darkMatterRoutes,
                stats = stats,
                showShield = darkMatterShield,
            )
            Spacer(Modifier.height(18.dp))

            val accessRevoked = fatalError == "Доступ отозван администратором"
            val title = when {
                reconnecting -> "Восстанавливаем связь…"
                connecting -> "Подключаемся…"
                running -> "VPN подключён"
                accessRevoked -> "Доступ отозван администратором"
                fatalError != null -> "Не удалось подключиться"
                else -> "Не подключено"
            }
            val detail = when {
                reconnecting -> "Ожидаем восстановления подключения"
                connecting -> "Устанавливаем связь с сервером"
                running -> activeHashSourceTitle(activeVkSource)
                accessRevoked -> "VPN отключён"
                fatalError != null -> "Проверьте сообщение ниже"
                setupWorkspace -> "Создайте звонок или вставьте ссылку WorkSpace"
                setupPersonal -> "Создайте личные ссылки VK"
                configIssue != null -> "Проверьте настройки подключения"
                else -> "Готовы, когда понадобится"
            }
            Text(title, color = ShadowLinkColors.Primary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                color = ShadowLinkColors.Secondary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )

            if (running) {
                ShadowSessionSummary(connectedSince = connectedSince, stats = stats, showTimer = showTimer, showStats = showStats)
            }

            Button(
                onClick = when {
                    running || connecting || reconnecting -> onDisconnect
                    currentProfile == null -> onOpenConnections
                    setupWorkspace -> ({ showWorkspace = true })
                    setupPersonal -> ({ showPersonal = true })
                    else -> ({ onConnect(currentProfile) })
                },
                enabled = currentProfile == null || running || connecting || reconnecting || setupWorkspace || setupPersonal || configIssue == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White.copy(alpha = 0.025f),
                    contentColor = ShadowLinkColors.Primary,
                    disabledContainerColor = Color.White.copy(alpha = 0.015f),
                    disabledContentColor = ShadowLinkColors.Secondary,
                ),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2C4660)),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 14.dp),
            ) {
                Text(
                    when {
                        running || connecting || reconnecting -> "Отключить"
                        currentProfile == null -> "Добавить подключение"
                        setupWorkspace -> "Настроить WorkSpace"
                        setupPersonal -> "Настроить личный VK"
                        else -> "Подключить"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (fatalError != null && !running) {
                Text(
                    fatalError.orEmpty(),
                    color = ShadowLinkColors.Danger,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            if (!running && !connecting && !reconnecting && !setupPersonal && !setupWorkspace && fatalError == null && currentProfile != null && configIssue != null) {
                Text(
                    configIssue,
                    color = ShadowLinkColors.Warning,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun ShadowLinkConnections(
    settingsStore: SettingsStore,
    invitationToOpen: String? = null,
    onInvitationOpened: () -> Unit = {},
    onAdd: () -> Unit,
    onOpenVps: () -> Unit = {},
    onProfileApplied: () -> Unit,
) {
    val context = LocalContext.current
    val profilesStore = remember { ProfilesStore(context) }
    val serversStore = remember { ServersStore(context) }
    val profiles = profilesStore.profiles.collectAsStateWithLifecycle(initialValue = null).value ?: return
    val groups by profilesStore.groups.collectAsStateWithLifecycle(initialValue = emptyList())
    val subscriptions = profilesStore.subscriptions.collectAsStateWithLifecycle(initialValue = null).value ?: return
    val currentProfileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val connecting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val activeProfileId by TunnelManager.activeProfileId.collectAsStateWithLifecycle()
    val selectedServerId by serversStore.selectedServerId.collectAsStateWithLifecycle(initialValue = null)
    val globalHashes by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var inspectingProfileId by rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var showLatency by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var showSubscriptions by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var focusedGroupId by rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var checkingAll by remember { androidx.compose.runtime.mutableStateOf(false) }
    val inspectingProfile = profiles.firstOrNull { it.id == inspectingProfileId }

    LaunchedEffect(invitationToOpen, inspectingProfileId, profiles) {
        if (invitationToOpen != null && profiles.any { it.id == invitationToOpen }) {
            inspectingProfileId = invitationToOpen
            onInvitationOpened()
        } else if (inspectingProfileId != null && inspectingProfile == null) {
            inspectingProfileId = null
        }
    }

    BackHandler(enabled = inspectingProfileId != null || showSubscriptions || showLatency || focusedGroupId != null) {
        when {
            showSubscriptions -> showSubscriptions = false
            inspectingProfileId != null -> inspectingProfileId = null
            showLatency -> showLatency = false
            focusedGroupId != null -> focusedGroupId = null
        }
    }

    val profileSubscription = inspectingProfile?.subscriptionIn(subscriptions)
    if (showSubscriptions) {
        ShadowSubscriptionsScreen(
            subscriptions = subscriptions,
            initialSubscriptionId = profileSubscription?.id,
            onSubscriptionDeleted = { groupId ->
                if (focusedGroupId == groupId) focusedGroupId = null
            },
            settingsStore = settingsStore,
            profilesStore = profilesStore,
            onBack = { showSubscriptions = false },
            onOpenProfiles = { groupId ->
                showSubscriptions = false
                inspectingProfileId = null
                focusedGroupId = groupId
            },
        )
        return
    }

    if (inspectingProfile != null) {
        ShadowLinkConnectionDetail(
            profile = inspectingProfile,
            subscription = profileSubscription,
            onOpenSubscription = { showSubscriptions = true },
            selected = inspectingProfile.id == currentProfileId,
            active = (running || connecting) && inspectingProfile.id == activeProfileId,
            settingsStore = settingsStore,
            profilesStore = profilesStore,
            onBack = { inspectingProfileId = null },
            onOpenVps = onOpenVps,
            onProfileApplied = onProfileApplied,
        )
        return
    }
    if (showLatency) {
        ShadowLatencyComparisonScreen(settingsStore, profiles, onBack = { showLatency = false })
        return
    }

    fun checkProfile(profile: ConnectionProfile, finished: (() -> Unit)? = null) {
        if (com.wdtt.client.ProfileDiagnostics.isRunning(profile.id)) return
        val hashes = profile.effectiveVkHashes(globalHashes)
        TunnelManager.scope.launch {
            com.wdtt.client.ProfileDiagnostics.run(context, profile, hashes)
            withContext(Dispatchers.Main) { finished?.invoke() }
        }
    }

    val visibleProfiles = focusedGroupId?.let { groupId -> profiles.filter { it.groupId == groupId } } ?: profiles
    val groupById = groups.associateBy { it.id }
    val subscriptionByGroupId = subscriptions
        .filter { it.groupId.isNotBlank() }
        .associateBy { it.groupId }
    val sections = buildConnectionsSections(profiles, groups, subscriptions, focusedGroupId)

    val profileCard: @Composable (ConnectionProfile) -> Unit = { profile ->
        val markers = connectionMarkers(profile.id, currentProfileId, activeProfileId, running, connecting)
        val selected = markers.selectedForNextStart
        val active = markers.activeSession
        val state = com.wdtt.client.ProfileDiagnostics.states[profile.id]
        val checking = state?.let { it.running || it.requested } == true
        val rtt = state?.verdict?.facts?.get("rtt_ms")?.toLongOrNull()
        val failed = state?.verdict?.severity == com.wdtt.client.DiagSeverity.ERROR
        SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { inspectingProfileId = profile.id }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(width = 38.dp, height = 44.dp)
                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = .10f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Storage, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(profile.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
                    Text(profile.peer, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (selected) Text("Выбран", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                        if (selectedServerId == profile.id) Text("Мой VPS", color = Color(0xFF43A047), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        if (active) Text(if (markers.sessionStarting) "Запускается" else "VPN активен", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelSmall)
                    }
                    when {
                        checking -> Text("Проверяем TURN и рукопожатие…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                        rtt != null -> Text("Установление соединения: $rtt мс", color = latencyColor(rtt), style = MaterialTheme.typography.labelSmall)
                        failed -> Text(state?.verdict?.title ?: "Не удалось проверить", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                        (state?.finishedAtMs ?: 0L) > 0L -> Text(
                            state?.verdict?.title ?: "Проверка завершена",
                            color = diagnosticStatusColor(state?.verdict?.severity),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (profile.vkHashSource == VKHashSource.SERVER) "Проверка — в разделе VK сервера" else "Доступность подключения",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.TextButton(
                    onClick = {
                        if (profile.vkHashSource == VKHashSource.SERVER) inspectingProfileId = profile.id
                        else checkProfile(profile)
                    },
                    enabled = !checking && !checkingAll && !running && !connecting,
                ) { Text(if (checking) "…" else if (profile.vkHashSource == VKHashSource.SERVER) "Открыть" else "Проверить") }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Text(
            "Подключения",
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 2.dp, top = 32.dp, bottom = 8.dp),
        )

            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
            Surface(
                onClick = onAdd,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(27.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = .22f),
                contentColor = MaterialTheme.colorScheme.primary,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Add, null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.size(10.dp))
                    Text("Добавить", fontSize = 16.sp, lineHeight = 20.sp)
                }
            }
        }
        Text(
            "Готовое подключение — по ссылке, QR-коду или файлу.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )

        if (focusedGroupId != null) {
            val title = subscriptionByGroupId[focusedGroupId]?.name ?: groupById[focusedGroupId]?.name ?: "Группа"
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, fontWeight = FontWeight.SemiBold)
                        Text("Показаны профили выбранного источника", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.TextButton(onClick = { focusedGroupId = null }) { Text("Показать все") }
                }
            }
        }

        SLSectionTitle("Готовые подключения · ${visibleProfiles.size}", modifier = Modifier.padding(top = 4.dp))

        if (visibleProfiles.isEmpty()) {
            Text(
                if (focusedGroupId == null) "Подключений пока нет. Импортируйте готовое подключение с помощью кнопки выше."
                else "В этом источнике пока нет подключений.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                sections.forEach { section ->
                    if (section.title.isNotBlank()) {
                        Text(section.title, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 16.dp, top = 6.dp))
                    }
                    section.profiles.forEach { profileCard(it) }
                }
            }
            Text(
                "Откройте подключение для выбора и запуска. Изменение работающего VPN выполняется после переподключения.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }

        SLPrimaryButton(
            title = if (checkingAll) "Проверяем подключения…" else "Проверить все",
            enabled = profiles.isNotEmpty() && !checkingAll && !running && !connecting,
            onClick = {
                checkingAll = true
                TunnelManager.scope.launch {
                    profiles.forEach { profile ->
                        val hashes = profile.effectiveVkHashes(globalHashes)
                        com.wdtt.client.ProfileDiagnostics.run(context, profile, hashes)
                    }
                    withContext(Dispatchers.Main) { checkingAll = false }
                }
            },
        )
        Text(
            if (running || connecting) "Проверка доступна после остановки VPN."
            else "Проверяется получение TURN-доступа и рукопожатие. Выбранное подключение не меняется.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        SLSectionTitle("Инструменты", modifier = Modifier.padding(top = 4.dp))
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(.5.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                ShadowSettingsRow("Подписки", "Сохранённые источники подключений", Icons.Outlined.Refresh) { showSubscriptions = true }
                ShadowSettingsDivider()
                ShadowSettingsRow("Результаты проверок", "Подробности по всем подключениям", Icons.Outlined.Speed) { showLatency = true }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ShadowLinkConnectionDetail(
    profile: ConnectionProfile,
    subscription: ProfileSubscription?,
    onOpenSubscription: () -> Unit,
    selected: Boolean,
    active: Boolean,
    settingsStore: SettingsStore,
    profilesStore: ProfilesStore,
    onBack: () -> Unit,
    onOpenVps: () -> Unit,
    onProfileApplied: () -> Unit,
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val connecting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val activeVkSource by TunnelManager.activeVkSource.collectAsStateWithLifecycle()
    val globalHashes by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    val manualPorts by settingsStore.manualPortsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val dtlsPort by settingsStore.serverDtlsPort.collectAsStateWithLifecycle(initialValue = 56000)
    var shareProfile by remember { androidx.compose.runtime.mutableStateOf<ConnectionProfile?>(null) }
    var confirmDelete by remember(profile.id, subscription?.id) { androidx.compose.runtime.mutableStateOf(false) }
    var copyInProgress by remember { androidx.compose.runtime.mutableStateOf(false) }
    var editIdentity by rememberSaveable(profile.id, subscription?.id) { androidx.compose.runtime.mutableStateOf(false) }
    var showAccessSource by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var configureWorkspace by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var configureVk by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var configureServerVk by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var editTechnical by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var technicalReturnsToAccess by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val advancedMode by settingsStore.advancedMode.collectAsStateWithLifecycle(initialValue = false)
    val managedServers by remember { ServersStore(context) }.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    // Ownership is an explicit id association created by the VPS wizard.
    // Never infer it from endpoint, name, diagnostic key or imported metadata.
    val managedVpsAccess = remember(managedServers) {
        ManagedVpsAccess.fromServerIds(managedServers.map { it.id })
    }
    val connectionRole = managedVpsAccess.roleFor(
        profileId = profile.id,
        invitationId = profile.invitationId,
        guestStatsToken = profile.guestStatsToken,
    )
    val isManagedByThisApp = connectionRole == ConnectionRole.OWNER
    val canEditTechnical = advancedMode && profile.canEditTechnicalSettings(isManagedByThisApp)
    val isGuestAccess = connectionRole == ConnectionRole.GUEST
    val sourceLabel = when {
        isManagedByThisApp -> "Ваш VPS · установлен из приложения"
        subscription != null -> "Из подписки"
        isGuestAccess || profile.managedSubId.isNotBlank() -> "Гостевой доступ"
        else -> "Локальное подключение"
    }
    val diagnosticState = com.wdtt.client.ProfileDiagnostics.states[profile.id]
    val checking = diagnosticState?.let { it.running || it.requested } == true
    val diagnosticRtt = diagnosticState?.verdict?.facts?.get("rtt_ms")?.toLongOrNull()
    val diagnosticVerdict = diagnosticState?.verdict
    val workspaceCheck = profile.vkHashSource == VKHashSource.WORKSPACE

    fun checkProfile() {
        if (checking || running || connecting) return
        val hashes = profile.effectiveVkHashes(globalHashes)
        TunnelManager.scope.launch { com.wdtt.client.ProfileDiagnostics.run(context, profile, hashes) }
    }

    if (editIdentity && subscription == null) {
        ShadowLinkIdentityEditor(
            profile = profile,
            profilesStore = profilesStore,
            isManagedByThisApp = isManagedByThisApp,
            onBack = { editIdentity = false },
        )
        return
    }
    if (configureVk) {
        ShadowPersonalVkScreen(settingsStore, profile, profilesStore, onBack = { configureVk = false })
        return
    }
    if (configureServerVk) {
        ShadowServerVkScreen(profile, profilesStore, canEditTechnical, onBack = { configureServerVk = false })
        return
    }
    if (configureWorkspace) {
        ShadowWorkspaceScreen(profile, profilesStore, onBack = { configureWorkspace = false })
        return
    }
    if (showAccessSource) {
        ShadowAccessSourceScreen(
            profile = profile,
            settingsStore = settingsStore,
            active = active,
            activeVkSource = activeVkSource,
            advancedMode = canEditTechnical,
            onBack = { showAccessSource = false },
            onOpenPersonal = { configureVk = true },
            onOpenServer = { configureServerVk = true },
            onOpenWorkspace = { configureWorkspace = true },
            onChooseProvided = { ready ->
                scope.launch {
                    val notice = try {
                        if (profilesStore.saveIfUnchanged(profile, ready)) {
                            if (selected) profilesStore.applyProfile(context, ready.id)
                            "Готовое подключение выбрано для следующего запуска"
                        } else "Профиль изменился. Откройте его заново."
                    } catch (e: java.io.IOException) {
                        "Не удалось сохранить выбор. Повторите попытку."
                    }
                    Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
                }
            },
            onOpenTechnical = {
                showAccessSource = false
                technicalReturnsToAccess = true
                editTechnical = true
            },
        )
        return
    }
    if (editTechnical && canEditTechnical) {
        ShadowTechnicalProfileScreen(
            profile = profile,
            selected = selected,
            profilesStore = profilesStore,
            onBack = {
                editTechnical = false
                if (technicalReturnsToAccess) {
                    technicalReturnsToAccess = false
                    showAccessSource = true
                }
            },
        )
        return
    }

    ShadowLinkDetailFrame("Подключение", onBack) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLCard {
                Text(profile.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(profile.peer, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                Text("WG через VK TURN", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Text(sourceLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(if (selected) "Выбран для следующего запуска" else "Не выбран для следующего запуска", color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Text(
                    when {
                        active && connecting && !running -> "VPN запускается с этим подключением"
                        active && running -> "VPN сейчас работает с этим подключением"
                        running || connecting -> "VPN сейчас использует другое подключение"
                        else -> "VPN сейчас не подключён"
                    },
                    color = if (active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!workspaceCheck) when {
                    checking -> Text("Проверяем TURN и рукопожатие…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    diagnosticRtt != null -> Text("Установление соединения: $diagnosticRtt мс", color = latencyColor(diagnosticRtt), style = MaterialTheme.typography.bodySmall)
                    diagnosticVerdict != null -> Text(diagnosticVerdict.title, color = diagnosticStatusColor(diagnosticVerdict.severity), style = MaterialTheme.typography.bodySmall)
                }
            }

            SLSectionTitle("Подключение", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                SLPrimaryButton(
                    if (profile.needsWorkspaceRoom) "Настроить WorkSpace"
                    else if (profile.needsPersonalRooms) "Настроить личный VK"
                    else if (active && (running || connecting)) "VPN уже использует это подключение"
                    else if (running || connecting) "Переключиться сейчас"
                    else "Подключиться",
                    enabled = profile.needsWorkspaceRoom || profile.needsPersonalRooms || !(active && (running || connecting)),
                    onClick = {
                        if (profile.needsWorkspaceRoom) {
                            configureWorkspace = true
                        } else if (profile.needsPersonalRooms) {
                            configureVk = true
                        } else scope.launch {
                            profilesStore.applyProfile(context, profile.id)
                            (context as? MainActivity)?.connectSelectedProfile(profile)
                            onProfileApplied()
                        }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLMenuRow(
                    title = if (selected) "Выбран для следующего запуска" else "Выбрать для следующего запуска",
                    subtitle = if (selected) "Текущий профиль" else "Не запускает VPN",
                    icon = Icons.Outlined.CheckCircle,
                    showChevron = false,
                    onClick = if (selected) null else ({
                        scope.launch {
                            profilesStore.applyProfile(context, profile.id)
                        }
                    }),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLMenuRow(
                    if (checking) "Проверяем доступность…" else "Проверить доступность",
                    when {
                        profile.vkHashSource == VKHashSource.SERVER -> "Используйте проверку в разделе VK сервера"
                        checking -> "Проверяется TURN и рукопожатие…"
                        workspaceCheck && diagnosticVerdict != null -> {
                            val time = android.text.format.DateFormat.format("HH:mm:ss", diagnosticState.finishedAtMs)
                            "$time · ${diagnosticVerdict.title}"
                        }
                        diagnosticRtt != null -> "Установление соединения: $diagnosticRtt мс"
                        diagnosticVerdict != null -> diagnosticVerdict.title
                        running || connecting -> "Доступно после остановки VPN"
                        else -> "Не меняет выбор и не запускает VPN"
                    },
                    Icons.Outlined.Speed,
                    showChevron = profile.vkHashSource == VKHashSource.SERVER,
                    onClick = if (checking || running || connecting) null else if (profile.vkHashSource == VKHashSource.SERVER) ({ configureServerVk = true }) else ::checkProfile,
                )
                if (workspaceCheck && !checking && diagnosticVerdict != null && diagnosticVerdict.text.isNotBlank()) {
                    Text(diagnosticVerdict.text, color = diagnosticStatusColor(diagnosticVerdict.severity), style = MaterialTheme.typography.bodySmall)
                }
            }

            SLSectionTitle("Источник доступа", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                SLMenuRow(
                    "Источник доступа",
                    "Для следующего запуска: ${vkSourceTitle(profile.vkHashSource.storedValue)}",
                    Icons.Outlined.VpnKey,
                    showChevron = true,
                ) { showAccessSource = true }
            }

            SLSectionTitle("Профиль", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                if (subscription != null) {
                    SLMenuRow("Перейти к подписке", "Название и группу задаёт подписка «${subscription.name}»",
                        Icons.Outlined.Refresh, showChevron = true, onClick = onOpenSubscription)
                } else {
                    SLMenuRow("Название и группа", "Изменить локальные метаданные", Icons.Outlined.Edit, showChevron = true) { editIdentity = true }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (advancedMode && !canEditTechnical) {
                    SLMenuRow("Параметры задаёт администратор", profile.peer, Icons.Outlined.Tune, showChevron = false)
                } else if (canEditTechnical) {
                    SLMenuRow("Технические параметры", "Сервер, порты и локальный туннель", Icons.Outlined.Tune, showChevron = true) {
                        technicalReturnsToAccess = false
                        editTechnical = true
                    }
                }
            }

            SLSectionTitle("Поделиться", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                if (!connectionRole.canShareConnection) {
                    SLMenuRow("Гостевой доступ нельзя передавать другим", "Новый доступ создаёт только владелец VPS", Icons.Outlined.AccountCircle, showChevron = false)
                } else {
                    SLMenuRow("Поделиться подключением", "QR, ссылка или файл .qwdtt", Icons.Outlined.Share, showChevron = true) { shareProfile = profile }
                }
            }

            if (connectionRole.showsServerAdministration) {
                SLSectionTitle("Управление VPS", modifier = Modifier.padding(start = 0.dp))
                SLCard {
                    SLMenuRow("Пользователи и приглашения", "Отдельные доступы к этому VPS", Icons.Outlined.AccountCircle, showChevron = true, onClick = onOpenVps)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow("Управление сервером", "Обновления, доступ и диагностика", Icons.Outlined.Storage, showChevron = true, onClick = onOpenVps)
                }
            }

            SLSectionTitle("Дополнительные действия", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                SLMenuRow(
                    "Создать копию подключения",
                    if (copyInProgress) "Сохраняем…" else "Независимая локальная копия",
                    Icons.Outlined.DataObject,
                    showChevron = false,
                    onClick = if (copyInProgress) null else ({
                        copyInProgress = true
                        scope.launch {
                            runCatching { profilesStore.duplicateProfile(profile) }
                                .onSuccess { copy ->
                                    Toast.makeText(context, "Создано: ${copy.name}", Toast.LENGTH_SHORT).show()
                                    onBack()
                                }
                                .onFailure { error ->
                                    Toast.makeText(
                                        context,
                                        "Не удалось создать копию: ${error.message ?: "ошибка сохранения"}",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            copyInProgress = false
                        }
                    }),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLMenuRow(
                    "Удалить подключение",
                    if (subscription != null) {
                        "Подключением управляет подписка. Удалить можно только подписку целиком."
                    } else if (active && (running || connecting)) {
                        "Сначала отключите работающий VPN"
                    } else if (isManagedByThisApp) {
                        "Сам VPS и его настройка останутся без изменений"
                    } else {
                        "Удалится только это подключение с устройства"
                    },
                    Icons.Outlined.Delete,
                    tint = MaterialTheme.colorScheme.error,
                    showChevron = false,
                    onClick = if (subscription != null || (active && (running || connecting))) null else ({ confirmDelete = true }),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    shareProfile?.let { item ->
        ExportProfileSheet(
            profile = item,
            serverDtlsPort = if (manualPorts) dtlsPort else 56000,
            onDismissRequest = { shareProfile = null },
        )
    }
    if (confirmDelete && subscription == null) {
        SLConfirmationDialog(
            title = "Удалить подключение?",
            message = if (isManagedByThisApp) {
                "Сам VPS и его сохранённая настройка останутся. Подключение можно получить снова из управления VPS."
            } else {
                "Подключение будет удалено только с этого устройства. При необходимости его можно импортировать повторно."
            },
            confirmTitle = "Удалить",
            destructive = true,
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    if (profilesStore.deleteProfile(profile.id)) onBack()
                    else Toast.makeText(context, "Подключением управляет подписка", Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}

@Composable
private fun ShadowAccessSourceScreen(
    profile: ConnectionProfile,
    settingsStore: SettingsStore,
    active: Boolean,
    activeVkSource: String,
    advancedMode: Boolean,
    onBack: () -> Unit,
    onOpenPersonal: () -> Unit,
    onOpenServer: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onChooseProvided: (ConnectionProfile) -> Unit,
    onOpenTechnical: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val globalHashes by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    val personalCount = VkRoomPool.parse(profile.personalVkHashes).size
    val profileCount = VkRoomPool.parse(profile.vkHashes).size
    val globalCount = VkRoomPool.parse(globalHashes).size
    val serverCount = profile.serverVK.hashList().size
    val serverLimit = profile.serverVK.effectiveRoomPoolLimit()
    val assignedSource = VKHashSource.fromStored(profile.serverVK.managedSource)

    ShadowLinkDetailFrame("Источник доступа", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLCard {
                Text("Транспорт", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                Text("VK TURN", fontWeight = FontWeight.SemiBold)
                Text("VPN-сервер: ${profile.peer}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Для следующего запуска: ${vkSourceTitle(profile.vkHashSource.storedValue)}", style = MaterialTheme.typography.bodySmall)
                Text(
                    if (active) "Активная сессия: ${vkSourceTitle(activeVkSource)}"
                    else "Этот профиль сейчас не используется активной сессией",
                    color = if (active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            SLSectionTitle("Доступные источники", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                SLMenuRow(
                    "Личный VK",
                    "Сохранено личных ссылок: $personalCount из ${VkRoomPool.MAX}",
                    Icons.Outlined.VpnKey,
                    showChevron = true,
                    onClick = onOpenPersonal,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLMenuRow(
                    "VK сервера",
                    when {
                        profile.vkHashSource == VKHashSource.SERVER || assignedSource == VKHashSource.SERVER -> "Назначен администратором · $serverCount из $serverLimit"
                        serverCount > 0 -> "Сохранено: $serverCount из $serverLimit · выбор по назначению админа"
                        else -> "Только по назначению администратора"
                    },
                    Icons.Outlined.Storage,
                    showChevron = true,
                    onClick = onOpenServer,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLMenuRow(
                    "VK WorkSpace",
                    if (profile.workspaceCallLink.isBlank()) "Ссылка звонка не задана" else "Ссылка звонка сохранена",
                    Icons.Outlined.Language,
                    showChevron = true,
                    onClick = onOpenWorkspace,
                )
                profile.selectProvidedLinks()?.let { ready ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow(
                        "Использовать готовое подключение",
                        "Ссылок от администратора: ${VkRoomPool.parse(ready.vkHashes).size}",
                        Icons.Outlined.DataObject,
                        onClick = { onChooseProvided(ready) },
                    )
                }
                if (!profile.useGlobalHashes || profile.vkHashSource == VKHashSource.PROVIDED) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow(
                        "Ссылки профиля",
                        "Сохранено в подключении: $profileCount",
                        Icons.Outlined.DataObject,
                        showChevron = advancedMode,
                        onClick = if (advancedMode) onOpenTechnical else null,
                    )
                }
                if (profile.useGlobalHashes) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow(
                        "Общий список",
                        "Используется общий список · сохранено: $globalCount",
                        Icons.Outlined.Refresh,
                        showChevron = false,
                    )
                }
            }
            Text(
                "Личные ссылки, серверные хеши и данные готового профиля хранятся раздельно. Изменения применяются при следующем подключении.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ShadowWorkspaceScreen(
    profile: ConnectionProfile,
    profilesStore: ProfilesStore,
    onBack: () -> Unit,
) = androidx.compose.runtime.key(profile.id) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val original = remember { profile }
    var link by remember { androidx.compose.runtime.mutableStateOf(original.workspaceCallLink) }
    var saving by remember { androidx.compose.runtime.mutableStateOf(false) }
    var creating by remember { androidx.compose.runtime.mutableStateOf(false) }
    var message by remember { androidx.compose.runtime.mutableStateOf("") }
    val updated = original.selectWorkspace(link)

    ShadowLinkDetailFrame("VK WorkSpace", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLCard {
                Text("Источник доступа", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "WorkSpace использует отдельную ссылку звонка. Личные и серверные VK-хеши здесь не применяются.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                SLFormTextField(link, { link = it }, "Ссылка VK WorkSpace")
            }
            Text(
                if (message.isBlank()) "Создайте новый звонок или вставьте ссылку вида https://calls.myteam.mail.ru/join/..." else message,
                color = if (message.startsWith("Ссылка")) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            SLPrimaryButton(
                title = if (creating) "Создаём звонок…" else "Создать звонок WorkSpace",
                enabled = !creating && !saving,
                onClick = {
                    creating = true
                    message = "Создаём звонок WorkSpace…"
                    val previousLink = link
                    scope.launch {
                        WorkspaceCallCreator.create()
                            .onSuccess {
                                if (link == previousLink) {
                                    link = it
                                    message = "Звонок создан. Нажмите «Сохранить и выбрать WorkSpace»."
                                } else {
                                    message = "Вы изменили ссылку. Проверьте её перед сохранением."
                                }
                            }
                            .onFailure { message = it.message ?: "Не удалось создать звонок WorkSpace" }
                        creating = false
                    }
                },
            )
            SLPrimaryButton(
                title = if (saving) "Сохраняем…" else "Сохранить и выбрать WorkSpace",
                enabled = updated != null && !saving && !creating,
                onClick = {
                    scope.launch {
                        if (updated == null) return@launch
                        saving = true
                        runCatching {
                            check(profilesStore.saveIfUnchanged(original, updated)) { "Профиль изменился. Откройте его заново." }
                        }
                            .onSuccess {
                                profilesStore.applyProfile(context, updated.id)
                                message = "Ссылка сохранена; источник выбран для следующего запуска"
                                onBack()
                            }
                            .onFailure { message = it.message ?: "Не удалось сохранить ссылку" }
                        saving = false
                    }
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ShadowTechnicalProfileScreen(
    profile: ConnectionProfile,
    selected: Boolean,
    profilesStore: ProfilesStore,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val original = remember(profile.id) { profile }
    var peer by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.peer) }
    var hashes by remember(profile.id) {
        androidx.compose.runtime.mutableStateOf(if (profile.vkHashSource == VKHashSource.PERSONAL)
            profile.personalVkHashes.ifBlank { profile.vkHashes } else profile.vkHashes)
    }
    var workers by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.workersPerHash.toString()) }
    var listenPort by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.listenPort.toString()) }
    var password by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.password) }
    var diagKey by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.diagKey) }
    var wgPort by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.serverWgPort.takeIf { it > 0 }?.toString().orEmpty()) }
    var rawPort by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.serverRawPort.takeIf { it > 0 }?.toString().orEmpty()) }
    var directPort by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.serverDirectPort.takeIf { it > 0 }?.toString().orEmpty()) }
    var useGlobalHashes by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.useGlobalHashes) }
    var saving by remember { androidx.compose.runtime.mutableStateOf(false) }
    var message by remember { androidx.compose.runtime.mutableStateOf("") }

    val workspace = profile.vkHashSource == VKHashSource.WORKSPACE
    val editRoomList = !workspace && profile.vkHashSource != VKHashSource.SERVER && profile.vkHashSource != VKHashSource.CATALOG
    val parsedWorkers = workers.toIntOrNull()
    val parsedListenPort = listenPort.toIntOrNull()
    val valid = peer.trim().isNotEmpty() && password.isNotEmpty() &&
        (workspace || (parsedWorkers != null && parsedWorkers in 1..SettingsStore.MAX_TOTAL_WORKERS)) &&
        parsedListenPort != null && parsedListenPort in 1..65535 &&
        (!editRoomList || useGlobalHashes || hashes.trim().isNotEmpty())

    ShadowLinkDetailFrame("Технические параметры", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLSectionTitle("Сервер", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                ShadowLabeledFormField("Адрес сервера", peer, { peer = it })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ShadowLabeledFormField(
                    "Пароль",
                    password,
                    { password = it },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ShadowLabeledFormField(
                    "Ключ диагностики",
                    diagKey,
                    { diagKey = it },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                )
            }

            if (editRoomList) {
                SLSectionTitle("VK Call Link", modifier = Modifier.padding(start = 0.dp))
                SLCard {
                    SLMenuRow(
                        if (useGlobalHashes) "Используется общий список" else "Используется список подключения",
                        if (useGlobalHashes) "Настраивается в расширенном режиме" else "До четырёх ссылок или хешей",
                        Icons.Outlined.VpnKey,
                        showChevron = false,
                    ) { useGlobalHashes = !useGlobalHashes }
                    if (!useGlobalHashes) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ShadowLabeledFormField("VK-хеши через запятую", hashes, { hashes = it }, singleLine = false)
                    }
                }
            }

            SLSectionTitle("Локальный туннель", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                if (!workspace) {
                    ShadowLabeledFormField("Потоков на хеш", workers, { workers = it.filter(Char::isDigit) })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                ShadowLabeledFormField("Локальный порт", listenPort, { listenPort = it.filter(Char::isDigit) })
            }

            SLSectionTitle("Порты сервера", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                ShadowLabeledFormField("WireGuard", wgPort, { wgPort = it.filter(Char::isDigit) }, emptyHint = "Автоматически")
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ShadowLabeledFormField("Raw tunnel", rawPort, { rawPort = it.filter(Char::isDigit) }, emptyHint = "Автоматически")
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ShadowLabeledFormField("Прямое подключение", directPort, { directPort = it.filter(Char::isDigit) }, emptyHint = "Автоматически")
            }
            Text(
                if (message.isEmpty()) "Пустые серверные порты будут рассчитаны автоматически." else message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            SLPrimaryButton(
                title = if (saving) "Сохраняем…" else "Сохранить",
                enabled = valid && !saving,
                onClick = {
                    scope.launch {
                        saving = true
                        val normalizedHashes = hashes.split(Regex("[,\\s\\n]+"), limit = 4)
                            .map(String::trim).filter(String::isNotEmpty).joinToString(",")
                        val updated = profile.copy(
                            peer = peer.trim(),
                            vkHashes = if (editRoomList) normalizedHashes else profile.vkHashes,
                            workersPerHash = parsedWorkers ?: profile.workersPerHash,
                            listenPort = parsedListenPort ?: profile.listenPort,
                            password = password,
                            useGlobalHashes = useGlobalHashes,
                            diagKey = diagKey.trim(),
                            serverWgPort = wgPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                            serverRawPort = rawPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                            serverDirectPort = directPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                            personalVkHashes = if (profile.vkHashSource == VKHashSource.PERSONAL && !useGlobalHashes) {
                                normalizedHashes
                            } else profile.personalVkHashes,
                        )
                        runCatching {
                            profilesStore.saveTechnicalEdit(original, updated)
                            if (selected) profilesStore.applyProfile(context, updated.id)
                        }.onSuccess {
                            message = "Параметры сохранены"
                            onBack()
                        }.onFailure { message = it.message ?: "Не удалось сохранить параметры" }
                        saving = false
                    }
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ShadowLabeledFormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    emptyHint: String = "",
    singleLine: Boolean = true,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        SLFormTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = emptyHint,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
        )
    }
}

@Composable
private fun ShadowLinkIdentityEditor(
    profile: ConnectionProfile,
    profilesStore: ProfilesStore,
    isManagedByThisApp: Boolean,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val groups by profilesStore.groups.collectAsStateWithLifecycle(initialValue = emptyList())
    val initialGroupName = groups.firstOrNull { it.id == profile.groupId }?.name.orEmpty()
    var name by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.name) }
    var groupName by remember(profile.id, initialGroupName) { androidx.compose.runtime.mutableStateOf(initialGroupName) }
    var saving by remember { androidx.compose.runtime.mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    ShadowLinkDetailFrame("Название и группа", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLSectionTitle("Подключение", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                SLFormTextField(name, { name = it }, "Название")
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLFormTextField(groupName, { groupName = it }, "Группа")
            }
            Text(
                if (isManagedByThisApp) {
                    "Изменения сохраняются только в этом подключении. Настройка VPS не меняется."
                } else {
                    "Название и группа сохраняются только на этом устройстве."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            SLPrimaryButton(
                title = if (saving) "Сохраняем…" else "Сохранить",
                enabled = !saving && name.trim().isNotEmpty(),
                onClick = {
                    scope.launch {
                        saving = true
                        val trimmedGroup = groupName.trim()
                        val groupId = if (trimmedGroup.isEmpty()) "" else {
                            profilesStore.findGroupByName(trimmedGroup)?.id ?: UUID.randomUUID().toString().also {
                                profilesStore.saveGroup(ProfileGroup(it, trimmedGroup))
                            }
                        }
                        runCatching { profilesStore.updateLocalIdentity(profile.id, groupId, name.trim()) }
                            .onSuccess { onBack() }
                            .onFailure { Toast.makeText(context, it.message ?: "Не удалось сохранить", Toast.LENGTH_LONG).show() }
                        saving = false
                    }
                },
            )
        }
    }
}

@Composable
private fun ShadowPersonalVkScreen(
    settingsStore: SettingsStore,
    profile: ConnectionProfile,
    profilesStore: ProfilesStore,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val vkPath by settingsStore.vkAnonPath.collectAsStateWithLifecycle(initialValue = "vkcalls")
    var effectiveSource by remember(profile.id) { androidx.compose.runtime.mutableStateOf(profile.vkHashSource) }
    var personalHashes by remember(profile.id) {
        androidx.compose.runtime.mutableStateOf(
            profile.personalVkHashes.ifBlank {
                profile.vkHashes.takeIf { profile.vkHashSource == VKHashSource.PERSONAL }.orEmpty()
            },
        )
    }
    var policyLoading by remember(profile.id) { androidx.compose.runtime.mutableStateOf(false) }
    val personalHashList = VkRoomPool.parse(personalHashes)
    var personalResults by remember(profile.id) { androidx.compose.runtime.mutableStateOf<Map<Int, HashCheckResult>>(emptyMap()) }
    var busy by remember { androidx.compose.runtime.mutableStateOf(false) }
    var message by remember { androidx.compose.runtime.mutableStateOf("") }
    var messageIsError by remember { androidx.compose.runtime.mutableStateOf(false) }
    var personalHashToReplace by remember(profile.id) {
        androidx.compose.runtime.mutableStateOf<Int?>(null)
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val loggedIn = VkAuthWebViewManager.hasVkAuthorization()

    LaunchedEffect(profile.id, profile.invitationId, profile.serverVK.endpoint, profile.password) {
        policyLoading = true
        runCatching {
            ManagedVkPolicyResolver.refresh(context, profilesStore, profile)
        }.onSuccess { updated ->
            effectiveSource = updated.vkHashSource
            personalHashes = updated.personalVkHashes.ifBlank {
                updated.vkHashes.takeIf { updated.vkHashSource == VKHashSource.PERSONAL }.orEmpty()
            }
        }.onFailure { error ->
            messageIsError = true
            message = error.message ?: "Не удалось обновить выбор VK с сервера"
        }
        policyLoading = false
    }

    ShadowLinkDetailFrame("Личный VK", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLCard {
                Text(profile.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(profile.peer, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                Text(
                    "Для подключения выбрано: ${vkSourceTitle(effectiveSource.storedValue)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            SLSectionTitle("Мои VK-ссылки", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.AccountCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            if (personalHashList.isEmpty()) "Личные ссылки ещё не созданы"
                            else "Личных ссылок: ${personalHashList.size} из ${VkRoomPool.MAX}",
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            if (personalHashList.isEmpty()) {
                                "Создайте ссылки для подключения через личный VK"
                            } else if (effectiveSource == VKHashSource.PERSONAL) {
                                "Выбраны для следующего подключения"
                            } else {
                                "Сохраняются отдельно и готовы к переключению"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                personalHashList.forEachIndexed { index, hash ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val result = personalResults[index + 1]
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Личная ссылка ${index + 1}", fontWeight = FontWeight.Medium)
                        Text(
                            hash.take(12) + if (hash.length > 12) "…" else "",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        result?.let {
                            Text(
                                it.message,
                                color = when (it.status) {
                                    "ok" -> MaterialTheme.colorScheme.tertiary
                                    "checking", "solving_captcha" -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.error
                                },
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (result != null && result.status !in setOf("ok", "checking", "solving_captcha")) {
                            androidx.compose.material3.TextButton(
                                onClick = { personalHashToReplace = index + 1 },
                                enabled = !policyLoading && !busy,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 0.dp,
                                    vertical = 0.dp,
                                ),
                            ) {
                                Text("Пересоздать только эту ссылку")
                            }
                        }
                    }
                }
            }

            SLPrimaryButton(
                title = when {
                    policyLoading -> "Проверяем выбор…"
                    busy -> "Выполняется…"
                    !loggedIn -> "Войти в VK и создать личные ссылки"
                    personalHashList.size < VkRoomPool.MAX -> "Создать недостающие личные ссылки"
                    else -> "Пересоздать личные ссылки"
                },
                enabled = !policyLoading && !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        message = ""
                        messageIsError = false
                        runCatching {
                            ProfileSyncCoordinator.withSessionEditing(context, profile.id) {
                            val hadVkSession = VkAuthWebViewManager.hasVkAuthorization()
                            if (!hadVkSession) {
                                VkAuthWebViewManager.loginOnly(context).getOrThrow()
                            }
                            // A successful first login must not keep links created by
                            // an anonymous flow or by another VK account. Replace the
                            // whole profile-owned set. A later repair of an incomplete
                            // set only creates the missing links.
                            val replaceAll = !hadVkSession || personalHashList.size >= VkRoomPool.MAX
                            val count = if (replaceAll) VkRoomPool.MAX else VkRoomPool.MAX - personalHashList.size
                            val created = VkCallHashGenerator.generateHashes(context, count).getOrThrow()
                            val updated = if (replaceAll) {
                                created.distinct().take(VkRoomPool.MAX)
                            } else {
                                (personalHashList + created).distinct().take(VkRoomPool.MAX)
                            }
                            check(updated.size == VkRoomPool.MAX) { "VK создал не все личные ссылки" }
                            val newPersonalHashes = updated.joinToString(",")
                            val latest = profilesStore.getProfileOnce(profile.id) ?: error("Подключение удалено.")
                            val keepManagedSource = latest.vkHashSource != VKHashSource.PERSONAL
                            val savedProfile = if (keepManagedSource) {
                                latest.copy(personalVkHashes = newPersonalHashes)
                            } else {
                                latest.copy(
                                    vkHashes = newPersonalHashes,
                                    useGlobalHashes = false,
                                    vkHashSource = VKHashSource.PERSONAL,
                                    personalVkHashes = newPersonalHashes,
                                )
                            }
                            check(profilesStore.saveIfUnchanged(latest, savedProfile)) { "Подключение изменилось. Повторите попытку." }
                            created.forEach { hash ->
                                VKLocalRoomArchive.record(context, listOf(hash), "android-created:${profile.id}")
                            }
                            VKCreatedRoomSync.capture(context, savedProfile, created)
                            effectiveSource = savedProfile.vkHashSource
                            personalHashes = newPersonalHashes
                            val successMessage = when {
                                keepManagedSource && replaceAll && personalHashList.isEmpty() ->
                                    "Личные VK-хеши созданы и сохранены отдельно"
                                keepManagedSource && replaceAll -> "Личные VK-хеши обновлены"
                                keepManagedSource -> "Недостающие личные VK-хеши добавлены"
                                replaceAll && personalHashList.isEmpty() -> "VK-хеши созданы"
                                replaceAll -> "VK-хеши обновлены"
                                else -> "Недостающие VK-хеши добавлены"
                            }
                            message = successMessage
                            Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
                            }
                        }.onFailure {
                            messageIsError = true
                            message = it.message ?: "Не удалось настроить VK"
                        }
                        busy = false
                    }
                },
            )
            if (personalHashList.isNotEmpty() && effectiveSource != VKHashSource.PERSONAL) {
                SLSecondaryButton("Использовать личный VK", onClick = {
                    scope.launch {
                        val latest = profilesStore.getProfileOnce(profile.id) ?: return@launch
                        val updated = latest.copy(
                            vkHashes = personalHashes,
                            personalVkHashes = personalHashes,
                            useGlobalHashes = false,
                            vkHashSource = VKHashSource.PERSONAL,
                            serverVK = latest.assignmentForLocalChoice(),
                        )
                        if (!profilesStore.saveIfUnchanged(latest, updated)) {
                            messageIsError = true
                            message = "Подключение изменилось. Откройте его заново."
                            return@launch
                        }
                        profilesStore.applyProfile(context, updated.id)
                        effectiveSource = VKHashSource.PERSONAL
                        message = "Личный VK выбран для следующего запуска"
                    }
                })
            }
            if (effectiveSource != VKHashSource.PERSONAL) {
                Text(
                    "Создание личных ссылок не меняет источник подключения. Выберите «Использовать личный VK», чтобы применить их при следующем запуске.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
            androidx.compose.material3.OutlinedButton(
                onClick = {
                    busy = true
                    scope.launch {
                        ProfileSyncCoordinator.withSessionEditing(context, profile.id) {
                            personalResults = HashCheckHelper.checkHashes(
                                context,
                                personalHashList.mapIndexed { index, hash -> index + 1 to hash },
                                vkAnonPath = vkPath,
                                authorizationMode = VKAuthorizationMode.AUTHORIZED,
                            ) { slot, result ->
                                scope.launch(Dispatchers.Main) { personalResults = personalResults + (slot to result) }
                            }
                        }
                        busy = false
                    }
                },
                enabled = personalHashList.isNotEmpty() && !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("Проверить личные ссылки") }
            if (message.isNotBlank()) {
                Text(message, color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp))
            }
            Text(
                "Проверка не запускает VPN. VK может запросить капчу или временно ограничить слишком частые проверки.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    personalHashToReplace?.let { slot ->
        SLConfirmationDialog(
            title = "Пересоздать личную ссылку $slot?",
            message = "Будет заменена только ссылка $slot. Остальные личные ссылки не изменятся. Новая ссылка начнёт использоваться при следующем подключении.",
            confirmTitle = "Пересоздать",
            onDismiss = { personalHashToReplace = null },
            onConfirm = {
                personalHashToReplace = null
                scope.launch {
                    busy = true
                    message = ""
                    messageIsError = false
                    runCatching {
                        ProfileSyncCoordinator.withSessionEditing(context, profile.id) {
                        if (!VkAuthWebViewManager.hasVkAuthorization()) {
                            VkAuthWebViewManager.loginOnly(context).getOrThrow()
                        }
                        check(slot in 1..personalHashList.size) {
                            "Выбранная личная ссылка больше не существует"
                        }
                        val replacement = VkCallHashGenerator.generateHashes(context, 1)
                            .getOrThrow()
                            .firstOrNull()
                            ?.trim()
                            .orEmpty()
                        check(replacement.isNotBlank()) { "VK не создал новую ссылку" }
                        val otherHashes = personalHashList.filterIndexed { index, _ -> index != slot - 1 }
                        check(replacement !in otherHashes) { "VK вернул уже существующую ссылку. Повторите попытку." }
                        val updated = personalHashList.toMutableList().apply {
                            this[slot - 1] = replacement
                        }
                        val newPersonalHashes = updated.joinToString(",")
                        val latest = profilesStore.getProfileOnce(profile.id) ?: error("Подключение удалено.")
                        val savedProfile = if (latest.vkHashSource == VKHashSource.PERSONAL) {
                            latest.copy(
                                vkHashes = newPersonalHashes,
                                useGlobalHashes = false,
                                personalVkHashes = newPersonalHashes,
                            )
                        } else {
                            latest.copy(personalVkHashes = newPersonalHashes)
                        }
                        check(profilesStore.saveIfUnchanged(latest, savedProfile)) { "Подключение изменилось. Повторите попытку." }
                        VKLocalRoomArchive.record(context, listOf(replacement), "android-created:${profile.id}")
                        VKCreatedRoomSync.capture(context, savedProfile, listOf(replacement))
                        effectiveSource = savedProfile.vkHashSource
                        personalHashes = newPersonalHashes
                        val successMessage = "Личная ссылка $slot пересоздана"
                        personalResults = personalResults + (
                            slot to HashCheckResult(replacement, "ok", successMessage)
                        )
                        }
                    }.onFailure { error ->
                        val errorMessage = error.message ?: "Не удалось пересоздать личную ссылку $slot"
                        personalResults = personalResults + (
                            slot to HashCheckResult(
                                personalHashList.getOrElse(slot - 1) { "" },
                                "error",
                                errorMessage,
                            )
                        )
                    }
                    busy = false
                }
            },
        )
    }
}

internal fun serverVkPolicyAllowed(profile: ConnectionProfile): Boolean {
    val assignedSource = VKHashSource.fromStored(profile.serverVK.managedSource)
    return profile.vkHashSource == VKHashSource.SERVER ||
        assignedSource == VKHashSource.SERVER ||
        (profile.vkHashSource == VKHashSource.UNSPECIFIED && assignedSource == VKHashSource.UNSPECIFIED)
}

@Composable
private fun ShadowServerVkScreen(
    profile: ConnectionProfile,
    profilesStore: ProfilesStore,
    canEditTechnical: Boolean,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val activeVkSource by TunnelManager.activeVkSource.collectAsStateWithLifecycle()
    val saved = profile.serverVK
    val deviceId = remember(context) { DeviceIdentity.stableUuid(context) }
    val defaultEndpoint = remember(profile.peer) {
        ServerVKClient.defaultEndpoint(profile.peer).orEmpty()
    }
    val configuredEndpoint = saved.pendingEndpoint.ifBlank { saved.endpoint.ifBlank { defaultEndpoint } }
    var endpoint by remember(profile.id, configuredEndpoint, canEditTechnical) {
        androidx.compose.runtime.mutableStateOf(configuredEndpoint)
    }
    var busy by remember { androidx.compose.runtime.mutableStateOf(false) }
    var message by remember { androidx.compose.runtime.mutableStateOf("") }
    var messageIsError by remember { androidx.compose.runtime.mutableStateOf(false) }
    var serverHashResults by remember(profile.id) {
        androidx.compose.runtime.mutableStateOf<Map<Int, HashCheckResult>>(emptyMap())
    }
    var checkingServerHashes by remember { androidx.compose.runtime.mutableStateOf(false) }
    var confirmReplace by remember { androidx.compose.runtime.mutableStateOf(false) }
    var confirmNewAttempt by remember { androidx.compose.runtime.mutableStateOf(false) }
    val hashes = saved.hashList()
    val poolLimit = saved.effectiveRoomPoolLimit()
    val hasPending = saved.pendingRequest.isNotBlank()
    // Personal VK and WorkSpace can always be selected locally. Server VK is
    // selectable only when the broker assigned it (remembered in managedSource
    // after the user temporarily chose a local source).
    val serverPolicyAllowed = serverVkPolicyAllowed(profile)
    val assignedSource = VKHashSource.fromStored(profile.serverVK.managedSource)

    LaunchedEffect(profile.id, profile.peer) {
        if (ServerVKClient.managedEndpoint(profile.serverVK.endpoint, profile.peer) != null) {
            busy = true
            runCatching {
                ManagedVkPolicyResolver.refresh(context, profilesStore, profile)
            }.onFailure { error ->
                messageIsError = true
                message = error.message ?: "Не удалось получить выбор VK с сервера"
            }
            busy = false
        }
    }

    LaunchedEffect(profile.id, deviceId, saved.deviceId) {
        if (saved.deviceId != deviceId) {
            // Hash ownership and pending receipts are device-bound. A build-67
            // random broker UUID must never be reused after identity unification.
            profilesStore.saveProfile(profile.copy(serverVK = saved.copy(
                enabled = false,
                hashes = "",
                deviceId = deviceId,
                pendingRequest = "",
                pendingOperation = "",
                pendingEndpoint = "",
            )))
        }
    }

    fun runOperation(operation: String, retry: Boolean = false) {
        if (busy) return
        if (!serverPolicyAllowed) {
            messageIsError = true
            message = "VK сервера доступны только по назначению администратора. Личный VK и WorkSpace доступны отдельно."
            return
        }
        val rawEndpoint = (if (canEditTechnical) endpoint else configuredEndpoint).trim()
        if (ServerVKClient.managedEndpoint(rawEndpoint, profile.peer) == null) {
            messageIsError = true
            message = "Адрес управления должен совпадать с сервером VPN. Используйте $defaultEndpoint."
            return
        }
        if (operation == "turn" && saved.endpoint != rawEndpoint) {
            messageIsError = true
            message = "Для проверки используйте сохранённый адрес. После изменения сначала создайте новый набор."
            return
        }
        val requestId = if (retry && saved.pendingRequest.isNotBlank()) saved.pendingRequest
            else UUID.randomUUID().toString().lowercase()
        val operationSettings = saved.copy(deviceId = deviceId).let { current ->
            if (operation == "turn") current else current.copy(
                pendingRequest = requestId,
                pendingOperation = operation,
                pendingEndpoint = rawEndpoint,
            )
        }
        scope.launch {
            busy = true
            message = ""
            messageIsError = false
            val connection = ServerVKConnection(profile.peer, rawEndpoint, profile.password, deviceId, operationSettings.hashList())
            runCatching {
                if (operation != "turn") {
                    check(profilesStore.saveIfUnchanged(profile, profile.copy(serverVK = operationSettings))) {
                        "Параметры подключения изменились. Повторите попытку."
                    }
                }
                if (operation == "turn") {
                    check(hashes.isNotEmpty()) { "Сначала создайте хеши этого устройства" }
                    checkingServerHashes = true
                    serverHashResults = emptyMap()
                    hashes.forEachIndexed { index, hash ->
                        val slot = index + 1
                        serverHashResults = serverHashResults + (
                            slot to HashCheckResult(hash, "checking", "Проверяем TURN-доступ…")
                        )
                        runCatching { ServerVKClient.seed(connection, hash) }
                            .onSuccess {
                                serverHashResults = serverHashResults + (
                                    slot to HashCheckResult(hash, "ok", "TURN-доступ получен")
                                )
                            }
                            .onFailure { error ->
                                serverHashResults = serverHashResults + (
                                    slot to HashCheckResult(
                                        hash,
                                        "error",
                                        error.message ?: "Не удалось получить TURN-доступ",
                                    )
                                )
                            }
                    }
                    checkingServerHashes = false
                    ""
                } else {
                    val reply = ServerVKClient.request(connection, operation, requestId)
                    val replyLimit = VkRoomPool.effectiveLimit(reply.roomPoolLimit ?: poolLimit)
                    check(reply.hashes.isNotEmpty() && reply.hashes.size <= replyLimit) { "Сервер вернул неверный набор хешей" }
                    val latest = profilesStore.getProfileOnce(profile.id) ?: error("Подключение удалено")
                    check(latest.peer == profile.peer && latest.password == profile.password && latest.serverVK.pendingRequest == requestId) {
                        "Настройки подключения изменились; ответ не применён"
                    }
                    val responseHashes = if (operation == "replace") {
                        reply.hashes
                    } else {
                        VkRoomPool.merge(operationSettings.hashList(), reply.hashes, replyLimit)
                    }
                    check(VkRoomPool.isReady(responseHashes, replyLimit)) {
                        "Сервер вернул неверный набор хешей"
                    }
                    val updated = latest.serverVK.copy(
                        endpoint = rawEndpoint,
                        enabled = true,
                        hashes = responseHashes.joinToString(","),
                        deviceId = deviceId,
                        pendingRequest = "",
                        pendingOperation = "",
                        pendingEndpoint = "",
                        roomPoolLimit = reply.roomPoolLimit ?: saved.roomPoolLimit,
                    )
                    check(profilesStore.saveIfUnchanged(latest, latest.copy(serverVK = updated))) { "Параметры подключения изменились." }
                    serverHashResults = emptyMap()
                    if (responseHashes.size == replyLimit) {
                        "Набор из ${replyLimit} хешей ${if (operation == "replace") "обновлён" else "готов"}. Он будет использован при следующем подключении."
                    } else {
                        "Сохранено ${reply.hashes.size} из $replyLimit. Нажмите «Дополнить до $replyLimit хешей»."
                    }
                }
            }.onSuccess { message = it }.onFailure { error ->
                checkingServerHashes = false
                messageIsError = true
                message = error.message ?: "VK сервера недоступен. Старые хеши сохранены."
            }
            busy = false
        }
    }

    ShadowLinkDetailFrame("VK сервера", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SLCard {
                Text("Cookies VK остаются на сервере", fontWeight = FontWeight.SemiBold)
                Text(
                    "Этот телефон получает собственные хеши (до $poolLimit) и временные TURN-данные. Вход пользователя в VK не требуется.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SLSectionTitle("Сервер", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                if (!canEditTechnical) SLValueRow("HTTPS-адрес VK сервера", configuredEndpoint)
                else ShadowLabeledFormField(
                    "HTTPS-адрес VK сервера",
                    endpoint,
                    { endpoint = it },
                    emptyHint = "https://сервер:8443/v1/vk",
                )
            }
            SLSectionTitle("Хеши устройства", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                Text(
                    if (running) "Сейчас используется: ${vkSourceTitle(activeVkSource)}" else "VPN сейчас не подключён",
                    color = if (running && activeVkSource == VKHashSource.SERVER.storedValue) {
                        MaterialTheme.colorScheme.tertiary
                    } else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "При следующем подключении: ${vkSourceTitle(profile.vkHashSource.storedValue)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text("VK сервера для подключения", fontWeight = FontWeight.Medium)
                    Text(
                        when {
                            !serverPolicyAllowed -> "Не используется: администратор выбрал другой источник"
                            hashes.size == poolLimit -> "Используется автоматически при подключении"
                            else -> "Набор будет получен автоматически при подключении"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Сохранено хешей: ${hashes.size} из $poolLimit", modifier = Modifier.padding(vertical = 8.dp))
                hashes.forEachIndexed { index, hash ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            "Хеш ${index + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(
                                hash,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        serverHashResults[index + 1]?.let { result ->
                            Text(
                                result.message,
                                color = when (result.status) {
                                    "ok" -> MaterialTheme.colorScheme.tertiary
                                    "checking" -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.error
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (result.status == "ok") FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
            if (!serverPolicyAllowed) {
                Text(
                    if (assignedSource != VKHashSource.UNSPECIFIED) {
                        "VK сервера доступны только по назначению администратора. Сейчас назначен ${vkSourceTitle(assignedSource.storedValue)}; личный VK и WorkSpace можно использовать отдельно."
                    } else {
                        "VK сервера ещё не назначены администратором. Личный VK и WorkSpace доступны отдельно."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
            SLPrimaryButton(
                title = when {
                    busy -> "Связываемся с сервером…"
                    hashes.size == poolLimit -> "Пересоздать мои хеши"
                    hashes.isNotEmpty() -> "Дополнить до $poolLimit хешей"
                    else -> "Создать мои хеши"
                },
                enabled = !busy && serverPolicyAllowed,
                onClick = {
                    when {
                        hashes.size == poolLimit -> confirmReplace = true
                        hasPending -> confirmNewAttempt = true
                        else -> runOperation("create")
                    }
                },
            )
            if (hashes.isNotEmpty() && profile.vkHashSource != VKHashSource.SERVER && serverPolicyAllowed) {
                SLSecondaryButton("Использовать VK сервера", onClick = {
                    scope.launch {
                        val latest = profilesStore.getProfileOnce(profile.id) ?: return@launch
                        if (!serverVkPolicyAllowed(latest) || latest.serverVK.hashList().isEmpty()) {
                            messageIsError = true
                            message = "VK сервера больше недоступен для этого подключения."
                            return@launch
                        }
                        val updated = latest.copy(
                            vkHashSource = VKHashSource.SERVER,
                            useGlobalHashes = false,
                            serverVK = latest.serverVK.copy(
                                managedSource = latest.serverVK.managedSource.ifBlank { latest.vkHashSource.storedValue },
                            ),
                        )
                        if (!profilesStore.saveIfUnchanged(latest, updated)) {
                            messageIsError = true
                            message = "Подключение изменилось. Откройте его заново."
                            return@launch
                        }
                        profilesStore.applyProfile(context, updated.id)
                        message = "VK сервера выбран для следующего запуска"
                    }
                })
            }
            androidx.compose.material3.OutlinedButton(
                onClick = { runOperation("turn") },
                enabled = !busy && serverPolicyAllowed && hashes.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text(if (checkingServerHashes) "Проверяем…" else "Проверить все ${hashes.size} из $poolLimit") }
            if (hasPending) {
                androidx.compose.material3.OutlinedButton(
                    onClick = { runOperation(saved.pendingOperation.ifBlank { "create" }, retry = true) },
                    enabled = !busy && serverPolicyAllowed,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Проверить предыдущую операцию") }
                androidx.compose.material3.TextButton(
                    onClick = { confirmNewAttempt = true },
                    enabled = !busy && serverPolicyAllowed,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Разрешить новую попытку") }
            }
            if (message.isNotBlank()) {
                Text(
                    message,
                    color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
            Text(
                "Личные VK-хеши хранятся отдельно. Новый набор применяется при следующем подключении и не отключает работающий VPN. Хеши других устройств не меняются.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmReplace) {
        SLConfirmationDialog(
            title = "Пересоздать хеши этого телефона?",
            message = if (hasPending) {
                "Есть незавершённая предыдущая операция. Сервер создаст отдельный набор из $poolLimit новых хешей; старый набор сохранится до успешного ответа. Работающий VPN не отключится."
            } else {
                "Сервер создаст $poolLimit новых хешей. Старый набор сохранится до успешной проверки всего набора. Работающий VPN не отключится."
            },
            confirmTitle = "Пересоздать",
            onDismiss = { confirmReplace = false },
            onConfirm = { confirmReplace = false; runOperation("replace") },
        )
    }
    if (confirmNewAttempt) {
        SLConfirmationDialog(
            title = "Начать отдельную попытку?",
            message = "Предыдущий звонок мог быть создан, даже если ответ потерялся. Новая попытка может создать ещё один; автоматически это не выполняется.",
            confirmTitle = "Новая попытка",
            onDismiss = { confirmNewAttempt = false },
            onConfirm = {
                confirmNewAttempt = false
                scope.launch {
                    val latest = profilesStore.getProfileOnce(profile.id) ?: return@launch
                    profilesStore.saveProfile(latest.copy(serverVK = latest.serverVK.copy(
                        pendingRequest = "", pendingOperation = "", pendingEndpoint = "",
                    )))
                    messageIsError = false
                    message = "Можно начать новую попытку. Сохранённые хеши не изменены."
                }
            },
        )
    }
}

@Composable
private fun ShadowLatencyComparisonScreen(
    settingsStore: SettingsStore,
    profiles: List<ConnectionProfile>,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val globalHashes by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    var checkingAll by remember { androidx.compose.runtime.mutableStateOf(false) }

    fun check(profile: ConnectionProfile, finished: (() -> Unit)? = null) {
        if (com.wdtt.client.ProfileDiagnostics.isRunning(profile.id)) return
        val hashes = profile.effectiveVkHashes(globalHashes)
        TunnelManager.scope.launch {
            com.wdtt.client.ProfileDiagnostics.run(context, profile, hashes)
            withContext(Dispatchers.Main) { finished?.invoke() }
        }
    }

    ShadowLinkDetailFrame("Сравнение задержек", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (profiles.isEmpty()) {
                SLCard { Text("Нет подключений для проверки", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                profiles.forEach { profile ->
                    val state = com.wdtt.client.ProfileDiagnostics.states[profile.id]
                    val checking = state?.let { it.running || it.requested } == true
                    val rtt = state?.verdict?.facts?.get("rtt_ms")?.toLongOrNull()
                    val failed = state?.verdict?.severity == com.wdtt.client.DiagSeverity.ERROR
                    SLCard {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(profile.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                                Text(profile.peer, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                when {
                                    checking -> Text("Проверяем TURN и рукопожатие…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                    rtt != null -> Text("$rtt мс", color = latencyColor(rtt), fontWeight = FontWeight.SemiBold)
                                    failed -> Text(state?.verdict?.title ?: "Не удалось проверить", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                                    (state?.finishedAtMs ?: 0L) > 0L -> Text(
                                        state?.verdict?.title ?: "Проверка завершена",
                                        color = diagnosticStatusColor(state?.verdict?.severity),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                            androidx.compose.material3.TextButton(
                                onClick = { check(profile) },
                                enabled = !checking && !running && !checkingAll,
                            ) { Text(if (checking) "…" else "Проверить") }
                        }
                    }
                }
            }
            SLPrimaryButton(
                title = if (checkingAll) "Проверяем…" else "Проверить все",
                enabled = profiles.isNotEmpty() && !running && !checkingAll,
                onClick = {
                    checkingAll = true
                    TunnelManager.scope.launch {
                        profiles.forEach { profile ->
                            val hashes = profile.effectiveVkHashes(globalHashes)
                            com.wdtt.client.ProfileDiagnostics.run(context, profile, hashes)
                        }
                        withContext(Dispatchers.Main) { checkingAll = false }
                    }
                },
            )
            Text(
                if (running) "Остановите VPN, чтобы сравнить подключения." else "Проверка запускает реальное получение TURN-доступа и рукопожатие, не меняя выбранное подключение.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun latencyColor(milliseconds: Long): Color = when {
    milliseconds < 1_000 -> MaterialTheme.colorScheme.tertiary
    milliseconds < 3_000 -> shadowWarningColor()
    else -> MaterialTheme.colorScheme.error
}

@Composable
private fun diagnosticStatusColor(severity: com.wdtt.client.DiagSeverity?): Color = when (severity) {
    com.wdtt.client.DiagSeverity.OK -> MaterialTheme.colorScheme.tertiary
    com.wdtt.client.DiagSeverity.WARN -> shadowWarningColor()
    com.wdtt.client.DiagSeverity.ERROR -> MaterialTheme.colorScheme.error
    null -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun shadowWarningColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() > .5f) Color(0xFF9B6500) else Color(0xFFF4BC67)

private data class DMParticle(
    val y: Float, val sphereRadius: Float,
    val baseCos: Float, val baseSin: Float,
    val yWaveCos: Float, val yWaveSin: Float,
    val lightCos: Float, val lightSin: Float,
    val scatter: Float, val scatterCos: Float, val scatterSin: Float, val scatterSin2: Float,
)
private data class DMSymbolParticle(
    val x: Float, val y: Float, val delay: Float,
    val driftCos: Float, val driftSin: Float, val shield: Boolean,
)
private data class DMVector(val x: Float, val y: Float, val z: Float)

private data class DMCubic(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val x2: Float, val y2: Float, val x3: Float, val y3: Float,
) {
    fun point(t: Float): Pair<Float, Float> {
        val u = 1f - t
        return Pair(
            u * u * u * x0 + 3f * u * u * t * x1 + 3f * u * t * t * x2 + t * t * t * x3,
            u * u * u * y0 + 3f * u * u * t * y1 + 3f * u * t * t * y2 + t * t * t * y3,
        )
    }
}

private val dmShieldCurves = listOf(
    DMCubic(0f, -43f, 12f, -36f, 23f, -33f, 35f, -29f),
    DMCubic(35f, -29f, 35f, -10f, 36f, 0f, 31f, 13f),
    DMCubic(31f, 13f, 25f, 29f, 10f, 40f, 0f, 46f),
    DMCubic(0f, 46f, -10f, 40f, -25f, 29f, -31f, 13f),
    DMCubic(-31f, 13f, -36f, 0f, -35f, -10f, -35f, -29f),
    DMCubic(-35f, -29f, -23f, -33f, -12f, -36f, 0f, -43f),
)

@Composable
private fun DarkMatterOrb(
    active: Boolean,
    busy: Boolean,
    failed: Boolean,
    style: String,
    colorMode: String,
    motionMode: String,
    quality: String,
    routesEnabled: Boolean,
    stats: String,
    showShield: Boolean,
) {
    var clock by remember { mutableFloatStateOf(0f) }
    val visible by com.wdtt.client.LocalUiVisibility.current.collectAsStateWithLifecycle()
    if (!visible) return
    com.wdtt.client.VisibleEffect(motionMode, quality, busy) {
        if (motionMode == "disabled") return@VisibleEffect
        var previous = 0L
        var frameIndex = 0
        while (true) {
            withFrameNanos { now ->
                frameIndex++
                val renderFrame = quality != "economical" || frameIndex % 2 == 0
                if (previous != 0L && motionMode != "disabled" && renderFrame) {
                    val delta = ((now - previous) / 1_000_000_000f).coerceIn(0f, .04f)
                    val motionScale = if (motionMode == "simplified") .12f else 1f
                    clock += delta * (if (busy) 1.4f else .95f) * motionScale
                }
                if (renderFrame) previous = now
            }
        }
    }
    val targetEnergy = when { active -> 1f; busy -> .8f; failed -> .45f; else -> 0f }
    val energy by animateFloatAsState(targetEnergy, tween(800, easing = CubicBezierEasing(.2f, 0f, .2f, 1f)), label = "dark_matter_energy")
    val targetAssembly = if (active && showShield) 1f else 0f
    val assembly by animateFloatAsState(targetAssembly, tween(if (targetAssembly > 0f) 1000 else 750, easing = LinearEasing), label = "dark_matter_shield")
    val accent = when {
        failed -> Color(0xFFF0AE5C)
        colorMode == "emerald" -> Color(0xFF62EFC6)
        colorMode == "violet" -> Color(0xFFB290FF)
        colorMode == "silver" -> Color(0xFFD7E4F5)
        colorMode == "blue" -> Color(0xFF82BEFF)
        active -> Color(0xFFE1F3FF) // Ice Blue, matched to the approved iOS screen.
        busy -> Color(0xFFB7DBFF)
        else -> Color(0xFF707E95)
    }
    val routeActivity = remember { Animatable(0f) }
    LaunchedEffect(stats, active, busy, routesEnabled) {
        if (!routesEnabled || (!active && !busy)) {
            routeActivity.snapTo(0f)
        } else {
            routeActivity.snapTo(if (busy) .5f else 1f)
            routeActivity.animateTo(if (busy) .5f else .12f, tween(950, easing = LinearEasing))
        }
    }
    val sphereParticles = remember {
        val count = 3000
        val golden = 2.39996323
        List(count) { index ->
            val y = (1.0 - 2.0 * (index + .5) / count).toFloat()
            val angle = index * golden
            val phase = index * 1.732
            val lightPhase = angle * 2.0 + y * 7.0
            DMParticle(
                y = y,
                sphereRadius = sqrt(max(0f, 1f - y * y)),
                baseCos = cos(angle).toFloat(), baseSin = sin(angle).toFloat(),
                yWaveCos = cos(y * 5.0).toFloat(), yWaveSin = sin(y * 5.0).toFloat(),
                lightCos = cos(lightPhase).toFloat(), lightSin = sin(lightPhase).toFloat(),
                scatter = sin(index * 78.233).pow(2.0).toFloat(),
                scatterCos = cos(phase).toFloat(), scatterSin = sin(phase).toFloat(),
                scatterSin2 = sin(phase * 2.0).toFloat(),
            )
        }
    }
    val symbolParticles = remember {
        buildList {
            repeat(420) { index ->
                val normalized = index / 420f
                val curvePosition = normalized * dmShieldCurves.size
                val curveIndex = minOf(dmShieldCurves.lastIndex, curvePosition.toInt())
                val point = dmShieldCurves[curveIndex].point(curvePosition - curveIndex)
                val contour = if (index % 3 == 0) .91f else 1f
                val angle = index * 2.399963
                add(DMSymbolParticle(point.first * contour / 132f, point.second * contour / 132f,
                    sin(index * 78.233).pow(2.0).toFloat(), cos(angle).toFloat(), sin(angle).toFloat(), true))
            }
            repeat(130) { index ->
                val progress = index / 129f
                val first = progress < .36f
                val t = if (first) progress / .36f else (progress - .36f) / .64f
                val sx = if (first) -18f else -5f; val sy = if (first) 0f else 13f
                val ex = if (first) -5f else 21f; val ey = if (first) 13f else -17f
                val jitter = (index % 5 - 2) * .75f
                val angle = index * 2.39996
                add(DMSymbolParticle((sx + (ex - sx) * t + jitter) / 132f,
                    (sy + (ey - sy) * t - jitter * .7f) / 132f,
                    sin(index * 19.33).pow(2.0).toFloat(), cos(angle).toFloat(), sin(angle).toFloat(), false))
            }
        }
    }
    // One native drawPoints call per visual bucket replaces thousands of
    // individual Canvas drawCircle calls while preserving all 3,000 points.
    val spherePointData = remember { Array(9 * 16) { FloatArray(6000) } }
    val spherePointCounts = remember { IntArray(9 * 16) }
    val spherePaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            strokeCap = AndroidPaint.Cap.ROUND
        }
    }
    // shield, check and their dark halo; 12 opacity x 10 radius buckets each.
    val symbolPointData = remember { Array(3 * 12 * 10) { FloatArray(1100) } }
    val symbolPointCounts = remember { IntArray(3 * 12 * 10) }
    val symbolPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            strokeCap = AndroidPaint.Cap.ROUND
        }
    }
    val frontPower = remember { FloatArray(257) { (it / 256.0).pow(1.6).toFloat() } }
    val routeArcs = remember {
        fun vector(latitude: Double, longitude: Double): DMVector = DMVector(
            (cos(latitude) * cos(longitude)).toFloat(),
            sin(latitude).toFloat(),
            (cos(latitude) * sin(longitude)).toFloat(),
        )
        List(30) { index ->
            val i = index.toDouble()
            val a = vector(sin(i * 3.18 + .8) * .95, i * 2.39996)
            val b = vector(cos(i * 2.12) * 1.05, i * 2.39996 + 1.6 + .6 * sin(i))
            val dot = (a.x * b.x + a.y * b.y + a.z * b.z).coerceIn(-.9999f, .9999f).toDouble()
            val angle = kotlin.math.acos(dot)
            val angleSine = sin(angle)
            List(76) { segment ->
                val progress = segment / 75.0
                val first = sin((1.0 - progress) * angle) / angleSine
                val second = sin(progress * angle) / angleSine
                DMVector(
                    (a.x * first + b.x * second).toFloat(),
                    (a.y * first + b.y * second).toFloat(),
                    (a.z * first + b.z * second).toFloat(),
                )
            }
        }
    }

    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
        val c = center
        val referenceRadius = 132.dp.toPx()
        val baseRadius = minOf(size.width * .36f, size.height * .39f, referenceRadius)
        val classicStyle = style == "cloud" || style == "silentTransition"
        val scatterEnvelope = if (classicStyle) 1f else 1f + (1f - energy) * .85f
        val safeRadius = size.minDimension * .5f / (scatterEnvelope * 1.24f)
        val radius = minOf(baseRadius, safeRadius)
        val densityScale = density

        if (energy > .001f) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(accent.copy(alpha = .09f * energy), accent.copy(alpha = .025f * energy), Color.Transparent),
                    center = c,
                    radius = radius * 1.6f,
                ), radius = radius * 1.6f, center = c,
            )
        }

        val rotation = clock * if (busy) .43f else .168f
        val rotationCos = cos(rotation.toDouble()).toFloat(); val rotationSin = sin(rotation.toDouble()).toFloat()
        val tilt = .34f + .12f * sin((clock * .27f).toDouble()).toFloat()
        val tiltCos = cos(tilt.toDouble()).toFloat(); val tiltSin = sin(tilt.toDouble()).toFloat()
        val waveCos = cos((clock * .8f).toDouble()).toFloat(); val waveSin = sin((clock * .8f).toDouble()).toFloat()
        val lightClockCos = cos((clock * 3f).toDouble()).toFloat(); val lightClockSin = sin((clock * 3f).toDouble()).toFloat()
        spherePointCounts.fill(0)
        sphereParticles.forEach { particle ->
            val y = particle.y
            val delta = .18f * (particle.yWaveSin * waveCos + particle.yWaveCos * waveSin)
            val delta2 = delta * delta
            val deltaSin = delta * (1f - delta2 / 6f)
            val deltaCos = 1f - delta2 * .5f
            val angleCos = particle.baseCos * deltaCos - particle.baseSin * deltaSin
            val angleSin = particle.baseSin * deltaCos + particle.baseCos * deltaSin
            val scatter = if (classicStyle) 0f else (1f - energy) * (.2f + particle.scatter * .65f)
            val x = angleCos * particle.sphereRadius + particle.scatterCos * scatter
            val renderY = y + particle.scatterSin2 * scatter
            val z = angleSin * particle.sphereRadius + particle.scatterSin * scatter
            val xx = x * rotationCos - z * rotationSin
            var zz = x * rotationSin + z * rotationCos
            val yy = renderY * tiltCos - zz * tiltSin
            zz = renderY * tiltSin + zz * tiltCos
            val perspective = 1f / (1f - zz * .19f)
            val front = ((zz + 1f) * .5f).coerceIn(0f, 1f)
            val twoDeltaSin = 2f * deltaSin * deltaCos
            val twoDeltaCos = deltaCos * deltaCos - deltaSin * deltaSin
            val adjustCos = twoDeltaCos * lightClockCos + twoDeltaSin * lightClockSin
            val adjustSin = twoDeltaSin * lightClockCos - twoDeltaCos * lightClockSin
            val lightWave = (.5f + .5f * (particle.lightCos * adjustCos - particle.lightSin * adjustSin)).coerceIn(0f, 1f)
            val light2 = lightWave * lightWave
            val light4 = light2 * light2
            val light = light4 * light4 * light4 * .65f * energy
            val dotRadius = (.42f + .75f * front + .55f * light) * perspective * densityScale
            val frontIndex = (front * 256f).roundToInt().coerceIn(0, 256)
            val alpha = ((.07f + .65f * frontPower[frontIndex] + light * .65f) * (.25f + .75f * energy)).coerceIn(0f, 1f)
            val radiusBucket = (((dotRadius.coerceAtLeast(.5f) - .5f) / .65f).roundToInt()).coerceIn(0, 8)
            val alphaBucket = (alpha * 15f).roundToInt().coerceIn(0, 15)
            val bucket = alphaBucket * 9 + radiusBucket
            val offset = spherePointCounts[bucket]
            spherePointData[bucket][offset] = c.x + xx * radius * perspective
            spherePointData[bucket][offset + 1] = c.y + yy * radius * perspective
            spherePointCounts[bucket] = offset + 2
        }
        drawIntoCanvas { canvas ->
            spherePaint.color = accent.toArgb()
            spherePointCounts.forEachIndexed { bucket, count ->
                if (count == 0) return@forEachIndexed
                val alphaBucket = bucket / 9
                val radiusBucket = bucket % 9
                spherePaint.alpha = (((alphaBucket + .5f) / 16f) * 255f).roundToInt()
                spherePaint.strokeWidth = 2f * (.5f + radiusBucket * .65f)
                canvas.nativeCanvas.drawPoints(spherePointData[bucket], 0, count, spherePaint)
            }
        }

        val routeCount = when {
            !routesEnabled -> 0
            busy && routeActivity.value >= .015f -> 4
            active && routeActivity.value >= .015f -> (1 + (routeActivity.value * 4f).toInt()).coerceAtMost(5)
            else -> 0
        }
        if (routeCount > 0) {
            fun projectRoute(value: DMVector): Triple<Offset, Float, Float> {
                val xx = value.x * rotationCos - value.z * rotationSin
                var zz = value.x * rotationSin + value.z * rotationCos
                val yy = value.y * tiltCos - zz * tiltSin
                zz = value.y * tiltSin + zz * tiltCos
                val perspective = 1f / (1f - zz * .19f)
                return Triple(
                    Offset(c.x + xx * radius * perspective, c.y + yy * radius * perspective),
                    zz,
                    perspective,
                )
            }
            repeat(routeCount) { routeIndex ->
                val arc = routeArcs[(routeIndex + (clock * .07f).toInt()) % routeArcs.size]
                val routePath = Path()
                var drawing = false
                arc.forEach { value ->
                    val projected = projectRoute(value)
                    if (projected.second >= -.05f) {
                        if (drawing) routePath.lineTo(projected.first.x, projected.first.y)
                        else routePath.moveTo(projected.first.x, projected.first.y)
                        drawing = true
                    } else {
                        drawing = false
                    }
                }
                drawPath(
                    routePath,
                    color = accent.copy(alpha = .16f * routeActivity.value),
                    style = Stroke(width = .55f * densityScale, cap = StrokeCap.Round),
                )
                val forward = routeIndex % 2 == 0
                val phase = (clock * .23f + routeIndex * .19f) % 1f
                val head = ((if (forward) phase else 1f - phase) * 75f).toInt().coerceIn(0, 75)
                repeat(7) { trail ->
                    val pointIndex = (head + if (forward) -trail else trail).coerceIn(0, 75)
                    val projected = projectRoute(arc[pointIndex])
                    if (projected.second >= 0f) {
                        val fade = 1f - trail / 7f
                        drawCircle(
                            color = (if (forward) accent else Color(0xFFE1F8FF))
                                .copy(alpha = fade * fade * routeActivity.value),
                            radius = (1.2f + fade * fade * 2.4f) * densityScale,
                            center = projected.first,
                        )
                    }
                }
            }
        }

        if (assembly > .001f) {
            val symbolScale = radius / referenceRadius * .9f
            symbolPointCounts.fill(0)
            symbolParticles.forEach { particle ->
                val progress = if (particle.shield) assembly else ((assembly - .65f) / .35f).coerceIn(0f, 1f)
                val delayRange = if (particle.shield) .18f else .12f
                val completionRange = if (particle.shield) .82f else .88f
                val raw = ((progress - particle.delay * delayRange) / completionRange).coerceIn(0f, 1f)
                val alpha = raw * raw * (3f - 2f * raw)
                if (alpha <= .001f) return@forEach
                val drift = (1f - alpha) * if (particle.shield) 2.8f else 1.8f
                val px = particle.x * referenceRadius + particle.driftCos * drift
                val py = particle.y * referenceRadius + particle.driftSin * drift
                val inner = (if (particle.shield) .77f + .18f * alpha else .85f + .2f * alpha) * symbolScale * densityScale
                val pos = Offset(c.x + px * symbolScale, c.y + py * symbolScale)
                fun appendSymbol(category: Int, pointRadius: Float, pointAlpha: Float) {
                    val radiusBucket = ((pointRadius.coerceAtLeast(.5f) - .5f) / 1.5f).roundToInt().coerceIn(0, 9)
                    val alphaBucket = (pointAlpha.coerceIn(0f, 1f) * 11f).roundToInt().coerceIn(0, 11)
                    val bucket = category * 120 + alphaBucket * 10 + radiusBucket
                    val offset = symbolPointCounts[bucket]
                    symbolPointData[bucket][offset] = pos.x
                    symbolPointData[bucket][offset + 1] = pos.y
                    symbolPointCounts[bucket] = offset + 2
                }
                // Halo must be painted first. Painting it last darkens the icon,
                // which is the opposite of the iOS point-fragment result.
                appendSymbol(0, inner + 3f * symbolScale * densityScale, alpha * .25f)
                appendSymbol(if (particle.shield) 1 else 2, inner, alpha * if (particle.shield) .94f else .98f)
            }
            drawIntoCanvas { canvas ->
                symbolPointCounts.forEachIndexed { bucket, count ->
                    if (count == 0) return@forEachIndexed
                    val category = bucket / 120
                    val localBucket = bucket % 120
                    val alphaBucket = localBucket / 10
                    val radiusBucket = localBucket % 10
                    symbolPaint.color = when (category) {
                        0 -> Color(0xFF080B11).toArgb()
                        1 -> accent.toArgb()
                        else -> lerp(accent, Color.White, .35f).toArgb()
                    }
                    symbolPaint.alpha = (((alphaBucket + .5f) / 12f) * 255f).roundToInt()
                    symbolPaint.strokeWidth = 2f * (.5f + radiusBucket * 1.5f)
                    canvas.nativeCanvas.drawPoints(symbolPointData[bucket], 0, count, symbolPaint)
                }
            }
        }
    }
}

@Composable
private fun ShadowSessionSummary(connectedSince: Long, stats: String, showTimer: Boolean, showStats: Boolean) {
    var tick by remember { mutableLongStateOf(0L) }
    com.wdtt.client.VisibleEffect(connectedSince, showTimer) {
        if (!showTimer || connectedSince <= 0L) return@VisibleEffect
        while (true) {
            tick = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    tick // keep the session clock recomposing once per second
    val elapsedSeconds = if (connectedSince > 0L) ((System.currentTimeMillis() - connectedSince) / 1000).coerceAtLeast(0) else 0
    val hours = elapsedSeconds / 3600
    val time = if (hours > 0) {
        "%02d:%02d:%02d".format(hours, (elapsedSeconds / 60) % 60, elapsedSeconds % 60)
    } else {
        "%02d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60)
    }
    fun traffic(symbol: String): String {
        return Regex("""${Regex.escape(symbol)}\s*([\d.,]+\s*(?:[КМГ]?Б|B|KB|MB|GB)?)""")
            .find(stats)?.groupValues?.getOrNull(1)?.trim()?.ifBlank { "—" } ?: "—"
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showStats) {
            ShadowSessionMetric("↓  Получено", traffic("↓"), Alignment.Start, Modifier.weight(1f))
        }
        if (showStats && showTimer) {
            Box(Modifier.width(1.dp).height(42.dp).background(ShadowLinkColors.Stroke))
        }
        if (showTimer) {
            ShadowSessionMetric("Сеанс", time, Alignment.CenterHorizontally, Modifier.weight(1f))
        }
        if (showStats && showTimer) {
            Box(Modifier.width(1.dp).height(42.dp).background(ShadowLinkColors.Stroke))
        }
        if (showStats) {
            ShadowSessionMetric("↑  Отправлено", traffic("↑"), Alignment.End, Modifier.weight(1f))
        }
    }
}

@Composable
private fun ShadowSessionMetric(title: String, value: String, alignment: Alignment.Horizontal, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = alignment) {
        Text(title, color = ShadowLinkColors.Secondary, fontSize = 12.sp, maxLines = 1)
        Text(
            value,
            color = ShadowLinkColors.Primary,
            fontFamily = FontFamily.Monospace,
            fontSize = 15.sp,
            maxLines = 1,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

@Composable
fun ShadowLinkSettingsMenu(
    onOpenPage: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
    ) {
        Text(
            "Настройки",
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 24.sp,
            lineHeight = 30.sp,
            letterSpacing = (-0.4).sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 1.dp, top = 60.dp, bottom = 11.dp),
        )
        ShadowSettingsSection("Аккаунт") {
            ShadowSettingsRow(
                "Аккаунты VK",
                if (VkAuthWebViewManager.hasVkAuthorization()) {
                    VkAuthWebViewManager.savedVkAccountSummary() ?: "Вход сохранён, профиль не определён"
                } else "Вход не выполнен",
                Icons.Outlined.AccountCircle,
            ) { onOpenPage(5) }
        }
        ShadowSettingsSection("Сеть и VPN") {
            ShadowSettingsRow("Маршрутизация", "Общие правила обхода VPN", Icons.Outlined.AltRoute) { onOpenPage(3) }
            ShadowSettingsDivider()
            ShadowSettingsRow("Параметры VPN", "Транспорт, DNS, порты и режим", Icons.Outlined.Tune) { onOpenPage(1) }
            ShadowSettingsDivider()
            ShadowSettingsRow("Тест скорости", "Измерение текущего соединения", Icons.Outlined.Speed) { onOpenPage(6) }
            ShadowSettingsDivider()
            ShadowSettingsRow("Диагностика VPN", "Состояние VPN на этом Android", Icons.Outlined.HealthAndSafety) { onOpenPage(7) }
            ShadowSettingsRow("Статистика VPN", "Сеанс, трафик и задержка", Icons.Outlined.BarChart) { onOpenPage(8) }
        }
        ShadowSettingsSection("Служебное") {
            ShadowSettingsRow("Технический журнал", "События приложения и VPN", Icons.Outlined.Terminal) { onOpenPage(4) }
            ShadowSettingsDivider()
            ShadowSettingsRow("Сетевые обращения", "Последние DNS, VK и серверные запросы", Icons.Outlined.Cloud) { onOpenPage(14) }
            ShadowSettingsDivider()
            ShadowSettingsRow("Фоновая работа", "Батарея и стабильность VPN", Icons.Outlined.Settings) { onOpenPage(15) }
        }
        ShadowSettingsSection("Интерфейс") {
            ShadowSettingsRow("Визуализация VPN", "Стиль, цвет и движение Dark Matter", Icons.Outlined.Pattern) { onOpenPage(9) }
            ShadowSettingsDivider()
            ShadowSettingsRow("Карточка VPN и уведомление", "Отображение и таймер", Icons.Outlined.PhoneIphone) { onOpenPage(10) }
        }
        ShadowSettingsSection("Данные") {
            ShadowSettingsRow("Данные приложения", "Резервная копия, восстановление и кэш", Icons.Outlined.Storage) { onOpenPage(11) }
        }
        ShadowSettingsSection("Дополнительно") {
            ShadowSettingsRow("Расширенный режим", "Технические инструменты", Icons.Outlined.Tune) { onOpenPage(12) }
        }
        ShadowSettingsSection("О приложении") {
            ShadowSettingsRow("О приложении и версиях", "${BuildConfig.VERSION_NAME.removePrefix("v")} · сборка ${BuildConfig.VERSION_CODE}", Icons.Outlined.Info) { onOpenPage(13) }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun ShadowSettingsSection(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = .1.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 6.dp),
    )
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column { content() }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun ShadowSettingsRow(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 58.dp)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 7.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 18.sp)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .75f), modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun ShadowSettingsDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .72f),
        thickness = .5.dp,
        modifier = Modifier.padding(start = 63.dp),
    )
}
