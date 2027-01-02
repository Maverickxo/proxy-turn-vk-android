package com.wdtt.client.ui

import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.Stable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.BypassRoutes
import com.wdtt.client.RawTunVpnService
import com.wdtt.client.RussianBypassRouteStore
import com.wdtt.client.BypassShare
import com.wdtt.client.SettingsStore
import com.wdtt.client.ProfilesStore
import com.wdtt.client.TunnelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Stable
data class AppItem(
    val name: String,
    val packageName: String,
    val icon: ImageBitmap?,
    val isSystem: Boolean = false
)

object AppCache {
    var cachedList: List<AppItem>? = null
}

private enum class ExceptionsPane { Routes, Apps }

private val BypassCardShape = RoundedCornerShape(14.dp)
private val BypassControlShape = RoundedCornerShape(12.dp)

@Composable
private fun BypassPaneSegment(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
        shape = RoundedCornerShape(7.dp),
        shadowElevation = if (selected) 1.dp else 0.dp,
        modifier = modifier.fillMaxHeight().clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                title,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExceptionsTab(showTitle: Boolean = true, onOpenNetworkActivity: (() -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val settingsStore = remember { SettingsStore(context) }
    val colors = MaterialTheme.colorScheme

    var pane by rememberSaveable { mutableStateOf(ExceptionsPane.Routes) }
    var detailPane by rememberSaveable { mutableStateOf<ExceptionsPane?>(null) }

    val savedExcluded by settingsStore.excludedApps.collectAsStateWithLifecycle(initialValue = "")
    val selectedPackages = remember(savedExcluded) {
        savedExcluded.split(",").filter { it.isNotEmpty() }.toSet()
    }

    var appsList by remember { mutableStateOf<List<AppItem>>(AppCache.cachedList ?: emptyList()) }
    var isLoading by remember { mutableStateOf(AppCache.cachedList == null) }
    var isMigrationReady by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }

    val savedBypass by settingsStore.bypassRoutes.collectAsStateWithLifecycle(initialValue = "")
    val russianSitesDirect by settingsStore.russianSitesDirect.collectAsStateWithLifecycle(initialValue = false)
    val connectionMode by settingsStore.connectionMode.collectAsStateWithLifecycle(
        initialValue = SettingsStore.CONNECTION_MODE_VPN
    )
    val profilesStore = remember { ProfilesStore(context) }
    val profiles by profilesStore.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentProfileId by settingsStore.currentProfileId.collectAsStateWithLifecycle(initialValue = "")
    val currentProfile = profiles.firstOrNull { it.id == currentProfileId }
    val usesAndroidTun = SettingsStore.normalizeConnectionMode(connectionMode) in setOf(
        SettingsStore.CONNECTION_MODE_RAWTUN, SettingsStore.CONNECTION_MODE_VPN,
    )
    val appliedRoutes by RawTunVpnService.routes.collectAsStateWithLifecycle()
    val tunnelRunning by TunnelManager.running.collectAsStateWithLifecycle(initialValue = false)
    val bypassRules = remember(savedBypass) {
        BypassRoutes.limitRules(BypassRoutes.parseRules(savedBypass))
    }
    var newRule by remember { mutableStateOf("") }
    var bypassHint by remember { mutableStateOf<String?>(null) }
    var bypassBusy by remember { mutableStateOf(false) }
    var shareBusy by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    var showExportDialog by remember { mutableStateOf(false) }
    var exportScope by remember { mutableStateOf(BypassShare.Scope.All) }
    var pendingExportScope by remember { mutableStateOf<BypassShare.Scope?>(null) }

    var showImportDialog by remember { mutableStateOf(false) }
    var pendingImportJson by remember { mutableStateOf<String?>(null) }
    var importPeek by remember { mutableStateOf<BypassShare.PeekResult?>(null) }
    var importScope by remember { mutableStateOf(BypassShare.Scope.All) }

    fun persistBypass(rules: List<String>, limitNote: String? = null) {
        scope.launch {
            bypassBusy = true
            bypassHint = null
            try {
                val capped = BypassRoutes.limitRules(rules)
                val raw = capped.joinToString("\n")
                settingsStore.saveBypassRoutes(raw)
                BypassRoutes.clearResolveCache()
                val result = withContext(Dispatchers.IO) {
                    BypassRoutes.preview(raw, context, russianSitesDirect)
                }
                bypassHint = when {
                    result.unresolved.isNotEmpty() ->
                        "Не резолвится: ${result.unresolved.take(2).joinToString()}"
                    result.truncated ->
                        "Список урезан — слишком много адресов"
                    usesAndroidTun && tunnelRunning ->
                        "Переподключите VPN, чтобы применить изменения"
                    capped.isEmpty() -> null
                    limitNote != null -> limitNote
                    else -> null
                }
                if (!usesAndroidTun) {
                    TunnelManager.reloadWireGuard()
                }
            } catch (e: Exception) {
                bypassHint = "Ошибка: ${e.message}"
            } finally {
                bypassBusy = false
            }
        }
    }

    fun setRussianSitesDirect(enabled: Boolean) {
        if (bypassBusy || enabled == russianSitesDirect) return
        scope.launch {
            bypassBusy = true
            bypassHint = null
            try {
                settingsStore.saveRussianSitesDirect(enabled)
                BypassRoutes.clearResolveCache()
                bypassHint = when {
                    usesAndroidTun && tunnelRunning -> "Применится при следующем подключении"
                    enabled -> "Режим включён. Список применится при подключении."
                    else -> "RU-обход выключен"
                }
                if (!usesAndroidTun) TunnelManager.reloadWireGuard()
            } catch (e: Exception) {
                bypassHint = "Ошибка: ${e.message}"
            } finally {
                bypassBusy = false
            }
        }
    }

    fun addBypassRule() {
        val rule = newRule.trim()
        if (rule.isEmpty() || bypassBusy) return
        if (bypassRules.any { it.equals(rule, ignoreCase = true) }) {
            bypassHint = "Уже в списке"
            newRule = ""
            return
        }
        if (bypassRules.size >= BypassRoutes.MAX_RULES) {
            bypassHint = "Лимит ${BypassRoutes.MAX_RULES} сайтов"
            return
        }
        newRule = ""
        persistBypass(bypassRules + rule)
    }

    fun removeBypassRule(rule: String) {
        if (bypassBusy) return
        persistBypass(bypassRules.filterNot { it == rule })
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val chosen = pendingExportScope
        pendingExportScope = null
        if (uri == null || chosen == null) return@rememberLauncherForActivityResult
        scope.launch {
            shareBusy = true
            try {
                val json = BypassShare.exportJson(settingsStore, chosen)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось сохранить файл")
                }
                val what = when (chosen) {
                    BypassShare.Scope.All -> "всё"
                    BypassShare.Scope.Routes -> "сайты"
                    BypassShare.Scope.Apps -> "приложения"
                }
                Toast.makeText(context, "Экспорт ($what) готов", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                shareBusy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            shareBusy = true
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("Не удалось прочитать файл")
                }
                val peek = BypassShare.peek(text)
                if (!peek.hasRoutes && !peek.hasApps) {
                    Toast.makeText(context, "В файле нет данных обхода", Toast.LENGTH_LONG).show()
                    return@launch
                }
                pendingImportJson = text
                importPeek = peek
                importScope = when {
                    peek.hasRoutes && peek.hasApps -> BypassShare.Scope.All
                    peek.hasRoutes -> BypassShare.Scope.Routes
                    else -> BypassShare.Scope.Apps
                }
                showImportDialog = true
            } catch (e: Exception) {
                Toast.makeText(context, "Ошибка чтения: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                shareBusy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            settingsStore.migrateLegacyWhitelistMode()
            settingsStore.migrateWhitelistToBypassOnlyMode()
        }
        isMigrationReady = true
        if (AppCache.cachedList != null) return@LaunchedEffect
        isLoading = true
        withContext(Dispatchers.IO) {
            val list = mutableListOf<AppItem>()
            val pm = context.packageManager
            pm.getInstalledApplications(PackageManager.GET_META_DATA).forEach { app ->
                if (app.packageName != context.packageName &&
                    !app.packageName.contains("vkontakte") &&
                    !app.packageName.contains("vk.calls")
                ) {
                    val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    val drawable = app.loadIcon(pm)
                    val iconBitmap = if (drawable != null) {
                        val w = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 128
                        val h = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 128
                        runCatching { drawable.toBitmap(w, h).asImageBitmap() }.getOrNull()
                    } else null
                    list.add(
                        AppItem(
                            name = app.loadLabel(pm).toString(),
                            packageName = app.packageName,
                            icon = iconBitmap,
                            isSystem = isSystem
                        )
                    )
                }
            }
            appsList = list.sortedBy { it.name.lowercase() }
            AppCache.cachedList = appsList
        }
        isLoading = false
    }

    val filteredApps = remember(appsList, showSystemApps, searchQuery, selectedPackages) {
        val baseList = if (showSystemApps) appsList else appsList.filter { !it.isSystem }
        val matchingApps = if (searchQuery.isBlank()) {
            baseList
        } else {
            baseList.filter {
                it.name.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
            }
        }
        matchingApps.sortedWith(
            compareByDescending<AppItem> { it.packageName in selectedPackages }
                .thenBy { it.name.lowercase(Locale.getDefault()) }
                .thenBy { it.packageName }
        )
    }

    BackHandler(enabled = !showTitle && detailPane != null) { detailPane = null }
    LaunchedEffect(detailPane) {
        detailPane?.let { pane = it }
    }

    if (!showTitle && detailPane == null) {
        val modeTitle = when (SettingsStore.normalizeConnectionMode(connectionMode)) {
            SettingsStore.CONNECTION_MODE_RAWTUN -> "qWDTT RAW"
            SettingsStore.CONNECTION_MODE_SOCKS -> "Локальный SOCKS5"
            else -> "VPN через VK"
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            SLSectionTitle(
                currentProfile?.let { "Выбранное подключение: ${it.name}" } ?: "Выбранное подключение",
                modifier = Modifier.padding(start = 0.dp),
            )
            SLCard {
                SLMenuRow(
                    title = currentProfile?.let { modeTitle } ?: "Нет подключения",
                    subtitle = currentProfile?.peer.orEmpty(),
                    icon = Icons.Outlined.NetworkCheck,
                )
            }

            SLSectionTitle("Обход VPN", modifier = Modifier.padding(start = 0.dp, top = 14.dp))
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Language, null, tint = colors.primary, modifier = Modifier.size(23.dp))
                    Text("RU-сайты напрямую", color = colors.onSurface, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(start = 13.dp))
                    Text("Эксперимент", color = ShadowLinkColors.Warning, fontSize = 11.sp, modifier = Modifier.padding(end = 10.dp))
                    SLSwitch(russianSitesDirect, ::setRussianSitesDirect, enabled = !bypassBusy)
                }
                if (russianSitesDirect) {
                    val feed = remember(context) { RussianBypassRouteStore.status(context) }
                    val snapshot by feed.collectAsStateWithLifecycle(initialValue = null)
                    val active = appliedRoutes?.takeIf { tunnelRunning && it.russian && !it.lockdown }
                    snapshot?.let { info ->
                        val details = remember(info, active?.appliedRemote, active?.pendingUpdate) {
                            russianRouteDetails(info, active?.appliedRemote, active?.pendingUpdate == true)
                        }
                        Text(
                            details,
                            color = colors.onSurfaceVariant,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(start = 36.dp, bottom = 5.dp),
                        )
                    }
                }
                HorizontalDivider(color = colors.outlineVariant, modifier = Modifier.padding(start = 36.dp))
                SLMenuRow(
                    title = "Адреса вне VPN",
                    subtitle = if (bypassRules.isNotEmpty()) "Настроено · ${bypassRules.size}" else "Выкл.",
                    icon = Icons.Outlined.AltRoute,
                    showChevron = true,
                    onClick = { detailPane = ExceptionsPane.Routes },
                )
                HorizontalDivider(color = colors.outlineVariant, modifier = Modifier.padding(start = 52.dp))
                SLMenuRow(
                    title = "Приложения вне VPN",
                    subtitle = if (selectedPackages.isEmpty()) "Не выбраны" else "Выбрано: ${selectedPackages.size}",
                    icon = Icons.Outlined.Apps,
                    showChevron = true,
                    onClick = { detailPane = ExceptionsPane.Apps },
                )
                if (onOpenNetworkActivity != null) {
                    HorizontalDivider(color = colors.outlineVariant, modifier = Modifier.padding(start = 52.dp))
                    SLMenuRow(
                        title = "Сетевые обращения",
                        subtitle = "Адреса через VPN",
                        icon = Icons.Outlined.ListAlt,
                        showChevron = true,
                        onClick = onOpenNetworkActivity,
                    )
                }
            }
            val status = appliedRoutes
            val note = when {
                tunnelRunning && status?.lockdown == true -> "Android запрещает трафик вне VPN. Исключения приостановлены."
                tunnelRunning && status != null && status.russian != russianSitesDirect ->
                    "Переподключите VPN, чтобы применить изменение."
                tunnelRunning && status?.truncated == true -> "Часть маршрутов не поместилась в таблицу Android."
                tunnelRunning && status?.russian == true ->
                    "Всего маршрутов вне VPN: ${status.count} · Выявлено IP за сеанс: ${status.learned}"
                tunnelRunning && status != null && status.learned > 0 ->
                    "Выявлено IP за сеанс: ${status.learned}"
                else -> bypassHint
            }
            if (!note.isNullOrBlank()) {
                Text(note, color = colors.onSurfaceVariant, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            Text(
                "Выбранные приложения целиком работают вне VPN. В остальных напрямую открываются ручные адреса и, при включённом RU-режиме, сайты .ru, .рф, .su и известные российские сервисы. Остальной трафик идёт через VPN. Изменения адресов и RU-режима применяются после переподключения.",
                color = colors.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 0.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!showTitle && detailPane != null) {
                IconButton(onClick = { detailPane = null }, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад", tint = colors.primary)
                }
                Text(
                    if (detailPane == ExceptionsPane.Routes) "Адреса вне VPN" else "Приложения вне VPN",
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(start = 6.dp),
                )
            } else if (showTitle) {
                Text(
                    "Обход",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp
                    ),
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f)
                )
            } else Spacer(Modifier.weight(1f))
            IconButton(
                onClick = { showExportDialog = true },
                enabled = !shareBusy && !bypassBusy,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    Icons.Outlined.FileUpload,
                    contentDescription = "Экспорт",
                    tint = colors.onSurfaceVariant
                )
            }
            IconButton(
                onClick = { importLauncher.launch("*/*") },
                enabled = !shareBusy && !bypassBusy,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    Icons.Outlined.FileDownload,
                    contentDescription = "Импорт",
                    tint = colors.onSurfaceVariant
                )
            }
        }

        if (bypassBusy || shareBusy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .height(2.dp),
                color = colors.primary,
                trackColor = colors.surfaceVariant
            )
        }

        if (showTitle) {
            Surface(
                color = colors.surfaceVariant,
                shape = RoundedCornerShape(9.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp).height(36.dp),
            ) {
                Row(Modifier.padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    BypassPaneSegment(
                        title = "Сайты  ${bypassRules.size}",
                        selected = pane == ExceptionsPane.Routes,
                        modifier = Modifier.weight(1f),
                    ) { pane = ExceptionsPane.Routes }
                    BypassPaneSegment(
                        title = "Приложения  ${selectedPackages.size}",
                        selected = pane == ExceptionsPane.Apps,
                        modifier = Modifier.weight(1f),
                    ) { pane = ExceptionsPane.Apps }
                }
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (pane == ExceptionsPane.Apps) Modifier.fillMaxHeight()
                    else Modifier.wrapContentHeight()
                )
                .padding(bottom = 4.dp),
            shape = BypassCardShape,
            color = colors.surface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            when (pane) {
                ExceptionsPane.Routes -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "RU-сайты напрямую",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                )
                                Text(
                                    ".ru, .рф, .su и российские сервисы · эксперимент",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            SLSwitch(
                                checked = russianSitesDirect,
                                onCheckedChange = ::setRussianSitesDirect,
                                enabled = !bypassBusy,
                            )
                        }
                        if (onOpenNetworkActivity != null) {
                            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f), modifier = Modifier.padding(start = 18.dp))
                            Row(
                                Modifier.fillMaxWidth().clickable(onClick = onOpenNetworkActivity).heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Сетевые обращения", color = colors.onSurface, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                Text("Адреса через VPN", color = colors.onSurfaceVariant, fontSize = 12.sp)
                                Spacer(Modifier.width(6.dp))
                                Text("›", color = colors.onSurfaceVariant, fontSize = 19.sp)
                            }
                        }
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${bypassRules.size} / ${BypassRoutes.MAX_RULES}",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = 0.2.sp
                                ),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            if (bypassRules.isNotEmpty()) {
                                TextButton(
                                    onClick = { showClearConfirm = true },
                                    enabled = !bypassBusy,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        "Очистить",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.error
                                    )
                                }
                            }
                        }

                        BypassInputBar(
                            value = newRule,
                            onValueChange = { newRule = it.filter { c -> c != '\n' && c != '\r' } },
                            enabled = !bypassBusy,
                            canAdd = !bypassBusy &&
                                newRule.isNotBlank() &&
                                bypassRules.size < BypassRoutes.MAX_RULES,
                            busy = bypassBusy,
                            onAdd = { addBypassRule() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                        )

                        bypassHint?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                            )
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(top = 10.dp),
                            color = colors.outlineVariant.copy(alpha = 0.35f)
                        )

                        if (bypassRules.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(120.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "Список пуст\nДобавьте домен или IP",
                                    textAlign = TextAlign.Center,
                                    color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().heightIn(max = 330.dp),
                                contentPadding = PaddingValues(bottom = 12.dp)
                            ) {
                                items(bypassRules, key = { it }) { rule ->
                                    BypassRuleRow(
                                        rule = rule,
                                        enabled = !bypassBusy,
                                        onRemove = { removeBypassRule(rule) }
                                    )
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = colors.outlineVariant.copy(alpha = 0.22f)
                                    )
                                }
                            }
                        }
                    }
                }

                ExceptionsPane.Apps -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 6.dp),
                            shape = BypassControlShape,
                            color = colors.surfaceVariant.copy(alpha = 0.42f),
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.28f))
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    "Приложения без VPN",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Включите тумблер у приложения, которое должно работать напрямую. Все остальные продолжат работать через VPN.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                Text(
                                    text = "При системной настройке «Блокировать без VPN» обход VPN запрещён: для безопасности все приложения останутся внутри VPN.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant.copy(alpha = 0.68f)
                                )
                            }
                        }

                        BypassSearchBar(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Системные",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            SLSwitch(
                                checked = showSystemApps,
                                onCheckedChange = { showSystemApps = it }
                            )
                        }

                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))

                        if (!isMigrationReady || isLoading) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                            }
                        } else {
                            LazyColumn(
                                state = rememberLazyListState(),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 12.dp)
                            ) {
                                items(filteredApps, key = { it.packageName }) { app ->
                                    val isSelected = selectedPackages.contains(app.packageName)
                                    AppRow(
                                        app = app,
                                        isSelected = isSelected,
                                        onClick = {
                                            val newList = if (isSelected) {
                                                selectedPackages - app.packageName
                                            } else {
                                                selectedPackages + app.packageName
                                            }
                                            scope.launch {
                                                settingsStore.saveExceptionsMode(
                                                    newList.joinToString(","),
                                                    false,
                                                )
                                                TunnelManager.reloadAppRouting()
                                            }
                                        }
                                    )
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                                        color = colors.outlineVariant.copy(alpha = 0.22f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (pane == ExceptionsPane.Routes) {
            Text(
                "Правила работают вместе: выбранные приложения полностью работают без VPN. " +
                    "В остальных приложениях действуют ручные правила и включённый RU-режим. Другой трафик идёт через VPN. " +
                    "В режиме Raw изменения сайтов применяются после переподключения. " +
                    "Системная функция Android «Блокировать без VPN» должна быть выключена.",
                color = colors.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }

    if (showClearConfirm) SLConfirmationDialog(
        title = "Очистить сайты?",
        message = "Будут удалены все ${bypassRules.size} правил.",
        confirmTitle = "Удалить",
        destructive = true,
        onDismiss = { showClearConfirm = false },
        onConfirm = {
            showClearConfirm = false
            persistBypass(emptyList())
        },
    )

    if (showExportDialog) {
        SLFullScreenSheet(title = "Экспорт", onDismiss = { showExportDialog = false }) {
            Text("Что сохранить в файл?", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                    ScopeRadio(
                        label = "Всё",
                        subtitle = "Сайты и приложения",
                        selected = exportScope == BypassShare.Scope.All,
                        onClick = { exportScope = BypassShare.Scope.All }
                    )
                    HorizontalDivider(color = colors.outlineVariant)
                    ScopeRadio(
                        label = "Только сайты",
                        subtitle = "${bypassRules.size} правил",
                        selected = exportScope == BypassShare.Scope.Routes,
                        onClick = { exportScope = BypassShare.Scope.Routes }
                    )
                    HorizontalDivider(color = colors.outlineVariant)
                    ScopeRadio(
                        label = "Только приложения",
                        subtitle = "${selectedPackages.size} без VPN",
                        selected = exportScope == BypassShare.Scope.Apps,
                        onClick = { exportScope = BypassShare.Scope.Apps }
                    )
            }
            SLPrimaryButton("Сохранить", onClick = {
                        showExportDialog = false
                        pendingExportScope = exportScope
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                        val suffix = when (exportScope) {
                            BypassShare.Scope.All -> "all"
                            BypassShare.Scope.Routes -> "sites"
                            BypassShare.Scope.Apps -> "apps"
                        }
                        exportLauncher.launch("qwdtt_bypass_${suffix}_$stamp.json")
                    })
            SLSecondaryButton("Отмена", onClick = { showExportDialog = false })
        }
    }

    if (showImportDialog) {
        val peek = importPeek
        SLFullScreenSheet(title = "Импорт", onDismiss = {
                showImportDialog = false
                pendingImportJson = null
                importPeek = null
            }) {
                    if (peek != null) {
                        Text(
                            buildString {
                                if (peek.hasRoutes) append("${peek.routesCount} сайтов")
                                if (peek.hasRoutes && peek.hasApps) append(" · ")
                                if (peek.hasApps) {
                                    append("${peek.appsCount} прилож. без VPN")
                                    if (peek.isWhitelist) append(" · старый формат будет преобразован")
                                }
                                if (peek.isPlainText) append(" · текстовый список")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Text("Что заменить в текущих настройках?", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
                    SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                    ScopeRadio(
                        label = "Всё",
                        subtitle = "Сайты и приложения",
                        selected = importScope == BypassShare.Scope.All,
                        enabled = peek?.hasRoutes == true && peek.hasApps,
                        onClick = { importScope = BypassShare.Scope.All }
                    )
                    HorizontalDivider(color = colors.outlineVariant)
                    ScopeRadio(
                        label = "Только сайты",
                        subtitle = "Приложения не трогать",
                        selected = importScope == BypassShare.Scope.Routes,
                        enabled = peek?.hasRoutes == true,
                        onClick = { importScope = BypassShare.Scope.Routes }
                    )
                    HorizontalDivider(color = colors.outlineVariant)
                    ScopeRadio(
                        label = "Только приложения",
                        subtitle = "Сайты не трогать",
                        selected = importScope == BypassShare.Scope.Apps,
                        enabled = peek?.hasApps == true,
                        onClick = { importScope = BypassShare.Scope.Apps }
                    )
                    }
                SLPrimaryButton("Импортировать", onClick = {
                        val json = pendingImportJson
                        val chosen = importScope
                        showImportDialog = false
                        pendingImportJson = null
                        importPeek = null
                        if (json != null) scope.launch {
                            shareBusy = true
                            bypassBusy = true
                            bypassHint = null
                            try {
                                val result = BypassShare.importJson(settingsStore, json, chosen)
                                val bypassBuild = if (
                                    chosen == BypassShare.Scope.All ||
                                    chosen == BypassShare.Scope.Routes
                                ) {
                                    withContext(Dispatchers.IO) {
                                        val raw = settingsStore.bypassRoutes.first()
                                        val russian = settingsStore.russianSitesDirect.first()
                                        BypassRoutes.preview(raw, context, russian)
                                    }
                                } else null
                                // Иначе остаётся старая подсказка «Обход сайтов выключен»
                                // до пересоздания вкладки.
                                if (chosen != BypassShare.Scope.Apps) {
                                    pane = ExceptionsPane.Routes
                                    bypassHint = when {
                                        bypassBuild?.unresolved?.isNotEmpty() == true ->
                                            "Не резолвится: ${bypassBuild.unresolved.take(2).joinToString()}"
                                        bypassBuild?.truncated == true ->
                                            "Список урезан — слишком много адресов"
                                        else -> null
                                    }
                                }
                                if (chosen == BypassShare.Scope.Apps || chosen == BypassShare.Scope.All) {
                                    TunnelManager.reloadAppRouting("импортирован список приложений")
                                } else if (!usesAndroidTun) {
                                    TunnelManager.reloadWireGuard()
                                }
                                val warn = buildString {
                                    if (result.routesTruncated) {
                                        append(" ⚠ до ${BypassRoutes.MAX_RULES} сайтов")
                                    }
                                    if (bypassBuild?.truncated == true) {
                                        append(" ⚠ часть IP не влезла")
                                    }
                                }
                                val summary = when (result.scope) {
                                    BypassShare.Scope.All ->
                                        "${result.routes} сайтов, ${result.apps} прилож. без VPN"
                                    BypassShare.Scope.Routes -> "${result.routes} сайтов"
                                    BypassShare.Scope.Apps ->
                                        "${result.apps} прилож. без VPN"
                                }
                                Toast.makeText(context, "Импорт: $summary$warn", Toast.LENGTH_LONG).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, "Ошибка импорта: ${e.message}", Toast.LENGTH_LONG).show()
                            } finally {
                                shareBusy = false
                                bypassBusy = false
                            }
                        }
                    })
                SLSecondaryButton("Отмена", onClick = {
                        showImportDialog = false
                        pendingImportJson = null
                        importPeek = null
                    })
        }
    }
}

@Composable
private fun BypassInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    canAdd: Boolean,
    busy: Boolean,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.height(48.dp),
        shape = BypassControlShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.55f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = colors.onSurface,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canAdd) onAdd() }),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                "домен, *.site.ru или IP…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant.copy(alpha = 0.65f),
                                fontSize = 14.sp
                            )
                        }
                        inner()
                    }
                }
            )
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(1.dp)
                    .background(colors.outlineVariant.copy(alpha = 0.45f))
            )
            IconButton(
                onClick = onAdd,
                enabled = canAdd,
                modifier = Modifier.size(52.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.primary
                    )
                } else {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "Добавить",
                        tint = if (canAdd) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.35f)
                    )
                }
            }
        }
    }
}

@Composable
private fun BypassSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.height(48.dp),
        shape = BypassControlShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.55f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = colors.onSurfaceVariant
            )
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                "Поиск…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant.copy(alpha = 0.65f)
                            )
                        }
                        inner()
                    }
                }
            )
        }
    }
}

@Composable
private fun ScopeRadio(
    label: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .selectable(
                selected = selected,
                enabled = enabled,
                onClick = onClick,
                role = Role.RadioButton
            )
            .padding(vertical = 6.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                }
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                }
            )
        }
    }
}

@Composable
private fun BypassRuleRow(
    rule: String,
    enabled: Boolean,
    onRemove: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 18.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rule,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.1.sp
            ),
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        IconButton(
            onClick = onRemove,
            enabled = enabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Удалить",
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariant.copy(alpha = 0.55f)
            )
        }
    }
}

@Composable
fun AppRow(app: AppItem, isSelected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
        contentColor = colors.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (app.icon != null) {
                Image(
                    bitmap = app.icon,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .background(colors.surfaceVariant, RoundedCornerShape(8.dp))
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1
                )
            }

            SLSwitch(
                checked = isSelected,
                onCheckedChange = { onClick() },
            )
        }
    }
}
