package com.wdtt.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.PlatformTextStyle
import com.wdtt.client.PeerAddress
import com.wdtt.client.ConnectionProfile
import com.wdtt.client.DeviceIdentity
import com.wdtt.client.DeviceEnrollmentClient
import com.wdtt.client.DeviceEnrollmentLink
import com.wdtt.client.ServerVKClient
import com.wdtt.client.ServerVKSettings
import com.wdtt.client.VKHashSource
import com.wdtt.client.WorkspaceCallLink
import com.wdtt.client.effectiveVkHashes
import com.wdtt.client.ProfilesStore
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import com.wdtt.client.SettingsStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import com.wdtt.client.ProfileGroup
import com.wdtt.client.ProfileSubscription
import java.util.UUID
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.ButtonDefaults
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.lazy.items
import androidx.compose.material.SwipeToDismiss
import androidx.compose.material.DismissValue
import androidx.compose.material.DismissDirection
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.rememberDismissState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Storage
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterialApi::class)
@Composable
fun ProfilesTab(
    onProfileApplied: () -> Unit = {},
    importFileUri: android.net.Uri? = null,
    onImportHandled: () -> Unit = {},
    requestCreateProfile: Boolean = false,
    onCreateProfileHandled: () -> Unit = {},
    onCreateFlowFinished: () -> Unit = {},
    onCreateVps: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profilesStore = remember { ProfilesStore(context) }
    val settingsStore = remember { SettingsStore(context) }

    val profiles by profilesStore.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val groups by profilesStore.groups.collectAsStateWithLifecycle(initialValue = emptyList())
    val subscriptions by profilesStore.subscriptions.collectAsStateWithLifecycle(initialValue = emptyList())

    var showMoreMenu by remember { mutableStateOf(false) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var rawImport by rememberSaveable { mutableStateOf("") }
    var showExportSheet by remember { mutableStateOf<ConnectionProfile?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val snackbarHostState = remember { SnackbarHostState() }
    var groupToExport by remember { mutableStateOf<ProfileGroup?>(null) }
    val globalHashes by settingsStore.globalVkHashes.collectAsStateWithLifecycle(initialValue = "")

    LaunchedEffect(requestCreateProfile) {
        if (requestCreateProfile) {
            showCreateSheet = true
            onCreateProfileHandled()
        }
    }

    val pingResults = com.wdtt.client.PingHelper.pingResults
    val pingingState = com.wdtt.client.PingHelper.pingingState
    val pingJobs = remember { mutableMapOf<String, Job>() }

    fun pingProfile(profile: ConnectionProfile) {
        if (pingingState[profile.id] == true) return
        pingingState[profile.id] = true
        pingJobs[profile.id] = scope.launch {
            try {
                // Resolve effective hashes: use global if profile says so
                val effectiveHashes = profile.effectiveVkHashes(globalHashes)
                val profileWithHashes = profile.copy(vkHashes = effectiveHashes)
                val result = com.wdtt.client.PingHelper.measurePing(context, profileWithHashes)
                pingResults[profile.id] = result
            } finally {
                pingingState[profile.id] = false
                pingJobs.remove(profile.id)
            }
        }
    }

    // Проверка соединения отдельного профиля (кнопка на карточке). Лист с
    // подробностями открывается сразу и обновляется по ходу проверки.
    var diagProfileId by rememberSaveable { mutableStateOf<String?>(null) }

    fun checkProfile(profile: ConnectionProfile) {
        diagProfileId = profile.id
        if (com.wdtt.client.ProfileDiagnostics.isRunning(profile.id)) return
        val effectiveHashes = profile.effectiveVkHashes(globalHashes)
        // Не rememberCoroutineScope: уход с вкладки не должен обрывать проверку.
        com.wdtt.client.TunnelManager.scope.launch {
            val rtt = com.wdtt.client.ProfileDiagnostics.run(context, profile, effectiveHashes)
            withContext(Dispatchers.Main) { pingResults[profile.id] = rtt }
        }
    }

    fun pingAllProfiles(list: List<ConnectionProfile>) {
        list.forEach { pingProfile(it) }
    }

    fun cancelPings() {
        pingJobs.values.toList().forEach { it.cancel() }
        pingJobs.clear()
        profiles.forEach { pingingState[it.id] = false }
    }

    val exportZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val jsonArray = JSONArray()
                        profiles.forEach { p ->
                            val obj = JSONObject()
                            obj.put("id", p.id)
                            obj.put("name", p.name)
                            obj.put("peer", p.peer)
                            obj.put("vkHashes", p.vkHashes.takeIf {
                                p.vkHashSource == VKHashSource.PROVIDED || p.vkHashSource == VKHashSource.UNSPECIFIED
                            }.orEmpty())
                            obj.put("workersPerHash", p.workersPerHash)
                            obj.put("listenPort", p.listenPort)
                            obj.put("password", p.password)
                            obj.put("vkSource", p.vkHashSource.storedValue)
                            if (p.vkHashSource == VKHashSource.SERVER && p.serverVK.endpoint.isNotBlank()) {
                                obj.put("serverVKURL", p.serverVK.endpoint)
                            }
                            val groupName = groups.find { it.id == p.groupId }?.name ?: ""
                            obj.put("groupName", groupName)
                            jsonArray.put(obj)
                        }
                        context.contentResolver.openOutputStream(uri)?.use { os ->
                            ZipOutputStream(os).use { zos ->
                                val entry = ZipEntry("profiles.json")
                                zos.putNextEntry(entry)
                                zos.write(jsonArray.toString().toByteArray(Charsets.UTF_8))
                                zos.closeEntry()
                            }
                        }
                    }
                    Toast.makeText(context, "Профили успешно экспортированы", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val jsonArray = JSONArray()
                        val profilesToExport = if (groupToExport != null) profiles.filter { it.groupId == groupToExport!!.id } else profiles
                        profilesToExport.forEach { p ->
                            val obj = JSONObject()
                            obj.put("id", p.id)
                            obj.put("name", p.name)
                            obj.put("peer", p.peer)
                            obj.put("vkHashes", p.vkHashes.takeIf {
                                p.vkHashSource == VKHashSource.PROVIDED || p.vkHashSource == VKHashSource.UNSPECIFIED
                            }.orEmpty())
                            obj.put("workersPerHash", p.workersPerHash)
                            obj.put("listenPort", p.listenPort)
                            obj.put("password", p.password)
                            obj.put("vkSource", p.vkHashSource.storedValue)
                            if (p.vkHashSource == VKHashSource.SERVER && p.serverVK.endpoint.isNotBlank()) {
                                obj.put("serverVKURL", p.serverVK.endpoint)
                            }
                            jsonArray.put(obj)
                        }
                        context.contentResolver.openOutputStream(uri)?.use { os ->
                            val output = if (groupToExport != null) {
                                val rootObj = JSONObject()
                                rootObj.put("subscriptionName", groupToExport!!.name)
                                rootObj.put("profiles", jsonArray)
                                rootObj.toString(4)
                            } else {
                                jsonArray.toString(4)
                            }
                            os.write(output.toByteArray(Charsets.UTF_8))
                        }
                    }
                    Toast.makeText(context, "Папка успешно экспортирована", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    groupToExport = null
                }
            }
        } else {
            groupToExport = null
        }
    }

    val importZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    var importedCount = 0
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { inputStream ->
                            ZipInputStream(inputStream).use { zis ->
                                var entry = zis.nextEntry
                                while (entry != null) {
                                    if (entry.name.endsWith(".json")) {
                                        val content = zis.bufferedReader(Charsets.UTF_8).readText()
                                        val jsonArray = JSONArray(content)
                                        val localGroupsCache = mutableMapOf<String, String>()

                                        for (i in 0 until jsonArray.length()) {
                                            val obj = jsonArray.getJSONObject(i)
                                            val name = obj.optString("name", "Imported")
                                            val peer = obj.optString("peer", "")
                                            val vkHashes = obj.optString("vkHashes", "")
                                            val workers = obj.optInt("workersPerHash", 9)
                                            val port = obj.optInt("listenPort", 9000)
                                            val pass = obj.optString("password", "")
                                            val vkSource = VKHashSource.fromStored(obj.optString("vkSource"))
                                            val serverVkUrl = obj.optString("serverVKURL").trim()
                                            val groupName = obj.optString("groupName", "")
                                            
                                            val targetGroupId = if (groupName.isNotBlank()) {
                                                localGroupsCache.getOrPut(groupName.trim().lowercase()) {
                                                    profilesStore.resolveGroupIdForImport(groupName)
                                                }
                                            } else {
                                                ""
                                            }
                                            
                                            val created = profilesStore.createProfile(name, peer, vkHashes, workers, port, pass, targetGroupId)
                                            profilesStore.saveProfile(created.copy(
                                                vkHashSource = vkSource,
                                                serverVK = ServerVKSettings(
                                                    endpoint = serverVkUrl.takeIf { ServerVKClient.endpoint(it) != null }.orEmpty(),
                                                ),
                                            ))
                                            importedCount++
                                        }
                                        break
                                    }
                                    entry = zis.nextEntry
                                }
                            }
                        }
                    }
                    Toast.makeText(context, "Импортировано профилей: $importedCount", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Ошибка импорта: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val sortByPing by settingsStore.sortProfilesByPing.collectAsStateWithLifecycle(initialValue = false)
    val displayProfiles = remember(profiles, pingResults.toMap(), sortByPing) {
        if (sortByPing) {
            profiles.sortedWith(compareBy<ConnectionProfile> {
                val ping = pingResults[it.id]
                if (ping != null && ping >= 0) ping else Long.MAX_VALUE
            }.thenBy { it.name })
        } else {
            profiles
        }
    }
    val currentPeer by settingsStore.peer.collectAsStateWithLifecycle(initialValue = "")
    val currentHashes by settingsStore.vkHashes.collectAsStateWithLifecycle(initialValue = "")
    val currentWorkers by settingsStore.workersPerHash.collectAsStateWithLifecycle(initialValue = 9)
    val currentPort by settingsStore.listenPort.collectAsStateWithLifecycle(initialValue = 9000)
    val currentPassword by settingsStore.connectionPassword.collectAsStateWithLifecycle(initialValue = "")
    val currentProfileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")

    var editorVisible by rememberSaveable { mutableStateOf(false) }
    var editingProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var nameInput by rememberSaveable { mutableStateOf("") }
    var peerInput by rememberSaveable { mutableStateOf("") }
    var hashesInput by rememberSaveable { mutableStateOf("") }
    var workersInput by rememberSaveable { mutableStateOf("9") }
    var portInput by rememberSaveable { mutableStateOf("9000") }
    var passwordInput by rememberSaveable { mutableStateOf("") }
    var useGlobalHashesInput by rememberSaveable { mutableStateOf(true) }
    var showGroupManagement by rememberSaveable { mutableStateOf(false) }
    var showAddSubscriptionDialog by rememberSaveable { mutableStateOf(false) }
    var savingSubscription by remember { mutableStateOf(false) }
    var refreshingSubId by remember { mutableStateOf<String?>(null) }
    var deleteSubTarget by remember { mutableStateOf<ProfileSubscription?>(null) }
    var selectedFilterGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var moveToGroupTarget by rememberSaveable { mutableStateOf<ConnectionProfile?>(null) }
    var deleteTarget by rememberSaveable { mutableStateOf<ConnectionProfile?>(null) }
    var pendingDeletes by remember { mutableStateOf(setOf<String>()) }
    var scannedProfile by remember { mutableStateOf<ConnectionProfile?>(null) }
    var scannedMultipleProfiles by remember { mutableStateOf<ParsedSubscription?>(null) }
    var pendingEnrollment by remember { mutableStateOf<DeviceEnrollmentLink?>(null) }
    var enrollmentImporting by remember { mutableStateOf(false) }
    var enrollmentImportError by remember { mutableStateOf<String?>(null) }
    var showFormatsInfoDialog by rememberSaveable { mutableStateOf(false) }
    var deviceStatuses by remember { mutableStateOf<Map<String, ProfileDeviceStatus>>(emptyMap()) }
    var unbindTarget by remember { mutableStateOf<ConnectionProfile?>(null) }
    var unbindOnlyCurrent by remember { mutableStateOf(true) }
    val savedServerDtlsPort by settingsStore.serverDtlsPort.collectAsStateWithLifecycle(initialValue = 56000)
    val savedManualPortsEnabled by settingsStore.manualPortsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val advancedMode by settingsStore.advancedMode.collectAsStateWithLifecycle(initialValue = false)

    fun prepareImport(rawText: String) {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("qwdtt://enroll", ignoreCase = true)) {
            val link = DeviceEnrollmentLink.parse(trimmed)
            if (link == null) {
                Toast.makeText(context, "QR добавления устройства повреждён или истёк", Toast.LENGTH_LONG).show()
                return
            }
            showCreateSheet = false
            enrollmentImportError = null
            pendingEnrollment = link
            return
        }
        val parsed = parseMultipleConfigs(rawText)
        if (parsed == null) {
            Toast.makeText(context, "Ссылка или файл не распознаны", Toast.LENGTH_LONG).show()
            return
        }
        showCreateSheet = false
        if (parsed.profiles.size == 1) scannedProfile = parsed.profiles.first()
        else scannedMultipleProfiles = parsed
    }

    val subscriptionGroupIds = remember(subscriptions) {
        subscriptions.mapNotNull { it.groupId.takeIf { id -> id.isNotBlank() } }.toSet()
    }
    val isSubscriptionFilter = selectedFilterGroup != null && subscriptionGroupIds.contains(selectedFilterGroup)
    val visibleSubscriptions = remember(subscriptions, selectedFilterGroup) {
        when (selectedFilterGroup) {
            null -> subscriptions
            else -> subscriptions.filter { it.groupId == selectedFilterGroup }
        }
    }

    val visibleProfiles = remember(displayProfiles, pendingDeletes, selectedFilterGroup) {
        displayProfiles.filterNot { pendingDeletes.contains(it.id) }.filter {
            if (selectedFilterGroup == null) true
            else it.groupId == selectedFilterGroup
        }
    }

    val density = LocalDensity.current
    val spacingPx = with(density) { 12.dp.toPx() }

    var draggingList by remember { mutableStateOf(emptyList<ConnectionProfile>()) }
    var isDragging by remember { mutableStateOf(false) }
    var draggedIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    var itemHeights by remember { mutableStateOf(mapOf<String, Int>()) }

    LaunchedEffect(visibleProfiles, isDragging) {
        if (!isDragging) {
            draggingList = visibleProfiles
        }
    }

    // Лаунчер системного выборщика файлов
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                prepareImport(text)
            } catch (e: Exception) {
                Toast.makeText(context, "Ошибка чтения файла: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            onCreateFlowFinished()
        }
    }

    // Автообработка URI если приложение открыли через файл
    LaunchedEffect(importFileUri) {
        val uri = importFileUri ?: return@LaunchedEffect
        try {
            val text = if (uri.scheme.equals("qwdtt", ignoreCase = true)) {
                uri.toString()
            } else {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
            }
            prepareImport(text)
        } catch (e: Exception) {
            Toast.makeText(context, "Ошибка чтения файла: ${e.message}", Toast.LENGTH_SHORT).show()
        }
        onImportHandled()
    }

    com.wdtt.client.VisibleEffect(profiles, savedManualPortsEnabled, savedServerDtlsPort) {
        val androidId = DeviceIdentity.stableUuid(context)
        val dtlsPort = if (savedManualPortsEnabled) savedServerDtlsPort else 56000
        while (true) {
            profiles.forEach { profile ->
                if (profile.password.isNotBlank() && profile.peer.isNotBlank()) {
                    launch {
                        val status = fetchProfileStatus(profile.peer, dtlsPort, profile.password, androidId)
                        if (status != null) {
                            deviceStatuses = deviceStatuses + (profile.id to status)
                        } else {
                            deviceStatuses = deviceStatuses + (profile.id to ProfileDeviceStatus(isError = true))
                        }
                    }
                }
            }
            kotlinx.coroutines.delay(8000)
        }
    }

    fun openEditor(profile: ConnectionProfile? = null) {
        editingProfileId = profile?.id
        nameInput = profile?.name ?: ""
        peerInput = profile?.peer ?: currentPeer
        hashesInput = profile?.vkHashes ?: currentHashes
        workersInput = (profile?.workersPerHash ?: currentWorkers).toString()
        portInput = (profile?.listenPort ?: currentPort).toString()
        portInput = (profile?.listenPort ?: currentPort).toString()
        passwordInput = profile?.password ?: currentPassword
        useGlobalHashesInput = profile?.useGlobalHashes ?: true
        editorVisible = true
    }

    val editingWorkspace = profiles.firstOrNull { it.id == editingProfileId }?.vkHashSource == VKHashSource.WORKSPACE

    fun saveEditor() {
        if (!editorVisible) return
        editorVisible = false
        
        val name = nameInput.trim()
        val peer = peerInput.trim()
        val hashes = hashesInput.trim()
        val workers = workersInput.toIntOrNull()?.coerceIn(1, SettingsStore.MAX_TOTAL_WORKERS) ?: 9
        val port = portInput.toIntOrNull()?.coerceIn(1, 65535) ?: 9000
        val password = passwordInput
        
        if (name.isBlank() || peer.isBlank() || (!editingWorkspace && !useGlobalHashesInput && hashes.isBlank()) || password.isBlank()) {
            editorVisible = true // Revert if validation fails
            return
        }

        val currentEditId = editingProfileId
        val useGlobal = useGlobalHashesInput
        scope.launch {
            if (currentEditId == null) {
                val p = profilesStore.createProfile(name, peer, hashes, workers, port, password, "")
                profilesStore.saveProfile(p.copy(useGlobalHashes = useGlobal))
            } else {
                val existingProfile = profiles.firstOrNull { it.id == currentEditId } ?: return@launch
                val diagKey = existingProfile.diagKey.takeIf {
                    PeerAddress.host(existingProfile.peer).equals(PeerAddress.host(peer), ignoreCase = true)
                }.orEmpty()
                val updated = if (existingProfile.vkHashSource == VKHashSource.WORKSPACE) {
                    existingProfile.copy(
                        name = name, peer = peer, listenPort = port, password = password,
                        diagKey = diagKey, useGlobalHashes = false,
                    )
                } else {
                    ConnectionProfile(
                        id = currentEditId, name = name, peer = peer, vkHashes = hashes,
                        workersPerHash = workers, listenPort = port, password = password,
                        trafficMb = existingProfile.trafficMb, groupId = existingProfile.groupId,
                        useGlobalHashes = useGlobal, diagKey = diagKey,
                    )
                }
                profilesStore.saveProfile(updated)
            }
            onCreateFlowFinished()
        }
    }

    if (editorVisible) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { editorVisible = false; onCreateFlowFinished() },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { editorVisible = false; onCreateFlowFinished() }) { Icon(Icons.Filled.Close, "Закрыть") }
                        Text(if (editingProfileId == null) "Новое подключение" else "Параметры подключения", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SLSectionTitle("Подключение", modifier = Modifier.padding(start = 0.dp))
                        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                            ProfileLabeledField("Название", nameInput, { nameInput = it })
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            ProfileLabeledField("Адрес сервера", peerInput, { peerInput = it })
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            ProfileLabeledField(
                                "Пароль",
                                passwordInput,
                                { passwordInput = it },
                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            )
                        }
                        if (!editingWorkspace) {
                            SLSectionTitle("VK Call Link", modifier = Modifier.padding(start = 0.dp))
                            SLCard {
                                SLMenuRow(
                                    if (useGlobalHashesInput) "Используется общий список" else "Используется список подключения",
                                    if (useGlobalHashesInput) "Настраивается в расширенном режиме" else "До четырёх ссылок или хешей",
                                    Icons.Filled.RssFeed,
                                    showChevron = false,
                                ) { useGlobalHashesInput = !useGlobalHashesInput }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                ProfileLabeledField(
                                    "VK-хеши",
                                    if (useGlobalHashesInput) globalHashes else hashesInput,
                                    { hashesInput = it },
                                    emptyHint = if (useGlobalHashesInput) "Общий список не задан" else "Через запятую",
                                    enabled = !useGlobalHashesInput,
                                    singleLine = false,
                                )
                            }
                        }
                        SLSectionTitle("Локальный туннель", modifier = Modifier.padding(start = 0.dp))
                        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                            if (!editingWorkspace) {
                                ProfileLabeledField("Потоки", workersInput, { workersInput = it.filter(Char::isDigit) })
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            ProfileLabeledField("Локальный порт", portInput, { portInput = it.filter(Char::isDigit) })
                        }
                        SLPrimaryButton(
                            "Сохранить",
                            enabled = nameInput.trim().isNotEmpty() && peerInput.trim().isNotEmpty() && passwordInput.isNotEmpty() && (editingWorkspace || useGlobalHashesInput || hashesInput.trim().isNotEmpty()),
                            onClick = ::saveEditor,
                        )
                        Text("Ручной ввод доступен в расширенном режиме. Для готового сервера удобнее использовать ссылку, QR-код или файл .qwdtt.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp))
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    if (showAddSubscriptionDialog) {
        AddSubscriptionDialog(
            saving = savingSubscription,
            onDismiss = {
                if (!savingSubscription) {
                    showAddSubscriptionDialog = false
                    onCreateFlowFinished()
                }
            },
            onConfirm = { url ->
                if (savingSubscription) return@AddSubscriptionDialog
                savingSubscription = true
                scope.launch {
                    val result = profilesStore.addSubscription(url)
                    savingSubscription = false
                    result.fold(
                        onSuccess = {
                            Toast.makeText(context, "Подписка «${it.name}» добавлена", Toast.LENGTH_SHORT).show()
                            selectedFilterGroup = it.groupId.ifBlank { selectedFilterGroup }
                            showAddSubscriptionDialog = false
                            onCreateFlowFinished()
                        },
                        onFailure = { e ->
                            Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    )
                }
            }
        )
    }

    deleteSubTarget?.let { sub ->
        DeleteSubscriptionDialog(
            sub = sub,
            onDismiss = { deleteSubTarget = null },
            onConfirm = {
                scope.launch {
                    profilesStore.deleteSubscription(sub.id)
                    if (selectedFilterGroup == sub.groupId) selectedFilterGroup = null
                    deleteSubTarget = null
                    Toast.makeText(context, "Подписка удалена", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    if (showGroupManagement) {
        GroupManagementDialog(
            groups = groups,
            subscriptionGroupIds = subscriptionGroupIds,
            profilesStore = profilesStore,
            onDismissRequest = { showGroupManagement = false },
            onExportGroup = { group ->
                showGroupManagement = false
                groupToExport = group
                exportJsonLauncher.launch("${group.name}.json")
            }
        )
    }

    if (moveToGroupTarget != null) {
        MoveToGroupDialog(
            profile = moveToGroupTarget!!,
            groups = groups,
            excludedGroupIds = subscriptionGroupIds,
            onDismissRequest = { moveToGroupTarget = null },
            onGroupSelected = { groupId ->
                val target = moveToGroupTarget!!
                scope.launch {
                    try {
                        profilesStore.saveProfile(target.copy(groupId = groupId))
                    } catch (e: Exception) {
                        Toast.makeText(context, e.message ?: "Ошибка", Toast.LENGTH_LONG).show()
                    }
                }
                moveToGroupTarget = null
            }
        )
    }

    if (deleteTarget != null) {
        val target = deleteTarget!!
        SLConfirmationDialog(
            title = "Удалить профиль?",
            message = "Профиль «${target.name}» будет удалён с этого устройства. Это действие нельзя отменить.",
            confirmTitle = "Удалить",
            destructive = true,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                scope.launch { profilesStore.deleteProfile(target.id) }
                deleteTarget = null
            },
        )
    }

    if (unbindTarget != null) {
        val target = unbindTarget!!
        SLConfirmationDialog(
            title = "Отвязать устройство",
            message = if (unbindOnlyCurrent) "Текущее устройство будет отвязано от этого профиля."
                else "Все привязанные устройства будут сброшены. Это освободит лимиты подключения.",
            confirmTitle = if (unbindOnlyCurrent) "Отвязать" else "Сбросить",
            destructive = true,
            onDismiss = { unbindTarget = null },
            onConfirm = {
                        val androidId = DeviceIdentity.stableUuid(context)
                        val deviceIdToSend = if (unbindOnlyCurrent) androidId else ""
                        val dtlsPort = if (savedManualPortsEnabled) savedServerDtlsPort else 56000
                        deviceStatuses = deviceStatuses + (target.id to (deviceStatuses[target.id] ?: ProfileDeviceStatus()).copy(isLoading = true))
                        scope.launch {
                            val success = sendUnbindRequest(target.peer, dtlsPort, target.password, deviceIdToSend)
                            if (success) {
                                Toast.makeText(context, if (unbindOnlyCurrent) "Устройство успешно отвязано!" else "Все привязки успешно сброшены!", Toast.LENGTH_SHORT).show()
                                val status = fetchProfileStatus(target.peer, dtlsPort, target.password, androidId)
                                if (status != null) {
                                    deviceStatuses = deviceStatuses + (target.id to status)
                                } else {
                                    deviceStatuses = deviceStatuses + (target.id to ProfileDeviceStatus(isError = true))
                                }
                            } else {
                                Toast.makeText(context, "Не удалось отвязать устройства", Toast.LENGTH_SHORT).show()
                                deviceStatuses = deviceStatuses + (target.id to (deviceStatuses[target.id] ?: ProfileDeviceStatus()).copy(isLoading = false))
                            }
                        }
                        unbindTarget = null
            },
        )
    }

    if (scannedProfile != null) {
        val profile = scannedProfile!!
        SLFullScreenSheet(title = "Импорт профиля", onDismiss = { scannedProfile = null; onCreateFlowFinished() }) {
            SLCard {
                SLMenuRow(profile.name, profile.peer, Icons.Filled.Download, tint = MaterialTheme.colorScheme.primary)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (profile.vkHashSource == VKHashSource.WORKSPACE) {
                    SLValueRow("Источник доступа", "VK WorkSpace")
                    SLValueRow("Потоков", "1")
                } else {
                    SLValueRow("Потоков", profile.workersPerHash.toString())
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLValueRow("VK-хешей", profile.vkHashes.split(",").count { it.isNotBlank() }.toString())
                }
            }
            if (profile.vkHashSource != VKHashSource.WORKSPACE && profile.vkHashes.isBlank()) {
                Text("VK-хеш не указан. После сохранения добавьте его в настройках профиля.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
            SLPrimaryButton("Сохранить подключение", onClick = {
                scope.launch {
                    profilesStore.saveProfile(profile)
                    Toast.makeText(context, "Профиль «${profile.name}» сохранён", Toast.LENGTH_SHORT).show()
                    scannedProfile = null
                    onCreateFlowFinished()
                }
            })
            SLSecondaryButton("Отмена", onClick = { scannedProfile = null; onCreateFlowFinished() })
        }
    }

    if (pendingEnrollment != null) {
        val link = pendingEnrollment!!
        SLFullScreenSheet(
            title = "Добавить моё устройство",
            onDismiss = {
                if (!enrollmentImporting) {
                    pendingEnrollment = null
                    enrollmentImportError = null
                    onCreateFlowFinished()
                }
            },
        ) {
            SLCard {
                SLMenuRow(link.name, link.peer, Icons.Filled.Download, tint = MaterialTheme.colorScheme.primary)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Источник VK", when (link.vkSource) {
                    VKHashSource.SERVER -> "Хеши сервера"
                    VKHashSource.PERSONAL -> "Личные хеши"
                    VKHashSource.CATALOG -> "Каталог сервера"
                    VKHashSource.WORKSPACE -> "VK WorkSpace"
                    else -> "Готовые хеши"
                })
            }
            Text(
                link.confirmationMessage,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            enrollmentImportError?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
            SLPrimaryButton(
                title = if (enrollmentImporting) "Добавляем…" else "Добавить это устройство",
                enabled = !enrollmentImporting,
                onClick = {
                    enrollmentImporting = true
                    enrollmentImportError = null
                    scope.launch {
                        try {
                            val existing = DeviceEnrollmentClient.findExisting(profiles, link)
                            // Even a stale local profile must redeem: the server returns the
                            // credential and device binding for this exact phone.
                            val result = DeviceEnrollmentClient.redeem(context, link, existing)
                            DeviceEnrollmentClient.storeResult(context, profilesStore, result, existing)
                            profilesStore.applyProfile(context, result.profile.id)
                            onProfileApplied()
                            Toast.makeText(context, "Устройство добавлено. VPN-профиль и вход VK перенесены безопасно.", Toast.LENGTH_LONG).show()
                            pendingEnrollment = null
                            onCreateFlowFinished()
                        } catch (failure: Exception) {
                            enrollmentImportError = failure.message ?: "Не удалось добавить устройство"
                        } finally {
                            enrollmentImporting = false
                        }
                    }
                },
            )
            SLSecondaryButton(
                "Отмена",
                onClick = {
                    pendingEnrollment = null
                    enrollmentImportError = null
                    onCreateFlowFinished()
                },
                enabled = !enrollmentImporting,
            )
        }
    }

    if (scannedMultipleProfiles != null) {
        val parsed = scannedMultipleProfiles!!
        val list = parsed.profiles
        var folderNameInput by remember { mutableStateOf(parsed.suggestedName ?: "Новая группа") }
        val importBlocked = groups.find { it.name.equals(folderNameInput.trim(), ignoreCase = true) }
            ?.let { subscriptionGroupIds.contains(it.id) } == true
        SLFullScreenSheet(title = "Импорт группы", onDismiss = { scannedMultipleProfiles = null; onCreateFlowFinished() }) {
            SLCard {
                SLMenuRow("Найдено профилей: ${list.size}", parsed.description, Icons.Filled.Folder)
                if (parsed.trafficUsedMb > 0 || parsed.trafficLimitMb > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLValueRow("Трафик", buildString {
                        if (parsed.trafficUsedMb > 0) append("${parsed.trafficUsedMb} МБ")
                        if (parsed.trafficLimitMb > 0) append(" / ${parsed.trafficLimitMb} МБ")
                    })
                }
            }
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
                SLLabeledField("Название папки", folderNameInput, { folderNameInput = it })
            }
            val existingGroup = groups.find { it.name.equals(folderNameInput.trim(), ignoreCase = true) }
            if (existingGroup != null) Text(
                if (subscriptionGroupIds.contains(existingGroup.id)) "«${existingGroup.name}» — папка подписки. Импорт недоступен."
                else "Папка «${existingGroup.name}» уже есть — её профили будут заменены.",
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            SLPrimaryButton("Импортировать", onClick = {
                        scope.launch {
                            val finalName = folderNameInput.trim()
                            if (finalName.isEmpty()) {
                                Toast.makeText(context, "Укажите название папки", Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            val targetGroup = groups.find { it.name.equals(finalName, ignoreCase = true) }
                            if (targetGroup != null && subscriptionGroupIds.contains(targetGroup.id)) {
                                Toast.makeText(context, "«$finalName» — подписка, импорт запрещён", Toast.LENGTH_LONG).show()
                                return@launch
                            }
                            try {
                                profilesStore.importProfilesToGroup(finalName, list)
                            } catch (e: Exception) {
                                Toast.makeText(context, e.message ?: "Ошибка импорта", Toast.LENGTH_LONG).show()
                                return@launch
                            }
                            val replaced = groups.any { it.name.equals(finalName, ignoreCase = true) }
                            Toast.makeText(
                                context,
                                if (replaced) "Папка «$finalName» заменена (${list.size} проф.)"
                                else "Импортировано профилей: ${list.size}",
                                Toast.LENGTH_SHORT
                            ).show()
                            scannedMultipleProfiles = null
                            onCreateFlowFinished()
                        }
                    }, enabled = !importBlocked && folderNameInput.trim().isNotEmpty())
            SLSecondaryButton("Отмена", onClick = { scannedMultipleProfiles = null; onCreateFlowFinished() })
        }
    }

    if (showFormatsInfoDialog) {
        SLFullScreenSheet(title = "Поддерживаемые форматы", onDismiss = { showFormatsInfoDialog = false }) {
                    Text(
                        "Shadow Link автоматически считывает и импортирует настройки из ссылок, файлов и QR-кодов.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // 1. URI ссылки
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("1. Ссылки / QR-коды", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "qwdtt://config?peer=IP:порт&pass=пароль&workers=потоки&port=локальный_порт&name=имя&hashes=vk_хеши",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp).horizontalScroll(rememberScrollState()),
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                maxLines = 1
                            )
                        }
                    }

                    // 2. Файлы
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("2. Файлы конфигурации", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            "Могут иметь любое расширение. Внутри должна быть конфигурация в виде URI-ссылки или JSON-структуры.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // 3. JSON структура
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("3. JSON структура", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            "Поддерживаются как стандартные ключи, так и альтернативные (pass, vkHashes, workersPerHash, listenPort):",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "{\n" +
                                "  \"name\": \"Имя профиля\",\n" +
                                "  \"peer\": \"IP_сервера\",\n" +
                                "  \"password\": \"пароль\",\n" +
                                "  \"hashes\": \"vk_хеши\",\n" +
                                "  \"workers\": 9,\n" +
                                "  \"port\": 9000\n" +
                                "}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp).horizontalScroll(rememberScrollState()),
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                            )
                        }
                    }

                    // 4. Группы / подписки
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("4. Подписки", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            "JSON на HTTPS: subscriptionName, description, trafficUsedMb, trafficLimitMb, profiles[]. Добавление: + → Подписка.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "{\n" +
                                "  \"subscriptionName\": \"Моя группа\",\n" +
                                "  \"description\": \"Описание для пользователя\",\n" +
                                "  \"trafficUsedMb\": 512.5,\n" +
                                "  \"trafficLimitMb\": 10240,\n" +
                                "  \"updatedAt\": \"2026-06-24\",\n" +
                                "  \"profiles\": [\n" +
                                "    { \"name\": \"Сервер 1\", \"peer\": \"IP:56000\", \"password\": \"...\" }\n" +
                                "  ]\n" +
                                "}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp).horizontalScroll(rememberScrollState()),
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                            )
                        }
                    }
            SLSecondaryButton("Готово", onClick = { showFormatsInfoDialog = false })
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 36.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "Подключения",
                    fontSize = 24.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(
                    onClick = { showFormatsInfoDialog = true },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = "Справка",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {

                IconButton(
                    onClick = { pingAllProfiles(profiles) }
                ) {
                    Icon(
                        imageVector = Icons.Filled.SignalCellularAlt,
                        contentDescription = "Проверить пинг",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                IconButton(
                    onClick = {
                        scope.launch { settingsStore.saveSortProfilesByPing(!sortByPing) }
                    },
                    modifier = Modifier.background(
                        color = if (sortByPing) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        shape = androidx.compose.foundation.shape.CircleShape
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Sort,
                        contentDescription = "Сортировать по пингу",
                        tint = if (sortByPing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box {
                    IconButton(
                        onClick = { showMoreMenu = true }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "Дополнительно",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Управление папками") },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            },
                            onClick = {
                                showGroupManagement = true
                                showMoreMenu = false
                            }
                        )
                        


                        DropdownMenuItem(
                            text = { Text("Экспорт всех профилей (ZIP)") },
                            onClick = {
                                showMoreMenu = false
                                exportZipLauncher.launch("wdtt_profiles_export.zip")
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Импорт профилей (ZIP)") },
                            onClick = {
                                showMoreMenu = false
                                importZipLauncher.launch("application/zip")
                            }
                        )
                    }
                }
            }
        }

        if (!isSubscriptionFilter) {
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                SLMenuRow(
                    title = "Добавить подключение",
                    subtitle = "QR-код, ссылка или файл",
                    icon = Icons.Filled.Add,
                    tint = MaterialTheme.colorScheme.tertiary,
                    showChevron = true,
                    onClick = { showCreateSheet = true },
                )
            }
        }

        if (groups.isNotEmpty()) {
            androidx.compose.foundation.lazy.LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            ) {
                item {
                    SLChoiceChip(
                        title = "Все",
                        selected = selectedFilterGroup == null,
                        onClick = { selectedFilterGroup = null },
                    )
                }
                item {
                    SLChoiceChip(
                        title = "Без папки",
                        selected = selectedFilterGroup == "",
                        onClick = { selectedFilterGroup = "" },
                    )
                }
                items(groups) { group ->
                    SLChoiceChip(
                        title = group.name,
                        selected = selectedFilterGroup == group.id,
                        onClick = { selectedFilterGroup = group.id },
                    )
                }
            }
        }

        visibleSubscriptions.forEach { sub ->
            SubscriptionInfoCard(
                sub = sub,
                isRefreshing = refreshingSubId == sub.id,
                onRefresh = {
                    refreshingSubId = sub.id
                    scope.launch {
                        val result = profilesStore.refreshSubscription(sub.id)
                        refreshingSubId = null
                        result.fold(
                            onSuccess = { count ->
                                Toast.makeText(context, "Обновлено профилей: $count", Toast.LENGTH_SHORT).show()
                            },
                            onFailure = { e ->
                                Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                            }
                        )
                    }
                },
                onDelete = { deleteSubTarget = sub },
                onOpenGroup = if (selectedFilterGroup == null && sub.groupId.isNotBlank()) {
                    { selectedFilterGroup = sub.groupId }
                } else {
                    null
                }
            )
        }

        if (profiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp, horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                    Text(
                        text = "Пока нет сохранённых профилей",

                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Text(
                        text = "Нажмите «Добавить подключение» выше",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    
                }
            }
        } else if (visibleProfiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isSubscriptionFilter) {
                        "Профилей пока нет. Нажмите обновить на карточке подписки."
                    } else {
                        "Папка пуста"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        } else {
            draggingList.forEachIndexed { index, profile ->
                androidx.compose.runtime.key(profile.id) {
                    val isActive = profile.id == currentProfileId
                    val effectiveHashes = profile.effectiveVkHashes(globalHashes)
                    val missingSource = if (profile.vkHashSource == VKHashSource.WORKSPACE) {
                        WorkspaceCallLink.validated(profile.workspaceCallLink) == null
                    } else effectiveHashes.isBlank()
                    val hasIssue = missingSource || profile.password.isBlank()

                    val dismissState = rememberDismissState(
                        confirmStateChange = { value ->
                            if (value == DismissValue.DismissedToStart) {
                                deleteTarget = profile
                            }
                            false
                        }
                    )

                    val isCurrentDragged = draggedIndex != null && draggingList.getOrNull(draggedIndex!!)?.id == profile.id
                    val translationY = if (isCurrentDragged) dragOffset else 0f
                    val scale = if (isCurrentDragged) 1.04f else 1.0f
                    val elevation = if (isCurrentDragged) 8.dp else 0.dp

                    SwipeToDismiss(
                    state = dismissState,
                    directions = setOf(DismissDirection.EndToStart),
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            itemHeights = itemHeights + (profile.id to coords.size.height)
                        }
                        .graphicsLayer {
                            this.translationY = translationY
                            this.scaleX = scale
                            this.scaleY = scale
                            this.shadowElevation = elevation.toPx()
                            this.shape = RoundedCornerShape(18.dp)
                            this.clip = isCurrentDragged
                        }
                        .pointerInput(profile.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { offset ->
                                    if (sortByPing) {
                                        Toast.makeText(context, "Отключите сортировку по пингу для ручного перемещения", Toast.LENGTH_SHORT).show()
                                        return@detectDragGesturesAfterLongPress
                                    }
                                    isDragging = true
                                    draggedIndex = draggingList.indexOfFirst { it.id == profile.id }
                                    dragOffset = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    val currentIdx = draggedIndex ?: return@detectDragGesturesAfterLongPress
                                    dragOffset += dragAmount.y

                                    // Swap down
                                    if (dragOffset > 0f && currentIdx < draggingList.size - 1) {
                                        val nextProfile = draggingList[currentIdx + 1]
                                        val nextHeight = itemHeights[nextProfile.id] ?: 0
                                        val swapThreshold = (nextHeight + spacingPx) / 2f
                                        if (dragOffset > swapThreshold) {
                                            val newList = draggingList.toMutableList()
                                            newList[currentIdx] = nextProfile
                                            newList[currentIdx + 1] = profile
                                            draggingList = newList
                                            draggedIndex = currentIdx + 1
                                            dragOffset -= (nextHeight + spacingPx)
                                        }
                                    }
                                    // Swap up
                                    else if (dragOffset < 0f && currentIdx > 0) {
                                        val prevProfile = draggingList[currentIdx - 1]
                                        val prevHeight = itemHeights[prevProfile.id] ?: 0
                                        val swapThreshold = (prevHeight + spacingPx) / 2f
                                        if (dragOffset < -swapThreshold) {
                                            val newList = draggingList.toMutableList()
                                            newList[currentIdx] = prevProfile
                                            newList[currentIdx - 1] = profile
                                            draggingList = newList
                                            draggedIndex = currentIdx - 1
                                            dragOffset += (prevHeight + spacingPx)
                                        }
                                    }
                                },
                                onDragEnd = {
                                    isDragging = false
                                    draggedIndex = null
                                    dragOffset = 0f
                                    scope.launch {
                                        val idsList = draggingList.map { it.id }
                                        profilesStore.reorderProfiles(idsList)
                                    }
                                },
                                onDragCancel = {
                                    isDragging = false
                                    draggedIndex = null
                                    dragOffset = 0f
                                }
                            )
                        },
                    background = {
                        if (dismissState.dismissDirection != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "Удалить",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(end = 32.dp).size(28.dp)
                                )
                            }
                        }
                    }
                ) {
                    AppSectionCard(
                        contentPadding = PaddingValues(16.dp),
                        border = if (isActive) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        else if (hasIssue) BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                        else null,
                        color = if (hasIssue) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.05f)
                        else null,
                        shadowElevation = if (isActive || hasIssue) 0.dp else null,
                        tonalElevation = if (isActive || hasIssue) 0.dp else null,
                        modifier = Modifier.clickable {
                            scope.launch {
                                profilesStore.applyProfile(context = context, id = profile.id)
                                Toast.makeText(context, "Применено", Toast.LENGTH_SHORT).show()
                                onProfileApplied()
                            }
                        }
                    ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val flag = getCountryFlag(profile.name)
                                    val displayName = if (flag.isNotEmpty()) "$flag ${profile.name}" else profile.name
                                    Text(
                                        text = displayName,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                                        ),
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = obfuscatePeer(profile.peer),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    val pingMs = pingResults[profile.id]
                                    if (pingMs != null) {
                                        val color = when {
                                            pingMs < 0 -> MaterialTheme.colorScheme.error
                                            pingMs < 700 -> Color(0xFF4CAF50)
                                            pingMs < 1000 -> Color(0xFFFFA000)
                                            else -> MaterialTheme.colorScheme.error
                                        }
                                        Box(modifier = Modifier.size(6.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
                                        Text(
                                            text = if (pingMs < 0) "Fail" else "${pingMs}ms",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = color,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }

                                val status = deviceStatuses[profile.id]
                                if (status != null && !status.isError && !profile.password.isBlank() && !profile.peer.isBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (status.isLoading) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(10.dp),
                                                    strokeWidth = 1.dp,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    "Загрузка статуса...",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        } else {
                                            val isExpired = status.expiresAt > 0L && System.currentTimeMillis() > status.expiresAt * 1000L
                                            if (isExpired) {
                                                Text(
                                                    "⏰ Пароль истёк",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            } else {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    val isFull = status.boundDevices >= status.maxDevices && !status.isCurrentBound
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = if (isFull) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                                        contentColor = if (isFull) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                                                    ) {
                                                        Text(
                                                            text = "Устройства: ${status.boundDevices} из ${status.maxDevices}",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                    if (status.boundDevices > 0 && status.isCurrentBound) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(20.dp)
                                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f))
                                                                .clickable {
                                                                    unbindOnlyCurrent = true
                                                                    unbindTarget = profile
                                                                },
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Filled.Delete,
                                                                contentDescription = "Отвязать это устройство",
                                                                tint = MaterialTheme.colorScheme.error,
                                                                modifier = Modifier.size(12.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            
                            Spacer(Modifier.width(8.dp))
                            
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Полная проверка профиля (как на главной): TURN,
                                // ответ сервера, пароль, порты, крупные пакеты.
                                val checking = com.wdtt.client.ProfileDiagnostics.isRunning(profile.id)
                                androidx.compose.material3.FilledIconButton(
                                    onClick = { checkProfile(profile) },
                                    modifier = Modifier.size(28.dp),
                                    colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        contentColor = MaterialTheme.colorScheme.primary
                                    ),
                                    enabled = pingingState[profile.id] != true
                                ) {
                                    if (checking || pingingState[profile.id] == true) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 1.5.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.NetworkCheck,
                                            contentDescription = "Проверить соединение",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }

                                Spacer(Modifier.width(8.dp))

                                androidx.compose.material3.FilledIconButton(
                                    onClick = { moveToGroupTarget = profile },
                                    modifier = Modifier.size(28.dp),
                                    colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                ) {
                                    Icon(
                                        Icons.Filled.Folder,
                                        contentDescription = "В папку...",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }

                                Spacer(Modifier.width(8.dp))

                                androidx.compose.material3.FilledIconButton(
                                    onClick = { showExportSheet = profile },
                                    modifier = Modifier.size(28.dp),
                                    colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                ) {
                                    Icon(
                                        Icons.Filled.Share,
                                        contentDescription = "Поделиться",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }

                                Spacer(Modifier.width(8.dp))

                                androidx.compose.material3.FilledIconButton(
                                    onClick = { openEditor(profile) },
                                    modifier = Modifier.size(28.dp),
                                    colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                ) {
                                    Icon(
                                        Icons.Filled.Edit,
                                        contentDescription = "Изменить",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        if (hasIssue) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val warnings = mutableListOf<String>()
                                if (missingSource) warnings.add(if (profile.vkHashSource == VKHashSource.WORKSPACE) "проверьте ссылку WorkSpace" else "хеш не указан")
                                if (profile.password.isBlank()) warnings.add("пароль не указан")
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "⚠️ " + warnings.joinToString(", ").replaceFirstChar { it.uppercase() },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
        }
        if (profiles.isNotEmpty()) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "💡 Смахните профиль влево для удаления",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp)
            )
        }
    }
}

    SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 92.dp))

    }

    val isPingingAny = pingingState.values.any { it }
    if (isPingingAny) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .background(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                                shape = androidx.compose.foundation.shape.CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SignalCellularAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    
                    Text(
                        text = "Замер задержки",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    
                    Text(
                        text = "Проверяем доступность и измеряем скорость подключения. Это может занять до 20 секунд.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
                    )
                    TextButton(onClick = ::cancelPings) {
                        Text("Отменить")
                    }
                }
            }
        }
    }

    if (showCreateSheet) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showCreateSheet = false; onCreateFlowFinished() },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                    SLNavigationBar(
                        title = "Добавить подключение",
                        onBack = { showCreateSheet = false; onCreateFlowFinished() },
                        close = true,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SLSectionTitle("Ссылка подключения или подписки", modifier = Modifier.padding(start = 0.dp))
                        SLCard {
                            SLFormTextField(
                                value = rawImport,
                                onValueChange = { rawImport = it },
                                placeholder = "qwdtt://, ссылка, JSON или Base64",
                                modifier = Modifier.height(116.dp),
                                singleLine = false,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SLMenuRow("Вставить из буфера", "", Icons.Filled.ContentCopy, showChevron = false) {
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                rawImport = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (rawImport.isNotBlank()) prepareImport(rawImport)
                                else Toast.makeText(context, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SLMenuRow("Сканировать QR-код", "", Icons.Filled.QrCodeScanner, showChevron = false) {
                                try {
                                    val activity = com.wdtt.client.MainActivity.currentActivity ?: context
                                    com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(activity).startScan()
                                        .addOnSuccessListener { barcode -> prepareImport(barcode.rawValue.orEmpty()) }
                                        .addOnFailureListener { e -> Toast.makeText(context, "Ошибка сканирования: ${e.message}", Toast.LENGTH_SHORT).show() }
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Не удалось запустить сканер: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SLMenuRow("Выбрать файл .qwdtt", "", Icons.Filled.FileOpen, showChevron = false) {
                                showCreateSheet = false
                                filePickerLauncher.launch("*/*")
                            }
                            SLPrimaryButton("Проверить и импортировать", onClick = { prepareImport(rawImport) }, enabled = rawImport.isNotBlank())
                        }
                        Text(
                            "Для уже настроенного сервера. Существующие подключения сохранятся; установка на VPS не запускается.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )

                        SLSectionTitle("Другие способы", modifier = Modifier.padding(start = 0.dp))
                        SLCard {
                            SLMenuRow("Создать свой VPN", "Установка на ваш чистый VPS", Icons.Filled.Storage, tint = MaterialTheme.colorScheme.tertiary, showChevron = true) {
                                showCreateSheet = false
                                onCreateVps()
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SLMenuRow("Подписка", "Профили по адресу JSON на сервере", Icons.Filled.RssFeed, showChevron = true) {
                                showCreateSheet = false
                                showAddSubscriptionDialog = true
                            }
                            if (advancedMode) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SLMenuRow("Ввести параметры вручную", "Расширенный режим", Icons.Filled.Add, showChevron = true) {
                                    showCreateSheet = false
                                    openEditor()
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(
                                "Поддерживаются qwdtt://, wdtt://, vkturnproxy://, freeturn://, csqtt://, JSON/Base64 qWDTT, файлы .qwdtt и HTTPS-подписки.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    diagProfileId?.let { id ->
        val profile = profiles.firstOrNull { it.id == id }
        if (profile == null) {
            diagProfileId = null
        } else {
            val diagState = com.wdtt.client.ProfileDiagnostics.states[id] ?: com.wdtt.client.DiagnosticsState()
            DiagnosticsSheet(
                state = diagState,
                tunnelActive = true,
                onRun = { checkProfile(profile) },
                onAction = {},
                onCopy = {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val report = "Профиль: ${profile.name}\n" + com.wdtt.client.ConnectionDiagnostics.reportText(diagState)
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Проверка профиля", report))
                    Toast.makeText(context, "Отчёт скопирован — паролей и ключей в нём нет", Toast.LENGTH_SHORT).show()
                },
                onDismiss = { diagProfileId = null },
                title = profile.name,
                standalone = true,
            )
        }
    }

    showExportSheet?.let { profile ->
        val exportDtlsPort = if (savedManualPortsEnabled) savedServerDtlsPort else 56000
        ExportProfileSheet(
            profile = profile,
            serverDtlsPort = exportDtlsPort,
            onDismissRequest = { showExportSheet = null }
        )
    }
}

@Composable
private fun ProfileLabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    emptyHint: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = true,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        SLFormTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = emptyHint,
            enabled = enabled,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
        )
    }
}


private fun parseQrConfig(rawText: String): ConnectionProfile? {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return null

    // 0. Try legacy original WDTT scheme
    if (trimmed.startsWith("wdtt://")) {
        try {
            // wdtt://<server_ip>:<dtls_port>:<wg_port>:<local_port>:<password>:<vk_hash>
            val parts = trimmed.removePrefix("wdtt://").split(":")
            if (parts.size >= 6) {
                val ip = parts[0]
                val dtlsPort = parts[1]
                val localPort = parts[3].toIntOrNull() ?: 9000
                val pass = parts[4]
                val hash = parts.drop(5).joinToString(":")
                return ConnectionProfile(
                    id = UUID.randomUUID().toString(),
                    name = "WDTT $ip",
                    peer = "$ip:$dtlsPort",
                    vkHashes = hash,
                    workersPerHash = 9,
                    listenPort = localPort,
                    password = pass
                )
            }
        } catch (e: Exception) {
            // continue parsing if failed
        }
    }

    // 1. Try URL scheme
    if (trimmed.startsWith("qwdtt://config") || trimmed.startsWith("qwdtt:config")) {
        try {
            val uri = android.net.Uri.parse(trimmed.replace("qwdtt:config", "qwdtt://config"))
            val name = uri.getQueryParameter("name") ?: "QR Профиль"
            val peerRaw = uri.getQueryParameter("peer") ?: return null
            val dtlsPortParam = uri.getQueryParameter("dtls_port") ?: uri.getQueryParameter("server_port")
            val peer = if (dtlsPortParam != null) {
                PeerAddress.ensurePort(peerRaw, dtlsPortParam.toIntOrNull()?.coerceIn(1, 65535) ?: 56000)
            } else {
                peerRaw
            }
            val hashes = uri.getQueryParameter("hashes") ?: ""
            val vkSource = VKHashSource.fromStored(uri.getQueryParameter("vkSource"))
            val serverVkUrl = uri.getQueryParameter("serverVKURL").orEmpty().trim()
            val workspaceCallLink = (uri.getQueryParameter("workspaceCallLink") ?: uri.getQueryParameter("callLink")).orEmpty().trim()
            val workers = uri.getQueryParameter("workers")?.toIntOrNull() ?: 18
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 9000
            val pass = uri.getQueryParameter("pass") ?: ""
            return ConnectionProfile(
                id = UUID.randomUUID().toString(),
                name = name,
                peer = peer,
                vkHashes = hashes,
                workersPerHash = workers,
                listenPort = port,
                password = pass,
                useGlobalHashes = hashes.isBlank() && vkSource != VKHashSource.PERSONAL,
                diagKey = uri.getQueryParameter("dk").orEmpty().trim(),
                vkHashSource = vkSource,
                personalVkHashes = hashes.takeIf { vkSource == VKHashSource.PERSONAL }.orEmpty(),
                serverVK = ServerVKSettings(endpoint = serverVkUrl.takeIf { ServerVKClient.endpoint(it) != null }.orEmpty()),
                workspaceCallLink = workspaceCallLink,
            )
        } catch (e: Exception) {
            // fallback
        }
    }

    // 2. Try JSON (raw or base64)
    var jsonStr = trimmed
    if (!trimmed.startsWith("{")) {
        try {
            val decodedBytes = android.util.Base64.decode(trimmed, android.util.Base64.DEFAULT)
            jsonStr = String(decodedBytes, Charsets.UTF_8).trim()
        } catch (e: Exception) {
            // not base64
        }
    }

    if (jsonStr.startsWith("{")) {
        try {
            val jsonObj = JSONObject(jsonStr)
            val name = jsonObj.optString("name", "QR Профиль")
            val peer = jsonObj.getString("peer")
            val hashes = jsonObj.optString("hashes", jsonObj.optString("vkHashes", ""))
            val workers = jsonObj.optInt("workers", jsonObj.optInt("workersPerHash", 18))
            val port = jsonObj.optInt("port", jsonObj.optInt("listenPort", 9000))
            val pass = jsonObj.optString("password", jsonObj.optString("pass", ""))
            val vkSource = VKHashSource.fromStored(jsonObj.optString("vkSource"))
            val serverVkUrl = jsonObj.optString("serverVKURL").trim()
            val workspaceCallLink = jsonObj.optString("workspaceCallLink", jsonObj.optString("callLink")).trim()
            return ConnectionProfile(
                id = UUID.randomUUID().toString(),
                name = name,
                peer = peer,
                vkHashes = hashes,
                workersPerHash = workers,
                listenPort = port,
                password = pass,
                useGlobalHashes = hashes.isBlank() && vkSource != VKHashSource.PERSONAL,
                diagKey = jsonObj.optString("diagKey", jsonObj.optString("dk", "")).trim(),
                vkHashSource = vkSource,
                personalVkHashes = hashes.takeIf { vkSource == VKHashSource.PERSONAL }.orEmpty(),
                serverVK = ServerVKSettings(endpoint = serverVkUrl.takeIf { ServerVKClient.endpoint(it) != null }.orEmpty()),
                workspaceCallLink = workspaceCallLink,
            )
        } catch (e: Exception) {
            // invalid json
        }
    }

    return null
}

private data class ParsedSubscription(
    val profiles: List<ConnectionProfile>,
    val suggestedName: String? = null,
    val description: String = "",
    val trafficUsedMb: Double = 0.0,
    val trafficLimitMb: Double = 0.0,
    val updatedAt: String = ""
)

private fun parseMultipleConfigs(rawText: String): ParsedSubscription? {
    val parsed = com.wdtt.client.SubscriptionImport.parsePayload(rawText) ?: run {
        val single = parseQrConfig(rawText) ?: return null
        // The legacy fallback must not bypass WorkSpace validation in SubscriptionImport.
        if (single.vkHashSource == VKHashSource.WORKSPACE) return null
        return ParsedSubscription(profiles = listOf(single), suggestedName = single.name)
    }
    return ParsedSubscription(
        profiles = parsed.profiles,
        suggestedName = parsed.subscriptionName,
        description = parsed.description,
        trafficUsedMb = parsed.trafficUsedMb,
        trafficLimitMb = parsed.trafficLimitMb,
        updatedAt = parsed.updatedAt
    )
}

// ==================== Profile Device Management API Client ====================

data class ProfileDeviceStatus(
    val maxDevices: Int = 1,
    val boundDevices: Int = 0,
    val activeDevices: Int = 0,
    val isCurrentBound: Boolean = false,
    val expiresAt: Long = 0L,
    val isError: Boolean = false,
    val isLoading: Boolean = false
)

private suspend fun fetchProfileStatus(
    peer: String,
    dtlsPort: Int,
    password: String,
    deviceId: String
): ProfileDeviceStatus? = withContext(Dispatchers.IO) {
	var conn: HttpURLConnection? = null
	try {
		val endpoint = "http://${PeerAddress.httpEndpoint(peer, dtlsPort)}"
		val nonce = requestProfileChallenge(endpoint) ?: return@withContext null
		val url = URL("$endpoint/api/profile/status")
		conn = url.openConnection() as HttpURLConnection
		conn.requestMethod = "POST"
		conn.connectTimeout = 4000
		conn.readTimeout = 4000
		conn.useCaches = false
		conn.doOutput = true
		conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
		conn.setRequestProperty("Accept", "application/json")
		val postData = profileProofBody("status", password, deviceId, nonce)
		conn.outputStream.use { it.write(postData.toByteArray(Charsets.UTF_8)) }

        val responseCode = conn.responseCode
        if (responseCode == 200) {
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            ProfileDeviceStatus(
                maxDevices = json.optInt("max_devices", 1),
                boundDevices = json.optInt("bound_devices", 0),
                activeDevices = json.optInt("active_devices", 0),
                isCurrentBound = json.optBoolean("is_current_bound", false),
                expiresAt = json.optLong("expires_at", 0L)
            )
        } else {
            null
        }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    } finally {
        conn?.disconnect()
    }
}

private suspend fun sendUnbindRequest(
    peer: String,
    dtlsPort: Int,
    password: String,
    deviceId: String
): Boolean = withContext(Dispatchers.IO) {
    var conn: HttpURLConnection? = null
	try {
		val endpoint = "http://${PeerAddress.httpEndpoint(peer, dtlsPort)}"
		val nonce = requestProfileChallenge(endpoint) ?: return@withContext false
		val url = URL("$endpoint/api/profile/unbind")
        conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")

		val postData = profileProofBody("unbind", password, deviceId, nonce)
        conn.outputStream.use { os ->
            os.write(postData.toByteArray(Charsets.UTF_8))
        }

        val responseCode = conn.responseCode
        responseCode == 200
    } catch (e: Exception) {
        e.printStackTrace()
        false
    } finally {
        conn?.disconnect()
	}
}

private fun requestProfileChallenge(endpoint: String): String? {
	var conn: HttpURLConnection? = null
	return try {
		conn = URL("$endpoint/api/profile/challenge").openConnection() as HttpURLConnection
		conn.requestMethod = "POST"
		conn.connectTimeout = 4000
		conn.readTimeout = 4000
		conn.doOutput = true
		conn.outputStream.use { it.write(ByteArray(0)) }
		if (conn.responseCode != 200) null
		else JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optString("nonce").takeIf { it.isNotBlank() }
	} catch (_: Exception) {
		null
	} finally {
		conn?.disconnect()
	}
}

private fun profileProofBody(action: String, password: String, deviceId: String, nonce: String): String {
	val idHash = MessageDigest.getInstance("SHA-256")
		.digest(("WDTT-PROFILE-ID-v1\u0000" + password).toByteArray(Charsets.UTF_8))
	val keyId = idHash.joinToString("") { "%02x".format(it.toInt() and 0xff) }
	val mac = Mac.getInstance("HmacSHA256")
	mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
	val proof = mac.doFinal("$action\n$deviceId\n$nonce".toByteArray(Charsets.UTF_8))
		.joinToString("") { "%02x".format(it.toInt() and 0xff) }
	return "device_id=${URLEncoder.encode(deviceId, "UTF-8")}" +
		"&nonce=${URLEncoder.encode(nonce, "UTF-8")}" +
		"&key_id=$keyId&proof=$proof"
}

fun getCountryFlag(profileName: String): String {
    val name = profileName.lowercase()
    return when {
        name.contains("герман") || name.contains("germany") -> "🇩🇪"
        name.contains("финлянд") || name.contains("finland") -> "🇫🇮"
        name.contains("нидерланд") || name.contains("netherlands") -> "🇳🇱"
        name.contains("сша") || name.contains("usa") || name.contains("америк") -> "🇺🇸"
        name.contains("росси") || name.contains("russia") || name.contains("рф") -> "🇷🇺"
        name.contains("франци") || name.contains("france") -> "🇫🇷"
        name.contains("швеци") || name.contains("sweden") -> "🇸🇪"
        name.contains("англи") || name.contains("великобритани") || name.contains("uk") -> "🇬🇧"
        name.contains("польш") || name.contains("poland") -> "🇵🇱"
        name.contains("турци") || name.contains("turkey") -> "🇹🇷"
        name.contains("канад") || name.contains("canada") -> "🇨🇦"
        name.contains("япони") || name.contains("japan") -> "🇯🇵"
        name.contains("украин") || name.contains("ukraine") -> "🇺🇦"
        name.contains("казахстан") || name.contains("kazakhstan") -> "🇰🇿"
        name.contains("испани") || name.contains("spain") -> "🇪🇸"
        name.contains("итали") || name.contains("italy") -> "🇮🇹"
        else -> ""
    }
}

private fun obfuscatePeer(peer: String): String {
    val ipv4Regex = Regex("^(\\d{1,3}\\.\\d{1,3}\\.)\\d{1,3}\\.\\d{1,3}(:\\d+)?$")
    if (ipv4Regex.matches(peer)) {
        return ipv4Regex.replace(peer, "$1***.***$2")
    }
    return peer
}
