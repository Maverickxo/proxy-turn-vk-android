package com.wdtt.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

data class ServerVKSettings(
    val endpoint: String = "",
    val enabled: Boolean = false,
    val hashes: String = "",
    val deviceId: String = "",
    val pendingRequest: String = "",
    val pendingOperation: String = "",
    val pendingEndpoint: String = "",
    val pendingHash: String = "",
    val catalogHashes: String = "",
    val assignmentId: String = "",
    val managedSource: String = "",
    /** Last server contract observed while resolving this profile. */
    val clientProtocol: Int = 0,
    val bootstrapVersion: Int = 0,
    val lastSyncAt: Long = 0L,
    /** Last successfully verified broker snapshot. Non-secret metadata only. */
    val lastVerifiedAt: Long = 0L,
    val managedConfigRevision: Long = 0L,
    /** Explicit broker denial is sticky until a later successful sync. */
    val deniedCode: String = "",
    val deniedMessage: String = "",
    val deniedAt: Long = 0L,
    /** Broker-advertised room-pool capability; 0 means an older/unknown broker. */
    val roomPoolLimit: Int = 0,
    /** Inactive ready-made links, local to this profile. Never use as a personal fallback. */
    val providedHashes: String = "",
) {
    fun hashList(): List<String> = hashes.split(Regex("[,\\s\\n]+"))
        .map { stripVkUrlStatic(it) }.map(String::trim).filter(String::isNotEmpty).distinct()

    fun catalogHashList(): List<String> = catalogHashes.split(Regex("[,\\s\\n]+"))
        .map { stripVkUrlStatic(it) }.map(String::trim).filter(String::isNotEmpty).distinct()

    fun effectiveRoomPoolLimit(): Int = VkRoomPool.effectiveLimit(roomPoolLimit)

    fun toJson(): String = JSONObject().apply {
        put("endpoint", endpoint)
        put("enabled", enabled)
        put("hashes", JSONArray(hashList()))
        put("deviceID", deviceId)
        put("pendingRequest", pendingRequest)
        put("pendingOperation", pendingOperation)
        put("pendingEndpoint", pendingEndpoint)
        put("pendingHash", pendingHash)
        put("catalogHashes", JSONArray(catalogHashList()))
        put("assignmentID", assignmentId)
        put("managedSource", managedSource)
        if (managedSource == VKHashSource.PROVIDED.storedValue && providedHashes.isNotEmpty()) {
            put("providedHashes", providedHashes)
        }
        put("clientProtocol", clientProtocol)
        put("bootstrapVersion", bootstrapVersion)
        put("lastSyncAt", lastSyncAt)
        put("lastVerifiedAt", lastVerifiedAt)
        put("managedConfigRevision", managedConfigRevision)
        put("deniedCode", deniedCode)
        put("deniedMessage", deniedMessage)
        put("deniedAt", deniedAt)
        if (roomPoolLimit > 0) put("roomPoolLimit", roomPoolLimit)
    }.toString()

    companion object {
        fun fromJson(raw: String?): ServerVKSettings {
            if (raw.isNullOrBlank()) return ServerVKSettings()
            return runCatching {
                val value = JSONObject(raw)
                val hashes = VkRoomPool.parseJson(value.optJSONArray("hashes")).joinToString(",")
                val catalogHashes = VkRoomPool.parseJson(value.optJSONArray("catalogHashes")).joinToString(",")
                val roomPoolLimit = value.optInt("roomPoolLimit", 0)
                    .takeIf { it in 1..VkRoomPool.MAX } ?: 0
                ServerVKSettings(
                    endpoint = value.optString("endpoint"),
                    enabled = value.optBoolean("enabled") && hashes.isNotBlank(),
                    hashes = hashes,
                    deviceId = value.optString("deviceID"),
                    pendingRequest = value.optString("pendingRequest"),
                    pendingOperation = value.optString("pendingOperation"),
                    pendingEndpoint = value.optString("pendingEndpoint"),
                    pendingHash = value.optString("pendingHash"),
                    catalogHashes = catalogHashes,
                    assignmentId = value.optString("assignmentID"),
                    managedSource = value.optString("managedSource"),
                    providedHashes = validatedProvidedHashes(value.optString("providedHashes")),
                    clientProtocol = value.optInt("clientProtocol"),
                    bootstrapVersion = value.optInt("bootstrapVersion"),
                    lastSyncAt = value.optLong("lastSyncAt"),
                    lastVerifiedAt = value.optLong("lastVerifiedAt"),
                    managedConfigRevision = value.optLong("managedConfigRevision"),
                    deniedCode = value.optString("deniedCode"),
                    deniedMessage = value.optString("deniedMessage"),
                    deniedAt = value.optLong("deniedAt"),
                    roomPoolLimit = roomPoolLimit,
                )
            }.getOrDefault(ServerVKSettings())
        }
    }
}

