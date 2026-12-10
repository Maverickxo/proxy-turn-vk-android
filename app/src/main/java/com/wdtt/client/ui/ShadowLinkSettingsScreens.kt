package com.wdtt.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wdtt.client.*
import com.wdtt.client.R
import com.wdtt.client.speedtest.ShadowSpeedPhase
import com.wdtt.client.speedtest.ShadowSpeedTestRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable
private fun slWarningColor(): Color = if (MaterialTheme.colorScheme.background.luminance() > .5f) {
    Color(0xFF9B6500)
} else {
    Color(0xFFF4BC67)
}

@Composable
private fun SettingsScreen(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, top = 4.dp, end = 18.dp, bottom = 24.dp),
        content = content,
    )
}

@Composable
private fun FormSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    if (title.isNotEmpty()) {
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            letterSpacing = 0.15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 14.dp, top = 11.dp, bottom = 6.dp),
        )
    } else {
        Spacer(Modifier.height(10.dp))
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun ValueRow(title: String, value: String, tint: Color = Color.Unspecified) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
        Text(value, color = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else tint, fontSize = 13.5.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun DiagnosticValueRow(title: String, value: String, monospace: Boolean = false) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(
                value,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontFamily = if (monospace) androidx.compose.ui.text.font.FontFamily.Monospace else null,
            )
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(start = 14.dp, top = 7.dp, end = 8.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, lineHeight = 19.sp)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 15.sp)
            }
        }
        SLSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.scale(.86f),
        )
    }
}

