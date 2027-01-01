package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class VpsProvisionRequest(
    val action: String,
    val host: String,
    val endpoint: String,
    val port: Int = 22,
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
    val fingerprint: String = "",
    val name: String = "",
    val hashes: List<String> = emptyList(),
    val guest: VpsGuestRequest? = null,
    val migration: VpsMigrationRequest? = null,
    val snapshotPath: String = "",
    val snapshotPassword: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        val discoveryOnly = action == "fingerprint" || action == "migration_fingerprint"
        put("action", action)
        put("host", host.trim())
        put("endpoint", endpoint.trim().lowercase())
        put("port", port)
        put("user", "root")
        // Discovery deliberately receives no authentication material. This is
        // the same trust-on-first-use boundary as the iOS implementation.
        put("password", if (discoveryOnly) "" else password)
        put("private_key", if (discoveryOnly) "" else privateKey)
        put("passphrase", if (discoveryOnly) "" else passphrase)
        put("fingerprint", fingerprint)
        put("name", name)
        put("hashes", JSONArray(hashes))
        guest?.let { put("guest", it.toJson()) }
        migration?.let { target ->
            put("migration", JSONObject().apply {
                put("host", target.host.trim())
                put("endpoint", target.endpoint.trim().lowercase())
                put("port", target.port)
                put("password", if (discoveryOnly) "" else target.password)
                put("private_key", if (discoveryOnly) "" else target.privateKey)
                put("passphrase", if (discoveryOnly) "" else target.passphrase)
                put("fingerprint", target.fingerprint)
                put("duckdns_token", target.duckDnsToken)
                if (target.moveDomain) put("move_domain", true)
            })
        }
        if (snapshotPath.isNotBlank()) put("snapshot_path", snapshotPath)
        if (snapshotPassword.isNotBlank()) put("snapshot_password", snapshotPassword)
    }
}

data class VpsGuestRequest(
    val operation: String,
    val id: String = "",
    val label: String = "",
    val maxDevices: Int = 1,
    val expiresAt: Long = 0L,
    val hashes: List<String> = emptyList(),
    val trafficLimitBytes: Long? = null,
    val resumeAccess: Boolean = false,
    val downloadMbps: Double? = null,
    val uploadMbps: Double? = null,
    val deviceId: String = "",
    val mutationId: String = "",
    val vkSource: VKHashSource? = null,
    val workspaceCallLink: String = "",
    val catalogOffset: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("operation", operation)
        put("id", id)
        put("label", label)
        put("max_devices", maxDevices)
        put("expires_at", expiresAt)
        put("hashes", JSONArray(hashes))
        trafficLimitBytes?.let { put("traffic_limit_bytes", it) }
        if (resumeAccess) put("resume_access", true)
        downloadMbps?.let { put("download_mbps", it) }
        uploadMbps?.let { put("upload_mbps", it) }
        if (deviceId.isNotBlank()) put("device_id", deviceId)
        vkSource?.let { put("vkSource", it.storedValue) }
        if (workspaceCallLink.isNotBlank()) put("workspaceCallLink", workspaceCallLink)
        if (catalogOffset > 0) put("catalogOffset", catalogOffset)
        if (mutationId.isNotBlank()) put("mutation_id", mutationId)
    }
}

data class VpsMigrationRequest(
    val host: String,
    val endpoint: String,
    val port: Int = 22,
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
    val fingerprint: String = "",
    val duckDnsToken: String = "",
    /** Explicit opt-in; false creates a second local VPS/profile identity. */
    val moveDomain: Boolean = false,
)

data class VpsProvisionResult(
    val ok: Boolean,
    val error: String = "",
    val data: JSONObject = JSONObject(),
)

data class VpsProvisionProgress(
    val stage: String,
    val title: String,
    val completed: Int,
    val total: Int,
)

/**
 * Executes the audited iOS provisioning transport from the app's private Go
 * binary. Secrets are passed in a mode-0600 cache file, never in argv/logcat.
 */