data class ServerVKConnection(
    val peer: String,
    val url: String,
    val password: String,
    val deviceId: String,
    val hashes: List<String>,
    val cachedTurns: Map<String, ServerVKTurn> = emptyMap(),
) {
    fun coreJson(): String = JSONObject().apply {
        require(ServerVKClient.managedEndpoint(url, peer) != null) { "Адрес управления не соответствует серверу VPN." }
        put("url", url)
        put("password", password)
        put("deviceID", deviceId)
        put("hashes", JSONArray(hashes))
        if (cachedTurns.isNotEmpty()) {
            put("cachedTurns", JSONObject().also { cache ->
                cachedTurns.forEach { (hash, turn) ->
                    cache.put(hash, JSONObject().apply {
                        put("username", turn.username)
                        put("password", turn.password)
                        put("addresses", JSONArray(turn.addresses))
                    })
                }
            })
        }
    }.toString()
}

data class ServerVKTurn(
    val username: String,
    val password: String,
    val addresses: List<String>,
)

data class ServerVKReply(
    val ok: Boolean,
    val code: String,
    val source: VKHashSource,
    val hashes: List<String>,
    val turn: ServerVKTurn?,
    val catalogHashes: List<String> = emptyList(),
    val assignedHashes: List<String> = emptyList(),
    val assignmentId: String = "",
    val catalogUploadSupported: Boolean = false,
    val minimumReadySupported: Boolean = false,
    val stage: String = "",
    val completed: Int = 0,
    val retryable: Boolean = false,
    val bootstrapVersion: Int = 0,
    val clientProtocol: Int = 0,
    val requestState: String = "",
    val requestOperation: String = "",
    val enrollmentToken: String = "",
    val enrollmentExpiresAt: Long = 0L,
    val enrollmentPassword: String = "",
    val enrollmentPayload: String = "",
    val syncID: String = "",
    val syncRevision: Long = 0L,
    val syncPayload: String = "",
    val syncSchema: Int? = null,
    val syncSupportedSchema: Int? = null,
    val roomPoolLimit: Int? = null,
)

