package com.wdtt.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.ConnectionProfile
import com.wdtt.client.ManagedServer
import com.wdtt.client.ProfilesStore
import com.wdtt.client.ServersStore
import com.wdtt.client.VkAuthWebViewManager
import com.wdtt.client.VkCallHashGenerator
import com.wdtt.client.VpsMigrationRequest
import com.wdtt.client.VpsProvisionRequest
import com.wdtt.client.VpsProvisionRunner
import com.wdtt.client.VpsJournal
import com.wdtt.client.VpsJournalEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID

private enum class SetupStage { ACCESS, REVIEW, INSTALLING, VK, READY }
private enum class ReadyPage { CHECKS, UPDATE, HISTORY, MIGRATE, SNAPSHOT_EXPORT, SNAPSHOT_RESTORE, ACCESS, INFO }

private fun ReadyPage.title(): String = when (this) {
    ReadyPage.CHECKS -> "Проверка работы"
    ReadyPage.UPDATE -> "Обновление сервера"
    ReadyPage.HISTORY -> "Проверка работы"
    ReadyPage.MIGRATE -> "Перенос на другой VPS"
    ReadyPage.SNAPSHOT_EXPORT -> "Скачать снимок"
    ReadyPage.SNAPSHOT_RESTORE -> "Развернуть из снимка"
    ReadyPage.ACCESS -> "Доступ к серверу"
    ReadyPage.INFO -> "Сведения о VPS"
}

private fun String.toSetupStage(): SetupStage = when (this) {
    "review" -> SetupStage.REVIEW
    "installing" -> SetupStage.INSTALLING
    "vk" -> SetupStage.VK
    "ready" -> SetupStage.READY
    else -> SetupStage.ACCESS
}

private fun SetupStage.persisted() = name.lowercase()

