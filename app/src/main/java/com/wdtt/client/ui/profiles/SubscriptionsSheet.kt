package com.wdtt.client.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.outlined.AddCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.ProfilesStore
import com.wdtt.client.LEGACY_PASSWORD_CHANGE
import com.wdtt.client.SubscriptionAddressChange
import com.wdtt.client.SettingsStore
import kotlinx.coroutines.launch
import java.net.URI
import com.wdtt.client.ProfileSubscription
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class MovePrompt(val id: String, val keepCopies: Boolean, val change: SubscriptionAddressChange)

@Composable
internal fun subscriptionRefreshAction(
    store: ProfilesStore,
    setBusy: (String?) -> Unit,
    onSuccess: (Int) -> Unit = {},
    onError: (String) -> Unit,
): (ProfileSubscription) -> Unit {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<MovePrompt?>(null) }
    fun refresh(id: String, keep: Boolean, approval: SubscriptionAddressChange? = null) {
        setBusy(id)
        scope.launch {
            try {
                store.refreshSubscription(id, keep, approval).fold(onSuccess) { failure ->
                    if (failure is SubscriptionAddressChange) pending = MovePrompt(id, keep, failure)
                    else onError(failure.message ?: "Не удалось обновить")
                }
            } finally {
                setBusy(null)
            }
        }
    }
    pending?.let { prompt ->
        SLConfirmationDialog(
            title = "Изменился адрес сервера",
            message = prompt.change.details,
            confirmTitle = "Обновить",
            onDismiss = { pending = null },
            onConfirm = {
                if (pending == prompt) {
                    pending = null
                    refresh(prompt.id, prompt.keepCopies, prompt.change)
                }
            },
        )
    }
    return { sub -> refresh(sub.id, sub.lastSyncError == LEGACY_PASSWORD_CHANGE) }
}

private fun formatTrafficMb(value: Double): String {
    return when {
        value >= 1024 -> String.format(Locale.US, "%.2f ГБ", value / 1024.0)
        value >= 1 -> String.format(Locale.US, "%.1f МБ", value)
        value > 0 -> String.format(Locale.US, "%.2f МБ", value)
        else -> "0 МБ"
    }
}

private fun formatSyncTime(ts: Long): String {
    if (ts <= 0L) return "ещё не обновлялась"
    return SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ts))
}

@Composable
internal fun AddSubscriptionDialog(
    store: ProfilesStore,
    onDismiss: () -> Unit,
    onSaved: (ProfileSubscription) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var urlInput by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<SubscriptionAddressChange?>(null) }

    fun submit(approval: SubscriptionAddressChange? = null) {
        if (saving) return
        saving = true
        errorMessage = null
        scope.launch {
            try {
                store.addSubscription(urlInput, approval).fold(
                    onSuccess = { result ->
                        val message = if (result.updated) "Подписка уже добавлена и обновлена"
                            else "Подписка «${result.subscription.name}» добавлена"
                        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                        onSaved(result.subscription)
                    },
                    onFailure = { failure ->
                        if (failure is SubscriptionAddressChange) pending = failure
                        else errorMessage = failure.message ?: "Не удалось добавить подписку"
                    },
                )
            } finally {
                saving = false
            }
        }
    }

    SLFullScreenSheet(title = "Новая подписка", onDismiss = { if (!saving) onDismiss() }) {
        SLCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
            SLLabeledField("Адрес подписки", urlInput, { urlInput = it; errorMessage = null }, placeholder = "https://example.com/sub.json", enabled = !saving)
        }
        Text("Вставьте ссылку — название и профили загрузятся автоматически.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        errorMessage?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
        }
        SLPrimaryButton(if (saving) "Загрузка…" else "Добавить", onClick = { submit() }, enabled = !saving && urlInput.isNotBlank())
    }
    pending?.let { change ->
        SLConfirmationDialog(
            title = "Изменился адрес сервера",
            message = change.details,
            confirmTitle = "Обновить",
            onDismiss = { pending = null },
            onConfirm = {
                if (pending === change) {
                    pending = null
                    submit(change)
                }
            },
        )
    }
}

internal const val SUBSCRIPTION_VPN_BUSY = "Сначала отключите VPN, затем удалите подписку."