class ServerVKFailure(
    val code: String,
    val stage: String = "",
    val completed: Int = 0,
    val retryable: Boolean = false,
    val httpStatus: Int? = null,
) : IllegalStateException(messageFor(code, stage, completed, retryable)) {
    // The broker uses HTTP 409 for typed service errors too. An arbitrary
    // HTTP error or a retryable mutation is not permission to use a local pool.
    val temporaryManagementFailure: Boolean
        get() = (httpStatus == null || httpStatus == 200 || httpStatus == 409 || httpStatus in 502..504) &&
            when (code) {
                "unavailable", "server_timeout", "provider_timeout", "provider_unavailable", "storage_unavailable" -> true
                else -> false
            }

    companion object {
        private fun messageFor(code: String, stage: String, completed: Int, retryable: Boolean): String {
            val progress = if (completed > 0) " Подтверждено хешей: ${completed.coerceIn(0, VkRoomPool.MAX)}." else ""
            val continuation = if (retryable) " Повторите это же действие: сервер продолжит сохранённый запрос без создания дублей." else ""
            return when (code) {
            "server_vk_session_expired" -> if (stage == "create") {
                "VK не принял авторизацию сервера при создании комнаты. Администратору нужно проверить вход VK сервера.$progress$continuation"
            } else "Сессия VK сервера устарела. Администратору нужно обновить вход VK на сервере."
            "unauthorized" -> "Сервер не разрешил доступ. Проверьте срок действия и привязку этого телефона."
            "device_limit" -> "Достигнут лимит устройств. Администратор должен отвязать старое устройство или увеличить лимит."
            "enrollment_expired" -> "Одноразовый QR истёк. Создайте новый QR на первом устройстве."
            "enrollment_used" -> "Этот одноразовый QR уже использован другим устройством."
            "unsupported" -> "Сервер ещё не поддерживает добавление устройства. Обновите серверную часть."
            "device_bound" -> "Устройство не имеет доступа к этому подключению. Проверьте привязку у администратора."
            "access_expired" -> "Срок подписки истёк."
            "access_disabled" -> "Доступ приостановлен администратором."
            "inactive" -> "Доступ отключён, истёк срок или исчерпан лимит трафика."
            "traffic_limit" -> "Лимит трафика исчерпан."
            "rate_limited" -> "Слишком частые запросы. Подождите и повторите действие."
            "creation_unconfirmed" -> "Результат создания не подтверждён. Старые хеши сохранены; проверьте предыдущую операцию."
            "personal_vk_required" -> "Администратор выбрал личный VK. Войдите в свой VK-аккаунт."
            "invalid_source", "source_changed" -> "Источник VK изменён администратором. Повторите подключение."
            "invalid_endpoint" -> "Укажите HTTPS-адрес, заканчивающийся на /v1/vk."
            "invalid_hash", "hash_not_owned" -> "Этот VK-хеш не принадлежит данному устройству."
            "hash_not_current" -> "Хеш уже не входит в текущий серверный набор. Обновите состояние."
            "incomplete_pool" -> "Для точечной замены сначала нужен полный серверный набор."
            "invalid_request" -> "Сервер не поддерживает эту операцию или запрос устарел. Обновите серверную часть."
            "request_conflict" -> "Код запроса уже использован для другой операции. Начните новую попытку вручную."
            "busy", "creation_in_progress" -> "Сервер уже выполняет операцию. Повторите проверку позже."
            "cancelled" -> "Операция остановлена. Старый набор сохранён."
            "provider_timeout", "server_timeout" -> "VK не ответил вовремя. Это не подтверждает, что хеш нерабочий."
            "provider_rejected" -> "VK отклонил запрос. Старый набор сохранён."
            "provider_unavailable" -> "Не удалось получить TURN. Хеш не удалён и не помечен нерабочим автоматически."
            "storage_unavailable" -> "Сервер временно не может прочитать состояние VK."
            "pool_changed" -> "Набор уже изменился. Обновите состояние перед повторной операцией."
            "sync_conflict" -> "Профиль изменён на другом устройстве. Обновите данные и выберите нужную версию."
            "sync_key_required" -> "На этом устройстве нет ключа синхронизации. Добавьте его через QR с уже связанного устройства."
            "sync_upgrade_required" -> "Для синхронизации QR-входа обновите приложение. Сохранённые аккаунты и хеши не изменены."
            "invalid_reply" -> "Сервер вернул неполный или несовместимый ответ."
            else -> "VK сервера недоступен. Старые хеши сохранены."
            }
        }
    }
}

object ServerVKClient {
    private val hashPattern = Regex("^[A-Za-z0-9_-]{8,512}$")

    fun endpoint(raw: String): URL? = runCatching {
        val uri = URI(raw.trim())
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
        require(uri.userInfo == null && uri.query == null && uri.fragment == null && uri.path == "/v1/vk")
        uri.toURL()
    }.getOrNull()

    /** Compare host names, never their current DNS results or the VPN transport port. */
    fun managedEndpoint(raw: String, peer: String): URL? {
        val url = endpoint(raw) ?: return null
        val peerHost = PeerAddress.host(peer).removeSurrounding("[", "]").takeIf(String::isNotBlank) ?: return null
        return url.takeIf { it.host.removeSurrounding("[", "]").equals(peerHost, ignoreCase = true) && it.port == 8443 }
    }

    fun defaultEndpoint(peer: String): String? {
        val host = PeerAddress.host(peer).takeIf(String::isNotBlank) ?: return null
        return runCatching { URI("https", null, host, 8443, "/v1/vk", null, null).toString() }
            .getOrNull()?.takeIf { managedEndpoint(it, peer) != null }
    }

