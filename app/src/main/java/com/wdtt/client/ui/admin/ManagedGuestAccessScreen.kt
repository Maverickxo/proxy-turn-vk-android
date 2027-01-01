package com.wdtt.client.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wdtt.client.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagedGuestAccessScreen(server: ManagedServer, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { GuestAdminClient(context) }
    var guests by remember { mutableStateOf<List<ManagedGuest>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var create by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var sharedProfile by remember { mutableStateOf<GuestInvitation?>(null) }
    val selected = guests.firstOrNull { it.id == selectedId }
    val editing = guests.firstOrNull { it.id == editId && it.editable }

    fun refresh(success: String? = null) {
        loading = true
        message = null
        notice = success
        scope.launch {
            client.list(server).onSuccess { guests = it }.onFailure { message = it.message }
            loading = false
        }
    }
    LaunchedEffect(server.id) { refresh() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SLNavigationBar(
            title = "Пользователи",
            onBack = onBack,
            modifier = Modifier.padding(horizontal = 8.dp),
            trailing = {
                IconButton(onClick = { refresh() }, enabled = !loading) {
                    Icon(Icons.Default.Refresh, "Обновить", tint = MaterialTheme.colorScheme.primary)
                }
            },
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                SLCard {
                    SLMenuRow(
                        title = server.name.ifBlank { "Ваш VPS" },
                        subtitle = "Каждому человеку — отдельный доступ. SSH и аккаунт владельца не передаются.",
                        icon = Icons.Default.Devices,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLPrimaryButton("Пригласить человека", onClick = { create = true }, icon = Icons.Default.Add, enabled = !loading)
                }
            }
            if (!notice.isNullOrBlank()) item {
                Text(notice.orEmpty(), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
            if (!message.isNullOrBlank()) item {
                Text(message.orEmpty(), color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
            item { SLSectionTitle("Приглашённые", modifier = Modifier.padding(start = 0.dp)) }
            if (guests.isEmpty() && !loading) item {
                SLCard {
                    Text("Список пока пуст. Обновите данные или пригласите человека.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                }
            }
            items(guests, key = { it.id }) { guest ->
                SLCard(modifier = Modifier.fillMaxWidth().clickable(enabled = !loading) { selectedId = guest.id }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(guest.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                            SLStatusPill(guest.statusTitle(), if (guest.canConnect()) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Трафик: ${formatBytes((guest.downloadBytes ?: 0) + (guest.uploadBytes ?: 0))}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            Text("Устройства: ${guest.devicesBound} из ${guest.maxDevices}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    var lastAttempt by remember(server.id) { mutableStateOf<Pair<GuestForm, String>?>(null) }
    var createError by remember(server.id) { mutableStateOf<String?>(null) }
    if (create) GuestFormSheet(null, onDismiss = {
        create = false
        createError = null
        lastAttempt = null
    }, catalog = { offset -> client.catalog(server, offset) }, submitting = loading, error = createError) { form ->
        if (loading) return@GuestFormSheet
        val id = lastAttempt?.takeIf { it.first == form }?.second ?: UUID.randomUUID().toString()
        lastAttempt = form to id
        createError = null
        loading = true
        scope.launch {
            client.create(server, id, form.name, form.devices, form.expiresAt, form.hashes, form.source,
                form.workspaceCallLink, form.limitBytes, form.downloadMbps, form.uploadMbps)
                .onSuccess {
                    lastAttempt = null
                    create = false
                    sharedProfile = it
                    refresh()
                }.onFailure {
                    val text = it.message ?: "Не удалось создать приглашение"
                    if (create) createError = text else message = text
                    loading = false
                }
        }
    }
    if (editing != null) GuestFormSheet(editing, onDismiss = { editId = null }) { form ->
        editId = null; loading = true
        scope.launch {
            client.settings(server, editing, form.limitBytes, form.resume, form.devices, form.expiresAt, form.downloadMbps, form.uploadMbps)
                .onSuccess { refresh() }.onFailure { message = it.message; loading = false }
        }
    }
    selected?.let { guest ->
        GuestDetailsSheet(
            server = server,
            guest = guest,
            client = client,
            onDismiss = { selectedId = null },
            onEdit = { selectedId = null; editId = guest.id },
            onShared = { sharedProfile = it },
            onChanged = { selectedId = null; refresh(it) },
        )
    }
    sharedProfile?.let { profile -> InvitationSheet(profile, onDismiss = { sharedProfile = null }) }
}

private data class GuestForm(
    val name: String,
    val devices: Int,
    val expiresAt: Long,
    val hashes: List<String>,
    val limitBytes: Long,
    val downloadMbps: Double,
    val uploadMbps: Double,
    val resume: Boolean,
    val source: VKHashSource,
    val workspaceCallLink: String,
)

@Composable
private fun GuestFormSheet(
    existing: ManagedGuest?,
    onDismiss: () -> Unit,
    catalog: (suspend (Int) -> Result<GuestCatalogPage>)? = null,
    submitting: Boolean = false,
    error: String? = null,
    onSave: (GuestForm) -> Unit,
) {
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var devices by rememberSaveable(existing?.id) { mutableStateOf((existing?.maxDevices ?: 1).toString()) }
    val originalExpiry = existing?.expiresAt ?: 0L
    var limited by rememberSaveable(existing?.id) { mutableStateOf(originalExpiry > 0) }
    var expiry by rememberSaveable(existing?.id) {
        mutableLongStateOf(if (originalExpiry > 0) originalExpiry else GuestExpiry.extend(0, Instant.now().epochSecond) ?: GuestExpiry.MAX)
    }
    var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
    LaunchedEffect(limited, expiry) {
        now = Instant.now().epochSecond
        if (limited && expiry in (now + 1)..GuestExpiry.MAX) {
            kotlinx.coroutines.delay((expiry * 1000L - System.currentTimeMillis()).coerceAtLeast(1L))
            now = Instant.now().epochSecond
        }
    }
    var source by rememberSaveable { mutableStateOf(VKHashSource.UNSPECIFIED) }
    var hashes by remember { mutableStateOf("") }
    var workspace by remember { mutableStateOf("") }
    var selectedRooms by remember { mutableStateOf(emptyList<String>()) }
    val link = if (source == VKHashSource.WORKSPACE && workspace.isNotBlank()) WorkspaceCallLink.validated(workspace) else ""
    val rooms = when (source) {
        VKHashSource.PROVIDED -> invitationHashes(hashes)
        VKHashSource.CATALOG -> selectedRooms.takeIf { it.isNotEmpty() }
        else -> emptyList()
    }
    var limitGb by rememberSaveable(existing?.id) { mutableStateOf(GuestQuotaInput.format(existing?.trafficLimitBytes)) }
    val limitBytes = GuestQuotaInput.parse(limitGb)
    var down by rememberSaveable(existing?.id) { mutableStateOf(existing?.downloadMbps?.takeIf { it > 0 }?.toString().orEmpty()) }
    var up by rememberSaveable(existing?.id) { mutableStateOf(existing?.uploadMbps?.takeIf { it > 0 }?.toString().orEmpty()) }
    var resume by rememberSaveable(existing?.id) { mutableStateOf(false) }
    val valid = !submitting && (existing != null || (source != VKHashSource.UNSPECIFIED && link != null && rooms != null)) &&
        name.trim().isNotEmpty() && name.length <= 60 && (devices.toIntOrNull() ?: 0) in 1..20 &&
        limitBytes != null && GuestExpiry.forSave(limited, expiry, now) != null
    SLFullScreenSheet(title = if (existing == null) "Приглашение" else "Ограничения", onDismiss = onDismiss) {
        SLSectionTitle("Кому даём доступ", modifier = Modifier.padding(start = 0.dp))
        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
            SLLabeledField("Имя человека", name, { name = it.take(60) }, enabled = existing == null)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SLLabeledField("Устройств", devices, { devices = it.filter(Char::isDigit).take(2) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        SLSectionTitle("Срок доступа", modifier = Modifier.padding(start = 0.dp))
        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ограничить срок", modifier = Modifier.weight(1f), fontSize = 15.sp)
                SLSwitch(limited, { limited = it })
            }
            if (limited) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                GuestExpiryPicker(expiry) { expiry = it }
                if (existing != null) {
                    SLSecondaryButton("Продлить на 30 дней", onClick = {
                        GuestExpiry.extend(expiry, Instant.now().epochSecond)?.let { expiry = it }
                    }, enabled = GuestExpiry.extend(expiry, now) != null)
                }
                if (GuestExpiry.forSave(true, expiry, now) == null) {
                    Text(if (expiry <= now) "Выберите дату и время в будущем или снимите ограничение срока."
                         else "Срок не может быть позже ${guestExpiryText(GuestExpiry.MAX)}.",
                         color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
            } else {
                Text("Без срока", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        if (existing == null) {
            SLSectionTitle("Источник доступа", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
                listOf(VKHashSource.PERSONAL, VKHashSource.SERVER, VKHashSource.WORKSPACE,
                    VKHashSource.PROVIDED, VKHashSource.CATALOG).forEachIndexed { index, option ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().clickable(enabled = !submitting) { source = option }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(invitationSourceTitle(option), Modifier.weight(1f), fontSize = 15.sp)
                        RadioButton(selected = source == option, onClick = null)
                    }
                }
            }
            Text(when (source) {
                VKHashSource.UNSPECIFIED -> "Выберите, как получатель будет подключаться."
                VKHashSource.PERSONAL -> "Получатель войдёт в свой VK и создаст личные комнаты."
                VKHashSource.SERVER -> "Комнаты выдаст VPS. Получателю не нужно входить в VK."
                VKHashSource.WORKSPACE -> "Можно оставить поле пустым. Тогда получатель создаст звонок или укажет свою ссылку."
                VKHashSource.PROVIDED -> "Укажите от 1 до 10 готовых ссылок или хешей. Разделяйте их пробелом или новой строкой."
                VKHashSource.CATALOG -> "Выберите до 10 разрешённых комнат. Получатель войдёт в свой VK."
            }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            when (source) {
                VKHashSource.WORKSPACE -> SLCard {
                    SLLabeledField("Ссылка звонка", workspace, { workspace = it }, placeholder = "https://calls.myteam.mail.ru/join/…")
                    if (link == null) Text("Проверьте ссылку WorkSpace", color = MaterialTheme.colorScheme.error)
                }
                VKHashSource.PROVIDED -> SLCard {
                    SLLabeledField("Готовые хеши", hashes, { hashes = it }, singleLine = false)
                    if (hashes.isNotBlank() && rooms == null) Text("Проверьте формат, количество и повторы ссылок.", color = MaterialTheme.colorScheme.error)
                }
                VKHashSource.CATALOG -> if (catalog != null) GuestCatalogPicker(catalog, selectedRooms) { selectedRooms = it }
                else -> Unit
            }
        }
        SLSectionTitle("Ограничения", modifier = Modifier.padding(start = 0.dp))
        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
            SLLabeledField("Лимит трафика, ГБ", limitGb, { limitGb = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, placeholder = "Без лимита")
            if (limitBytes == null) Text("Введите лимит до 100 000 ГБ или оставьте поле пустым.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SLLabeledField("↓ Мбит/с", down, { down = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, modifier = Modifier.weight(1f), placeholder = "Без лимита", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                SLLabeledField("↑ Мбит/с", up, { up = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, modifier = Modifier.weight(1f), placeholder = "Без лимита", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
            if (existing != null && existing.editable && !existing.active &&
                (existing.paused || existing.allows(GuestAction.RESUME))) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Возобновить доступ", modifier = Modifier.weight(1f), fontSize = 15.sp)
                    SLSwitch(resume, { resume = it })
                }
                Text(
                    "Если истёк только срок, достаточно его продлить. Переключатель снимает ручную блокировку. Для подключения нужны действующий срок и доступный трафик.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp
                )
            }
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
        SLPrimaryButton(if (submitting) "Создаём приглашение…" else if (existing == null) "Создать приглашение" else "Сохранить", onClick = {
                now = Instant.now().epochSecond
                val expiresAt = GuestExpiry.forSave(limited, expiry, now) ?: return@SLPrimaryButton
                onSave(GuestForm(
                    name.trim(), devices.toIntOrNull() ?: 1, expiresAt,
                    rooms.orEmpty(),
                    limitBytes ?: return@SLPrimaryButton, down.replace(',', '.').toDoubleOrNull() ?: 0.0,
                    up.replace(',', '.').toDoubleOrNull() ?: 0.0, resume, source, link.orEmpty(),
                ))
            }, enabled = valid)
        Text("Создаётся отдельный пользователь VPN. Данные root остаются только у владельца.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

private fun invitationSourceTitle(source: VKHashSource) = when (source) {
    VKHashSource.PROVIDED -> "Готовые хеши"
    VKHashSource.CATALOG -> "Каталог · личный VK"
    else -> vkSourceTitle(source.storedValue)
}

@Composable
private fun GuestCatalogPicker(
    load: suspend (Int) -> Result<GuestCatalogPage>,
    selected: List<String>,
    onChange: (List<String>) -> Unit,
) {
    var page by remember { mutableStateOf<GuestCatalogPage?>(null) }
    var offset by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(offset, retry) {
        page = null
        failure = null
        load(offset).onSuccess { page = it }.onFailure { failure = it.message ?: "Каталог недоступен" }
    }
    SLCard {
        Text("Выбрано комнат · " + selected.size, fontWeight = FontWeight.SemiBold)
        val current = page
        if (failure != null) Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
        else if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (current.hashes.isEmpty()) Text("В каталоге нет доступных комнат.")
        current?.hashes?.forEach { hash ->
            val checked = hash in selected
            val allowed = checked || selected.size < VkRoomPool.MAX
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = allowed) {
                onChange(if (checked) selected - hash else selected + hash)
            }, verticalAlignment = Alignment.CenterVertically) {
                Text(hash, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                Checkbox(checked, onCheckedChange = null, enabled = allowed)
            }
        }
        Row {
            if (offset > 0) TextButton(onClick = { offset -= 50 }) { Text("Назад") }
            TextButton(onClick = { retry++ }) { Text("Обновить") }
            if (current?.more == true) TextButton(onClick = { offset += 50 }) { Text("Далее") }
        }
        if (selected.isNotEmpty()) TextButton(onClick = { onChange(emptyList()) }) { Text("Очистить выбор") }
    }
}

private fun guestExpiryText(seconds: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(seconds * 1000L))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuestExpiryPicker(expiry: Long, onChange: (Long) -> Unit) {
    val context = LocalContext.current
    val local = Instant.ofEpochSecond(expiry).atZone(ZoneId.systemDefault())
    var pickDate by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var skippedHour by rememberSaveable(expiry) { mutableStateOf(false) }
    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Действует до", modifier = Modifier.align(Alignment.CenterVertically), fontSize = 15.sp)
        val date = Date(expiry * 1000L)
        TextButton(onClick = { pickDate = true }) { Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(date)) }
        TextButton(onClick = { pickDate = false }) { Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(date)) }
    }
    if (skippedHour) {
        Text("Такого времени нет из-за перевода часов. Выберите другое время.",
            color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
    }
    pickDate?.let { dateMode ->
        DisposableEffect(dateMode, local, context) {
            fun applySelection(seconds: Long?) {
                skippedHour = seconds == null
                if (seconds != null) onChange(seconds)
            }
            val theme = android.R.style.Theme_Material_Dialog_Alert
            val dialog = if (dateMode) {
                DatePickerDialog(context, theme, { _, year, month, day ->
                    applySelection(GuestExpiry.selected(local, date = LocalDate.of(year, month + 1, day)))
                }, local.year, local.monthValue - 1, local.dayOfMonth).apply {
                    datePicker.minDate = System.currentTimeMillis()
                    datePicker.maxDate = GuestExpiry.MAX * 1000L
                }
            } else {
                TimePickerDialog(context, theme, { _, hour, minute ->
                    applySelection(GuestExpiry.selected(local, time = LocalTime.of(hour, minute)))
                }, local.hour, local.minute, android.text.format.DateFormat.is24HourFormat(context))
            }
            dialog.setOnDismissListener { pickDate = null }
            dialog.show()
            onDispose {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
        }
    }
}

@Composable
private fun GuestDetailsSheet(
    server: ManagedServer,
    guest: ManagedGuest,
    client: GuestAdminClient,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onShared: (GuestInvitation) -> Unit,
    onChanged: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(guest.id) { mutableStateOf(false) }
    var confirm by remember(guest.id) { mutableStateOf<GuestAction?>(null) }
    var error by remember(guest.id) { mutableStateOf<String?>(null) }
    fun runAction(block: suspend () -> Result<Unit>) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block().onFailure { error = it.message ?: "Не удалось выполнить действие." }
            } finally { busy = false }
        }
    }
    SLFullScreenSheet(title = guest.name, onDismiss = { if (!busy) onDismiss() }) {
            SLSectionTitle("Доступ", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                SLValueRow("Состояние", guest.statusTitle())
                if (guest.source != VKHashSource.UNSPECIFIED) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SLValueRow("Источник в приглашении", invitationSourceTitle(guest.source))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Трафик", formatBytes((guest.downloadBytes ?: 0) + (guest.uploadBytes ?: 0)))
                guest.trafficLimitBytes?.takeIf { it > 0 }?.let { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant); SLValueRow("Лимит", formatBytes(it)) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Скорость", "↓ ${speed(guest.downloadMbps)} · ↑ ${speed(guest.uploadMbps)}")
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Срок", if (guest.expiresAt > 0) guestExpiryText(guest.expiresAt) else "Без срока")
            }
            SLSectionTitle("Управление", modifier = Modifier.padding(start = 0.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            if (guest.editable) SLPrimaryButton("Изменить ограничения", onClick = onEdit, enabled = !busy)
            if (guest.revoked) {
                Text("Приглашение больше не действует. Чтобы вернуть доступ, создайте новое приглашение.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            } else if (!guest.pending) {
                if (guest.expired()) Text("Для подключения продлите срок в ограничениях.", fontSize = 13.sp)
                if (guest.quotaReached) Text("Для подключения увеличьте лимит или сбросьте счётчики.", fontSize = 13.sp)
                if (!guest.editable) Text("Сервер не передал все ограничения. Обновите список пользователей.", fontSize = 13.sp)
                if (guest.canConnect() && !guest.disconnectSupported) {
                    Text("Для безопасного разового отключения обновите сервер.", fontSize = 13.sp)
                }
            }
            for (action in listOf(GuestAction.RESUME, GuestAction.DISCONNECT, GuestAction.PAUSE)) {
                if (guest.allows(action)) SLSecondaryButton(action.title(guest), onClick = { confirm = action }, enabled = !busy)
            }
            if (guest.canConnect()) SLSecondaryButton("Передать приглашение", onClick = {
                runAction { client.export(server, guest).map { onShared(it) } }
            }, icon = Icons.Default.Share, enabled = !busy)
            if (guest.devices.isNotEmpty()) {
                SLSectionTitle("Привязанные устройства", modifier = Modifier.padding(start = 0.dp))
                SLCard {
                  guest.devices.forEachIndexed { index, device ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(device.id, fontFamily = FontFamily.Monospace, fontSize = 12.sp); if (device.ip.isNotBlank()) Text(device.ip, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp) }
                        if (guest.canDetach) IconButton(onClick = {
                            runAction { client.detach(server, guest, device.id).onSuccess { onChanged("Устройство отвязано.") } }
                        }, enabled = !busy) { Icon(Icons.Default.Close, "Отвязать", tint = MaterialTheme.colorScheme.error) }
                    }
                    if (index != guest.devices.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                  }
                }
            }
            for (action in listOf(GuestAction.RESET, GuestAction.REVOKE, GuestAction.DELETE)) {
                if (guest.allows(action)) SLSecondaryButton(action.title(guest), onClick = { confirm = action },
                    icon = if (action == GuestAction.DELETE) Icons.Default.Delete else null,
                    enabled = !busy, destructive = action != GuestAction.RESET)
            }
            if (!guest.deleteSupported) Text("Сервер не подтвердил поддержку удаления. Обновите список пользователей.", fontSize = 13.sp)
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
    }
    confirm?.takeIf { guest.allows(it) }?.let { action ->
        SLConfirmationDialog(
            title = action.title(guest) + "?",
            message = "«${guest.name}». " + action.explanation(),
            confirmTitle = action.verb(),
            destructive = action != GuestAction.RESUME,
            onConfirm = {
                confirm = null
                runAction {
                    client.perform(server, guest, action).onSuccess { onChanged("«${guest.name}». " + action.success()) }
                }
            },
            onDismiss = { confirm = null },
        )
    }
}

@Composable
private fun InvitationSheet(profile: GuestInvitation, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val link = profile.link
    var qrUnavailable by remember(link) { mutableStateOf(false) }
    var qr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(link) {
        qr = withContext(Dispatchers.Default) { generateQrCode(link, 700) }
        qrUnavailable = qr == null
    }
    SLFullScreenSheet(title = "Приглашение", onDismiss = onDismiss) {
            Text("Приглашение готово", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Ссылка содержит отдельный пароль пользователя. Передавайте её только тому, кому доверяете.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            SLValueRow("Источник доступа", invitationSourceTitle(profile.source))
            if (qrUnavailable) Text("Не удалось создать QR-код. Передайте приглашение ссылкой.")
            qr?.let { bitmap ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "QR-код приглашения",
                        modifier = Modifier.size(240.dp).background(Color.White, RoundedCornerShape(18.dp)).padding(12.dp),
                    )
                }
            }
            SLSecondaryButton("Копировать ссылку", onClick = { clipboard.setText(AnnotatedString(link)) }, icon = Icons.Default.ContentCopy)
            SLPrimaryButton("Поделиться", onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, link) }, "Поделиться приглашением")) }, icon = Icons.Default.Share)
            SLSecondaryButton("Готово", onClick = onDismiss)
    }
}

private fun GuestAction.title(guest: ManagedGuest) = when (this) {
    GuestAction.DISCONNECT -> "Отключить сейчас"
    GuestAction.PAUSE -> "Приостановить доступ"
    GuestAction.RESUME -> "Возобновить доступ"
    GuestAction.RESET -> "Сбросить счётчики трафика"
    GuestAction.REVOKE -> if (guest.pending) "Повторить отзыв доступа" else "Отозвать доступ"
    GuestAction.DELETE -> "Удалить пользователя"
}
private fun GuestAction.verb() = when (this) {
    GuestAction.DISCONNECT -> "Отключить"
    GuestAction.PAUSE -> "Приостановить"
    GuestAction.RESUME -> "Возобновить"
    GuestAction.RESET -> "Сбросить"
    GuestAction.REVOKE -> "Отозвать"
    GuestAction.DELETE -> "Удалить"
}
private fun GuestAction.explanation() = when (this) {
    GuestAction.DISCONNECT -> "Текущие сеансы VPN завершатся. Пользователь сможет сразу подключиться снова."
    GuestAction.PAUSE -> "Текущие сеансы завершатся. До возобновления доступа подключиться нельзя. Устройства и статистика сохранятся."
    GuestAction.RESUME -> "Пользователь сможет подключаться по прежнему профилю. Ограничения и счётчики сохранятся."
    GuestAction.RESET -> "Счётчики трафика будут обнулены. Ручная блокировка сохранится."
    GuestAction.REVOKE -> "Приглашение перестанет работать навсегда. Запись и статистика сохранятся."
    GuestAction.DELETE -> "Пользователь, статистика и привязки будут удалены безвозвратно."
}
private fun GuestAction.success() = when (this) {
    GuestAction.DISCONNECT -> "Текущие сеансы завершены. Доступ сохранён."
    GuestAction.PAUSE -> "Доступ приостановлен."
    GuestAction.RESUME -> "Доступ возобновлён."
    GuestAction.RESET -> "Счётчики трафика сброшены."
    GuestAction.REVOKE -> "Доступ отозван."
    GuestAction.DELETE -> "Пользователь удалён."
}
private fun speed(value: Double?): String = if (value == null || value <= 0) "без лимита" else "${value.toInt()} Мбит/с"
private fun formatBytes(value: Long): String = when {
    value >= 1_073_741_824L -> "%.1f ГБ".format(value / 1_073_741_824.0)
    value >= 1_048_576L -> "%.1f МБ".format(value / 1_048_576.0)
    value >= 1024L -> "%.1f КБ".format(value / 1024.0)
    else -> "$value Б"
}
