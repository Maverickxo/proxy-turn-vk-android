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
) {
    fun hashList(): List<String> = hashes.split(Regex("[,\\s\\n]+"))
        .map(String::trim).filter(String::isNotEmpty).distinct().take(4)

    fun toJson(): String = JSONObject().apply {
        put("endpoint", endpoint)
        put("enabled", enabled)
        put("hashes", JSONArray(hashList()))
        put("deviceID", deviceId)
        put("pendingRequest", pendingRequest)
        put("pendingOperation", pendingOperation)
        put("pendingEndpoint", pendingEndpoint)
    }.toString()

    companion object {
        fun fromJson(raw: String?): ServerVKSettings {
            if (raw.isNullOrBlank()) return ServerVKSettings()
            return runCatching {
                val value = JSONObject(raw)
                val hashes = buildList {
                    val array = value.optJSONArray("hashes") ?: JSONArray()
                    for (index in 0 until minOf(array.length(), 4)) {
                        array.optString(index).trim().takeIf(String::isNotEmpty)?.let(::add)
                    }
                }.distinct().joinToString(",")
                ServerVKSettings(
                    endpoint = value.optString("endpoint"),
                    enabled = value.optBoolean("enabled") && hashes.isNotBlank(),
                    hashes = hashes,
                    deviceId = value.optString("deviceID"),
                    pendingRequest = value.optString("pendingRequest"),
                    pendingOperation = value.optString("pendingOperation"),
                    pendingEndpoint = value.optString("pendingEndpoint"),
                )
            }.getOrDefault(ServerVKSettings())
        }
    }
}

data class ServerVKConnection(
    val url: String,
    val password: String,
    val deviceId: String,
    val hashes: List<String>,
) {
    fun coreJson(): String = JSONObject().apply {
        put("url", url)
        put("password", password)
        put("deviceID", deviceId)
        put("hashes", JSONArray(hashes))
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
)

class ServerVKFailure(val code: String) : IllegalStateException(messageFor(code)) {
    companion object {
        private fun messageFor(code: String): String = when (code) {
            "server_vk_session_expired" -> "Сессия VK сервера устарела. Администратору нужно обновить вход VK на сервере."
            "unauthorized" -> "Сервер не разрешил доступ. Проверьте срок действия, лимит устройств и привязку этого телефона."
            "rate_limited" -> "Слишком частые запросы. Подождите и повторите действие."
            "creation_unconfirmed" -> "Результат создания не подтверждён. Старые хеши сохранены; проверьте предыдущую операцию."
            "personal_vk_required" -> "Администратор выбрал личный VK. Войдите в свой VK-аккаунт."
            "invalid_source", "source_changed" -> "Источник VK изменён администратором. Повторите подключение."
            "invalid_endpoint" -> "Укажите HTTPS-адрес, заканчивающийся на /v1/vk."
            "invalid_hash", "hash_not_owned" -> "Этот VK-хеш не принадлежит данному устройству."
            "request_conflict" -> "Код запроса уже использован для другой операции. Начните новую попытку вручную."
            "busy", "cancelled" -> "Сервер ещё обрабатывает запрос. Повторите проверку предыдущей операции."
            else -> "VK сервера недоступен. Старые хеши сохранены."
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

    suspend fun request(
        connection: ServerVKConnection,
        operation: String,
        requestId: String = UUID.randomUUID().toString().lowercase(),
        hash: String? = null,
    ): ServerVKReply = withContext(Dispatchers.IO) {
        val url = endpoint(connection.url) ?: throw ServerVKFailure("invalid_endpoint")
        require(runCatching { UUID.fromString(connection.deviceId) }.isSuccess) { "Неверный идентификатор устройства" }
        require(runCatching { UUID.fromString(requestId) }.isSuccess) { "Неверный идентификатор запроса" }
        val body = JSONObject().apply {
            put("password", connection.password)
            put("deviceID", connection.deviceId.lowercase())
            put("requestID", requestId.lowercase())
            put("operation", operation)
            hash?.let { put("hash", it) }
        }.toString().toByteArray(Charsets.UTF_8)
        val connectionUrl = (url.openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 45_000
            readTimeout = 45_000
            requestMethod = "POST"
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            // Broker authentication is profile-password/device based. Never
            // let a process-wide CookieHandler attach the user's VK session.
            setRequestProperty("Cookie", "")
            setFixedLengthStreamingMode(body.size)
        }
        try {
            connectionUrl.outputStream.use { it.write(body) }
            val status = connectionUrl.responseCode
            if (status in 300..399) throw ServerVKFailure("unavailable")
            val stream = if (status in 200..299) connectionUrl.inputStream else connectionUrl.errorStream
            val data = stream?.use(::readBounded) ?: ByteArray(0)
            val reply = parseReply(String(data, Charsets.UTF_8))
            if (!reply.ok || status != 200) throw ServerVKFailure(reply.code.ifBlank { "unavailable" })
            reply
        } catch (failure: ServerVKFailure) {
            throw failure
        } catch (_: Exception) {
            throw ServerVKFailure("unavailable")
        } finally {
            connectionUrl.disconnect()
        }
    }

    suspend fun seed(connection: ServerVKConnection, hash: String): ServerVKTurn {
        require(hashPattern.matches(hash)) { "Неверный VK-хеш" }
        return request(connection, operation = "turn", hash = hash).turn
            ?: throw ServerVKFailure("invalid_reply")
    }

    internal fun parseReply(raw: String): ServerVKReply {
        val value = runCatching { JSONObject(raw) }.getOrElse { throw ServerVKFailure("invalid_reply") }
        val hashes = buildList {
            val array = value.optJSONArray("hashes") ?: JSONArray()
            require(array.length() <= 4) { "too many hashes" }
            for (index in 0 until array.length()) add(array.getString(index).trim())
        }
        if (hashes.size != hashes.distinct().size || hashes.any { !hashPattern.matches(it) }) {
            throw ServerVKFailure("invalid_reply")
        }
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
            hashes,
            turn,
        )
    }

    private fun readBounded(stream: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > 65_536) throw ServerVKFailure("invalid_reply")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