@Composable
fun DeployScreen(
    initialServerId: String?,
    onBack: () -> Unit,
    onFinished: (() -> Unit)? = null,
    onOpenUsers: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val serversStore = remember { ServersStore(context) }
    val profilesStore = remember { ProfilesStore(context) }
    val runner = remember { VpsProvisionRunner(context) }
    val journal = remember { VpsJournal(context) }
    val savedServers by serversStore.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    val createsNew = remember { initialServerId == null }

    var serverId by rememberSaveable { mutableStateOf(initialServerId) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var stage by rememberSaveable { mutableStateOf(SetupStage.ACCESS) }
    var host by rememberSaveable { mutableStateOf("") }
    var vpnHost by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("22") }
    var useKey by rememberSaveable { mutableStateOf(false) }
    var password by rememberSaveable { mutableStateOf("") }
    var privateKey by remember { mutableStateOf("") }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var rememberAccess by rememberSaveable { mutableStateOf(false) }
    var fingerprint by rememberSaveable { mutableStateOf("") }
    var candidateFingerprint by rememberSaveable { mutableStateOf("") }
    var hashes by remember { mutableStateOf<List<String>>(emptyList()) }
    var installationStarted by rememberSaveable { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var remoteStage by remember { mutableStateOf("") }
    var reportOs by remember { mutableStateOf("") }
    var reportFreeMb by remember { mutableStateOf(0L) }
    var reportResume by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var readyPage by rememberSaveable { mutableStateOf<ReadyPage?>(null) }
    var showForgetConfirm by rememberSaveable { mutableStateOf(false) }
    var showSetupMenu by rememberSaveable { mutableStateOf(false) }
    var pendingSnapshotExport by remember { mutableStateOf<File?>(null) }
    var pendingSnapshotRestore by remember { mutableStateOf<File?>(null) }
    var migrationFingerprint by rememberSaveable { mutableStateOf("") }
    var candidateMigrationFingerprint by rememberSaveable { mutableStateOf("") }
    var journalEntries by remember { mutableStateOf<List<VpsJournalEntry>>(emptyList()) }

    val effectiveEndpoint = vpnHost.trim().lowercase().ifBlank { host.trim() }
    val displayName = name.trim().ifBlank { if (host.isBlank()) "Новый сервер" else "qWDTT · ${host.trim()}" }
    val hasAccess = if (useKey) privateKey.isNotBlank() else password.isNotBlank()

    LaunchedEffect(host, busy, readyPage, message, error) {
        if (host.isNotBlank()) journalEntries = journal.entries(host)
    }

    LaunchedEffect(initialServerId, savedServers) {
        if (!loaded && initialServerId != null) {
            val server = savedServers.firstOrNull { it.id == initialServerId } ?: return@LaunchedEffect
            serverId = server.id
            host = server.ip
            vpnHost = server.vpnHost
            name = server.name
            port = server.sshPort.ifBlank { "22" }
            useKey = server.sshUseKey
            password = server.sshPassword
            privateKey = server.sshPrivateKey
            passphrase = server.sshKeyPassphrase
            rememberAccess = server.rememberAccess
            fingerprint = server.sshFingerprint
            hashes = server.vkHashes
            installationStarted = server.installationStarted
            stage = server.setupStep.toSetupStage()
            loaded = true
        } else if (initialServerId == null) {
            loaded = true
        }
    }

    suspend fun checkpoint(nextStage: SetupStage = stage): ManagedServer {
        val existing = serverId?.let { serversStore.getServerOnce(it) }
        val draft = (existing ?: ManagedServer(
            id = "",
            name = displayName,
            ip = host.trim(),
            sshLogin = "root",
            sshPassword = "",
            sshUseKey = useKey,
            sshPrivateKey = "",
            sshKeyPassphrase = "",
            sshKeyName = "",
            sshPort = port,
            dns1 = "1.1.1.1",
            dns2 = "1.0.0.1",
            adminPassword = "",
        )).copy(
            name = displayName,
            ip = host.trim(),
            vpnHost = vpnHost.trim().lowercase(),
            sshLogin = "root",
            sshPassword = if (rememberAccess && !useKey) password else "",
            sshUseKey = useKey,
            sshPrivateKey = if (rememberAccess && useKey) privateKey else "",
            sshKeyPassphrase = if (rememberAccess && useKey) passphrase else "",
            sshPort = port,
            sshFingerprint = fingerprint,
            setupStep = nextStage.persisted(),
            vkHashes = hashes,
            rememberAccess = rememberAccess,
            installationStarted = installationStarted,
        )
        val saved = if (draft.id.isBlank()) serversStore.addServer(draft) else {
            serversStore.updateServer(draft)
            draft
        }
        serverId = saved.id
        return saved
    }

    fun validationError(): String? {
        val pieces = host.trim().split('.')
        if (pieces.size != 4 || pieces.any { it.toIntOrNull() !in 0..255 || it != (it.toIntOrNull()?.toString()) }) {
            return "Введите публичный IPv4-адрес VPS без https:// и порта."
        }
        if (effectiveEndpoint.contains("://") || effectiveEndpoint.contains('/') || effectiveEndpoint.contains(':') || !effectiveEndpoint.contains('.')) {
            return "Укажите IP или домен VPN без https://, пути и порта."
        }
        if (port.toIntOrNull() !in 1..65535) return "Порт SSH должен быть от 1 до 65535."
        if (name.length > 80 || name.contains('\n')) return "Название должно быть не длиннее 80 символов."
        if (!hasAccess) return if (useKey) "Выберите закрытый SSH-ключ." else "Введите пароль root от VPS."
        return null
    }

    fun request(action: String) = VpsProvisionRequest(
        action = action,
        host = host,
        endpoint = effectiveEndpoint,
        port = port.toIntOrNull() ?: 22,
        password = if (useKey) "" else password,
        privateKey = if (useKey) privateKey else "",
        passphrase = if (useKey) passphrase else "",
        fingerprint = fingerprint,
        name = displayName,
        hashes = hashes,
    )

    fun checkVps() {
        val issue = validationError()
        if (issue != null) { error = issue; return }
        scope.launch {
            busy = true; error = null
            try {
                checkpoint(SetupStage.ACCESS)
                if (fingerprint.isBlank()) {
                    message = "Проверяем SSH-сервер…"
                    val result = runner.run(request("fingerprint"))
                    if (!result.ok) { error = VpsProvisionRunner.errorText(result.error); return@launch }
                    candidateFingerprint = result.data.optString("fingerprint")
                    if (!candidateFingerprint.startsWith("SHA256:")) error = "SSH-сервер вернул некорректный отпечаток ключа."
                } else {
                    message = "Проверяем систему и свободные порты…"
                    val result = runner.run(request("check"))
                    if (!result.ok) { error = VpsProvisionRunner.errorText(result.error); return@launch }
                    reportOs = result.data.optString("os", "Ubuntu 24.04")
                    reportFreeMb = result.data.optLong("free_mb", 0L)
                    reportResume = result.data.optBoolean("resume", false)
                    stage = SetupStage.REVIEW
                    checkpoint(stage)
                }
            } finally { busy = false }
        }
    }

    fun trustFingerprint() {
        if (!candidateFingerprint.startsWith("SHA256:")) return
        fingerprint = candidateFingerprint
        candidateFingerprint = ""
        checkVps()
    }

    fun attachExistingShadowLink() {
        val issue = validationError()
        if (issue != null) { error = issue; return }
        if (!fingerprint.startsWith("SHA256:")) {
            error = "Сначала проверьте и подтвердите SSH-ключ VPS."
            return
        }
        scope.launch {
            busy = true; error = null; message = "Читаем установленный Shadow Link…"
            try {
                val result = runner.run(request("profile"))
                if (!result.ok) { error = VpsProvisionRunner.errorText(result.error); return@launch }
                val remote = result.data
                val remoteHashes = buildList {
                    val array = remote.optJSONArray("hashes")
                    if (array != null) for (index in 0 until array.length()) {
                        array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                if (remoteHashes.isEmpty()) {
                    error = "На VPS не найдены настроенные VK-хеши."
                    return@launch
                }
                val id = serverId ?: UUID.randomUUID().toString()
                val remoteName = remote.optString("name").ifBlank { displayName }
                val savedServer = ManagedServer(
                    id = id,
                    name = remoteName,
                    ip = host.trim(),
                    sshLogin = "root",
                    sshPassword = if (rememberAccess && !useKey) password else "",
                    sshUseKey = useKey,
                    sshPrivateKey = if (rememberAccess && useKey) privateKey else "",
                    sshKeyPassphrase = if (rememberAccess && useKey) passphrase else "",
                    sshKeyName = "",
                    sshPort = port,
                    dns1 = "1.1.1.1",
                    dns2 = "1.0.0.1",
                    adminPassword = "",
                    dtlsPort = 56000,
                    wgPort = 56001,
                    vpnHost = effectiveEndpoint,
                    sshFingerprint = fingerprint,
                    setupStep = SetupStage.READY.persisted(),
                    vkHashes = remoteHashes,
                    rememberAccess = rememberAccess,
                    installationStarted = true,
                )
                if (serverId == null) serversStore.addServer(savedServer) else serversStore.updateServer(savedServer)
                val savedProfile = ConnectionProfile(
                    id = id,
                    name = remoteName,
                    peer = remote.optString("peer", "$effectiveEndpoint:56000"),
                    vkHashes = remoteHashes.joinToString(","),
                    workersPerHash = remote.optInt("workers", 30),
                    listenPort = 9000,
                    password = remote.optString("password"),
                    useGlobalHashes = false,
                    serverWgPort = 56001,
                    serverRawPort = 56003,
                    serverDirectPort = 56002,
                )
                profilesStore.saveProfile(savedProfile)
                profilesStore.applyProfile(context, id)
                serversStore.setSelectedServerId(id)
                serverId = id
                name = remoteName
                hashes = remoteHashes
                stage = SetupStage.READY
                message = "Существующий Shadow Link добавлен. Установка не запускалась."
                Toast.makeText(context, "Существующий сервер добавлен", Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }

    val uiVisibility = com.wdtt.client.LocalUiVisibility.current
    suspend fun pollInstallation() {
        while (scope.isActive) {
            uiVisibility.first { it }
            message = "Проверяем состояние на VPS…"
            val status = runner.run(request("status"))
            if (!status.ok) { error = VpsProvisionRunner.errorText(status.error); return }
            remoteStage = status.data.optString("stage")
            status.data.optString("error_code").takeIf { it.isNotBlank() }?.let {
                error = VpsProvisionRunner.errorText(it); return
            }
            when (remoteStage) {
                "needs_vk" -> {
                    stage = SetupStage.VK
                    checkpoint(stage)
                    return
                }
                "server_ready" -> {
                    stage = SetupStage.READY
                    checkpoint(stage)
                    return
                }
                "failed", "interrupted" -> {
                    error = "Установка на VPS остановилась. Проверку можно повторить: ключи и настройки сохранятся."
                    return
                }
                else -> {
                    if (!status.data.optBoolean("job_active", false)) {
                        error = "VPS вернул неизвестное состояние установки."
                        return
                    }
                    message = when (remoteStage) {
                        "packages" -> "Устанавливаем системные пакеты…"
                        "server" -> "Устанавливаем WDTT…"
                        "firewall" -> "Настраиваем сеть и firewall…"
                        "verify" -> "Проверяем установленный сервер…"
                        else -> "Установка выполняется на VPS…"
                    }
                    delay(4_000)
                }
            }
        }
    }

    fun install() {
        scope.launch {
            busy = true; error = null
            try {
                stage = SetupStage.INSTALLING
                installationStarted = true
                checkpoint(stage)
                message = "Передаём установщик и запускаем задачу на VPS…"
                val started = runner.run(request("start"))
                if (!started.ok) { error = VpsProvisionRunner.errorText(started.error); return@launch }
                pollInstallation()
            } finally { busy = false }
        }
    }

    fun createVkLinks() {
        scope.launch {
            busy = true; error = null
            try {
                if (!VkAuthWebViewManager.hasVkAuthorization()) {
                    message = "Войдите в VK…"
                    VkAuthWebViewManager.loginOnly(context).getOrThrow()
                }
                message = "Создаём ссылки VK…"
                val created = VkCallHashGenerator.generateHashes(context, (4 - hashes.size).coerceAtLeast(1)).getOrThrow()
                hashes = (hashes + created).distinct().take(4)
                checkpoint(SetupStage.VK)
            } catch (t: Throwable) {
                error = t.message ?: "Не удалось создать ссылки VK."
            } finally { busy = false }
        }
    }

    fun finishSetup() {
        if (hashes.isEmpty()) { error = "Сначала создайте хотя бы одну ссылку VK."; return }
        scope.launch {
            busy = true; error = null; message = "Привязываем ссылки и получаем профиль…"
            try {
                val result = runner.run(request("finish"))
                if (!result.ok) { error = VpsProvisionRunner.errorText(result.error); return@launch }
                val profile = result.data
                val id = serverId ?: return@launch
                profilesStore.saveProfile(
                    ConnectionProfile(
                        id = id,
                        name = profile.optString("name", displayName),
                        peer = profile.optString("peer", "$effectiveEndpoint:56000"),
                        vkHashes = hashes.joinToString(","),
                        workersPerHash = profile.optInt("workers", 30),
                        listenPort = 9000,
                        password = profile.optString("password"),
                        useGlobalHashes = false,
                        serverWgPort = 56001,
                        serverRawPort = 56003,
                        serverDirectPort = 56002,
                    )
                )
                stage = SetupStage.READY
                checkpoint(stage)
            } finally { busy = false }
        }
    }

    suspend fun applyMigrationResult(
        data: JSONObject,
        targetHost: String,
        targetEndpoint: String,
        targetFingerprint: String,
        targetPassword: String,
        moveDomain: Boolean,
    ) {
        val profileData = data.optJSONObject("profile") ?: JSONObject()
        val sourceId = serverId ?: return
        val existingProfile = profilesStore.getProfileOnce(sourceId)
        val resultHashes = buildList {
            val array = profileData.optJSONArray("hashes")
            if (array != null) for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }.ifEmpty { hashes }
        val profileTemplate = (existingProfile ?: ConnectionProfile(
            id = sourceId,
            name = displayName,
            peer = "$targetEndpoint:56000",
            vkHashes = resultHashes.joinToString(","),
            workersPerHash = 30,
            listenPort = 9000,
            password = profileData.optString("password"),
            useGlobalHashes = false,
            serverWgPort = 56001,
            serverRawPort = 56003,
            serverDirectPort = 56002,
        ))
        val migratedProfile = profileTemplate.copy(
            name = profileData.optString("name", profileTemplate.name),
            peer = profileData.optString("peer", "$targetEndpoint:56000"),
            password = profileData.optString("password", profileTemplate.password),
            vkHashes = resultHashes.joinToString(","),
        )
        if (moveDomain) {
            // Explicit move: update the existing identity in place. This is
            // the only branch allowed to replace the source endpoint/profile.
            profilesStore.saveProfile(migratedProfile.copy(id = sourceId))
            val source = serversStore.getServerOnce(sourceId)
            if (source != null) {
                serversStore.updateServer(source.copy(
                    ip = targetHost,
                    vpnHost = targetEndpoint,
                    sshPassword = if (source.rememberAccess) targetPassword else "",
                    sshUseKey = false,
                    sshPrivateKey = "",
                    sshKeyPassphrase = "",
                    sshFingerprint = targetFingerprint,
                    setupStep = SetupStage.READY.persisted(),
                    vkHashes = resultHashes,
                    installationStarted = true,
                ))
            }
            serverId = sourceId
            profilesStore.applyProfile(context, sourceId)
            serversStore.setSelectedServerId(sourceId)
        } else {
            // Safe-copy default: source server/profile remain untouched. Use a
            // fresh id for both records and select the new destination only
            // after it passed the remote profile check.
            val destinationId = UUID.randomUUID().toString()
            val source = serversStore.getServerOnce(sourceId) ?: ManagedServer(
                id = sourceId,
                name = displayName,
                ip = host,
                sshLogin = "root",
                sshPassword = "",
                sshUseKey = false,
                sshPrivateKey = "",
                sshKeyPassphrase = "",
                sshKeyName = "",
                sshPort = port,
                dns1 = "1.1.1.1",
                dns2 = "1.0.0.1",
                adminPassword = "",
            )
            val destination = source.copy(
                id = destinationId,
                name = "${source.name.ifBlank { displayName }} · $targetHost",
                ip = targetHost,
                vpnHost = targetEndpoint,
                sshPassword = if (source.rememberAccess) targetPassword else "",
                sshUseKey = false,
                sshPrivateKey = "",
                sshKeyPassphrase = "",
                sshFingerprint = targetFingerprint,
                setupStep = SetupStage.READY.persisted(),
                vkHashes = resultHashes,
                installationStarted = true,
            )
            serversStore.addServer(destination)
            profilesStore.saveProfile(migratedProfile.copy(
                id = destinationId,
                name = migratedProfile.name.ifBlank { destination.name },
            ))
            serverId = destinationId
            host = targetHost
            vpnHost = targetEndpoint
            name = destination.name
            fingerprint = targetFingerprint
            useKey = false
            password = targetPassword
            privateKey = ""
            passphrase = ""
            hashes = resultHashes
            stage = SetupStage.READY
            serversStore.setSelectedServerId(destinationId)
            profilesStore.applyProfile(context, destinationId)
        }
        readyPage = null
    }

    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }
                .getOrNull()?.takeIf { it.contains("PRIVATE KEY") }?.let {
                    privateKey = it.trim(); useKey = true
                } ?: Toast.makeText(context, "Нужен закрытый SSH-ключ, не .pub", Toast.LENGTH_LONG).show()
        }
    }

    val snapshotSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val source = pendingSnapshotExport
        if (uri != null && source != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
                    ?: error("Не удалось открыть выбранный файл")
            }.onSuccess {
                Toast.makeText(context, "Снимок сохранён", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(context, "Не удалось сохранить снимок", Toast.LENGTH_LONG).show()
            }
        }
        source?.delete()
        pendingSnapshotExport = null
    }

    val snapshotPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        pendingSnapshotRestore?.delete()
        pendingSnapshotRestore = uri?.let { selected ->
            runCatching {
                File.createTempFile("shadow-link-restore-", ".slsnapshot", context.cacheDir).also { destination ->
                    context.contentResolver.openInputStream(selected)?.use { input -> destination.outputStream().use { input.copyTo(it) } }
                        ?: error("Не удалось открыть снимок")
                }
            }.onFailure {
                Toast.makeText(context, "Не удалось прочитать снимок", Toast.LENGTH_LONG).show()
            }.getOrNull()
        }
    }

    BackHandler(enabled = !busy) {
        if (readyPage != null) readyPage = null else onBack()
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        SLNavigationBar(
            title = readyPage?.title() ?: if (createsNew) "Новый VPS" else "Мой VPS",
            onBack = { if (readyPage != null) readyPage = null else onBack() },
            modifier = Modifier.padding(horizontal = 8.dp),
            trailing = if (serverId != null && readyPage == null) {{
                Box {
                    IconButton(onClick = { showSetupMenu = true }, enabled = !busy) {
                        Icon(Icons.Default.MoreVert, "Меню VPS", tint = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(expanded = showSetupMenu, onDismissRequest = { showSetupMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (stage == SetupStage.READY) "Забыть этот VPS" else "Забыть настройку") },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { showSetupMenu = false; showForgetConfirm = true },
                        )
                    }
                }
            }} else null,
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (stage != SetupStage.READY) item {
                val step = when (stage) {
                    SetupStage.ACCESS -> "Шаг 1 из 3 · Доступ к VPS"
                    SetupStage.REVIEW -> "Шаг 1 из 3 · Подтверждение установки"
                    SetupStage.INSTALLING -> "Шаг 2 из 3 · Установка на VPS"
                    SetupStage.VK -> "Шаг 3 из 3 · Ссылки VK для VPN"
                    SetupStage.READY -> "Настройка завершена"
                }
                SetupCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(
                            if (stage == SetupStage.READY) Icons.Default.CloudDone else Icons.Default.Dns,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (stage == SetupStage.READY) "Сервер настроен" else "VPN на вашем VPS", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                if (stage == SetupStage.READY) displayName else "Установим Shadow Link на ваш сервер и создадим личный VPN.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(step, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }

            if (error != null) item {
                SetupCard(borderColor = MaterialTheme.colorScheme.error) {
                    Text("Не удалось завершить действие", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    Text(error!!, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            if (busy) item {
                SetupCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(message, modifier = Modifier.weight(1f))
                    }
                }
            }

            when (stage) {
                SetupStage.ACCESS -> {
                    item { SectionTitle("Ваш VPS") }
                    item {
                        SetupCard(spacing = 0.dp) {
                            SLFormTextField(host, { host = it.filterNot(Char::isWhitespace); fingerprint = "" }, "IP-адрес", enabled = !busy && !installationStarted)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SLFormTextField(vpnHost, { vpnHost = it.filterNot(Char::isWhitespace); fingerprint = "" }, "Домен VPN (необязательно)", enabled = !busy && !installationStarted)
                            if (vpnHost.isNotBlank()) Text("При переносе VPS достаточно изменить A-запись домена — приглашения останутся прежними.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SLFormTextField(name, { name = it.take(80) }, "Название (необязательно)", enabled = !busy)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Пользователь")
                                Text("root", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SetupChoice("Пароль", !useKey, Modifier.weight(1f)) { useKey = false }
                                SetupChoice("SSH-ключ", useKey, Modifier.weight(1f)) { useKey = true }
                            }
                            if (useKey) {
                                SLSecondaryButton(if (privateKey.isBlank()) "Выбрать закрытый ключ" else "Ключ выбран", onClick = { keyPicker.launch("*/*") }, icon = Icons.Default.Key)
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SLFormTextField(passphrase, { passphrase = it }, "Пароль ключа, если задан", visualTransformation = PasswordVisualTransformation())
                            } else {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SLFormTextField(password, { password = it }, "Пароль root", enabled = !busy, visualTransformation = PasswordVisualTransformation())
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = !busy) { rememberAccess = !rememberAccess }) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Сохранить SSH-доступ на устройстве")
                                    Text("Защищено Android Keystore", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                SLSwitch(rememberAccess, { rememberAccess = it }, enabled = !busy)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TextButton(onClick = { advanced = !advanced }) { Text("Порт SSH") }
                            if (advanced) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SLFormTextField(port, { port = it.filter(Char::isDigit).take(5) }, "Порт SSH")
                            }
                        }
                    }
                    if (candidateFingerprint.isNotBlank()) item {
                        SetupCard(borderColor = MaterialTheme.colorScheme.primary) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary)
                                Text("Первое подключение", fontWeight = FontWeight.Bold)
                            }
                            Text(candidateFingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            Text("Сверьте отпечаток с консолью провайдера. Пароль ещё не отправлен.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SLPrimaryButton("Доверять этому ключу", onClick = ::trustFingerprint)
                            TextButton(
                                onClick = {
                                    fingerprint = candidateFingerprint
                                    candidateFingerprint = ""
                                    attachExistingShadowLink()
                                },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Добавить существующий Shadow Link (только чтение)") }
                            TextButton(onClick = { candidateFingerprint = "" }, modifier = Modifier.fillMaxWidth()) { Text("Отмена") }
                        }
                    } else item {
                        SLPrimaryButton("Проверить VPS", onClick = ::checkVps, enabled = !busy)
                        TextButton(
                            onClick = ::attachExistingShadowLink,
                            enabled = !busy && fingerprint.startsWith("SHA256:"),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Добавить существующий Shadow Link (только чтение)") }
                        Text("Нужен чистый VPS: Ubuntu 24.04, amd64, root и TUN. Проверка ничего не устанавливает.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }

                SetupStage.REVIEW -> {
                    item {
                        SetupCard {
                            Text("Сервер проверен", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            ValueRow("Адрес", host)
                            ValueRow("Адрес VPN", effectiveEndpoint)
                            ValueRow("Система", reportOs.ifBlank { "Ubuntu 24.04" })
                            if (reportFreeMb > 0) ValueRow("Свободно", "${reportFreeMb / 1024} ГБ")
                            if (reportResume) Text("Найдена установка этого мастера", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    item {
                        SetupCard {
                            FeatureRow("WDTT 1.5.76 · проверенная серверная сборка")
                            FeatureRow("Отдельный пользователь VPN")
                            FeatureRow("Панель закрыта от интернета")
                        }
                    }
                    item {
                        SLPrimaryButton(if (reportResume) "Продолжить установку" else "Установить на этот VPS", onClick = ::install, enabled = !busy)
                        TextButton(onClick = { stage = SetupStage.ACCESS }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Изменить доступ") }
                        Text("Обычно несколько минут. Авторизация VK будет отдельным следующим шагом.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                SetupStage.INSTALLING -> item {
                    SetupCard {
                        Icon(Icons.Default.Storage, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                        Text(if (remoteStage.isBlank()) "Установка на VPS" else message, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Работа выполняется на VPS. Можно свернуть приложение и вернуться позже.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!busy) SLPrimaryButton("Продолжить наблюдение", onClick = { scope.launch { busy = true; try { pollInstallation() } finally { busy = false } } })
                    }
                }

                SetupStage.VK -> item {
                    SetupCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            Text("Сервер готов к подключению", fontWeight = FontWeight.Bold)
                        }
                        Text("Осталось получить ссылки на звонки VK, через которые будет работать VPN.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ValueRow("Ссылки VK", "${hashes.size} из 4")
                        if (hashes.size < 4) SLPrimaryButton(
                            if (VkAuthWebViewManager.hasVkAuthorization()) "Создать ссылки VK" else "Войти в VK",
                            onClick = ::createVkLinks,
                            enabled = !busy,
                        )
                        if (hashes.isNotEmpty()) OutlinedButton(onClick = ::finishSetup, enabled = !busy && hasAccess, modifier = Modifier.fillMaxWidth()) { Text("Завершить настройку") }
                        Text("Можно завершить с одной ссылкой. Данные входа VK остаются на устройстве.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                SetupStage.READY -> {
                    if (readyPage != null) {
                        item {
                            ReadyDetailContent(
                                page = readyPage!!,
                                serverName = displayName,
                                host = host,
                                endpoint = effectiveEndpoint,
                                sshPort = port,
                                hashCount = hashes.size,
                                hasStoredAccess = hasAccess,
                                busy = busy,
                                onRefresh = {
                                    scope.launch {
                                        busy = true; error = null; message = "Запрашиваем состояние VPS…"
                                        try {
                                            val result = runner.run(request("status"))
                                            if (!result.ok) error = VpsProvisionRunner.errorText(result.error)
                                            else {
                                                remoteStage = result.data.optString("stage")
                                                message = "VPS ответил. Стадия: ${remoteStage.ifBlank { "server_ready" }}"
                                            }
                                        } finally { busy = false }
                                    }
                                },
                                onUpdate = {
                                    scope.launch {
                                        busy = true; error = null; message = "Передаём проверенную сборку…"
                                        try {
                                            val result = runner.run(request("update"))
                                            if (!result.ok) error = VpsProvisionRunner.errorText(result.error) else pollInstallation()
                                        } finally { busy = false }
                                    }
                                },
                                onSnapshotExport = { snapshotPassword ->
                                    scope.launch {
                                        busy = true; error = null; message = "Создаём защищённый снимок на VPS…"
                                        val destination = File(context.cacheDir, "shadow-link-${System.currentTimeMillis()}.slsnapshot")
                                        try {
                                            val result = runner.run(request("snapshot_export").copy(
                                                snapshotPath = destination.absolutePath,
                                                snapshotPassword = snapshotPassword,
                                            ))
                                            if (!result.ok) {
                                                destination.delete()
                                                error = VpsProvisionRunner.errorText(result.error)
                                            } else {
                                                pendingSnapshotExport = destination
                                                snapshotSaver.launch("${displayName.replace(Regex("[^A-Za-zА-Яа-я0-9._-]"), "-")}.slsnapshot")
                                            }
                                        } finally { busy = false }
                                    }
                                },
                                migrationFingerprint = migrationFingerprint,
                                candidateMigrationFingerprint = candidateMigrationFingerprint,
                                journalEntries = journalEntries,
                                snapshotRestoreSelected = pendingSnapshotRestore != null,
                                onClearJournal = {
                                    journal.clear(host)
                                    journalEntries = emptyList()
                                },
                                onCopyReport = {
                                    val report = journal.report(host, displayName)
                                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                        .setPrimaryClip(ClipData.newPlainText("Отчёт Shadow Link VPS", report))
                                    Toast.makeText(context, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
                                },
                                onShareReport = {
                                    val report = journal.report(host, displayName)
                                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "Shadow Link · $displayName")
                                        putExtra(Intent.EXTRA_TEXT, report)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }, "Поделиться отчётом").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                },
                                onSelectSnapshot = { snapshotPicker.launch("*/*") },
                                onCheckDestination = { targetHost, targetEndpoint, targetPassword ->
                                    scope.launch {
                                        busy = true; error = null; message = "Получаем SSH-ключ нового VPS…"
                                        migrationFingerprint = ""
                                        candidateMigrationFingerprint = ""
                                        try {
                                            val target = VpsMigrationRequest(
                                                host = targetHost,
                                                endpoint = targetEndpoint.ifBlank { targetHost },
                                                password = targetPassword,
                                            )
                                            val result = runner.run(request("migration_fingerprint").copy(migration = target))
                                            if (!result.ok) error = VpsProvisionRunner.errorText(result.error)
                                            else candidateMigrationFingerprint = result.data.optString("fingerprint")
                                        } finally { busy = false }
                                    }
                                },
                                onTrustDestination = {
                                    if (candidateMigrationFingerprint.startsWith("SHA256:")) {
                                        migrationFingerprint = candidateMigrationFingerprint
                                        candidateMigrationFingerprint = ""
                                    }
                                },
                                onRunMigration = { restoreSnapshot, moveDomain, targetHost, targetEndpoint, targetPassword, snapshotPassword ->
                                    scope.launch {
                                        busy = true; error = null
                                        message = if (restoreSnapshot) "Разворачиваем снимок на новом VPS…" else "Переносим сервер на новый VPS…"
                                        try {
                                            val endpoint = if (moveDomain) {
                                                targetEndpoint.ifBlank { effectiveEndpoint }
                                            } else {
                                                targetEndpoint.ifBlank { targetHost }
                                            }
                                            val target = VpsMigrationRequest(
                                                host = targetHost,
                                                endpoint = endpoint,
                                                password = targetPassword,
                                                fingerprint = migrationFingerprint,
                                                moveDomain = moveDomain,
                                            )
                                            val action = if (restoreSnapshot) "snapshot_restore" else "migrate"
                                            val result = runner.run(request(action).copy(
                                                migration = target,
                                                snapshotPath = if (restoreSnapshot) pendingSnapshotRestore?.absolutePath.orEmpty() else "",
                                                snapshotPassword = if (restoreSnapshot) snapshotPassword else "",
                                            )) { progress ->
                                                if (progress.title.isNotBlank()) {
                                                    scope.launch { message = progress.title }
                                                }
                                            }
                                            if (!result.ok) error = VpsProvisionRunner.errorText(result.error)
                                            else {
                                                applyMigrationResult(result.data, targetHost, endpoint, migrationFingerprint, targetPassword, moveDomain)
                                                pendingSnapshotRestore?.delete()
                                                pendingSnapshotRestore = null
                                                Toast.makeText(context, if (restoreSnapshot) "Снимок развёрнут" else "Перенос завершён", Toast.LENGTH_LONG).show()
                                            }
                                        } finally { busy = false }
                                    }
                                },
                            )
                        }
                    } else {
                        item { SectionTitle("Обзор") }
                        item {
                            SetupCard {
                                ValueRow("Сервер", host)
                                ValueRow("Версия сервера", "Ещё не проверена")
                                ValueRow("Служба WDTT", "Нет данных")
                                ValueRow("Ссылки VK", hashes.size.toString())
                                ValueRow("Название подключения", displayName)
                                OutlinedButton(onClick = onFinished ?: onBack, modifier = Modifier.fillMaxWidth()) { Text("Открыть подключение") }
                            }
                        }
                        item { SectionTitle("Пользователи") }
                        item {
                            SetupCard { SetupMenuRow("Пользователи и приглашения", "Доступы, лимиты и устройства", Icons.Default.People, onClick = { onOpenUsers?.invoke() }) }
                        }
                        item { SectionTitle("Обслуживание") }
                        item {
                            SetupCard {
                                SetupMenuRow("Проверить работу", "Состояние VPS и тест через VK", Icons.Default.CheckCircle) { readyPage = ReadyPage.CHECKS }
                                HorizontalDivider()
                                SetupMenuRow("Обновление", "Версия сервера и установка обновлений", Icons.Default.Update) { readyPage = ReadyPage.UPDATE }
                                HorizontalDivider()
                                SetupMenuRow("История установки", "Задача на VPS и выполненные этапы", Icons.Default.History) { readyPage = ReadyPage.HISTORY }
                                HorizontalDivider()
                                SetupMenuRow("Перенести на другой VPS", "Пользователи, ключи, настройки и адрес VPN", Icons.Default.SwapHoriz) { readyPage = ReadyPage.MIGRATE }
                                HorizontalDivider()
                                SetupMenuRow("Скачать снимок", "Защищённый архив пользователей и настроек", Icons.Default.Download) { readyPage = ReadyPage.SNAPSHOT_EXPORT }
                                HorizontalDivider()
                                SetupMenuRow("Развернуть из снимка", "Восстановить архив на чистом VPS", Icons.Default.Upload) { readyPage = ReadyPage.SNAPSHOT_RESTORE }
                            }
                        }
                        item { SectionTitle("Настройки этого VPS") }
                        item {
                            SetupCard {
                                SetupMenuRow("Доступ к серверу", "Пароль или SSH-ключ для управления", Icons.Default.Key) { readyPage = ReadyPage.ACCESS }
                                HorizontalDivider()
                                SetupMenuRow("Сведения о VPS", "Система, ресурсы и последний ответ", Icons.Default.Info) { readyPage = ReadyPage.INFO }
                                HorizontalDivider()
                                SetupMenuRow("Забыть локальную настройку VPS", "Сервер и VPN-профиль останутся без изменений", Icons.Default.Delete, destructive = true) { showForgetConfirm = true }
                            }
                        }
                        item { SLPrimaryButton("К моим серверам", onClick = onFinished ?: onBack) }
                    }
                }
            }
        }
    }
    if (showForgetConfirm) {
        SLConfirmationDialog(
            title = "Забыть этот VPS?",
            message = "Удалится только локальная настройка и SSH-доступ. VPN-профиль и установка на сервере останутся без изменений.",
            confirmTitle = "Забыть",
            destructive = true,
            onDismiss = { showForgetConfirm = false },
            onConfirm = {
                showForgetConfirm = false
                serverId?.let { id -> scope.launch { serversStore.deleteServer(id); (onFinished ?: onBack).invoke() } }
            },
        )
    }
}

@Composable
private fun SetupCard(
    borderColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.outlineVariant,
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, borderColor),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

@Composable
private fun SetupChoice(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    SLChoiceChip(title = label, selected = selected, onClick = onClick, modifier = modifier)
}

@Composable
private fun ValueRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(value, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FeatureRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(text)
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 0.dp, top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun ReadyDetailContent(
    page: ReadyPage,
    serverName: String,
    host: String,
    endpoint: String,
    sshPort: String,
    hashCount: Int,
    hasStoredAccess: Boolean,
    busy: Boolean,
    onRefresh: () -> Unit,
    onUpdate: () -> Unit,
    onSnapshotExport: (String) -> Unit,
    migrationFingerprint: String,
    candidateMigrationFingerprint: String,
    journalEntries: List<VpsJournalEntry>,
    snapshotRestoreSelected: Boolean,
    onClearJournal: () -> Unit,
    onCopyReport: () -> Unit,
    onShareReport: () -> Unit,
    onSelectSnapshot: () -> Unit,
    onCheckDestination: (String, String, String) -> Unit,
    onTrustDestination: () -> Unit,
    onRunMigration: (Boolean, Boolean, String, String, String, String) -> Unit,
) {
    var targetHost by rememberSaveable { mutableStateOf("") }
    var targetEndpoint by rememberSaveable { mutableStateOf("") }
    var targetPassword by rememberSaveable { mutableStateOf("") }
    var snapshotPassword by rememberSaveable { mutableStateOf("") }
    var snapshotPasswordConfirmation by rememberSaveable { mutableStateOf("") }
    var diagnosticTab by rememberSaveable(page) { mutableStateOf(if (page == ReadyPage.HISTORY) 1 else 0) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SetupCard {
            ValueRow("Сервер", serverName)
            ValueRow("Адрес", host)
        }
        when (page) {
            ReadyPage.CHECKS, ReadyPage.HISTORY -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SetupChoice("Проверки", diagnosticTab == 0, Modifier.weight(1f)) { diagnosticTab = 0 }
                    SetupChoice("История", diagnosticTab == 1, Modifier.weight(1f)) { diagnosticTab = 1 }
                    SetupChoice("Журнал", diagnosticTab == 2, Modifier.weight(1f)) { diagnosticTab = 2 }
                }
                if (diagnosticTab == 0) {
                    SectionTitle("Службы и настройки")
                    SetupCard {
                        FeatureRow("Доступ root")
                        FeatureRow("Устройство TUN")
                        FeatureRow("Система systemd")
                        FeatureRow("Служба WDTT")
                        FeatureRow("Служебные порты только на localhost")
                    }
                    Text("Нет результата — ещё не проверено, а не ошибка. Работа службы не подтверждает доступ в интернет через VPN.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SectionTitle("Соединение с телефона")
                    SetupCard {
                        Button(onClick = onRefresh, enabled = !busy && hasStoredAccess, modifier = Modifier.fillMaxWidth()) { Text("Проверить соединение через VK") }
                    }
                    Text("Сначала отключите VPN. Проверим VK TURN и рукопожатие с сервером. Интернет проверяйте отдельно после подключения VPN.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SetupCard {
                        SetupMenuRow("Сведения о VPS", "SSH, система, ресурсы и время ответа", Icons.Default.Info, onClick = onRefresh)
                    }
                } else if (diagnosticTab == 1) {
                    SetupCard {
                        ValueRow("Текущий этап", "Сервер готов")
                        ValueRow("Задача на VPS", "Не выполняется")
                        Text("Это история настройки сервера. Просмотр не запускает установку повторно.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SectionTitle("История установки")
                    SetupCard {
                        if (journalEntries.isEmpty()) {
                            Text("Сохранённых этапов пока нет", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            journalEntries.takeLast(8).forEach { entry ->
                                val suffix = entry.stage.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                Text(
                                    "${if (entry.ok) "✓" else "!"} ${VpsJournal.label(entry.action)}$suffix",
                                    color = if (entry.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    Text("Время берётся с VPS. Здесь только реально записанные этапы, без расчётных процентов готовности.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SetupCard {
                        SetupMenuRow("Проверка перед установкой", "root, TUN, systemd и свободные порты", Icons.Default.CheckCircle, onClick = onRefresh)
                    }
                } else {
                    SectionTitle("Журнал на Android")
                    SetupCard {
                        SetupMenuRow("Очистить журнал", "Событий: ${journalEntries.size}", Icons.Default.Delete, destructive = true, onClick = onClearJournal)
                        HorizontalDivider()
                        if (journalEntries.isEmpty()) {
                            Text("Журнал пуст", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            journalEntries.takeLast(12).asReversed().forEach { entry ->
                                Text(
                                    "${if (entry.ok) "✓" else "!"} ${VpsJournal.label(entry.action)}${entry.stage.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}",
                                    color = if (entry.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    SetupCard {
                        SetupMenuRow("Копировать отчёт", "Без паролей, ключей, cookies и VK-хешей", Icons.Default.Info, onClick = onCopyReport)
                        HorizontalDivider()
                        SetupMenuRow("Поделиться отчётом", "Отчёт о состоянии этого VPS", Icons.Default.Upload, onClick = onShareReport)
                    }
                    Text("Копия отчёта содержит IP сервера, этапы и результаты проверок, но не содержит закрытых данных.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = onRefresh, enabled = !busy && hasStoredAccess, modifier = Modifier.fillMaxWidth()) { Text("Обновить диагностику") }
            }
            ReadyPage.UPDATE -> {
                SectionTitle("Обновления")
                SetupCard {
                    ValueRow("Версия сервера", "Ещё не проверена")
                    ValueRow("Версия в приложении", "WDTT 1.5.76")
                    OutlinedButton(onClick = onRefresh, enabled = !busy && hasStoredAccess, modifier = Modifier.fillMaxWidth()) { Text("Проверить обновление") }
                    Button(onClick = onUpdate, enabled = !busy && hasStoredAccess, modifier = Modifier.fillMaxWidth()) { Text("Обновить сервер…") }
                }
                Text("Перед обновлением создаётся резервная копия; пользователи и ключи сохраняются.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ReadyPage.MIGRATE, ReadyPage.SNAPSHOT_RESTORE -> {
                val restoresSnapshot = page == ReadyPage.SNAPSHOT_RESTORE
                var moveDomain by rememberSaveable(page) { mutableStateOf(false) }
                if (restoresSnapshot) {
                    SectionTitle("Снимок")
                    SetupCard {
                        OutlinedButton(onClick = onSelectSnapshot, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Upload, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (snapshotRestoreSelected) "Снимок выбран" else "Выбрать файл .slsnapshot")
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SLFormTextField(snapshotPassword, { snapshotPassword = it }, "Пароль снимка", visualTransformation = PasswordVisualTransformation())
                        Text("Пароль не сохраняется и не передаётся на VPS.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SectionTitle(if (page == ReadyPage.MIGRATE) "Новый VPS" else "Чистый VPS для восстановления")
                SetupCard(spacing = 0.dp) {
                    SLFormTextField(targetHost, { targetHost = it.filterNot(Char::isWhitespace) }, "IP-адрес нового VPS")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLFormTextField(targetEndpoint, { targetEndpoint = it.filterNot(Char::isWhitespace) }, "Домен VPN после переноса")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ValueRow("Пользователь", "root")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLFormTextField(targetPassword, { targetPassword = it }, "Пароль root нового VPS", visualTransformation = PasswordVisualTransformation())
                }
                if (candidateMigrationFingerprint.isNotBlank()) {
                    SetupCard(borderColor = MaterialTheme.colorScheme.primary) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Default.Security, null, tint = MaterialTheme.colorScheme.primary)
                            Text("SSH-ключ нового VPS", fontWeight = FontWeight.Bold)
                        }
                        Text(candidateMigrationFingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("Сверьте отпечаток с панелью провайдера.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SLPrimaryButton("Подтвердить", onClick = onTrustDestination)
                    }
                }
                if (migrationFingerprint.isNotBlank()) {
                    SetupCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Перенести домен на новый VPS", fontWeight = FontWeight.Medium)
                                Text(
                                    if (moveDomain) "Текущий профиль будет заменён после проверки."
                                    else "По умолчанию создаётся отдельный VPS и подключение; исходный не изменяется.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (moveDomain) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = moveDomain, onCheckedChange = { moveDomain = it }, enabled = !busy)
                        }
                    }
                }
                if (migrationFingerprint.isBlank()) {
                    SLPrimaryButton(
                        title = "Проверить новый VPS",
                        onClick = { onCheckDestination(targetHost, targetEndpoint, targetPassword) },
                        enabled = !busy && targetHost.isNotBlank() && targetPassword.isNotBlank(),
                    )
                } else {
                    FeatureRow("SSH-ключ нового VPS подтверждён")
                    SLPrimaryButton(
                        title = if (restoresSnapshot) "Развернуть снимок" else "Перенести сервер",
                        onClick = { onRunMigration(restoresSnapshot, moveDomain, targetHost, targetEndpoint, targetPassword, snapshotPassword) },
                        enabled = !busy && (!restoresSnapshot || (snapshotRestoreSelected && snapshotPassword.length >= 8)),
                    )
                }
                Text("Исходный VPS не изменяется до завершения проверки.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ReadyPage.SNAPSHOT_EXPORT -> {
                SectionTitle("Снимок сервера")
                SetupCard {
                    ValueRow("Сервер", serverName)
                    ValueRow("Адрес", host)
                    Text("В файл войдут пользователи, устройства, лимиты, ключи, VK-ссылки и настройки VPN. Системные журналы, SSH-ключ самого VPS и пароль root не копируются.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SectionTitle("Защита файла")
                SetupCard(spacing = 0.dp) {
                    SLFormTextField(snapshotPassword, { snapshotPassword = it }, "Придумайте пароль", visualTransformation = PasswordVisualTransformation())
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLFormTextField(snapshotPasswordConfirmation, { snapshotPasswordConfirmation = it }, "Повторите пароль", visualTransformation = PasswordVisualTransformation())
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLPrimaryButton(
                        title = "Создать снимок",
                        onClick = { onSnapshotExport(snapshotPassword) },
                        enabled = !busy && hasStoredAccess && snapshotPassword.length >= 8 && snapshotPassword == snapshotPasswordConfirmation,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                Text("Не менее 8 символов. Без этого пароля восстановить снимок невозможно; приложение его не сохраняет.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ReadyPage.ACCESS -> {
                SectionTitle("SSH-доступ")
                SetupCard {
                    ValueRow("Адрес", host)
                    ValueRow("Пользователь", "root")
                    ValueRow("Порт", sshPort)
                    ValueRow("Доступ", if (hasStoredAccess) "Сохранён в Android Keystore" else "Нужно ввести заново")
                    OutlinedButton(onClick = onRefresh, enabled = !busy && hasStoredAccess, modifier = Modifier.fillMaxWidth()) { Text("Проверить доступ и синхронизировать профиль") }
                }
            }
            ReadyPage.INFO -> {
                SectionTitle("Последние полученные сведения")
                SetupCard {
                    ValueRow("SSH", "root · порт $sshPort")
                    ValueRow("Адрес VPN", endpoint)
                    ValueRow("Система", "Ubuntu 24.04 · amd64")
                    ValueRow("Служба", "WDTT")
                    ValueRow("Ссылки VK", hashCount.toString())
                    OutlinedButton(onClick = onRefresh, enabled = !busy && hasStoredAccess, modifier = Modifier.fillMaxWidth()) { Text("Обновить сведения") }
                }
            }
        }
    }
}

@Composable
private fun SetupMenuRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    destructive: Boolean = false,
    onClick: () -> Unit = {},
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.padding(10.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (destructive) tint else MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}