    suspend fun request(
        connection: ServerVKConnection,
        operation: String,
        requestId: String = UUID.randomUUID().toString().lowercase(),
        hash: String? = null,
        minimumReady: Boolean = false,
        stepwise: Boolean = false,
        enrollmentToken: String? = null,
        enrollmentPayload: String? = null,
        syncID: String? = null,
        syncRevision: Long? = null,
        syncPayload: String? = null,
        syncSchema: Int? = null,
    ): ServerVKReply = withContext(Dispatchers.IO) {
        val url = managedEndpoint(connection.url, connection.peer) ?: throw ServerVKFailure("invalid_endpoint")
        require(runCatching { UUID.fromString(connection.deviceId) }.isSuccess) { "Неверный идентификатор устройства" }
        require(runCatching { UUID.fromString(requestId) }.isSuccess) { "Неверный идентификатор запроса" }
        val body = JSONObject().apply {
            put("password", connection.password)
            put("deviceID", connection.deviceId.lowercase())
            put("requestID", requestId.lowercase())
            put("operation", operation)
            hash?.let { put("hash", it) }
            enrollmentToken?.let { put("enrollmentToken", it) }
            enrollmentPayload?.let {
                require(it.length <= 128 * 1024 && it.matches(Regex("^[A-Za-z0-9_-]+$"))) { "Неверный зашифрованный пакет VK" }
                put("enrollmentPayload", it)
            }
            syncID?.let {
                val normalized = runCatching { UUID.fromString(it).toString().lowercase() }.getOrNull()
                require(normalized == it) { "Неверный идентификатор синхронизации" }
                put("syncID", it)
            }
            syncRevision?.let {
                require(it >= 0L) { "Неверная ревизия синхронизации" }
                put("syncRevision", it)
            }
            syncPayload?.let {
                require(it.length <= 128 * 1024 && it.matches(Regex("^[A-Za-z0-9_-]+$"))) {
                    "Неверный зашифрованный снимок профиля"
                }
                put("syncPayload", it)
            }
            syncSchema?.let {
                require(it == 2) { "Неверная версия синхронизации" }
                put("syncSchema", it)
            }
            if (minimumReady) put("minimumReady", true)
            if (stepwise) put("stepwise", true)
        }.toString().toByteArray(Charsets.UTF_8)
        require(body.size <= 196_608) { "Запрос синхронизации слишком большой" }
        val connectionUrl = (url.openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = if (operation == "config" || operation == "archive") 10_000 else 45_000
            readTimeout = if (operation == "config" || operation == "archive") 10_000 else 60_000
            requestMethod = "POST"
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            // Optional headers are compatible with older strict broker JSON schemas.
            setRequestProperty("X-ShadowLink-Platform", "android")
            setRequestProperty("X-ShadowLink-App", "qWDTT")
            setRequestProperty("X-ShadowLink-Version", BuildConfig.VERSION_NAME)
            setRequestProperty("X-ShadowLink-Build", BuildConfig.VERSION_CODE.toString())
            // Capability lives in a header because legacy brokers reject
            // unknown JSON fields with DisallowUnknownFields.
            setRequestProperty("X-ShadowLink-Sync-Schema", "2")
            // Room-pool capability is also a header. Brokers that predate the
            // capability ignore it and continue returning the legacy four-room
            // set; no new JSON key is sent to their strict decoder.
            setRequestProperty("X-ShadowLink-Room-Pool", VkRoomPool.CAPABILITY_HEADER_VALUE)
            // Broker authentication is profile-password/device based. Never
            // let a process-wide CookieHandler attach the user's VK session.
            setRequestProperty("Cookie", "")
            setFixedLengthStreamingMode(body.size)
        }
        var receivedStatus: Int? = null
        try {
            connectionUrl.outputStream.use { it.write(body) }
            val status = connectionUrl.responseCode
            receivedStatus = status
            if (status in 300..399) throw ServerVKFailure("invalid_reply", httpStatus = status)
            val stream = if (status in 200..299) connectionUrl.inputStream else connectionUrl.errorStream
            val data = stream?.use(::readBounded) ?: ByteArray(0)
            checkedReply(status, String(data, Charsets.UTF_8))
        } catch (failure: ServerVKFailure) {
            throw failure
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            // A failed read of an HTTP denial is still a failed check.
            if (receivedStatus != null && receivedStatus != 200 && receivedStatus !in 502..504) {
                throw ServerVKFailure("invalid_reply", httpStatus = receivedStatus)
            }
            throw ServerVKFailure("unavailable", httpStatus = receivedStatus)
        } catch (_: Exception) {
            throw ServerVKFailure("invalid_reply", httpStatus = receivedStatus)
        } finally {
            connectionUrl.disconnect()
        }
    }

    suspend fun seed(connection: ServerVKConnection, hash: String): ServerVKTurn {
        require(hashPattern.matches(hash)) { "Неверный VK-хеш" }
        return request(connection, operation = "turn", hash = hash).turn
            ?: throw ServerVKFailure("invalid_reply")
    }