@Composable
fun DeleteSubscriptionDialog(
    sub: ProfileSubscription,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    SLConfirmationDialog(
        title = "Удалить подписку?",
        message = "«${sub.name}» и все подключения этой подписки будут удалены с устройства. Сервер и отдельные копии останутся.",
        confirmTitle = "Удалить",
        destructive = true,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionInfoCard(
    sub: ProfileSubscription,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    onOpenGroup: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val hasLimit = sub.trafficLimitMb > 0
    val hasTraffic = sub.remoteTrafficUsedMb > 0 || hasLimit
    val progress = if (hasLimit && sub.trafficLimitMb > 0) {
        (sub.remoteTrafficUsedMb / sub.trafficLimitMb).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }

    val contentColor = MaterialTheme.colorScheme.onPrimaryContainer

    Surface(
        onClick = { onOpenGroup?.invoke() },
        enabled = onOpenGroup != null,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.RssFeed,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        sub.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row {
                    if (sub.lastSyncError == LEGACY_PASSWORD_CHANGE) {
                        androidx.compose.material3.TextButton(onClick = onRefresh, enabled = !isRefreshing) {
                            Text("Сохранить копии и обновить")
                        }
                    } else IconButton(onClick = onRefresh, enabled = !isRefreshing, modifier = Modifier.size(36.dp)) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = contentColor
                            )
                        } else {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Обновить подписку",
                                tint = contentColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Удалить подписку",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (sub.description.isNotBlank()) {
                Text(
                    sub.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor.copy(alpha = 0.85f)
                )
            }

            if (hasTraffic) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (hasLimit) {
                            "Трафик: ${formatTrafficMb(sub.remoteTrafficUsedMb)} из ${formatTrafficMb(sub.trafficLimitMb)}"
                        } else {
                            "Трафик: ${formatTrafficMb(sub.remoteTrafficUsedMb)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor,
                        fontWeight = FontWeight.Medium
                    )
                    if (hasLimit) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = contentColor.copy(alpha = 0.25f),
                        )
                    }
                }
            }

            Text(
                "Обновлено: ${formatSyncTime(sub.lastSyncAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = contentColor.copy(alpha = 0.75f)
            )
            if (sub.lastSyncError.isNotBlank()) {
                Text(
                    "Ошибка: ${sub.lastSyncError}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
fun ShadowSubscriptionsScreen(
    subscriptions: List<ProfileSubscription>,
    initialSubscriptionId: String?,
    onSubscriptionDeleted: (String) -> Unit,
    settingsStore: SettingsStore,
    profilesStore: ProfilesStore,
    onBack: () -> Unit,
    onOpenProfiles: (String) -> Unit = {},
) {
    val profiles by profilesStore.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val autoRefresh by settingsStore.subscriptionAutoRefreshHours.collectAsStateWithLifecycle(
        initialValue = SettingsStore.DEFAULT_SUB_AUTO_REFRESH_HOURS,
    )
    val scope = rememberCoroutineScope()
    var selectedId by rememberSaveable(initialSubscriptionId) { mutableStateOf(initialSubscriptionId) }
    var showAddForm by rememberSaveable { mutableStateOf(false) }
    var refreshingId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<ProfileSubscription?>(null) }
    var error by remember(selectedId, showAddForm) { mutableStateOf<String?>(null) }
    var showRefreshChoices by remember { mutableStateOf(false) }
    val selected = subscriptions.firstOrNull { it.id == selectedId }
    val refresh = subscriptionRefreshAction(profilesStore, { refreshingId = it },
        onSuccess = { error = null }, onError = { error = it })

    LaunchedEffect(selectedId, subscriptions) {
        if (selectedId != null && subscriptions.none { it.id == selectedId }) selectedId = null
    }

    fun navigateBack() {
        if (selectedId != null && initialSubscriptionId == null) selectedId = null else onBack()
    }
    BackHandler(enabled = !showAddForm && pendingDelete == null, onBack = ::navigateBack)

    ShadowLinkDetailFrame(if (selected == null) "Подписки" else "Подписка", ::navigateBack) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selected == null) {
                SLCard {
                    SLMenuRow(
                        "Добавить подписку",
                        "Профили по адресу JSON на сервере",
                        Icons.Outlined.AddCircle,
                        showChevron = true,
                    ) { showAddForm = true }
                }
                Text(
                    "Используется та же форма, что и в меню «Добавить». Рабочие профили сохраняются при ошибке обновления.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )

                SLSectionTitle("Подписки", modifier = Modifier.padding(start = 0.dp))
                if (subscriptions.isEmpty()) {
                    SLCard { Text("Подписок пока нет", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    subscriptions.forEach { sub ->
                        val count = profiles.count { it.groupId == sub.groupId }
                        SLCard {
                            Row(
                                Modifier.fillMaxWidth().clickable { selectedId = sub.id }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.RssFeed, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                    Text(sub.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                                    Text("${subscriptionHost(sub.url)} · профилей: $count", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                    Text("Обновлено: ${formatSyncTime(sub.lastSyncAt)}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    if (sub.lastSyncError.isNotBlank()) Text("Не удалось обновить", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                                }
                                Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                SLSectionTitle("Обновление", modifier = Modifier.padding(start = 0.dp))
                Box {
                    SLCard {
                        SLMenuRow(
                            "Обновлять при запуске",
                            autoRefreshLabel(autoRefresh),
                            Icons.Outlined.Schedule,
                            showChevron = true,
                        ) { showRefreshChoices = true }
                    }
                    androidx.compose.material3.DropdownMenu(
                        expanded = showRefreshChoices,
                        onDismissRequest = { showRefreshChoices = false },
                    ) {
                        listOf(0 to "При каждом запуске", 6 to "Если прошло 6 часов", 12 to "Если прошло 12 часов", 24 to "Если прошли сутки", 72 to "Если прошло 3 дня", -1 to "Выключено").forEach { (value, label) ->
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    showRefreshChoices = false
                                    scope.launch { settingsStore.saveSubscriptionAutoRefreshHours(value) }
                                },
                            )
                        }
                    }
                }
                Text(
                    "Приложение проверяет срок при запуске. Если обновление не удалось, рабочие профили не удаляются.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            } else {
                val count = profiles.count { it.groupId == selected.groupId }
                SLCard {
                    Text(selected.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Профилей: $count", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(subscriptionHost(selected.url), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(selected.url, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text("Ссылка может содержать ключ доступа. Передавайте её только доверенным людям.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    if (selected.description.isNotBlank()) Text(selected.description, style = MaterialTheme.typography.bodySmall)
                    Text("Обновлено: ${formatSyncTime(selected.lastSyncAt)}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    if (selected.lastSyncError.isNotBlank()) Text(selected.lastSyncError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                val keepCopies = selected.lastSyncError == LEGACY_PASSWORD_CHANGE
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = { refresh(selected) },
                        enabled = refreshingId == null,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (refreshingId == selected.id) "Обновляем…" else if (keepCopies) "Сохранить копии и обновить" else "Обновить") }
                    androidx.compose.material3.OutlinedButton(
                        onClick = { pendingDelete = selected },
                        enabled = refreshingId == null,
                        modifier = Modifier.weight(1f),
                    ) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
                }
                if (count > 0) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = { onOpenProfiles(selected.groupId) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Открыть полученные профили") }
                }
            }
            error?.takeIf { selected != null && it != selected.lastSyncError }?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showAddForm) {
        AddSubscriptionDialog(
            store = profilesStore,
            onDismiss = { showAddForm = false },
            onSaved = { sub ->
                showAddForm = false
                selectedId = sub.id
            },
        )
    }

    pendingDelete?.let { sub ->
        DeleteSubscriptionDialog(
            sub = sub,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                scope.launch {
                    if (profilesStore.deleteSubscription(sub.id)) {
                        onSubscriptionDeleted(sub.groupId)
                        selectedId = null
                    } else {
                        error = SUBSCRIPTION_VPN_BUSY
                    }
                }
            },
        )
    }
}

private fun subscriptionHost(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { url }

private fun autoRefreshLabel(value: Int): String = when (value) {
    0 -> "При каждом запуске"
    6 -> "Если прошло 6 часов"
    12 -> "Если прошло 12 часов"
    24 -> "Если прошли сутки"
    72 -> "Если прошло 3 дня"
    else -> "Выключено"
}
