package com.wdtt.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VpsJournalEntry(
    val atMs: Long,
    val action: String,
    val ok: Boolean,
    val stage: String = "",
    val error: String = "",
)

class VpsJournal(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("shadow_link_vps_journal", Context.MODE_PRIVATE)

    @Synchronized
    fun append(host: String, result: VpsJournalEntry) {
        val key = key(host)
        val current = entries(host).takeLast(MAX_ENTRIES - 1).toMutableList()
        current += result
        val array = JSONArray()
        current.forEach { entry ->
            array.put(JSONObject().apply {
                put("at", entry.atMs)
                put("action", entry.action)
                put("ok", entry.ok)
                put("stage", entry.stage)
                put("error", entry.error)
            })
        }
        prefs.edit().putString(key, array.toString()).apply()
    }

    @Synchronized
    fun entries(host: String): List<VpsJournalEntry> = runCatching {
        val array = JSONArray(prefs.getString(key(host), "[]"))
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(VpsJournalEntry(
                    atMs = item.optLong("at"),
                    action = item.optString("action"),
                    ok = item.optBoolean("ok"),
                    stage = item.optString("stage"),
                    error = item.optString("error"),
                ))
            }
        }
    }.getOrDefault(emptyList())

    fun clear(host: String) {
        prefs.edit().remove(key(host)).apply()
    }

    fun report(host: String, serverName: String): String = buildString {
        appendLine("Shadow Link · отчёт VPS")
        appendLine("Сервер: $serverName")
        appendLine("Адрес: $host")
        appendLine("Создан: ${formatTime(System.currentTimeMillis())}")
        appendLine()
        val items = entries(host)
        if (items.isEmpty()) appendLine("Событий пока нет.")
        items.forEach { entry ->
            append(formatTime(entry.atMs))
            append(" · ${label(entry.action)} · ")
            append(if (entry.ok) "успешно" else "ошибка")
            if (entry.stage.isNotBlank()) append(" · ${entry.stage}")
            if (entry.error.isNotBlank()) append(" · ${VpsProvisionRunner.errorText(entry.error)}")
            appendLine()
        }
        appendLine()
        append("Пароли, SSH-ключи, cookies и VK-хеши в отчёт не включены.")
    }

    companion object {
        private const val MAX_ENTRIES = 100
        private fun key(host: String) = "events_${host.trim().lowercase().replace(Regex("[^a-z0-9._:-]"), "_")}"
        private fun formatTime(value: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date(value))
        fun label(action: String): String = when (action) {
            "fingerprint" -> "Получение SSH-ключа"
            "preflight" -> "Проверка перед установкой"
            "install" -> "Запуск установки"
            "status" -> "Проверка состояния"
            "configure" -> "Настройка профиля"
            "update" -> "Обновление"
            "snapshot_export" -> "Создание снимка"
            "snapshot_restore" -> "Восстановление снимка"
            "migration_fingerprint" -> "Проверка нового VPS"
            "migrate" -> "Перенос VPS"
            else -> action.ifBlank { "Операция" }
        }
    }
}