class VpsProvisionRunner(private val context: Context) {
    suspend fun run(
        request: VpsProvisionRequest,
        onProgress: (VpsProvisionProgress) -> Unit = {},
    ): VpsProvisionResult = withContext(Dispatchers.IO) {
        val requestFile = File.createTempFile("shadowlink-vps-", ".json", context.cacheDir)
        runCatching { requestFile.setReadable(false, false) }
        runCatching { requestFile.setWritable(false, false) }
        requestFile.setReadable(true, true)
        requestFile.setWritable(true, true)
        try {
            requestFile.writeText(request.toJson().toString(), Charsets.UTF_8)
            val binary = File(context.applicationInfo.nativeLibraryDir, "libclient.so")
            val process = ProcessBuilder(binary.absolutePath, "-provision-json-file", requestFile.absolutePath)
                .redirectErrorStream(true)
                .apply {
                    environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                    environment()["TMPDIR"] = context.cacheDir.absolutePath
                }
                .start()
            var payload: String? = null
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    when {
                        line.startsWith(PROGRESS_PREFIX) -> {
                            runCatching {
                                val json = JSONObject(line.removePrefix(PROGRESS_PREFIX))
                                onProgress(
                                    VpsProvisionProgress(
                                        stage = json.optString("stage"),
                                        title = json.optString("title"),
                                        completed = json.optInt("completed", 0),
                                        total = json.optInt("total", 0),
                                    )
                                )
                            }
                        }
                        line.startsWith(RESULT_PREFIX) -> payload = line.removePrefix(RESULT_PREFIX)
                    }
                }
            }
            val exitCode = process.waitFor()
            if (exitCode != 0 || payload.isNullOrBlank()) {
                val result = VpsProvisionResult(false, "transport_failed")
                journal(request, result)
                return@withContext result
            }
            val root = JSONObject(payload)
            val result = VpsProvisionResult(
                ok = root.optBoolean("ok", false),
                error = root.optString("error"),
                data = root.optJSONObject("data") ?: JSONObject(),
            )
            journal(request, result)
            result
        } catch (_: Exception) {
            VpsProvisionResult(false, "transport_failed").also { journal(request, it) }
        } finally {
            requestFile.delete()
        }
    }

    private fun journal(request: VpsProvisionRequest, result: VpsProvisionResult) {
        VpsJournal(context).append(
            request.host,
            VpsJournalEntry(
                atMs = System.currentTimeMillis(),
                action = request.action,
                ok = result.ok,
                stage = result.data.optString("stage"),
                error = result.error,
            ),
        )
    }

    companion object {
        private const val RESULT_PREFIX = "PROVISION_RESULT|"
        private const val PROGRESS_PREFIX = "PROVISION_PROGRESS|"

        fun errorText(code: String): String = when (code) {
            "invalid_request" -> "Проверьте публичный IPv4, SSH-порт и данные доступа."
            "ssh_unreachable" -> "Нет связи с SSH-сервером. Проверьте адрес, порт и интернет."
            "ssh_auth" -> "Сервер не принял пароль root или SSH-ключ."
            "ssh_handshake" -> "Не удалось согласовать защищённое SSH-соединение."
            "host_key_changed" -> "SSH-ключ VPS изменился. Подключение заблокировано."
            "unsupported_os" -> "Нужен чистый VPS с Ubuntu 24.04 amd64."
            "not_root" -> "Для установки нужен доступ root."
            "tun_missing" -> "На VPS недоступно устройство TUN."
            "low_disk" -> "На VPS недостаточно свободного места."
            "port_busy" -> "Один из портов Shadow Link уже занят. На VPS ничего не изменено."
            "foreign_installation" -> "Найдена чужая установка WDTT. Мастер не будет её перезаписывать."
            "cancelled" -> "Действие остановлено. Установка на VPS могла продолжиться."
            "transport_failed" -> "Модуль управления VPS не ответил."
            "snapshot_password_invalid" -> "Неверный пароль снимка или файл повреждён."
            "snapshot_read_failed" -> "Не удалось прочитать выбранный снимок."
            "snapshot_write_failed", "snapshot_encrypt_failed" -> "Не удалось создать защищённый снимок."
            "migration_destination_not_clean" -> "На новом VPS уже есть установка. Нужен чистый Ubuntu 24.04."
            "migration_verify_failed" -> "Новый VPS установлен, но итоговая проверка не завершилась. Исходный VPS оставлен без изменений."
            "duckdns_update_failed" -> "Перенос выполнен, но DuckDNS не подтвердил смену адреса."
            "guest_vk_unavailable" -> "VK сервера недоступен. Проверьте вход в VK на VPS."
            "guest_broker_unavailable" -> "Сервис VK недоступен по HTTPS. Проверьте сертификат и порт 8443 на VPS."
            "guest_catalog_unavailable" -> "Комната каталога недоступна. Обновите список и выберите другую."
            "guest_source_invalid" -> "Проверьте источник доступа и комнаты пользователя."
            "guest_limit" -> "На сервере достигнут лимит пользователей."
            "guest_inactive" -> "Доступ пользователя отключён или истёк."
            "guest_traffic_limit" -> "Сначала увеличьте лимит трафика или сбросьте счётчики."
            "guest_missing" -> "Пользователь больше не найден на сервере."
            "guest_conflict" -> "Это приглашение уже существует с другими настройками."
            "guest_quota_unconfirmed" -> "Сервер не подтвердил новые ограничения пользователя."
            "guest_device_limit" -> "Сначала отвяжите лишние устройства."
            "guest_device_missing" -> "Устройство больше не привязано."
            "guest_device_unconfirmed" -> "Сервер не подтвердил отвязку устройства."
            "guest_update_required" -> "Обновите сервер для безопасного управления пользователями."
            "guest_mutation_unconfirmed" -> "Сервер не подтвердил изменение пользователя. Повторите операцию."
            else -> "Не удалось завершить действие: $code"
        }
    }
}
