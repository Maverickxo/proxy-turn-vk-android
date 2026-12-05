package com.wdtt.client

import android.content.Context
import android.util.Log
import java.util.UUID

/**
 * The single reconciliation path for a managed profile.
 *
 * Server policy chooses the source.  Android only caches the two independent
 * pools (server-owned and personal); it must never override the policy with a
 * second local switch.
 */
object ManagedVkPolicyResolver {
    suspend fun refresh(
        context: Context,
        profilesStore: ProfilesStore,
        original: ConnectionProfile,
    ): ConnectionProfile {
        var profile = original
        var invitationFailure: Throwable? = null

        if (profile.invitationId.isNotBlank()) {
            runCatching {
                GuestProfileClient.merge(profile, GuestProfileClient.sync(context, profile))
            }.onSuccess {
                profile = it
            }.onFailure {
                invitationFailure = it
                Log.w("GuestProfileClient", "Managed profile sync failed: ${it.javaClass.simpleName}")
            }
        }

        val endpoint = profile.serverVK.endpoint
        if (ServerVKClient.endpoint(endpoint) == null) {
            if (profile.invitationId.isNotBlank() && invitationFailure != null) {
                throw IllegalStateException("Не удалось обновить настройки подключения с сервера.", invitationFailure)
            }
            if (profile != original) profilesStore.saveProfile(profile)
            return profile
        }

        val deviceId = DeviceIdentity.stableUuid(context)
        val current = profile.serverVK.takeIf { it.deviceId == deviceId }
            ?: profile.serverVK.copy(
                enabled = false,
                hashes = "",
                deviceId = deviceId,
                pendingRequest = "",
                pendingOperation = "",
                pendingEndpoint = "",
                pendingHash = "",
            )
        val connection = ServerVKConnection(endpoint, profile.password, deviceId, current.hashList())
        val config = ServerVKClient.request(connection, "config")
        val syncedCurrent = current.copy(
            endpoint = endpoint,
            clientProtocol = config.clientProtocol,
            bootstrapVersion = config.bootstrapVersion,
            lastSyncAt = System.currentTimeMillis(),
        )
        val policy = config.source.let {
            if (it == VKHashSource.UNSPECIFIED) profile.vkHashSource else it
        }

        val resolved = when (policy) {
            VKHashSource.SERVER -> {
                val status = ServerVKClient.request(connection, "status")
                val hashes = status.hashes.ifEmpty {
                    val requestId = current.pendingRequest.ifBlank { UUID.randomUUID().toString().lowercase() }
                    val pending = syncedCurrent.copy(
                        endpoint = endpoint,
                        deviceId = deviceId,
                        pendingRequest = requestId,
                        pendingOperation = "create",
                        pendingEndpoint = endpoint,
                    )
                    profilesStore.saveProfile(profile.copy(vkHashSource = policy, serverVK = pending))
                    ServerVKClient.request(
                        ServerVKConnection(endpoint, profile.password, deviceId, pending.hashList()),
                        "create",
                        requestId,
                    ).hashes
                }
                check(hashes.size == 4) { "VK сервера не подготовил 4 хеша устройства" }
                profile.copy(
                    vkHashes = "",
                    useGlobalHashes = false,
                    vkHashSource = policy,
                    serverVK = syncedCurrent.copy(
                        endpoint = endpoint,
                        // Kept only for backwards-compatible serialization.  Usage
                        // is derived exclusively from vkHashSource.
                        enabled = true,
                        hashes = hashes.joinToString(","),
                        deviceId = deviceId,
                        pendingRequest = "",
                        pendingOperation = "",
                        pendingEndpoint = "",
                        pendingHash = "",
                        assignmentId = config.assignmentId,
                        managedSource = policy.storedValue,
                    ),
                )
            }
            VKHashSource.PERSONAL -> profile.copy(
                vkHashes = profile.personalVkHashes,
                useGlobalHashes = false,
                vkHashSource = policy,
                serverVK = syncedCurrent.copy(
                    endpoint = endpoint,
                    enabled = false,
                    pendingRequest = "",
                    pendingOperation = "",
                    pendingEndpoint = "",
                    pendingHash = "",
                    managedSource = policy.storedValue,
                ),
            )
            VKHashSource.CATALOG -> {
                val assigned = config.catalogHashes
                check(assigned.isNotEmpty()) { "Администратор ещё не назначил хеши из базы этому устройству" }
                profile.copy(
                    vkHashes = assigned.joinToString(","),
                    useGlobalHashes = false,
                    vkAuthorizationMode = VKAuthorizationMode.AUTHORIZED,
                    vkHashSource = policy,
                    serverVK = syncedCurrent.copy(
                        endpoint = endpoint,
                        enabled = false,
                        catalogHashes = assigned.joinToString(","),
                        assignmentId = config.assignmentId,
                        managedSource = policy.storedValue,
                        pendingRequest = "",
                        pendingOperation = "",
                        pendingEndpoint = "",
                        pendingHash = "",
                    ),
                )
            }
            VKHashSource.PROVIDED -> profile.copy(
                vkHashSource = policy,
                serverVK = syncedCurrent.copy(
                    endpoint = endpoint,
                    enabled = false,
                    pendingRequest = "",
                    pendingOperation = "",
                    pendingEndpoint = "",
                    pendingHash = "",
                    managedSource = policy.storedValue,
                ),
            )
            VKHashSource.UNSPECIFIED -> profile.copy(serverVK = syncedCurrent)
        }

        if (resolved != original) profilesStore.saveProfile(resolved)
        return resolved
    }
}
