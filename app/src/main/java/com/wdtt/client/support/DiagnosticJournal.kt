package com.wdtt.client.support

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * File-backed technical journal shared by the UI and the remote diagnostics
 * report. It mirrors the iOS vpn.log + vpn.log.1 model: the current file is
 * rotated once, reconnecting never destroys history, and only an explicit
 * user action clears it.
 */
object DiagnosticJournal {
    private const val MAX_FILE_BYTES = 512_000L
    private const val MAX_DISPLAY_CHARS = 100_000
    private val lock = Any()

    private var currentFile: File? = null
    private var archiveFile: File? = null
    private val _displayText = MutableStateFlow("")
    val displayText: StateFlow<String> = _displayText.asStateFlow()

    fun init(context: Context) = synchronized(lock) {
        if (currentFile != null) return@synchronized
        val directory = File(context.filesDir, "diagnostics").apply { mkdirs() }
        currentFile = File(directory, "shadow-link.log")
        archiveFile = File(directory, "shadow-link.log.1")
        refreshDisplayLocked()
    }

    fun append(message: String) = synchronized(lock) {
        val file = currentFile ?: return@synchronized
        val normalized = DiagnosticSanitizer.redactSecrets(message)
            .replace("\r\n", "\n").replace('\r', '\n').trimEnd()
        if (normalized.isEmpty()) return@synchronized
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$timestamp  $normalized\n"
        if (file.exists() && file.length() + line.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) {
            val archive = archiveFile
            archive?.delete()
            if (archive == null || !file.renameTo(archive)) file.delete()
        }
        runCatching { file.appendText(line, Charsets.UTF_8) }
        val next = (_displayText.value + line)
        _displayText.value = if (next.length > MAX_DISPLAY_CHARS) {
            "… (ранние строки скрыты на экране; они остаются в экспорте)\n" + next.takeLast(MAX_DISPLAY_CHARS)
        } else {
            next
        }
    }

    fun clear() = synchronized(lock) {
        currentFile?.delete()
        archiveFile?.delete()
        _displayText.value = ""
    }

    fun snapshot(): String = synchronized(lock) {
        buildString {
            archiveFile?.takeIf(File::exists)?.let {
                append(runCatching { it.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
            currentFile?.takeIf(File::exists)?.let {
                append(runCatching { it.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
        }
    }

    private fun refreshDisplayLocked() {
        val text = buildString {
            archiveFile?.takeIf(File::exists)?.let {
                append(runCatching { it.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
            currentFile?.takeIf(File::exists)?.let {
                append(runCatching { it.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
        }
        _displayText.value = if (text.length > MAX_DISPLAY_CHARS) {
            "… (ранние строки скрыты на экране; они остаются в экспорте)\n" + text.takeLast(MAX_DISPLAY_CHARS)
        } else {
            text
        }
    }
}
