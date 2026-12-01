package com.wdtt.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color.TRANSPARENT
import android.graphics.Typeface
import android.text.method.ScrollingMovementMethod
import android.widget.TextView
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wdtt.client.support.DiagnosticJournal
import com.wdtt.client.support.DiagnosticReportCollector
import com.wdtt.client.support.RemoteDiagnosticUpload
import kotlinx.coroutines.launch

private data class UploadNotice(
    val title: String,
    val message: String,
    val code: String? = null,
)

/** Android counterpart of the iOS LogsView, including its explicit consent flow. */
@Composable
fun LogsTab(showTitle: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val journal by DiagnosticJournal.displayText.collectAsStateWithLifecycle()
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmShare by remember { mutableStateOf(false) }
    var confirmUpload by remember { mutableStateOf(false) }
    var uploadInProgress by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<UploadNotice?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(start = 18.dp, end = 18.dp, top = if (showTitle) 30.dp else 4.dp, bottom = 18.dp),
    ) {
        if (showTitle) {
            Text(
                "Технический журнал",
                fontSize = 30.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }

        SLCard(
            modifier = Modifier.padding(bottom = 10.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Автопрокрутка", fontSize = 13.sp, modifier = Modifier.weight(1f))
                SLSwitch(checked = autoScroll, onCheckedChange = { autoScroll = it })
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                JournalAction(
                    title = "Очистить",
                    icon = { Icon(Icons.Default.Delete, null, Modifier.size(17.dp)) },
                    modifier = Modifier.weight(1f),
                    onClick = { confirmClear = true },
                )
                JournalAction(
                    title = "Поделиться",
                    icon = { Icon(Icons.Default.Share, null, Modifier.size(17.dp)) },
                    modifier = Modifier.weight(1f),
                    onClick = { confirmShare = true },
                )
                JournalAction(
                    title = if (uploadInProgress) "Отправка…" else "На сервер",
                    icon = {
                        if (uploadInProgress) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.CloudUpload, null, Modifier.size(17.dp))
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !uploadInProgress,
                    onClick = { confirmUpload = true },
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxSize(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            if (journal.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "Журнал пуст\n\nПодключитесь к VPN или воспроизведите проблему — новые события появятся здесь.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
            } else {
                JournalText(journal, autoScroll)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить технический журнал?") },
            text = { Text("Сохранённые события приложения и туннеля будут удалены. Подключения и настройки останутся.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    DiagnosticJournal.clear()
                }) { Text("Очистить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } },
        )
    }

    if (confirmShare) {
        AlertDialog(
            onDismissRequest = { confirmShare = false },
            title = { Text("Передать журнал?") },
            text = { Text("Журнал может содержать адреса и идентификаторы. Передавайте его только тому, кому доверяете.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmShare = false
                    scope.launch {
                        runCatching { DiagnosticReportCollector.export(context) }
                            .onSuccess { file ->
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(send, "Передать журнал"))
                            }
                            .onFailure {
                                Toast.makeText(context, "Не удалось подготовить журнал: ${it.message}", Toast.LENGTH_LONG).show()
                            }
                    }
                }) { Text("Продолжить") }
            },
            dismissButton = { TextButton(onClick = { confirmShare = false }) { Text("Отмена") } },
        )
    }

    if (confirmUpload) {
        AlertDialog(
            onDismissRequest = { confirmUpload = false },
            title = { Text("Отправить диагностику на сервер?") },
            text = { Text("Пароли, токены, cookies, ключи и ссылки подключения будут удалены на телефоне до отправки. Отчёт доступен только администратору и автоматически удалится через 14 дней.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUpload = false
                    if (DiagnosticJournal.snapshot().isBlank()) {
                        notice = UploadNotice("Журнал пуст", "Сначала воспроизведите проблему, затем повторите отправку.")
                        return@TextButton
                    }
                    uploadInProgress = true
                    scope.launch {
                        runCatching {
                            RemoteDiagnosticUpload.send(DiagnosticReportCollector.collect())
                        }.onSuccess { reply ->
                            uploadInProgress = false
                            notice = UploadNotice(
                                "Диагностика отправлена",
                                "Код отчёта: ${reply.code}\nСообщите этот код администратору.",
                                reply.code,
                            )
                        }.onFailure {
                            uploadInProgress = false
                            notice = UploadNotice("Не удалось отправить", it.message ?: "Неизвестная ошибка")
                        }
                    }
                }) { Text("Отправить") }
            },
            dismissButton = { TextButton(onClick = { confirmUpload = false }) { Text("Отмена") } },
        )
    }

    notice?.let { current ->
        AlertDialog(
            onDismissRequest = { notice = null },
            title = { Text(current.title) },
            text = { Text(current.message) },
            confirmButton = {
                if (current.code != null) {
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Код отчёта", current.code))
                        notice = null
                    }) { Text("Скопировать код") }
                } else {
                    TextButton(onClick = { notice = null }) { Text("Готово") }
                }
            },
            dismissButton = if (current.code != null) {
                { TextButton(onClick = { notice = null }) { Text("Готово") } }
            } else null,
        )
    }
}

@Composable
private fun JournalAction(
    title: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp),
    ) {
        icon()
        Spacer(Modifier.width(4.dp))
        Text(title, fontSize = 11.5.sp, maxLines = 1)
    }
}

@Composable
private fun JournalText(text: String, autoScroll: Boolean) {
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val density = LocalDensity.current
    val inset = with(density) { 12.dp.roundToPx() }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            TextView(context).apply {
                setBackgroundColor(TRANSPARENT)
                setTextColor(color)
                typeface = Typeface.MONOSPACE
                textSize = 10f
                setLineSpacing(0f, 1.08f)
                setPadding(inset, inset, inset, inset)
                setTextIsSelectable(true)
                movementMethod = ScrollingMovementMethod.getInstance()
            }
        },
        update = { view ->
            view.setTextColor(color)
            if (view.text.toString() != text) {
                val oldScroll = view.scrollY
                view.text = text
                view.post {
                    if (autoScroll) {
                        val bottom = ((view.layout?.height ?: 0) - view.height + view.paddingBottom).coerceAtLeast(0)
                        view.scrollTo(0, bottom)
                    } else {
                        view.scrollTo(0, oldScroll)
                    }
                }
            } else if (autoScroll) {
                view.post {
                    val bottom = ((view.layout?.height ?: 0) - view.height + view.paddingBottom).coerceAtLeast(0)
                    view.scrollTo(0, bottom)
                }
            }
        },
    )
}