    internal fun checkedReply(status: Int, raw: String): ServerVKReply {
        if (raw.isEmpty() && status in 502..504) throw ServerVKFailure("unavailable", httpStatus = status)
        val reply = parseReply(raw)
        if (!reply.ok || status != 200) throw ServerVKFailure(
            code = reply.code.ifBlank { "invalid_reply" },
            stage = reply.stage,
            completed = reply.completed,
            retryable = reply.retryable,
            httpStatus = status,
        )
        return reply
    }

    internal fun parseReply(raw: String): ServerVKReply {
        val value = runCatching { JSONObject(raw) }.getOrElse { throw ServerVKFailure("invalid_reply") }
        if (value.opt("ok") !is Boolean) throw ServerVKFailure("invalid_reply")
        fun hashes(name: String): List<String> = try {
            VkRoomPool.parseJson(value.optJSONArray(name))
        } catch (_: IllegalArgumentException) {
            throw ServerVKFailure("invalid_reply")
        }
        val currentHashes = hashes("hashes")
        val catalogHashes = hashes("catalogHashes")
        val assignedHashes = hashes("assignedHashes")
        val syncID = value.optString("syncID")
        val syncRevision = value.optLong("syncRevision")
        val syncPayload = value.optString("syncPayload")
        val syncSchema = value.optInt("syncSchema").takeIf { value.has("syncSchema") }
        val syncSupportedSchema = value.optInt("syncSupportedSchema").takeIf { value.has("syncSupportedSchema") }
        if (syncRevision < 0L || (syncID.isNotBlank() &&
                runCatching { UUID.fromString(syncID).toString().lowercase() }.getOrNull() != syncID) ||
            (syncPayload.isNotBlank() && (syncPayload.length > 128 * 1024 ||
                !syncPayload.matches(Regex("^[A-Za-z0-9_-]+$")))) ||
            (syncSchema != null && syncSchema !in 1..2) ||
            (syncSupportedSchema != null && syncSupportedSchema !in 1..2)
        ) throw ServerVKFailure("invalid_reply")
        val turn = value.optJSONObject("turn")?.let { objectValue ->
            val addresses = buildList {
                val array = objectValue.optJSONArray("addresses") ?: JSONArray()
                require(array.length() in 1..64) { "invalid addresses" }
                for (index in 0 until array.length()) add(array.getString(index).trim())
            }
            val username = objectValue.optString("username")
            val password = objectValue.optString("password")
            if (username.isBlank() || password.isBlank() || addresses.any(String::isBlank)) {
                throw ServerVKFailure("invalid_reply")
            }
            ServerVKTurn(username, password, addresses)
        }
        return ServerVKReply(
            value.optBoolean("ok"),
            value.optString("code"),
            VKHashSource.fromStored(value.optString("vkSource")),
            currentHashes,
            turn,
            catalogHashes = catalogHashes,
            assignedHashes = assignedHashes,
            assignmentId = value.optString("assignmentID"),
            catalogUploadSupported = value.optBoolean("catalogUploadSupported"),
            minimumReadySupported = value.optBoolean("minimumReadySupported"),
            stage = value.optString("stage"),
            completed = value.optInt("completed").coerceIn(0, VkRoomPool.MAX),
            retryable = value.optBoolean("retryable"),
            bootstrapVersion = value.optInt("bootstrapVersion"),
            clientProtocol = value.optInt("clientProtocol"),
            requestState = value.optString("requestState"),
            requestOperation = value.optString("requestOperation"),
            enrollmentToken = value.optString("enrollmentToken"),
            enrollmentExpiresAt = value.optLong("enrollmentExpiresAt"),
            enrollmentPassword = value.optString("enrollmentPassword"),
            enrollmentPayload = value.optString("enrollmentPayload"),
            syncID = syncID,
            syncRevision = syncRevision,
            syncPayload = syncPayload,
            syncSchema = syncSchema,
            syncSupportedSchema = syncSupportedSchema,
            roomPoolLimit = value.optInt("roomPoolLimit").takeIf { it in 1..VkRoomPool.MAX },
        )
    }

    fun validSingleReplacement(old: List<String>, new: List<String>, target: String): Boolean {
        if (old.size !in 1..VkRoomPool.MAX || new.size != old.size || new.distinct().size != new.size) return false
        val index = old.indexOf(target)
        if (index < 0 || old.contains(new[index]) || new.any { !hashPattern.matches(it) }) return false
        return old.indices.all { it == index || old[it] == new[it] }
    }

    private fun readBounded(stream: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > 196_608) throw ServerVKFailure("invalid_reply")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
