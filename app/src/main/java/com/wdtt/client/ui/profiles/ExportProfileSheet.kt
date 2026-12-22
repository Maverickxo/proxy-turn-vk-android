package com.wdtt.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.wdtt.client.ConnectionProfile
import com.wdtt.client.DeviceEnrollmentClient
import com.wdtt.client.PeerAddress
import com.wdtt.client.VKHashSource
import com.wdtt.client.WorkspaceCallLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

@Composable
fun ExportProfileSheet(
    profile: ConnectionProfile,
    serverDtlsPort: Int = 56000,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var showLink by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var enrollmentError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var enrollmentExpiry by remember { mutableStateOf(0L) }
    var reload by remember { mutableStateOf(0) }
    val warningColor = if (MaterialTheme.colorScheme.background.luminance() > .5f) Color(0xFF9B6500) else Color(0xFFF4BC67)

    val exportPeer = remember(profile.peer, serverDtlsPort) {
        PeerAddress.ensurePort(profile.peer, serverDtlsPort)
    }
    val legacyLink = remember(profile, exportPeer) {
        val nameEsc = URLEncoder.encode(profile.name, "UTF-8")
        val peerEsc = URLEncoder.encode(exportPeer, "UTF-8")
        val exportedHashes = profile.vkHashes.takeIf {
            profile.vkHashSource == VKHashSource.PROVIDED || profile.vkHashSource == VKHashSource.UNSPECIFIED
        }.orEmpty()
        val hashesEsc = URLEncoder.encode(exportedHashes, "UTF-8")
        val passEsc = URLEncoder.encode(profile.password, "UTF-8")
        val dkPart = if (profile.diagKey.isNotBlank()) "&dk=" + URLEncoder.encode(profile.diagKey, "UTF-8") else ""
        val sourcePart = profile.vkHashSource.storedValue.takeIf(String::isNotBlank)?.let {
            "&vkSource=" + URLEncoder.encode(it, "UTF-8")
        }.orEmpty()
        val serverPart = profile.serverVK.endpoint.takeIf { profile.vkHashSource == VKHashSource.SERVER && it.isNotBlank() }?.let {
            "&serverVKURL=" + URLEncoder.encode(it, "UTF-8")
        }.orEmpty()
        val workspacePart = profile.workspaceCallLink
            .let { WorkspaceCallLink.validated(it) }
            .takeIf { profile.vkHashSource == VKHashSource.WORKSPACE }
            ?.let {
            "&workspaceCallLink=" + URLEncoder.encode(it, "UTF-8")
        }.orEmpty()
        "qwdtt://config?name=$nameEsc&peer=$peerEsc&hashes=$hashesEsc&workers=${profile.workersPerHash}&port=${profile.listenPort}$sourcePart$serverPart$workspacePart&pass=$passEsc$dkPart"
    }
    val enrollmentMode = profile.invitationId.isNotBlank()

    LaunchedEffect(profile.id, reload) {
        copied = false
        showLink = false
        enrollmentError = null
        qrBitmap = null
        link = ""
        enrollmentExpiry = 0L
        if (enrollmentMode) {
            loading = true
            runCatching { DeviceEnrollmentClient.create(context, profile, serverDtlsPort) }
                .onSuccess {
                    link = DeviceEnrollmentClient.buildUri(it)
                    enrollmentExpiry = it.expiresAt
                }
                .onFailure { enrollmentError = it.message ?: "Не удалось создать одноразовый QR" }
            loading = false
        } else {
            link = legacyLink
            enrollmentExpiry = 0L
        }
        if (link.isNotBlank()) qrBitmap = withContext(Dispatchers.Default) { generateQrCode(link, 600) }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Готово",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 17.sp,
                        modifier = Modifier.clickable(onClick = onDismissRequest).padding(vertical = 12.dp, horizontal = 4.dp),
                    )
                    Text(
                        if (enrollmentMode) "Добавить моё устройство" else "Поделиться",
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.size(64.dp))
                }

                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(profile.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        exportPeer,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    if (loading) {
                        CircularProgressIndicator()
                        Text("Создаём одноразовый QR…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Box(
                            modifier = Modifier.size(244.dp).background(Color.White, RoundedCornerShape(24.dp)).padding(14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            qrBitmap?.let {
                                Image(it.asImageBitmap(), "QR-код профиля ${profile.name}", Modifier.fillMaxSize())
                            }
                        }
                    }

                    enrollmentError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        SLSecondaryAction("Создать новый QR", Icons.Outlined.WarningAmber) { reload++ }
                    }

                    if (link.isNotBlank()) Row(
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF9B6500).copy(alpha = .20f), RoundedCornerShape(14.dp)).padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(Icons.Outlined.WarningAmber, null, tint = warningColor)
                        Text(
                            if (enrollmentMode) {
                                "QR одноразовый и действует 10 минут. Он передаёт вход VK и личные хеши в сквозном шифровании: человек с QR сможет получить эту VK-сессию. Пароль VPN в QR не записывается."
                            } else {
                                "В ссылке, QR и файле находятся отдельный пароль пользователя и VK-хеши. Передавайте их только тому, кому доверяете."
                            },
                            color = warningColor,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (link.isNotBlank()) SLPrimaryButton(
                        title = "Поделиться ссылкой",
                        onClick = { shareText(context, link) },
                        icon = Icons.Outlined.Share,
                    )

                    if (link.isNotBlank()) SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { showLink = !showLink }.padding(vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Показать ссылку", modifier = Modifier.weight(1f), fontSize = 16.sp)
                            Icon(
                                if (showLink) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                                null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (showLink) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(
                                link,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    if (link.isNotBlank()) SLSecondaryAction(
                        title = if (copied) "Ссылка скопирована" else "Копировать ссылку",
                        icon = if (copied) Icons.Outlined.CheckCircle else Icons.Outlined.ContentCopy,
                    ) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Shadow Link", link))
                        copied = true
                        Toast.makeText(context, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
                    }

                    if (!enrollmentMode) {
                        SLSecondaryAction("Поделиться файлом .qwdtt", Icons.Outlined.Description) {
                            shareProfileFile(context, profile, exportPeer)
                        }
                    }

                    Text(
                        if (enrollmentMode && enrollmentExpiry > 0) {
                            "Откройте Shadow Link на другом iPhone или Android и отсканируйте QR. Новый пользователь не создаётся."
                        } else {
                            "Откройте QR, ссылку или файл приложением Shadow Link. Android понимает ту же ссылку и до четырёх VK-хешей."
                        },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun SLSecondaryAction(title: String, icon: ImageVector, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().height(52.dp).clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.size(10.dp))
            Text(title, color = MaterialTheme.colorScheme.primary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun shareText(context: Context, link: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, link)
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться ссылкой"))
}

private fun shareProfileFile(context: Context, profile: ConnectionProfile, exportPeer: String) {
    try {
        val json = JSONObject().apply {
            val exportedHashes = profile.vkHashes.takeIf {
                profile.vkHashSource == VKHashSource.PROVIDED || profile.vkHashSource == VKHashSource.UNSPECIFIED
            }.orEmpty()
            put("name", profile.name)
            put("peer", exportPeer)
            put("vkHashes", exportedHashes)
            put("workersPerHash", profile.workersPerHash)
            put("listenPort", profile.listenPort)
            put("password", profile.password)
            if (profile.vkHashSource != VKHashSource.UNSPECIFIED) put("vkSource", profile.vkHashSource.storedValue)
            if (profile.vkHashSource == VKHashSource.SERVER && profile.serverVK.endpoint.isNotBlank()) {
                put("serverVKURL", profile.serverVK.endpoint)
            }
            WorkspaceCallLink.validated(profile.workspaceCallLink)?.let { link ->
                if (profile.vkHashSource == VKHashSource.WORKSPACE) put("workspaceCallLink", link)
            }
            if (profile.diagKey.isNotBlank()) put("diagKey", profile.diagKey)
        }.toString(2)
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeName = profile.name.replace(Regex("[^A-Za-zА-Яа-я0-9._-]"), "_").ifBlank { "Shadow_Link" }
        val file = File(exportDir, "$safeName.qwdtt").apply { writeText(json) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Поделиться файлом .qwdtt"))
    } catch (_: Exception) {
        Toast.makeText(context, "Не удалось подготовить файл", Toast.LENGTH_SHORT).show()
    }
}

internal fun generateQrCode(text: String, size: Int): Bitmap? {
    return try {
        val bitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val pixels = IntArray(bitMatrix.width * bitMatrix.height)
        for (y in 0 until bitMatrix.height) {
            for (x in 0 until bitMatrix.width) {
                pixels[y * bitMatrix.width + x] = if (bitMatrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        Bitmap.createBitmap(bitMatrix.width, bitMatrix.height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, bitMatrix.width, 0, 0, bitMatrix.width, bitMatrix.height)
        }
    } catch (_: Exception) {
        null
    }
}
