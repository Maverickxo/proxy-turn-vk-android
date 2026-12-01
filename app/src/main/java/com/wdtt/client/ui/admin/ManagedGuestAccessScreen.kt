package com.wdtt.client.ui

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
import java.net.URLEncoder
import java.text.DateFormat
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
    var create by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var sharedProfile by remember { mutableStateOf<ConnectionProfile?>(null) }
    val selected = guests.firstOrNull { it.id == selectedId }
    val editing = guests.firstOrNull { it.id == editId }

    fun refresh() {
        loading = true
        message = null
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
                IconButton(onClick = ::refresh, enabled = !loading) {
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
                SLCard(modifier = Modifier.fillMaxWidth().clickable { selectedId = guest.id }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(guest.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                            SLStatusPill(guestStatus(guest), if (guest.active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Трафик: ${formatBytes((guest.downloadBytes ?: 0) + (guest.uploadBytes ?: 0))}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            Text("Устройства: ${guest.devicesBound} из ${guest.maxDevices}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    if (create) GuestFormSheet(null, onDismiss = { create = false }) { form ->
        create = false; loading = true
        scope.launch {
            client.create(server, UUID.randomUUID().toString(), form.name, form.devices, form.expiresAt, form.hashes, form.limitBytes, form.downloadMbps, form.uploadMbps)
                .onSuccess { sharedProfile = it; refresh() }.onFailure { message = it.message; loading = false }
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
            onChanged = { selectedId = null; refresh() },
            onError = { message = it },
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
)

@Composable
private fun GuestFormSheet(existing: ManagedGuest?, onDismiss: () -> Unit, onSave: (GuestForm) -> Unit) {
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var devices by rememberSaveable(existing?.id) { mutableStateOf((existing?.maxDevices ?: 1).toString()) }
    var days by rememberSaveable(existing?.id) { mutableStateOf("") }
    var hashes by rememberSaveable(existing?.id) { mutableStateOf("") }
    var limitGb by rememberSaveable(existing?.id) { mutableStateOf(existing?.trafficLimitBytes?.takeIf { it > 0 }?.let { "%.1f".format(it / 1_073_741_824.0) }.orEmpty()) }
    var down by rememberSaveable(existing?.id) { mutableStateOf(existing?.downloadMbps?.takeIf { it > 0 }?.toString().orEmpty()) }
    var up by rememberSaveable(existing?.id) { mutableStateOf(existing?.uploadMbps?.takeIf { it > 0 }?.toString().orEmpty()) }
    var resume by rememberSaveable(existing?.id) { mutableStateOf(false) }
    val valid = name.trim().isNotEmpty() && name.length <= 60 && (devices.toIntOrNull() ?: 0) in 1..20
    SLFullScreenSheet(title = if (existing == null) "Приглашение" else "Ограничения", onDismiss = onDismiss) {
        SLSectionTitle("Кому даём доступ", modifier = Modifier.padding(start = 0.dp))
        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
            SLLabeledField("Имя человека", name, { name = it.take(60) }, enabled = existing == null)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SLLabeledField("Устройств", devices, { devices = it.filter(Char::isDigit).take(2) }, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                SLLabeledField(if (existing == null) "Срок, дней" else "Новый срок, дней", days, { days = it.filter(Char::isDigit).take(4) }, modifier = Modifier.weight(1f), placeholder = "Без срока", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        }
        if (existing == null) {
            SLSectionTitle("Каналы подключения", modifier = Modifier.padding(start = 0.dp))
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
                SLLabeledField("VK-хеши", hashes, { hashes = it }, placeholder = "Пусто — получатель использует свой VK", singleLine = false)
            }
        }
        SLSectionTitle("Ограничения", modifier = Modifier.padding(start = 0.dp))
        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
            SLLabeledField("Лимит трафика, ГБ", limitGb, { limitGb = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, placeholder = "Без лимита")
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SLLabeledField("↓ Мбит/с", down, { down = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, modifier = Modifier.weight(1f), placeholder = "Без лимита", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                SLLabeledField("↑ Мбит/с", up, { up = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, modifier = Modifier.weight(1f), placeholder = "Без лимита", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
            if (existing != null && !existing.active) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Возобновить доступ", modifier = Modifier.weight(1f), fontSize = 15.sp)
                    SLSwitch(resume, { resume = it })
                }
            }
        }
        SLPrimaryButton(if (existing == null) "Создать приглашение" else "Сохранить", onClick = {
                val dayCount = days.toLongOrNull() ?: 0L
                val expiry = if (dayCount > 0) System.currentTimeMillis() / 1000L + dayCount * 86_400L else existing?.expiresAt ?: 0L
                val gb = limitGb.replace(',', '.').toDoubleOrNull() ?: 0.0
                onSave(GuestForm(
                    name.trim(), devices.toIntOrNull() ?: 1, expiry,
                    hashes.split(Regex("[,;\\s]+"), limit = 4).filter(String::isNotBlank),
                    (gb * 1_073_741_824.0).toLong(), down.replace(',', '.').toDoubleOrNull() ?: 0.0,
                    up.replace(',', '.').toDoubleOrNull() ?: 0.0, resume,
                ))
            }, enabled = valid)
        Text("Создаётся отдельный пользователь VPN. Данные root остаются только у владельца.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
private fun GuestDetailsSheet(
    server: ManagedServer,
    guest: ManagedGuest,
    client: GuestAdminClient,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onShared: (ConnectionProfile) -> Unit,
    onChanged: () -> Unit,
    onError: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    SLFullScreenSheet(title = guest.name, onDismiss = onDismiss) {
            SLSectionTitle("Доступ", modifier = Modifier.padding(start = 0.dp))
            SLCard {
                SLValueRow("Состояние", guestStatus(guest))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Трафик", formatBytes((guest.downloadBytes ?: 0) + (guest.uploadBytes ?: 0)))
                guest.trafficLimitBytes?.takeIf { it > 0 }?.let { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant); SLValueRow("Лимит", formatBytes(it)) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Скорость", "↓ ${speed(guest.downloadMbps)} · ↑ ${speed(guest.uploadMbps)}")
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SLValueRow("Срок", if (guest.expiresAt > 0) DateFormat.getDateInstance().format(Date(guest.expiresAt * 1000L)) else "Без срока")
            }
            SLSectionTitle("Управление", modifier = Modifier.padding(start = 0.dp))
            SLPrimaryButton("Изменить ограничения", onClick = onEdit, enabled = !busy)
            SLSecondaryButton("Передать приглашение", onClick = { busy = true; scope.launch { client.export(server, guest).onSuccess(onShared).onFailure { onError(it.message ?: "Ошибка") }; busy = false } }, icon = Icons.Default.Share, enabled = guest.active && !busy)
            if (guest.devices.isNotEmpty()) {
                SLSectionTitle("Привязанные устройства", modifier = Modifier.padding(start = 0.dp))
                SLCard {
                  guest.devices.forEachIndexed { index, device ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(device.id, fontFamily = FontFamily.Monospace, fontSize = 12.sp); if (device.ip.isNotBlank()) Text(device.ip, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp) }
                        IconButton(onClick = { busy = true; scope.launch { client.detach(server, guest, device.id).onSuccess { onChanged() }.onFailure { onError(it.message ?: "Ошибка") }; busy = false } }, enabled = guest.mutationsSupported && !busy) { Icon(Icons.Default.Close, "Отвязать", tint = MaterialTheme.colorScheme.error) }
                    }
                    if (index != guest.devices.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                  }
                }
            }
            SLSecondaryButton("Сбросить счётчики трафика", onClick = { confirm = "reset" }, enabled = guest.mutationsSupported && !busy)
            SLSecondaryButton("Отозвать доступ", onClick = { confirm = "revoke" }, enabled = !guest.revoked && !busy, destructive = true)
            SLSecondaryButton("Удалить пользователя", onClick = { confirm = "delete" }, icon = Icons.Default.Delete, enabled = guest.deleteSupported && !busy, destructive = true)
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
    }
    confirm?.let { action ->
        SLConfirmationDialog(title = "Подтвердить действие?", message = when (action) { "reset" -> "Счётчики трафика будут обнулены."; "revoke" -> "Доступ отключится, но запись и статистика сохранятся."; else -> "Пользователь, статистика и привязки будут удалены безвозвратно." }, confirmTitle = "Продолжить", destructive = action != "reset", onConfirm = { confirm = null; busy = true; scope.launch {
                val result = when (action) { "reset" -> client.resetTraffic(server, guest); "revoke" -> client.revoke(server, guest); else -> client.delete(server, guest) }
                result.onSuccess { onChanged() }.onFailure { onError(it.message ?: "Ошибка") }; busy = false
            } }, onDismiss = { confirm = null })
    }
}

@Composable
private fun InvitationSheet(profile: ConnectionProfile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val link = remember(profile) { qwdttInvitation(profile) }
    var qr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(link) {
        qr = withContext(Dispatchers.Default) { generateQrCode(link, 700) }
    }
    SLFullScreenSheet(title = "Приглашение", onDismiss = onDismiss) {
            Text("Приглашение готово", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Ссылка содержит отдельный пароль пользователя. Передавайте её только тому, кому доверяете.", color = MaterialTheme.colorScheme.onSurfaceVariant)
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

private fun qwdttInvitation(profile: ConnectionProfile): String {
    fun enc(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    return "qwdtt://config?name=${enc(profile.name)}&peer=${enc(profile.peer)}&hashes=${enc(profile.vkHashes)}&workers=${profile.workersPerHash}&port=${profile.listenPort}&pass=${enc(profile.password)}&invitationID=${enc(profile.invitationId)}&statsToken=${enc(profile.guestStatsToken)}"
}

private fun guestStatus(guest: ManagedGuest): String = when {
    guest.revoked -> "Отозван"
    guest.pending -> "Ожидает подтверждения"
    guest.online -> "Онлайн"
    guest.active -> "Активен"
    else -> "Отключён или истёк"
}
private fun speed(value: Double?): String = if (value == null || value <= 0) "без лимита" else "${value.toInt()} Мбит/с"
private fun formatBytes(value: Long): String = when {
    value >= 1_073_741_824L -> "%.1f ГБ".format(value / 1_073_741_824.0)
    value >= 1_048_576L -> "%.1f МБ".format(value / 1_048_576.0)
    value >= 1024L -> "%.1f КБ".format(value / 1024.0)
    else -> "$value Б"
}
