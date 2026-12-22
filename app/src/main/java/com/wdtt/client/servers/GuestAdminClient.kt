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
)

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
                    revoked = item.optBoolean("revoked"),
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

    suspend fun create(
        server: ManagedServer,
        id: String,
        name: String,
        maxDevices: Int,
        expiresAt: Long,
        hashes: List<String>,
        trafficLimitBytes: Long,
        downloadMbps: Double,
        uploadMbps: Double,
    ): Result<ConnectionProfile> = call(server, VpsGuestRequest(
        operation = "create",
        id = id,
        label = name,
        maxDevices = maxDevices,
        expiresAt = expiresAt,
        hashes = hashes,
        trafficLimitBytes = trafficLimitBytes,
        downloadMbps = downloadMbps,
        uploadMbps = uploadMbps,
    )).mapCatching(::profile)

    suspend fun export(server: ManagedServer, guest: ManagedGuest): Result<ConnectionProfile> =
        call(server, VpsGuestRequest("export", id = guest.id)).mapCatching(::profile)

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

    suspend fun resetTraffic(server: ManagedServer, guest: ManagedGuest): Result<Unit> =
        mutation(server, guest, "reset") { id -> call(server, VpsGuestRequest("reset", id = guest.id, mutationId = id)) }

    suspend fun detach(server: ManagedServer, guest: ManagedGuest, deviceId: String): Result<Unit> =
        mutation(server, guest, "detach:$deviceId") { id -> call(server, VpsGuestRequest("detach", id = guest.id, deviceId = deviceId, mutationId = id)) }

    suspend fun revoke(server: ManagedServer, guest: ManagedGuest): Result<Unit> =
        call(server, VpsGuestRequest("revoke", id = guest.id)).map { Unit }

    suspend fun delete(server: ManagedServer, guest: ManagedGuest): Result<Unit> =
        mutation(server, guest, "delete") { id -> call(server, VpsGuestRequest("delete", id = guest.id, mutationId = id)) }

    private suspend fun mutation(
        server: ManagedServer,
        guest: ManagedGuest,
        operation: String,
        block: suspend (String) -> Result<JSONObject>,
    ): Result<Unit> {
        val key = "${server.id}:${guest.id}:$operation"
        val mutationId = mutations.getString(key, null) ?: UUID.randomUUID().toString().also {
            mutations.edit().putString(key, it).commit()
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

    private fun profile(data: JSONObject): ConnectionProfile {
        val id = data.optString("invitationID")
        val token = data.optString("statsToken")
        require(id.isNotBlank() && token.isNotBlank()) { "Сервер не вернул приглашение" }
        val hashes = buildList {
            val array = data.optJSONArray("hashes")
            if (array != null) for (index in 0 until array.length()) array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(",")
        val vkSource = VKHashSource.fromStored(data.optString("vkSource"))
        if (vkSource == VKHashSource.WORKSPACE) {
            require(hashes.isBlank()) { "WorkSpace приглашение не должно содержать VK-хеши" }
        }
        return ConnectionProfile(
            id = UUID.randomUUID().toString(),
            name = data.optString("name", "Гостевой доступ"),
            peer = data.optString("peer"),
            vkHashes = hashes,
            workersPerHash = data.optInt("workers", 30),
            listenPort = 9000,
            password = data.optString("password"),
            useGlobalHashes = hashes.isBlank() && vkSource != VKHashSource.PERSONAL,
            invitationId = id,
            guestStatsToken = token,
            vkHashSource = vkSource,
            personalVkHashes = hashes.takeIf { vkSource == VKHashSource.PERSONAL }.orEmpty(),
            workspaceCallLink = if (vkSource == VKHashSource.WORKSPACE) {
                WorkspaceCallLink.validated(data.optString("workspaceCallLink", data.optString("callLink")))
                    ?: throw IllegalArgumentException("Сервер вернул недействительную ссылку WorkSpace")
            } else data.optString("workspaceCallLink", data.optString("callLink")),
        )
    }
}

private fun JSONObject.optLongOrNull(name: String): Long? = if (has(name) && !isNull(name)) optLong(name) else null
private fun JSONObject.optDoubleOrNull(name: String): Double? = if (has(name) && !isNull(name)) optDouble(name) else null
