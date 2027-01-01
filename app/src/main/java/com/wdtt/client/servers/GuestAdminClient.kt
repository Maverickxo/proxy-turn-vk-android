package com.wdtt.client

import android.content.Context
import org.json.JSONObject
import java.util.UUID

data class ManagedGuest(
    val id: String,
    val name: String,
    val maxDevices: Int,
    val devicesBound: Int,
    val expiresAt: Long,
    val active: Boolean,
    val online: Boolean,
    val pending: Boolean,
    val personalVk: Boolean,
    val revoked: Boolean,
    val downloadMbps: Double?,
    val uploadMbps: Double?,
    val mutationsSupported: Boolean,
    val deleteSupported: Boolean,
    val devices: List<ManagedGuestDevice>,
    val uploadBytes: Long?,
    val downloadBytes: Long?,
    val trafficLimitBytes: Long?,
    val paused: Boolean = false,
    val disconnectSupported: Boolean = false,
    val source: VKHashSource = VKHashSource.UNSPECIFIED,
) {
    val editable get() = !revoked && !pending && trafficLimitBytes != null &&
        downloadMbps != null && uploadMbps != null
    val canDetach get() = !revoked && !pending && mutationsSupported
    val quotaReached get() = trafficLimitBytes != null && trafficLimitBytes > 0 &&
        uploadBytes != null && downloadBytes != null && uploadBytes >= trafficLimitBytes - downloadBytes

    fun expired(now: Long = System.currentTimeMillis() / 1000L) = expiresAt > 0 && expiresAt <= now

    fun canConnect(now: Long = System.currentTimeMillis() / 1000L) =
        active && !pending && !revoked && !paused && !expired(now) && !quotaReached

    fun allows(action: GuestAction, now: Long = System.currentTimeMillis() / 1000L): Boolean = when (action) {
        GuestAction.DISCONNECT -> canConnect(now) && disconnectSupported
        GuestAction.PAUSE -> canConnect(now) && editable
        GuestAction.RESUME -> !active && editable && !expired(now) && !quotaReached
        GuestAction.RESET -> canDetach && uploadBytes != null && downloadBytes != null
        GuestAction.REVOKE -> !revoked && (pending || canConnect(now))
        GuestAction.DELETE -> deleteSupported
    }

    fun statusTitle(now: Long = System.currentTimeMillis() / 1000L): String = when {
        revoked -> "Доступ отозван"
        pending -> "Ожидает подтверждения"
        paused -> "Приостановлен"
        quotaReached -> "Лимит исчерпан"
        expired(now) -> "Срок истёк"
        !active -> "Отключён"
        online -> "Онлайн"
        else -> "Активен"
    }
}

enum class GuestAction(val operation: String, val requiresReceipt: Boolean = false) {
    DISCONNECT("disconnect", true), PAUSE("pause"), RESUME("resume"),
    RESET("reset", true), REVOKE("revoke"), DELETE("delete", true);

    fun confirmed(data: JSONObject): Boolean = when (this) {
        DISCONNECT -> data.opt("disconnected") == true && data.opt("updated") == true
        PAUSE, RESUME -> data.opt("updated") == true && data.opt("paused") == (this == PAUSE)
        RESET -> data.opt("updated") == true
        REVOKE -> data.opt("revoked") == true
        DELETE -> data.opt("deleted") == true
    }
}

data class ManagedGuestDevice(val id: String, val ip: String)

class GuestAdminClient(context: Context) {
    private val appContext = context.applicationContext
    private val runner = VpsProvisionRunner(context)
    private val mutations = appContext.getSharedPreferences("shadow_link_guest_mutations", Context.MODE_PRIVATE)

    suspend fun list(server: ManagedServer): Result<List<ManagedGuest>> = call(server, VpsGuestRequest("list")).mapCatching { data ->
        val users = data.optJSONArray("users") ?: error("Сервер не вернул список пользователей")
        buildList {
            for (index in 0 until users.length()) {
                val item = users.optJSONObject(index) ?: continue
                val devicesJson = item.optJSONArray("devices")
                val devices = buildList {
                    if (devicesJson != null) for (deviceIndex in 0 until devicesJson.length()) {
                        val device = devicesJson.optJSONObject(deviceIndex) ?: continue
                        add(ManagedGuestDevice(device.optString("id"), device.optString("ip")))
                    }
                }
                add(ManagedGuest(
                    id = item.optString("id"),
                    name = item.optString("name"),
                    maxDevices = item.optInt("max_devices"),
                    devicesBound = item.optInt("devices_bound"),
                    expiresAt = item.optLong("expires_at"),
                    active = item.optBoolean("active"),
                    online = item.optBoolean("online"),
                    pending = item.optBoolean("pending"),
                    personalVk = item.optBoolean("personal_vk"),
                    source = VKHashSource.fromStored(item.optString("vkSource")),
                    revoked = item.optBoolean("revoked"),
                    paused = item.opt("paused") == true,
                    disconnectSupported = item.opt("disconnect_supported") == true,
                    downloadMbps = item.optDoubleOrNull("download_mbps"),
                    uploadMbps = item.optDoubleOrNull("upload_mbps"),
                    mutationsSupported = item.optBoolean("mutations_supported"),
                    deleteSupported = item.optBoolean("delete_supported"),
                    devices = devices,
                    uploadBytes = item.optLongOrNull("upload_bytes"),
                    downloadBytes = item.optLongOrNull("download_bytes"),
                    trafficLimitBytes = item.optLongOrNull("traffic_limit_bytes"),
                ))
            }
        }
    }