@Composable
private fun PickerRow(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.5.sp, lineHeight = 18.sp)
        Spacer(Modifier.width(5.dp))
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f), modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun SettingsPickerDialog(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    swatches: Map<String, Color> = emptyMap(),
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    SLFullScreenSheet(title = title, onDismiss = onDismiss) {
        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 3.dp)) {
            options.forEachIndexed { index, option ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = if (swatches.containsKey(option.first)) 34.dp else 0.dp))
                Row(
                    Modifier.fillMaxWidth().clickable { onSelect(option.first) }.heightIn(min = 52.dp).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    swatches[option.first]?.let { swatch ->
                        Surface(
                            modifier = Modifier.size(22.dp),
                            shape = androidx.compose.foundation.shape.CircleShape,
                            color = swatch,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .55f)),
                        ) {}
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(option.second, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (selected == option.first || selected == "high" && option.first == "highRefresh") {
                        Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 21.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PrimaryAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    SLPrimaryButton(
        title = text,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
fun ShadowAccountScreen(settingsStore: SettingsStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasStoredAccount by remember { mutableStateOf(VkSelectedCredential.hasStored(context)) }
    var loggedIn by remember { mutableStateOf(VkAuthWebViewManager.hasVkAuthorization()) }
    var accountSummary by remember { mutableStateOf(VkAuthWebViewManager.savedVkAccountSummary()) }
    var selectedAccount by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var resolvingProfile by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun refreshState() {
        hasStoredAccount = VkSelectedCredential.hasStored(context)
        loggedIn = VkAuthWebViewManager.hasVkAuthorization()
        accountSummary = VkAuthWebViewManager.savedVkAccountSummary()
        if (!hasStoredAccount) selectedAccount = false
    }

    LaunchedEffect(loggedIn, accountSummary) {
        if (loggedIn && accountSummary == null && !resolvingProfile) {
            resolvingProfile = true
            VkAccountIdentityClient.refreshFromSavedSession(context)
                .onSuccess {
                    accountSummary = VkAuthWebViewManager.savedVkAccountSummary()
                    message = "Профиль VK определён: ${it.label}"
                }
                .onFailure {
                    message = "Вход VK сохранён. Имя профиля определится при создании личных хешей"
                }
            resolvingProfile = false
        }
    }

    SettingsScreen {
        FormSection("Аккаунты VK") {
            if (hasStoredAccount) {
                PickerRow(
                    accountSummary ?: if (resolvingProfile) "Определяем профиль…" else "Сохранённый профиль VK",
                    if (loggedIn) "Готов" else "Обновите вход",
                ) { selectedAccount = true }
            } else {
                ValueRow("Сохранённые профили", "Нет")
            }
        }

        if (!hasStoredAccount) {
            Text(
                "Вход VK хранится зашифрованно только на этом устройстве. После входа здесь появится профиль аккаунта.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
            PrimaryAction(if (busy) "Открываем VK…" else "Войти в VK", enabled = !busy) {
                scope.launch {
                    busy = true
                    message = ""
                    VkAuthWebViewManager.loginOnly(context)
                        .onSuccess {
                            refreshState()
                            message = accountSummary?.let { "Вход сохранён: $it" }
                                ?: "Вход VK сохранён. Определяем профиль…"
                        }
                        .onFailure { message = it.message ?: "Не удалось войти в VK" }
                    busy = false
                }
            }
        } else if (selectedAccount) {
            FormSection("Выбранный профиль") {
                ValueRow("Профиль", accountSummary ?: "Определяем…")
                ValueRow(
                    "Состояние входа",
                    if (loggedIn) "Действует" else "Требуется обновление",
                    if (loggedIn) MaterialTheme.colorScheme.tertiary else slWarningColor(),
                )
            }
            Text(
                "Обновляется только сессия этого VK-профиля. Личные хеши, комнаты, подключения и работающий VPN не изменяются.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
            PrimaryAction(if (busy) "Обновляем вход…" else "Обновить вход VK", enabled = !busy) {
                scope.launch {
                    busy = true
                    message = ""
                    runCatching {
                        val expected = VkLoginReplacement.expectedUserID(context)
                        val candidate = VkAuthWebViewManager.loginForReplacement(context).getOrThrow()
                        val identity = VkAccountIdentityClient.resolveCookie(context, candidate.cookieHeader).getOrThrow()
                        VkLoginReplacement.commitCookie(context, expected, candidate, identity)
                    }.onSuccess {
                        refreshState()
                        message = "Вход обновлён. Личные хеши и комнаты сохранены."
                    }.onFailure {
                        refreshState()
                        message = it.message ?: "Не удалось обновить вход. Прежние данные сохранены."
                    }
                    busy = false
                }
            }
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    message = "Откройте QR входа VK на компьютере и отсканируйте его."
                    scope.launch {
                        val expected = runCatching { VkLoginReplacement.expectedUserID(context) }.getOrElse {
                            message = it.message ?: "Не удалось определить текущий профиль VK"
                            busy = false
                            return@launch
                        }
                        val activity = MainActivity.currentActivity
                        if (activity == null) {
                            message = "Не удалось открыть сканер QR"
                            busy = false
                            return@launch
                        }
                        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(activity).startScan()
                            .addOnSuccessListener { barcode ->
                                scope.launch {
                                    runCatching {
                                        val raw = barcode.rawValue.orEmpty()
                                        VkNativeQrAuthorization.authorize(context, raw, expected) { status ->
                                            message = status
                                        }.also { VkLoginReplacement.commitApi(context, expected, it) }
                                    }.onSuccess { session ->
                                        refreshState()
                                        selectedAccount = true
                                        message = "Вход ${session.displayName} обновлён. Автопродление включено; хеши и комнаты сохранены."
                                    }.onFailure {
                                        refreshState()
                                        message = it.message ?: "QR-вход не обновлён. Прежние данные сохранены."
                                    }
                                    busy = false
                                }
                            }
                            .addOnCanceledListener {
                                message = "Сканирование отменено. Прежний вход и хеши не изменены."
                                busy = false
                            }
                            .addOnFailureListener {
                                message = "Не удалось прочитать QR: ${it.message ?: "ошибка сканера"}"
                                busy = false
                            }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Обновить по QR-коду VK") }
            TextButton(
                onClick = {
                    VkAuthWebViewManager.clearVkAuthorization()
                    refreshState()
                    message = "Сохранённый вход VK удалён. Личные хеши подключений не удалены."
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Удалить сохранённый вход", color = MaterialTheme.colorScheme.error) }
        } else {
            Text(
                "Выберите сохранённый профиль выше, чтобы обновить его вход обычным способом или по QR.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
        }
        if (message.isNotBlank()) {
            Text(
                message,
                color = if (loggedIn && !message.contains("не ", ignoreCase = true)) MaterialTheme.colorScheme.tertiary else slWarningColor(),
                fontSize = 13.sp,
                modifier = Modifier.padding(14.dp),
            )
        }
    }
}

@Composable
fun ShadowSpeedScreen(settingsStore: SettingsStore) {
    val peer by settingsStore.peer.collectAsStateWithLifecycle(initialValue = "")
    val context = LocalContext.current
    val progress by ShadowSpeedTestRunner.progress.collectAsStateWithLifecycle()
    val servers by ShadowSpeedTestRunner.servers.collectAsStateWithLifecycle()
    val serverError by ShadowSpeedTestRunner.serverError.collectAsStateWithLifecycle()
    val loadingServers by ShadowSpeedTestRunner.loadingServers.collectAsStateWithLifecycle()
    val prefs = remember { context.getSharedPreferences("shadow_speed_test", Context.MODE_PRIVATE) }
    var serverId by remember { mutableStateOf(prefs.getString("server_id", "").orEmpty()) }
    var serverLabel by remember { mutableStateOf(prefs.getString("server_label", "").orEmpty()) }
    var direction by remember { mutableStateOf(prefs.getString("direction", "both") ?: "both") }
    var threads by remember { mutableIntStateOf(prefs.getInt("threads", 4)) }
    var duration by remember { mutableIntStateOf(prefs.getInt("duration", 15)) }
    var research by remember { mutableStateOf(prefs.getBoolean("research", false)) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showServers by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    val running = progress.state == "running"

    fun persist() {
        prefs.edit().putString("server_id", serverId).putString("server_label", serverLabel)
            .putString("direction", direction).putInt("threads", threads).putInt("duration", duration)
            .putBoolean("research", research).apply()
    }

    if (showServers) {
        SLFullScreenSheet(title = "Сервер теста", onDismiss = { showServers = false }) {
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
                SLLabeledField("Поиск", search, { search = it }, placeholder = "Город, оператор или ID")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SLPrimaryButton(if (loadingServers) "Загрузка…" else if (search.isBlank()) "Ближайшие" else "Найти", onClick = { ShadowSpeedTestRunner.loadServers(context, search) }, enabled = !loadingServers, modifier = Modifier.weight(1f))
                SLSecondaryButton("Авто", onClick = { serverId = ""; serverLabel = ""; persist(); showServers = false }, modifier = Modifier.weight(1f))
            }
            if (loadingServers) LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
            if (serverError.isNotBlank()) Text(serverError, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            if (servers.isNotEmpty()) SLSectionTitle("Доступные серверы", modifier = Modifier.padding(start = 0.dp))
            servers.forEach { server ->
                SLCard(modifier = Modifier.clickable {
                    serverId = server.id
                    serverLabel = server.label
                    persist()
                    showServers = false
                }) {
                    Text(server.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                    Text(
                        "${server.country} · id ${server.id}" + if (server.latencyMs > 0) " · %.0f мс".format(server.latencyMs) else "",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }

    SettingsScreen {
        FormSection("Сервер") {
            TextButton(onClick = {
                showServers = true
                if (servers.isEmpty()) ShadowSpeedTestRunner.loadServers(context)
            }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text(serverLabel.ifBlank { "Авто (ближайший)" }, color = MaterialTheme.colorScheme.onSurface)
                    if (serverId.isNotBlank()) Text("id $serverId", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
            }
        }

        FormSection("Тест") {
            Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("download" to "Загрузка", "upload" to "Отдача", "both" to "Оба").forEach { (value, label) ->
                    SLChoiceChip(title = label, selected = direction == value, onClick = { direction = value; persist() }, modifier = Modifier.weight(1f))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(onClick = { showAdvanced = !showAdvanced }, modifier = Modifier.fillMaxWidth()) {
                Text(if (showAdvanced) "Скрыть параметры" else "Параметры", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                Text(if (showAdvanced) "⌃" else "⌄", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (showAdvanced) {
                Text("Потоки: $threads", color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(horizontal = 16.dp))
                Slider(
                    value = listOf(1, 2, 4, 8, 16, 32).indexOf(threads).coerceAtLeast(2).toFloat(),
                    onValueChange = { threads = listOf(1, 2, 4, 8, 16, 32)[it.roundToInt().coerceIn(0, 5)] },
                    onValueChangeFinished = ::persist,
                    valueRange = 0f..5f,
                    steps = 4,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Text("Длительность: $duration с", color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(horizontal = 16.dp))
                Slider(
                    value = duration.toFloat(),
                    onValueChange = { duration = (it / 5).roundToInt() * 5 },
                    onValueChangeFinished = ::persist,
                    valueRange = 5f..60f,
                    steps = 10,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                ToggleRow("Исследовательский режим", "Прогрев отбрасывается, результат считается по подтверждённым байтам", research) {
                    research = it; persist()
                }
            }
        }

        if (running) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary)
            ValueRow("Выполняется", when (progress.stage) { "ping" -> "выбор сервера"; "download" -> "загрузка"; "upload" -> "отдача"; else -> progress.stage })
            TextButton(onClick = { ShadowSpeedTestRunner.cancel() }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Остановить", color = MaterialTheme.colorScheme.error)
            }
        } else {
            PrimaryAction("Начать тест", enabled = peer.isNotBlank()) {
                persist()
                ShadowSpeedTestRunner.start(context, com.wdtt.client.speedtest.ShadowSpeedConfig(serverId, threads, direction, duration, research))
            }
        }

        if (progress.state != "idle") {
            FormSection("Результат") {
                if (progress.serverDescription.isNotBlank()) ValueRow("Сервер", progress.serverDescription)
                if (progress.ooklaSeesIp.isNotBlank()) ValueRow("IP глазами Ookla", progress.ooklaSeesIp)
                if (progress.pingMs > 0) ValueRow("Ping", "%.1f мс".format(progress.pingMs))
                progress.download?.let { SpeedPhaseRows("Загрузка", it) }
                progress.upload?.let { SpeedPhaseRows("Отдача", it) }
            }
        }
        if (progress.error.isNotBlank()) Text(progress.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
        Text(
            if (research) "После прогрева измерение идёт всё выбранное время. Результат — подтверждённые байты за фактическое окно."
            else "Тест может завершиться раньше, когда скорость стабилизируется. Трафик идёт по текущему VPN-маршруту.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
private fun ColumnScope.SpeedPhaseRows(title: String, phase: ShadowSpeedPhase) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ValueRow(title, "%.1f Мбит/с".format(if (phase.rawMbps > 0) phase.rawMbps else phase.libraryMbps), MaterialTheme.colorScheme.primary)
    ValueRow("Окно", "%.1f с · %d соединений".format(if (phase.windowSec > 0) phase.windowSec else phase.actualSec, phase.connsUsed))
    phase.warnings.forEach { warning ->
        Text(warning, color = slWarningColor(), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp))
    }
}

@Composable
fun ShadowDiagnosticsScreen() {
    val state by TunnelManager.diagnostics.collectAsStateWithLifecycle()
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsScreen {
        FormSection("Состояние VPN на этом Android") {
            ValueRow("VPN", if (running) "Подключён" else "Отключён", if (running) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            state.steps.forEach {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val mark = when (it.state) { DiagStepState.OK -> "✓"; DiagStepState.FAIL -> "✕"; DiagStepState.WARN -> "!"; DiagStepState.RUNNING -> "…"; else -> "—" }
                ValueRow(it.title, "$mark ${it.text}", if (it.state == DiagStepState.FAIL) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        state.verdict?.let { verdict ->
            FormSection("Результат") {
                Text(verdict.title, color = if (verdict.severity == DiagSeverity.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(16.dp))
                Text(verdict.text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
            }
        }
        PrimaryAction(if (state.running || state.requested) "Проверка…" else "Запустить диагностику", enabled = !state.running && !state.requested) { TunnelManager.requestDiagnostics() }
        if (!state.isEmpty) {
            TextButton(onClick = {
                val report = ConnectionDiagnostics.reportText(state).replace("qWDTT", "Shadow Link")
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Диагностика Shadow Link", report))
            }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Скопировать отчёт") }
        }
        if (!running) Text("Для полной проверки сначала подключите VPN. Запрос будет выполнен при следующем подключении.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(14.dp))
    }
}

@Composable
fun ShadowNetworkActivityScreen(settingsStore: SettingsStore) {
    val capture by TunnelManager.trafficCapture.collectAsStateWithLifecycle()
    val connected by TunnelManager.running.collectAsStateWithLifecycle()
    val savedRoutes by settingsStore.bypassRoutes.collectAsStateWithLifecycle(initialValue = "")
    val scope = rememberCoroutineScope()
    var search by rememberSaveable { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        TunnelManager.requestTrafficCapture("status")
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    val routes = remember(savedRoutes) { BypassRoutes.parseRules(savedRoutes) }
    val filtered = remember(capture.entries, search) {
        capture.entries.filter { entry ->
            search.isBlank() || entry.ip.contains(search, true) || entry.names.any { it.contains(search, true) }
        }
    }
    val remaining = ((capture.untilMs - now) / 1000L).coerceAtLeast(0L)

    fun setBypass(ip: String, enabled: Boolean) {
        val current = BypassRoutes.parseRules(savedRoutes).toMutableList()
        if (enabled) {
            if (current.none { it == ip || it == "$ip/32" }) {
                if (current.size >= BypassRoutes.MAX_RULES) {
                    message = "Достигнут предел ${BypassRoutes.MAX_RULES} правил."
                    return
                }
                current += ip
            }
        } else {
            current.removeAll { it == ip || it == "$ip/32" }
        }
        scope.launch { settingsStore.saveBypassRoutes(current.joinToString("\n")) }
        message = "Правило сохранено. Переподключите VPN для применения."
    }

    if (confirmClear) SLConfirmationDialog(
        title = "Очистить результаты?",
        message = "Сбор остановится, список адресов удалится. Сохранённые исключения останутся.",
        confirmTitle = "Очистить",
        destructive = true,
        onDismiss = { confirmClear = false },
        onConfirm = {
            TunnelManager.requestTrafficCapture("clear")
            confirmClear = false
        },
    )

    SettingsScreen {
        FormSection("Сбор через VPN") {
            ValueRow(
                "Состояние",
                when {
                    !connected -> "VPN отключён"
                    capture.running -> "Собираем · ${remaining} с"
                    capture.updatedAtMs > 0 -> "Сбор остановлен"
                    else -> "Готов к сбору"
                },
                if (capture.running) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(
                onClick = {
                    val action = if (capture.running) "stop" else "start"
                    if (!TunnelManager.requestTrafficCapture(action)) message = "VPN-процесс не ответил."
                },
                enabled = connected,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            ) {
                Icon(if (capture.running) Icons.Outlined.Terminal else Icons.Outlined.Language, null)
                Spacer(Modifier.width(8.dp))
                Text(if (capture.running) "Остановить сбор" else "Найти адреса · 2 минуты")
            }
        }
        Text(
            "Откройте нужное приложение после запуска сбора. Показываются только IPv4-адреса, прошедшие через VPN; имена берутся из DNS и открытого TLS SNI. Содержимое трафика не сохраняется.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        message?.let {
            Text(it, color = slWarningColor(), fontSize = 12.sp, modifier = Modifier.padding(14.dp))
        }
        FormSection("Поиск") {
            Box(Modifier.padding(horizontal = 16.dp)) {
                SLLabeledField("Домен или IP", search, { search = it }, placeholder = "Введите адрес")
            }
        }
        FormSection("Адреса · ${capture.entries.size}") {
            if (filtered.isEmpty()) {
                Text(
                    if (capture.running) "Откройте нужное приложение — адреса появятся здесь." else "Пока нет адресов. Запустите сбор при подключённом VPN.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
            filtered.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(entry.names.ifEmpty { listOf(entry.ip) }.joinToString(", "), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                    if (entry.names.isNotEmpty()) Text(entry.ip, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    else Text("Домен не определён", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    Text(
                        "${entry.protocols.joinToString("/")} · порты ${entry.ports.joinToString(", ").ifBlank { "—" }}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    Text(
                        "↑ ${formatTrafficBytes(entry.sent)}   ↓ ${formatTrafficBytes(entry.received)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Мимо VPN", color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                        SLSwitch(
                            checked = routes.any { it == entry.ip || it == "${entry.ip}/32" },
                            onCheckedChange = { setBypass(entry.ip, it) },
                        )
                    }
                }
            }
            if (capture.truncated) {
                Text("Достигнут предел 256 адресов. Начните новый сбор, закрыв лишние приложения.", color = slWarningColor(), fontSize = 12.sp, modifier = Modifier.padding(16.dp))
            }
        }
        TextButton(
            onClick = { confirmClear = true },
            enabled = capture.entries.isNotEmpty() || capture.running,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Очистить результаты", color = MaterialTheme.colorScheme.error) }
    }
}

private fun formatTrafficBytes(value: Long): String = when {
    value >= 1_073_741_824L -> "%.1f ГБ".format(value / 1_073_741_824.0)
    value >= 1_048_576L -> "%.1f МБ".format(value / 1_048_576.0)
    value >= 1024L -> "%.1f КБ".format(value / 1024.0)
    else -> "$value Б"
}

@Composable
fun ShadowStatsScreen() {
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val live by TunnelManager.liveStats.collectAsStateWithLifecycle()
    fun bytes(value: Long): String = when {
        value >= 1_073_741_824L -> "%.1f GB".format(value / 1_073_741_824.0)
        value >= 1_048_576L -> "%.1f MB".format(value / 1_048_576.0)
        value >= 1024L -> "%.1f KB".format(value / 1024.0)
        else -> "$value B"
    }
    fun rate(value: Double): String = when {
        value >= 1_048_576 -> "%.1f MB/s".format(value / 1_048_576.0)
        value >= 1024 -> "%.1f KB/s".format(value / 1024.0)
        else -> "%.0f B/s".format(value)
    }
    val real = running && live.sampleAtMs > 0
    fun shown(value: String) = if (real) value else "—"
    SettingsScreen {
        if (!running) {
            Text("Подключите VPN, чтобы получить статистику текущего сеанса.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
        } else if (!real) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.primary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowStatBox("↑ TX", shown(bytes(live.txBytes)), if (real) rate(live.txRate) else null, Modifier.weight(1f))
            ShadowStatBox("↓ RX", shown(bytes(live.rxBytes)), if (real) rate(live.rxRate) else null, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowStatBox("TURN RTT", shown("%.0f ms".format(live.turnRttMs)), null, Modifier.weight(1f))
            ShadowStatBox("DTLS HS", shown("%.0f ms".format(live.dtlsHandshakeMs)), null, Modifier.weight(1f))
            ShadowStatBox("Internet", shown(if (live.internetRttMs > 0) "%.0f ms".format(live.internetRttMs) else "—"), null, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowStatBox("Conns", shown("${live.active}/${live.total}"), null, Modifier.weight(1f))
            ShadowStatBox("Reconnects", shown(live.reconnects.toString()), null, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowStatBox("Uptime", shown(TunnelManager.formatUptime(live.uptimeSec * 1000)), null, Modifier.weight(1f))
            ShadowStatBox("Pool", shown("${live.poolFilled}/${live.poolWithCreds}/${live.poolSize}/${live.poolRelays}"),
                if (live.mintPausedSec > 0) "mint paused ${live.mintPausedSec}s" else null, Modifier.weight(1f))
            if (live.quotaRefusals > 0) {
                ShadowStatBox("486", live.quotaRefusals.toString(), null, Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ShadowStatBox(title: String, value: String, sub: String?, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 1)
            Text(value, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontWeight = FontWeight.Medium, maxLines = 1)
            if (sub != null) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 9.sp, maxLines = 1)
        }
    }
}

@Composable
fun ShadowVisualizationScreen(settingsStore: SettingsStore) {
    val style by settingsStore.darkMatterStyle.collectAsStateWithLifecycle(initialValue = "secureEdition")
    val color by settingsStore.darkMatterColor.collectAsStateWithLifecycle(initialValue = "iceBlue")
    val motion by settingsStore.darkMatterMotionMode.collectAsStateWithLifecycle(initialValue = "full")
    val shield by settingsStore.darkMatterShield.collectAsStateWithLifecycle(initialValue = true)
    val routes by settingsStore.darkMatterRoutes.collectAsStateWithLifecycle(initialValue = true)
    val quality by settingsStore.darkMatterQuality.collectAsStateWithLifecycle(initialValue = "automatic")
    val dockAccent by settingsStore.dockAccentMode.collectAsStateWithLifecycle(initialValue = "ice")
    val dockPulse by settingsStore.dockPulse.collectAsStateWithLifecycle(initialValue = true)
    val scope = rememberCoroutineScope()
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    val colorOptions = listOf("iceBlue" to "Ice Blue", "emerald" to "Emerald", "violet" to "Violet", "silver" to "Silver")
    val colorSwatches = mapOf(
        "iceBlue" to Color(0xFF82BEFF),
        "emerald" to Color(0xFF62EFC6),
        "violet" to Color(0xFFB290FF),
        "silver" to Color(0xFFD7E4F5),
    )
    val motionOptions = listOf("full" to "Полная", "simplified" to "Упрощённая", "disabled" to "Отключена")
    val qualityOptions = listOf("automatic" to "Автоматически", "economical" to "Экономичное", "standard" to "Стандартное", "highRefresh" to "Повышенная плавность")
    val dockOptions = listOf("ice" to "Ice Blue", "sync" to "Как у Dark Matter")

    when (picker) {
        "color" -> SettingsPickerDialog("Цвет", colorOptions, color, colorSwatches, { scope.launch { settingsStore.saveDarkMatterColor(it) }; picker = null }, { picker = null })
        "dock" -> SettingsPickerDialog("Подсветка", dockOptions, dockAccent, onSelect = { scope.launch { settingsStore.saveDockAccentMode(it) }; picker = null }, onDismiss = { picker = null })
        "motion" -> SettingsPickerDialog("Анимация", motionOptions, motion, onSelect = { scope.launch { settingsStore.saveDarkMatterMotionMode(it) }; picker = null }, onDismiss = { picker = null })
        "quality" -> SettingsPickerDialog("Частота кадров", qualityOptions, quality, onSelect = { scope.launch { settingsStore.saveDarkMatterQuality(it) }; picker = null }, onDismiss = { picker = null })
    }
    SettingsScreen {
        FormSection("Вид сферы") {
            ChoiceRow("Secure Edition", style == "secureEdition", "Beyond Borders: свободная сфера и опциональный щит") { scope.launch { settingsStore.saveDarkMatterStyle("secureEdition") } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceRow("Silent Transition", style == "silentTransition", "Классическая защищённая сфера") { scope.launch { settingsStore.saveDarkMatterStyle("silentTransition") } }
            if (style == "secureEdition") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ToggleRow("Щит с галочкой", "Появляется только после защищённого подключения", shield) { scope.launch { settingsStore.saveDarkMatterShield(it) } }
            }
        }
        Text(
            if (style == "secureEdition") "Щит появляется только после защищённого подключения. Его переключение не влияет на VPN."
            else "Классический стиль Silent Transition сохранён без запуска второго рендерера.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        FormSection("Цвет") {
            PickerRow("Тема", colorOptions.firstOrNull { it.first == color }?.second ?: "Ice Blue") { picker = "color" }
        }
        Text(
            "Цвет частиц, щита и световых маршрутов.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        FormSection("Нижняя панель") {
            PickerRow("Подсветка", dockOptions.firstOrNull { it.first == dockAccent }?.second ?: "Ice Blue") { picker = "dock" }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Световой импульс", "Анимация сигнальной линии", dockPulse) { scope.launch { settingsStore.saveDockPulse(it) } }
        }
        Text(
            "Ice Blue сохраняет фирменный цвет панели. Синхронизация использует выбранную тему Dark Matter. Импульс автоматически отключается при ограничениях энергии и движения.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        FormSection("Движение") {
            PickerRow("Анимация", motionOptions.firstOrNull { it.first == motion }?.second ?: "Полная") { picker = "motion" }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Световые маршруты", "Появляются при обмене данными", routes) { scope.launch { settingsStore.saveDarkMatterRoutes(it) } }
        }
        Text(
            "Маршруты появляются только при реальном обмене данными. Системное ограничение анимации применяется автоматически.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        FormSection("Качество") {
            PickerRow("Частота кадров", qualityOptions.firstOrNull { it.first == quality || quality == "high" && it.first == "highRefresh" }?.second ?: "Автоматически") { picker = "quality" }
        }
        Text(
            "При энергосбережении или высокой температуре приложение само снижает частоту кадров.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ChoiceRow(title: String, selected: Boolean, subtitle: String = "", onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (subtitle.isEmpty()) 46.dp else 56.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 15.sp, lineHeight = 19.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Start)
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    maxLines = 2,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                )
            }
        }
        if (selected) Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 19.sp, modifier = Modifier.padding(start = 9.dp))
    }
}

@Composable
private fun ColorChoiceRow(title: String, swatch: Color, selected: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Surface(
            modifier = Modifier.size(20.dp),
            shape = androidx.compose.foundation.shape.CircleShape,
            color = swatch,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .55f)),
        ) {}
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 15.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
        if (selected) Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 19.sp)
    }
}

@Composable
private fun CardStyleChoiceRow(
    style: String,
    title: String,
    detail: String,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 70.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fill = when (style) {
            "matter" -> Color(0xFF071524)
            "glass" -> accent.copy(alpha = .18f)
            "deep" -> Color(0xFF020812)
            "flow" -> Color(0xFF102238)
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
        Surface(
            color = fill,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(.5.dp, if (style == "classic") MaterialTheme.colorScheme.outlineVariant else accent.copy(alpha = .55f)),
            modifier = Modifier.width(78.dp).height(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Surface(color = accent.copy(alpha = if (style == "classic") .35f else .8f), shape = androidx.compose.foundation.shape.CircleShape, modifier = Modifier.size(18.dp)) {}
                if (style == "flow") Box(Modifier.fillMaxWidth().height(1.dp).background(accent.copy(alpha = .65f)))
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, lineHeight = 20.sp)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2)
        }
        if (selected) Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 21.sp)
    }
}

@Composable
fun ShadowCardScreen(settingsStore: SettingsStore) {
    val style by settingsStore.vpnCardStyle.collectAsStateWithLifecycle(initialValue = "classic")
    val palette by settingsStore.vpnCardPalette.collectAsStateWithLifecycle(initialValue = "iceBlue")
    val syncPalette by settingsStore.vpnCardSyncPalette.collectAsStateWithLifecycle(initialValue = false)
    val darkMatterPalette by settingsStore.darkMatterColor.collectAsStateWithLifecycle(initialValue = "iceBlue")
    val name by settingsStore.vpnCardName.collectAsStateWithLifecycle(initialValue = true)
    val route by settingsStore.vpnCardRoute.collectAsStateWithLifecycle(initialValue = true)
    val timer by settingsStore.vpnCardTimer.collectAsStateWithLifecycle(initialValue = true)
    val stats by settingsStore.vpnCardStats.collectAsStateWithLifecycle(initialValue = true)
    val profileName by settingsStore.currentProfileName.collectAsStateWithLifecycle(initialValue = "")
    val scope = rememberCoroutineScope()
    val resolvedPalette = if (syncPalette) darkMatterPalette else palette
    val accent = when (resolvedPalette) {
        "emerald" -> Color(0xFF62EFC6)
        "violet" -> Color(0xFFB290FF)
        "silver" -> Color(0xFFD7E4F5)
        else -> Color(0xFF82BEFF)
    }
    val previewColor = when (style) {
        "matter" -> Color(0xFF071524)
        "glass" -> accent.copy(alpha = .12f)
        "deep" -> Color(0xFF020812)
        "flow" -> accent.copy(alpha = .18f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    SettingsScreen {
        FormSection("Предпросмотр") {
            Surface(
                color = previewColor,
                shape = RoundedCornerShape(16.dp),
                border = if (style == "classic") null else BorderStroke(1.dp, accent.copy(alpha = .55f)),
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("VPN подключён", color = accent, fontWeight = FontWeight.SemiBold)
                    if (name) Text(profileName.ifBlank { "Shadow Link" }, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 5.dp))
                    if (timer) Text("00:12:48", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    if (route) Text("Весь трафик через VPN", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    if (stats) Text("↓ 139.6 МБ   ↑ 10 МБ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        FormSection("Стиль") {
            val styles = listOf(
                Triple("classic", "Классическая", "Текущая карточка Shadow Link"),
                Triple("matter", "Dark Matter", "Сфера частиц на тёмной поверхности"),
                Triple("glass", "Стекло", "Сфера внутри многослойного стекла"),
                Triple("deep", "Глубина", "Дымчатое стекло и приглушённая сфера"),
                Triple("flow", "Поток", "Стекло и цифровая лента"),
            )
            styles.forEachIndexed { index, item ->
                CardStyleChoiceRow(item.first, item.second, item.third, accent, style == item.first) { scope.launch { settingsStore.saveVpnCardStyle(item.first) } }
                if (index < styles.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 102.dp))
            }
        }
        if (style != "classic") {
            FormSection("Палитра") {
                ToggleRow("Как у Dark Matter", "Использовать цвет сферы на главной", syncPalette) {
                    scope.launch { settingsStore.saveVpnCardSyncPalette(it) }
                }
                if (!syncPalette) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ColorChoiceRow("Ice Blue", Color(0xFF82BEFF), palette == "iceBlue") { scope.launch { settingsStore.saveVpnCardPalette("iceBlue") } }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ColorChoiceRow("Emerald", Color(0xFF62EFC6), palette == "emerald") { scope.launch { settingsStore.saveVpnCardPalette("emerald") } }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ColorChoiceRow("Violet", Color(0xFFB290FF), palette == "violet") { scope.launch { settingsStore.saveVpnCardPalette("violet") } }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ColorChoiceRow("Silver", Color(0xFFD7E4F5), palette == "silver") { scope.launch { settingsStore.saveVpnCardPalette("silver") } }
                }
            }
        }
        FormSection("Данные карточки") {
            ToggleRow("Таймер подключения", "Показывать длительность текущего сеанса", timer) { scope.launch { settingsStore.saveVpnCardTimer(it) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Название подключения", "Показывать выбранный профиль", name) { scope.launch { settingsStore.saveVpnCardName(it) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Режим маршрутизации", "Показывать маршрут трафика", route) { scope.launch { settingsStore.saveVpnCardRoute(it) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Статистика", "Показывать состояние и трафик", stats) { scope.launch { settingsStore.saveVpnCardStats(it) } }
        }
        Text("На Android состояние VPN также отображается в постоянном уведомлении и системной строке состояния.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
    }
}

@Composable
fun ShadowVpnParametersScreen(settingsStore: SettingsStore) {
    val scope = rememberCoroutineScope()
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val connectionMode by settingsStore.connectionMode.collectAsStateWithLifecycle(initialValue = SettingsStore.CONNECTION_MODE_VPN)
    val turnTransport by settingsStore.turnTransport.collectAsStateWithLifecycle(initialValue = SettingsStore.TURN_TRANSPORT_TCP)
    val obfsMode by settingsStore.obfsMode.collectAsStateWithLifecycle(initialValue = "audio")
    val dnsPreset by settingsStore.goDnsPreset.collectAsStateWithLifecycle(initialValue = "yandex")
    val dnsCustom by settingsStore.goDnsCustom.collectAsStateWithLifecycle(initialValue = "")
    val dnsDohCustom by settingsStore.goDnsDohCustom.collectAsStateWithLifecycle(initialValue = "")
    val manualPorts by settingsStore.manualPortsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val dtlsPort by settingsStore.serverDtlsPort.collectAsStateWithLifecycle(initialValue = 56000)
    val wgPort by settingsStore.serverWgPort.collectAsStateWithLifecycle(initialValue = 56001)
    val rawPort by settingsStore.serverRawPort.collectAsStateWithLifecycle(initialValue = 56003)
    val directPort by settingsStore.serverDirectPort.collectAsStateWithLifecycle(initialValue = 56002)
    val listenPort by settingsStore.listenPort.collectAsStateWithLifecycle(initialValue = 9000)
    val turnHosts by settingsStore.turnHosts.collectAsStateWithLifecycle(initialValue = "")
    val socksPort by settingsStore.socksPort.collectAsStateWithLifecycle(initialValue = SettingsStore.DEFAULT_SOCKS_PORT)
    val socksAuth by settingsStore.socksAuthEnabled.collectAsStateWithLifecycle(initialValue = false)
    val socksUsername by settingsStore.socksUsername.collectAsStateWithLifecycle(initialValue = "")
    val socksPassword by settingsStore.socksPassword.collectAsStateWithLifecycle(initialValue = "")
    val autoLogs by settingsStore.autoSwitchToLogs.collectAsStateWithLifecycle(initialValue = true)
    val pipeline by settingsStore.connectionPipelineEnabled.collectAsStateWithLifecycle(initialValue = true)
    val stopOnWifi by settingsStore.stopOnWifi.collectAsStateWithLifecycle(initialValue = false)
    val bypassRefresh by settingsStore.bypassAutoRefresh.collectAsStateWithLifecycle(initialValue = true)

    var dtlsInput by remember(dtlsPort) { mutableStateOf(dtlsPort.toString()) }
    var wgInput by remember(wgPort) { mutableStateOf(wgPort.toString()) }
    var rawInput by remember(rawPort) { mutableStateOf(rawPort.toString()) }
    var directInput by remember(directPort) { mutableStateOf(directPort.toString()) }
    var listenInput by remember(listenPort) { mutableStateOf(listenPort.toString()) }
    var hostsInput by remember(turnHosts) { mutableStateOf(turnHosts) }
    var dnsInput by remember(dnsCustom) { mutableStateOf(dnsCustom) }
    var dohInput by remember(dnsDohCustom) { mutableStateOf(dnsDohCustom) }
    var socksPortInput by remember(socksPort) { mutableStateOf(socksPort.toString()) }
    var socksUserInput by remember(socksUsername) { mutableStateOf(socksUsername) }
    var socksPassInput by remember(socksPassword) { mutableStateOf(socksPassword) }
    var message by remember { mutableStateOf("") }

    fun savePorts() {
        val dtls = dtlsInput.toIntOrNull()
        val wg = wgInput.toIntOrNull()
        val raw = rawInput.toIntOrNull()
        val direct = directInput.toIntOrNull()
        val local = listenInput.toIntOrNull()
        if (listOf(dtls, wg, raw, direct, local).any { it == null || it !in 1..65535 }) {
            message = "Проверьте номера портов"
            return
        }
        scope.launch {
            settingsStore.savePorts(dtls!!, wg!!, local!!)
            settingsStore.saveServerRawPort(raw!!)
            settingsStore.saveServerDirectPort(direct!!)
            message = "Порты сохранены"
        }
    }

    SettingsScreen {
        if (running) {
            Text("VPN работает. Изменения режима, транспорта и маскировки применятся после переподключения.", color = slWarningColor(), fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        }
        FormSection("Режим подключения") {
            ChoiceRow("WireGuard", connectionMode == SettingsStore.CONNECTION_MODE_VPN) {
                if (!running) scope.launch { settingsStore.saveConnectionMode(SettingsStore.CONNECTION_MODE_VPN) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceRow("Raw tunnel", connectionMode == SettingsStore.CONNECTION_MODE_RAWTUN) {
                if (!running) scope.launch { settingsStore.saveConnectionMode(SettingsStore.CONNECTION_MODE_RAWTUN) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceRow("Локальный SOCKS5", connectionMode == SettingsStore.CONNECTION_MODE_SOCKS) {
                if (!running) scope.launch { settingsStore.saveConnectionMode(SettingsStore.CONNECTION_MODE_SOCKS) }
            }
        }
        if (connectionMode == SettingsStore.CONNECTION_MODE_SOCKS) {
            FormSection("SOCKS5") {
                SettingsLabeledField("Порт", socksPortInput, { socksPortInput = it.filter(Char::isDigit) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ToggleRow("Авторизация", "Требовать логин и пароль", socksAuth) { scope.launch { settingsStore.saveSocksAuthEnabled(it) } }
                if (socksAuth) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsLabeledField("Логин", socksUserInput, { socksUserInput = it })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsLabeledField("Пароль", socksPassInput, { socksPassInput = it }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                }
                PrimaryAction("Сохранить SOCKS5", enabled = socksPortInput.toIntOrNull() in 1..65535 && (!socksAuth || socksUserInput.isNotBlank() && socksPassInput.isNotBlank())) {
                    scope.launch {
                        settingsStore.saveSocksPort(socksPortInput.toInt())
                        settingsStore.saveSocksUsername(socksUserInput)
                        settingsStore.saveSocksPassword(socksPassInput)
                        message = "SOCKS5 сохранён: ${SettingsStore.socksListenAddress(socksPortInput.toInt())}"
                    }
                }
            }
        }
        FormSection("TURN и маскировка") {
            ChoiceRow("TURN по TCP", turnTransport == SettingsStore.TURN_TRANSPORT_TCP) {
                if (!running) scope.launch { settingsStore.saveTurnTransport(SettingsStore.TURN_TRANSPORT_TCP) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceRow("TURN по UDP", turnTransport == SettingsStore.TURN_TRANSPORT_UDP) {
                if (!running) scope.launch { settingsStore.saveTurnTransport(SettingsStore.TURN_TRANSPORT_UDP) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceRow("Маскировка под аудио", obfsMode == "audio") { if (!running) scope.launch { settingsStore.saveObfsMode("audio") } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceRow("Маскировка под видео", obfsMode == "video") { if (!running) scope.launch { settingsStore.saveObfsMode("video") } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsLabeledField("Свои TURN-адреса", hostsInput, { hostsInput = it }, emptyHint = "Необязательно")
            PrimaryAction("Сохранить TURN-адреса") { scope.launch { settingsStore.saveTurnHosts(hostsInput); message = "TURN-адреса сохранены" } }
        }
        FormSection("DNS") {
            listOf("yandex" to "Яндекс DNS", "cloudflare" to "Cloudflare", "google" to "Google", "custom" to "Свои DNS", "doh-custom" to "Свои DoH").forEachIndexed { index, (value, title) ->
                ChoiceRow(title, dnsPreset == value) { scope.launch { settingsStore.saveGoDns(value, dnsInput, dohInput) } }
                if (index < 4) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (dnsPreset == "custom") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("IP-адреса DNS", dnsInput, { dnsInput = it }, emptyHint = "1.1.1.1, 8.8.8.8")
            }
            if (dnsPreset == "doh-custom") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("URL DoH", dohInput, { dohInput = it }, emptyHint = "https://…/dns-query", singleLine = false)
            }
            if (dnsPreset == "custom" || dnsPreset == "doh-custom") {
                PrimaryAction("Сохранить DNS") { scope.launch { settingsStore.saveGoDns(dnsPreset, dnsInput, dohInput); message = "DNS сохранён" } }
            }
        }
        FormSection("Порты") {
            ToggleRow("Ручные порты", "Обычно оставьте автоматический выбор", manualPorts) { scope.launch { settingsStore.saveManualPortsEnabled(it) } }
            if (manualPorts) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("DTLS", dtlsInput, { dtlsInput = it.filter(Char::isDigit) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("WireGuard", wgInput, { wgInput = it.filter(Char::isDigit) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("Raw tunnel", rawInput, { rawInput = it.filter(Char::isDigit) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("Прямое подключение", directInput, { directInput = it.filter(Char::isDigit) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLabeledField("Локальный порт", listenInput, { listenInput = it.filter(Char::isDigit) })
                PrimaryAction("Сохранить порты", onClick = ::savePorts)
            }
        }
        FormSection("Поведение") {
            ToggleRow("Переходить в журнал", "Показывать журнал при запуске", autoLogs) { scope.launch { settingsStore.saveAutoSwitchToLogs(it) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Этапы подключения", "DNS → VK → DTLS → VPN", pipeline) { scope.launch { settingsStore.saveConnectionPipelineEnabled(it) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Отключать на Wi-Fi", "Использовать VPN только в мобильной сети", stopOnWifi) { scope.launch { settingsStore.saveStopOnWifi(it) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Обновлять маршруты обхода", "Повторно разрешать домены обхода", bypassRefresh) { scope.launch { settingsStore.saveBypassAutoRefresh(it) } }
        }
        if (message.isNotBlank()) Text(message, color = if (message.contains("сохран")) MaterialTheme.colorScheme.tertiary else slWarningColor(), fontSize = 13.sp, modifier = Modifier.padding(14.dp))
        Text("Технические параметры применяются к следующему запуску VPN. Профиль подключения редактируется отдельно в разделе «Подключения».", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
    }
}

@Composable
private fun SettingsLabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    emptyHint: String = "",
    singleLine: Boolean = true,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 15.sp)
        SLFormTextField(value, onValueChange, emptyHint, singleLine = singleLine, visualTransformation = visualTransformation)
    }
}

@Composable
fun ShadowDataScreen(settingsStore: SettingsStore, onOpenConnections: () -> Unit) {
    val profile by settingsStore.currentProfileName.collectAsStateWithLifecycle(initialValue = "")
    val context = LocalContext.current
    val store = remember { ProfilesStore(context) }
    val scope = rememberCoroutineScope()
    var pendingRestore by remember { mutableStateOf<String?>(null) }
    var pendingReset by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            runCatching { store.exportBackupJson() }.onSuccess { json ->
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) } }
                message = "Резервная копия создана"
            }.onFailure { message = it.message ?: "Не удалось создать копию" }
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Файл не читается") } }
                .onSuccess { pendingRestore = it }.onFailure { message = it.message ?: "Не удалось прочитать копию" }
        }
    }
    SettingsScreen {
        FormSection("Данные приложения") {
            ValueRow("Текущий профиль", profile.ifBlank { "Не выбран" })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ValueRow("Хранение", "На этом устройстве")
        }
        FormSection("Резервная копия") {
            TextButton(onClick = { createBackup.launch("shadow-link-backup.json") }, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text("Создать резервную копию") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(onClick = { openBackup.launch(arrayOf("application/json", "text/*")) }, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text("Восстановить из копии") }
        }
        FormSection("Обслуживание") {
            TextButton(onClick = { pendingReset = "cache" }, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Text("Очистить кэш подключений", color = slWarningColor())
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(onClick = { pendingReset = "browser" }, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Text("Сбросить профиль браузера", color = MaterialTheme.colorScheme.error)
            }
        }
        PrimaryAction("Управление подключениями", onClick = onOpenConnections)
        if (message.isNotBlank()) Text(message, color = if (message.contains("создана") || message.contains("восстановлено")) MaterialTheme.colorScheme.tertiary else slWarningColor(), fontSize = 13.sp, modifier = Modifier.padding(14.dp))
        Text("Копия содержит секретные параметры VPN. Храните её как пароль. Восстановление заменит текущую библиотеку подключений.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
    }
    pendingRestore?.let { raw ->
        SLConfirmationDialog(
            title = "Восстановить резервную копию?",
            message = "Текущие подключения, группы и подписки будут заменены.",
            confirmTitle = "Восстановить",
            onDismiss = { pendingRestore = null },
            onConfirm = {
                pendingRestore = null
                scope.launch { runCatching { store.restoreBackupJson(raw) }.onSuccess { message = "Восстановлено подключений: $it" }.onFailure { message = it.message ?: "Ошибка восстановления" } }
            },
        )
    }
    pendingReset?.let { target ->
        val browser = target == "browser"
        SLConfirmationDialog(
            title = if (browser) "Сбросить профиль браузера?" else "Очистить кэш подключений?",
            message = if (browser) "Сохранённый вход VK, cookies и данные встроенного браузера будут удалены." else "Временные файлы будут удалены. Подключения и их секреты сохранятся.",
            confirmTitle = if (browser) "Сбросить" else "Очистить",
            destructive = true,
            onDismiss = { pendingReset = null },
            onConfirm = {
                pendingReset = null
                scope.launch {
                    runCatching {
                        if (browser) {
                            VkAuthWebViewManager.clearVkAuthCookies()
                            VkWebViewCookies.clearCaptchaCookies()
                            android.webkit.WebStorage.getInstance().deleteAllData()
                            withContext(Dispatchers.IO) {
                                listOf("vk_profile.json", "captcha_browser_fp").forEach { name ->
                                    java.io.File(context.filesDir, name).delete()
                                }
                            }
                        } else {
                            withContext(Dispatchers.IO) {
                                context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                            }
                        }
                    }.onSuccess {
                        message = if (browser) "Профиль браузера сброшен" else "Кэш подключений очищен"
                    }.onFailure { message = it.message ?: "Не удалось выполнить очистку" }
                }
            },
        )
    }
}

@Composable
fun ShadowAdvancedScreen(
    settingsStore: SettingsStore,
    onBack: () -> Unit,
    onOpenDetailed: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenBackground: () -> Unit,
) {
    val context = LocalContext.current
    val profilesStore = remember { ProfilesStore(context) }
    val profiles by profilesStore.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val enabled by settingsStore.advancedMode.collectAsStateWithLifecycle(initialValue = false)
    val detailedLogs by settingsStore.detailedLogs.collectAsStateWithLifecycle(initialValue = false)
    val vkPath by settingsStore.vkAnonPath.collectAsStateWithLifecycle(initialValue = "vkcalls")
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf("main") }

    BackHandler(enabled = page != "main") { page = "main" }
    when {
        page == "shared" -> {
            ShadowSharedVkLinksScreen(settingsStore) { page = "main" }
            return
        }
        page == "browser" -> {
            ShadowBrowserProfileScreen { page = "main" }
            return
        }
        page.startsWith("health:") -> {
            val profile = profiles.firstOrNull { it.id == page.substringAfter(':') }
            if (profile != null) ShadowHashHealthScreen(settingsStore, profile) { page = "main" }
            else page = "main"
            return
        }
    }

    ShadowLinkDetailFrame("Расширенный режим", onBack) {
        SettingsScreen {
            FormSection("") {
                ToggleRow("Расширенный режим", "Показывает технические инструменты", enabled) { scope.launch { settingsStore.saveAdvancedMode(it) } }
            }
            Text("Выключение не сбрасывает сохранённые параметры подключения.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp))
            if (enabled) {
                FormSection("Соединение") {
                    SLMenuRow("Параметры VPN", "Транспорт, DNS, порты и режим", Icons.Outlined.Settings, showChevron = true, onClick = onOpenDetailed)
                }
                FormSection("Инструменты VK") {
                    SLMenuRow("Общий список ссылок", "До четырёх VK Call Link", Icons.Outlined.Link, showChevron = true) { page = "shared" }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow(
                        "Старый способ проверки VK",
                        "Принудительно использует путь с капчей",
                        vkPath == "legacy",
                    ) { legacy -> scope.launch { settingsStore.saveVkAnonPath(if (legacy) "legacy" else "vkcalls") } }
                    profiles.forEach { profile ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SLMenuRow("Проверка: ${profile.name}", "Состояние VK-хешей подключения", Icons.Outlined.Checklist, showChevron = true) {
                            page = "health:${profile.id}"
                        }
                    }
                }
                FormSection("Обслуживание") {
                    ToggleRow("Подробный журнал каждую секунду", "Увеличивает объём диагностических сообщений", detailedLogs) {
                        scope.launch { settingsStore.saveDetailedLogs(it) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow("Технический журнал", "События приложения и VPN", Icons.Outlined.Terminal, showChevron = true, onClick = onOpenLogs)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow("Профиль браузера", "Cookies, вход VK и отпечаток", Icons.Outlined.Language, showChevron = true) { page = "browser" }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLMenuRow("Фоновая работа", "Батарея и стабильность VPN", Icons.Outlined.Settings, showChevron = true, onClick = onOpenBackground)
                }
            }
        }
    }
}

@Composable
fun ShadowBackgroundScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? MainActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    var unrestricted by remember { mutableStateOf(activity?.isBatteryOptimizationDisabled() == true) }

    DisposableEffect(lifecycleOwner, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                unrestricted = activity?.isBatteryOptimizationDisabled() == true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    ShadowLinkDetailFrame("Фоновая работа", onBack) {
        SettingsScreen {
            FormSection("VPN в фоне") {
                ValueRow(
                    "Оптимизация батареи",
                    if (unrestricted) "Отключена" else "Включена",
                    if (unrestricted) MaterialTheme.colorScheme.tertiary else slWarningColor(),
                )
            }
            Text(
                if (unrestricted) {
                    "Android не должен останавливать VPN при выключенном экране."
                } else {
                    "Разрешите Shadow Link работать без ограничений батареи, иначе система может остановить VPN в фоне."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
            PrimaryAction(if (unrestricted) "Открыть системные настройки" else "Разрешить фоновую работу") {
                if (unrestricted) activity?.openBatteryOptimizationSettings()
                else activity?.requestBatteryOptimizationExemption()
            }
            Text(
                "На POCO / Xiaomi (HyperOS) дополнительно выберите: Батарея → Без ограничений. Системный диалог на этих устройствах может не появляться автоматически.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
        }
    }
}

@Composable
private fun ShadowSharedVkLinksScreen(settingsStore: SettingsStore, onBack: () -> Unit) {
    val stored by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    var values by remember(stored) {
        mutableStateOf(stored.split(Regex("[,\\s\\n]+"), limit = 4).filter { it.isNotBlank() }.let { list -> List(4) { list.getOrElse(it) { "" } } })
    }
    val scope = rememberCoroutineScope()
    ShadowLinkDetailFrame("Общий список ссылок", onBack) {
        SettingsScreen {
            FormSection("VK Call Link") {
                values.forEachIndexed { index, value ->
                    SLFormTextField(value, { next -> values = values.toMutableList().also { it[index] = next } }, "Ссылка ${index + 1}")
                    if (index < 3) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            Text("Используются подключениями, в которых выбран общий список. Можно указать до четырёх ссылок или хешей.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp))
            PrimaryAction("Сохранить") {
                scope.launch { settingsStore.saveGlobalVkHashes(values.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")) }
            }
        }
    }
}

@Composable
private fun ShadowHashHealthScreen(settingsStore: SettingsStore, profile: ConnectionProfile, onBack: () -> Unit) {
    val context = LocalContext.current
    val global by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")
    val vkPath by settingsStore.vkAnonPath.collectAsStateWithLifecycle(initialValue = "vkcalls")
    val source = if (profile.useGlobalHashes) global.ifBlank { profile.vkHashes } else profile.vkHashes
    val hashes = remember(source) { source.split(Regex("[,\\s\\n]+"), limit = 4).map { it.trim() }.filter { it.isNotEmpty() } }
    var results by remember(profile.id) { mutableStateOf<Map<Int, HashCheckResult>>(emptyMap()) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    ShadowLinkDetailFrame("Проверка ссылок", onBack) {
        SettingsScreen {
            FormSection(profile.name) {
                if (hashes.isEmpty()) {
                    Text("В подключении нет VK-хешей", color = slWarningColor(), modifier = Modifier.padding(16.dp))
                } else hashes.forEachIndexed { index, hash ->
                    val result = results[index + 1]
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Ссылка ${index + 1}", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                        Text(hash.take(12) + if (hash.length > 12) "…" else "", color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        result?.let { Text(it.message, color = when (it.status) { "ok" -> MaterialTheme.colorScheme.tertiary; "checking", "solving_captcha" -> MaterialTheme.colorScheme.primary; else -> slWarningColor() }, fontSize = 12.sp) }
                    }
                    if (index < hashes.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            PrimaryAction(if (checking) "Проверяем…" else "Проверить ссылки", enabled = hashes.isNotEmpty() && !checking) {
                checking = true
                scope.launch {
                    results = HashCheckHelper.checkHashes(
                        context,
                        hashes.mapIndexed { index, hash -> index + 1 to hash },
                        vkAnonPath = vkPath,
                        authorizationMode = if (VkAuthWebViewManager.hasVkAuthorization()) {
                            VKAuthorizationMode.AUTHORIZED
                        } else {
                            VKAuthorizationMode.AUTOMATIC
                        },
                    ) { slot, result ->
                        scope.launch(Dispatchers.Main) { results = results + (slot to result) }
                    }
                    checking = false
                }
            }
        }
    }
}

@Composable
private fun ShadowBrowserProfileScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var hasSession by remember { mutableStateOf(VkAuthWebViewManager.hasVkSessionCookie()) }
    var confirmReset by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    ShadowLinkDetailFrame("Профиль браузера", onBack) {
        SettingsScreen {
            FormSection("Состояние") {
                ValueRow("Вход VK", if (hasSession) "Сохранён" else "Не выполнен", if (hasSession) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ValueRow("Хранение", "На этом устройстве")
            }
            Text("Профиль содержит cookies и данные встроенного браузера. Он не входит в резервную копию подключений.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp))
            SLPrimaryButton("Сбросить профиль браузера", destructive = true, onClick = { confirmReset = true })
            if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(14.dp))
        }
    }
    if (confirmReset) SLConfirmationDialog(
        title = "Сбросить профиль браузера?",
        message = "Сохранённый вход VK, cookies и данные встроенного браузера будут удалены.",
        confirmTitle = "Сбросить",
        destructive = true,
        onDismiss = { confirmReset = false },
        onConfirm = {
            confirmReset = false
            scope.launch {
                VkAuthWebViewManager.clearVkAuthCookies()
                VkWebViewCookies.clearCaptchaCookies()
                android.webkit.WebStorage.getInstance().deleteAllData()
                withContext(Dispatchers.IO) { listOf("vk_profile.json", "captcha_browser_fp").forEach { java.io.File(context.filesDir, it).delete() } }
                hasSession = false
                message = "Профиль браузера сброшен"
            }
        },
    )
}

@Composable
fun ShadowAboutScreen(
    settingsStore: SettingsStore,
    onUpdateFound: (AppReleaseInfo) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profilesStore = remember(context) { ProfilesStore(context) }
    val profiles by profilesStore.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val subscriptions by profilesStore.subscriptions.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentProfileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val currentProfile = profiles.firstOrNull { it.id == currentProfileId }
    val lastSyncAt = latestProfileSyncAt(currentProfile, subscriptions)
    val lastSyncText = remember(lastSyncAt) {
        if (lastSyncAt > 0L) {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastSyncAt))
        } else {
            "Ещё не выполнялась"
        }
    }
    val includeBeta by settingsStore.includeBetaUpdates.collectAsStateWithLifecycle(initialValue = false)
    val updateInterval by settingsStore.updateCheckIntervalHours.collectAsStateWithLifecycle(initialValue = DEFAULT_UPDATE_CHECK_INTERVAL_HOURS)
    var checking by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf("") }
    var releaseUrl by remember { mutableStateOf("") }
    var showLicense by remember { mutableStateOf(false) }
    fun open(url: String) { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    SettingsScreen {
        FormSection("") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.brand_mark),
                    contentDescription = "Иконка Shadow Link",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(88.dp),
                )
                Text("Shadow Link", color = MaterialTheme.colorScheme.onSurface, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text(
                    "${BuildConfig.VERSION_NAME.removePrefix("v")} · сборка ${BuildConfig.VERSION_CODE}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
            }
        }
        FormSection("Автор проекта") {
            Text("MAVERICK", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, top = 16.dp))
            Text("Создатель Shadow Link", color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
            Text("Концепция, архитектура, разработка приложения и серверной части, дизайн и развитие проекта.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
        }
        FormSection("Диагностика версий") {
            DiagnosticValueRow("Версия приложения", BuildConfig.VERSION_NAME.removePrefix("v"))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DiagnosticValueRow("Сборка", BuildConfig.VERSION_CODE.toString())
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DiagnosticValueRow("Tunnel / engine", BuildConfig.TUNNEL_ENGINE_VERSION)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DiagnosticValueRow("Модуль сервера", BuildConfig.BUNDLED_SERVER_VERSION)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DiagnosticValueRow("API выбранного сервера", serverContractLabel(currentProfile?.serverVK ?: ServerVKSettings()))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DiagnosticValueRow("Последняя синхронизация", lastSyncText)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DiagnosticValueRow(
                "Профиль",
                currentProfile?.let { "${it.name}\n${it.id}" } ?: "Не выбран",
                monospace = currentProfile != null,
            )
        }
        FormSection("Обновления") {
            ToggleRow(
                title = "Автопроверка обновлений",
                subtitle = "GitHub Releases · каждые 24 часа",
                checked = updateInterval != UPDATE_CHECK_NEVER,
                onCheckedChange = { enabled ->
                    scope.launch {
                        settingsStore.saveUpdateCheckIntervalHours(if (enabled) DEFAULT_UPDATE_CHECK_INTERVAL_HOURS else UPDATE_CHECK_NEVER)
                    }
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow(
                title = "Предрелизные версии",
                subtitle = "Получать beta-сборки",
                checked = includeBeta,
                onCheckedChange = { enabled -> scope.launch { settingsStore.saveIncludeBetaUpdates(enabled) } },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(
                onClick = {
                    if (!checking) scope.launch {
                        checking = true
                        runCatching { fetchLatestReleaseInfo(BuildConfig.VERSION_NAME, includeBeta) }
                            .onSuccess { release ->
                                if (release == null) {
                                    updateMessage = "Не удалось получить сведения о выпуске"
                                } else {
                                    releaseUrl = release.releaseUrl
                                    updateMessage = if (isNewerVersion(BuildConfig.VERSION_NAME, release.versionTag, includeBeta)) {
                                        onUpdateFound(release)
                                        "Доступна ${release.versionTag} · можно установить"
                                    } else {
                                        "Установлена актуальная версия"
                                    }
                                }
                            }
                            .onFailure { updateMessage = it.message ?: "Ошибка проверки" }
                        checking = false
                    }
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) { Text(if (checking) "Проверка…" else "Проверить обновления") }
            if (updateMessage.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ValueRow("Статус", updateMessage, if (updateMessage.startsWith("Доступна")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (releaseUrl.isNotBlank() && updateMessage.startsWith("Доступна")) {
                TextButton(onClick = { open(releaseUrl) }, modifier = Modifier.fillMaxWidth()) { Text("Открыть выпуск") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ValueRow("Платформа", "Android")
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ValueRow("Протокол", "Shadow Link / qWDDT")
        }
        FormSection("Исходные проекты") {
            TextButton(onClick = { open("https://github.com/anton48/vk-turn-proxy-ios") }, modifier = Modifier.fillMaxWidth()) { Text("VK Turn Proxy · anton48") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(onClick = { open("https://github.com/cacggghp/vk-turn-proxy") }, modifier = Modifier.fillMaxWidth()) { Text("vk-turn-proxy · cacggghp") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(onClick = { open("https://github.com/amurcanov/proxy-turn-vk-android") }, modifier = Modifier.fillMaxWidth()) { Text("qWDTT / WDTT · amurcanov") }
        }
        FormSection("Лицензия") {
            TextButton(onClick = { showLicense = true }, modifier = Modifier.fillMaxWidth()) {
                Text("GNU GPL v3.0", modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                Text("Открыть", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (showLicense) {
        val licenseText = remember {
            runCatching { context.assets.open("LICENSE").bufferedReader().use { it.readText() } }
                .getOrElse { "Не удалось прочитать лицензию из приложения." }
        }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showLicense = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "GNU GPL v3.0",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f).padding(start = 8.dp),
                        )
                        TextButton(onClick = { showLicense = false }) { Text("Готово") }
                    }
                    Text(
                        licenseText,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    )
                }
            }
        }
    }
}