    internal suspend fun catalog(server: ManagedServer, offset: Int): Result<GuestCatalogPage> =
        call(server, VpsGuestRequest("catalog", catalogOffset = offset)).mapCatching { data ->
            GuestCatalogPage(VkRoomPool.parseJson(data.getJSONArray("hashes"), max = 50), data.getBoolean("more"))
        }

    suspend fun create(
        server: ManagedServer,
        id: String,
        name: String,
        maxDevices: Int,
        expiresAt: Long,
        hashes: List<String>,
        source: VKHashSource,
        workspaceCallLink: String,
        trafficLimitBytes: Long,
        downloadMbps: Double,
        uploadMbps: Double,
    ): Result<GuestInvitation> = call(server, VpsGuestRequest(
        operation = "create",
        id = id,
        label = name,
        maxDevices = maxDevices,
        expiresAt = expiresAt,
        hashes = hashes,
        vkSource = source,
        workspaceCallLink = workspaceCallLink,
        trafficLimitBytes = trafficLimitBytes,
        downloadMbps = downloadMbps,
        uploadMbps = uploadMbps,
    )).mapCatching { data ->
        GuestInvitation.fromReply(data, server.vpnHost.ifBlank { server.ip }, id).also {
            check(it.source == source) { "Сервер вернул другой источник. Проверьте пользователя на VPS." }
        }
    }

    suspend fun export(server: ManagedServer, guest: ManagedGuest): Result<GuestInvitation> =
        call(server, VpsGuestRequest("export", id = guest.id)).mapCatching {
            GuestInvitation.fromReply(it, server.vpnHost.ifBlank { server.ip }, guest.id)
        }

    suspend fun settings(
        server: ManagedServer,
        guest: ManagedGuest,
        trafficLimitBytes: Long,
        resumeAccess: Boolean,
        maxDevices: Int,
        expiresAt: Long,
        downloadMbps: Double,
        uploadMbps: Double,
    ): Result<Unit> = call(server, VpsGuestRequest(
        operation = "settings",
        id = guest.id,
        maxDevices = maxDevices,
        expiresAt = expiresAt,
        trafficLimitBytes = trafficLimitBytes,
        resumeAccess = resumeAccess,
        downloadMbps = downloadMbps,
        uploadMbps = uploadMbps,
    )).map { Unit }

    suspend fun perform(server: ManagedServer, guest: ManagedGuest, action: GuestAction): Result<Unit> {
        if (!guest.allows(action)) return Result.failure(IllegalStateException("Действие недоступно. Обновите список пользователей."))
        suspend fun send(id: String) = call(server, VpsGuestRequest(action.operation, id = guest.id, mutationId = id))
            .mapCatching { data ->
                check(action.confirmed(data)) { "Сервер не подтвердил действие. Обновите список пользователей." }
                data
            }
        return if (action.requiresReceipt) mutation(server, guest, action.operation) { send(it) }
        else send("").map { Unit }
    }

    suspend fun detach(server: ManagedServer, guest: ManagedGuest, deviceId: String): Result<Unit> =
        mutation(server, guest, "detach:$deviceId") { id -> call(server, VpsGuestRequest("detach", id = guest.id, deviceId = deviceId, mutationId = id)) }

    private suspend fun mutation(
        server: ManagedServer,
        guest: ManagedGuest,
        operation: String,
        block: suspend (String) -> Result<JSONObject>,
    ): Result<Unit> {
        val key = "${server.id}:${guest.id}:$operation"
        val mutationId = mutations.getString(key, null) ?: UUID.randomUUID().toString().also {
            if (!mutations.edit().putString(key, it).commit()) {
                return Result.failure(IllegalStateException("Не удалось сохранить номер операции. Повторите попытку."))
            }
        }
        val result = block(mutationId)
        if (result.isSuccess) mutations.edit().remove(key).apply()
        return result.map { Unit }
    }

    private suspend fun call(server: ManagedServer, guest: VpsGuestRequest): Result<JSONObject> {
        if ((!server.sshUseKey && server.sshPassword.isBlank()) || (server.sshUseKey && server.sshPrivateKey.isBlank())) {
            return Result.failure(IllegalStateException("Сначала сохраните SSH-доступ к VPS"))
        }
        val response = runner.run(VpsProvisionRequest(
            action = "guests",
            host = server.ip,
            endpoint = server.vpnHost.ifBlank { server.ip },
            port = server.sshPort.toIntOrNull() ?: 22,
            password = if (server.sshUseKey) "" else server.sshPassword,
            privateKey = if (server.sshUseKey) server.sshPrivateKey else "",
            passphrase = server.sshKeyPassphrase,
            fingerprint = server.sshFingerprint,
            name = server.name,
            guest = guest,
        ))
        return if (response.ok) Result.success(response.data)
        else Result.failure(IllegalStateException(VpsProvisionRunner.errorText(response.error)))
    }

}

private fun JSONObject.optLongOrNull(name: String): Long? = if (has(name) && !isNull(name)) optLong(name) else null
private fun JSONObject.optDoubleOrNull(name: String): Double? = if (has(name) && !isNull(name)) optDouble(name) else null
