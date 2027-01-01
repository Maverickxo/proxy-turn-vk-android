package com.wdtt.client

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * The single reconciliation path for a managed profile. A broker response is
 * authoritative; a local snapshot is only a bounded, last-known-good offline
 * fallback for transient transport failures. Explicit policy errors always
 * fail closed and are persisted so a later offline attempt cannot resurrect an
 * access that the administrator revoked.
 */
object ManagedVkPolicyResolver {
    /**
     * iOS source policy: Personal VK and WorkSpace are user-selectable local
     * sources even when the broker assigns another source. Server/catalog VK
     * sources remain administrator-assigned and cannot be enabled locally.
     */
    internal fun userSelectableSource(source: VKHashSource): Boolean = source in setOf(
        VKHashSource.PERSONAL,
        VKHashSource.WORKSPACE,
    )

    internal fun requiresManagedServerStep(source: VKHashSource): Boolean = source.requiresManagedServerStep()

    internal fun resolveRequestedSource(
        requested: VKHashSource,
        advertised: VKHashSource,
    ): VKHashSource = if (userSelectableSource(requested)) {
        requested
    } else {
        advertised.takeUnless { it == VKHashSource.UNSPECIFIED } ?: requested
    }

    private val explicitDenials = setOf(
        "unauthorized", "inactive", "device_limit", "device_bound", "access_expired",
        "access_disabled", "traffic_limit", "sync_conflict", "sync_upgrade_required",
        "invalid_reply", "invalid_source", "source_changed", "invalid_endpoint",
        "hash_not_owned", "hash_not_current", "incomplete_pool", "personal_vk_required",
    )

    private fun isExplicit(failure: ServerVKFailure): Boolean = failure.code in explicitDenials

    internal fun canUseOfflinePool(settings: ServerVKSettings, selected: VKHashSource, observed: VKHashSource?): Boolean =
        settings.deniedCode.isBlank() && (observed == null || observed == selected)

    internal fun withDenial(profile: ConnectionProfile, failure: ServerVKFailure): ConnectionProfile =
        if (!isExplicit(failure)) profile else profile.copy(serverVK = profile.serverVK.copy(
            deniedCode = failure.code,
            deniedMessage = failure.message ?: "Доступ запрещён",
            deniedAt = System.currentTimeMillis(),
        ))

    suspend fun refresh(
        context: Context,
        profilesStore: ProfilesStore,
        original: ConnectionProfile,
    ): ConnectionProfile {
        var profile = original
        var persisted = original
        suspend fun persist(next: ConnectionProfile) {
            if (next == persisted) return
            if (!profilesStore.saveIfUnchanged(persisted, next)) {
                throw java.io.IOException("Подключение изменилось. Повторите попытку.")
            }
            persisted = next
        }
        var invitationFailure: Throwable? = null

        // Personal VK and WorkSpace are local source choices. An old or
        // unreachable managed endpoint must not become a pre-connect gate for
        // either source; their own payload/link is validated by the caller.
        if (userSelectableSource(profile.vkHashSource)) return profile

        if (profile.invitationId.isNotBlank()) {
            runCatching {
                GuestProfileClient.merge(profile, GuestProfileClient.sync(context, profile),
                    subscription = profilesStore.belongsToSubscription(profile))
            }
                .onSuccess { profile = it }
                .onFailure {
                    if (it is CancellationException) throw it
                    if (it is ServerVKFailure && isExplicit(it)) {
                        persist(withDenial(profile, it))
                        throw it
                    }
                    invitationFailure = it
                    Log.w("GuestProfileClient", "Managed profile sync failed: ${it.javaClass.simpleName}")
                }
        }

        val endpoint = profile.serverVK.endpoint
        if (userSelectableSource(profile.vkHashSource) || ServerVKClient.managedEndpoint(endpoint, profile.peer) == null) {
            if (profile.invitationId.isNotBlank() && invitationFailure != null) {
                throw IllegalStateException("Не удалось обновить настройки подключения с сервера.", invitationFailure)
            }
            persist(profile)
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
        // A denied state is sticky for offline fallback, but an explicit user
        // retry must still be allowed to contact the broker and clear it after
        // a genuinely successful sync.
        val connection = ServerVKConnection(profile.peer, endpoint, profile.password, deviceId, current.hashList())
        val policyHint = profile.vkHashSource
        // Personal VK and WorkSpace are always user-selectable, as on iOS.
        // Server/catalog sources remain broker-assigned; a stale local edit
        // cannot grant access to those sources.
        val localSourceOverride = userSelectableSource(policyHint)
        var observedPolicy: VKHashSource? = null

        try {
            val config = ServerVKClient.request(connection, "config")
            val policy = resolveRequestedSource(policyHint, config.source)
            observedPolicy = policy
            val managedSourceMarker = if (localSourceOverride) {
                // Preserve the administrator assignment while a local
                // Personal/WorkSpace source is active. This allows returning
                // to VK Server only when it was actually assigned.
                profile.serverVK.managedSource.ifBlank { config.source.storedValue }
            } else {
                policy.storedValue
            }
            // A missing advertisement is an old broker and therefore stays on
            // the four-room lane. Only an explicit 10 response unlocks the
            // larger local pool.
            val poolLimit = VkRoomPool.effectiveLimit(config.roomPoolLimit ?: 0)
            val syncedCurrent = current.copy(
                endpoint = endpoint,
                clientProtocol = config.clientProtocol,
                bootstrapVersion = config.bootstrapVersion,
                roomPoolLimit = poolLimit,
                lastSyncAt = System.currentTimeMillis(),
                deniedCode = "",
                deniedMessage = "",
                deniedAt = 0L,
            )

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
                        persist(profile.copy(vkHashSource = policy, serverVK = pending))
                        ServerVKClient.request(
                            ServerVKConnection(profile.peer, endpoint, profile.password, deviceId, pending.hashList()),
                            "create", requestId,
                        ).hashes
                    }
                    check(VkRoomPool.isReady(hashes, poolLimit)) {
                        "VK сервера вернул недопустимый набор хешей"
                    }
                    val turns = hashes.associateWith { hash ->
                        ServerVKClient.seed(ServerVKConnection(profile.peer, endpoint, profile.password, deviceId, hashes), hash)
                    }
                    val verifiedAt = System.currentTimeMillis()
                    ManagedVkSnapshotStore.save(
                        context, profile.id,
                        ManagedVkSnapshot(endpoint, policy, hashes, emptyList(), config.assignmentId,
                            profile.managedConfigRevision.toLong(), verifiedAt, turns, poolLimit),
                    )
                    profile.copy(
                        vkHashes = "",
                        useGlobalHashes = false,
                        vkHashSource = policy,
                        serverVK = syncedCurrent.copy(
                            enabled = true,
                            hashes = hashes.joinToString(","),
                            deviceId = deviceId,
                            pendingRequest = "",
                            pendingOperation = "",
                            pendingEndpoint = "",
                            pendingHash = "",
                            assignmentId = config.assignmentId,
                            managedSource = managedSourceMarker,
                            lastVerifiedAt = verifiedAt,
                            roomPoolLimit = poolLimit,
                        ),
                    )
                }
                VKHashSource.PERSONAL -> {
                    val hashes = VkRoomPool.parse(profile.personalVkHashes)
                    if (!VkRoomPool.isValid(hashes, VkRoomPool.MAX, allowEmpty = true)) {
                        throw ServerVKFailure("personal_vk_required")
                    }
                    val verifiedAt = System.currentTimeMillis()
                    ManagedVkSnapshotStore.save(
                        context, profile.id,
                        ManagedVkSnapshot(endpoint, policy, hashes, emptyList(),
                            config.assignmentId, profile.managedConfigRevision.toLong(), verifiedAt, emptyMap(), poolLimit),
                    )
                    profile.copy(
                        vkHashes = hashes.joinToString(","),
                        useGlobalHashes = false,
                        vkHashSource = policy,
                        serverVK = syncedCurrent.copy(enabled = false, managedSource = managedSourceMarker,
                            lastVerifiedAt = verifiedAt),
                    )
                }
                VKHashSource.CATALOG -> {
                    val assigned = config.catalogHashes
                    check(assigned.isNotEmpty() && assigned.size <= poolLimit) {
                        "Администратор ещё не назначил хеши из базы этому устройству"
                    }
                    val verifiedAt = System.currentTimeMillis()
                    ManagedVkSnapshotStore.save(
                        context, profile.id,
                        ManagedVkSnapshot(endpoint, policy, assigned, assigned, config.assignmentId,
                            profile.managedConfigRevision.toLong(), verifiedAt, emptyMap(), poolLimit),
                    )
                    profile.copy(
                        vkHashes = assigned.joinToString(","),
                        useGlobalHashes = false,
                        vkAuthorizationMode = VKAuthorizationMode.AUTHORIZED,
                        vkHashSource = policy,
                        serverVK = syncedCurrent.copy(enabled = false, catalogHashes = assigned.joinToString(","),
                            assignmentId = config.assignmentId, managedSource = managedSourceMarker,
                            lastVerifiedAt = verifiedAt),
                    )
                }
                VKHashSource.WORKSPACE -> {
                    // Store a pending assignment. Tunnel validation requires a room before launch.
                    profile.copy(
                        vkHashes = "",
                        useGlobalHashes = false,
                        vkHashSource = policy,
                        serverVK = syncedCurrent.copy(enabled = false, managedSource = managedSourceMarker),
                    )
                }
                VKHashSource.PROVIDED -> profile.copy(vkHashSource = policy, serverVK = syncedCurrent.copy(
                    enabled = false, managedSource = managedSourceMarker,
                ))
                VKHashSource.UNSPECIFIED -> profile.copy(serverVK = syncedCurrent)
            }
            persist(resolved)
            return resolved
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ServerVKFailure) {
            if (isExplicit(failure)) {
                persist(withDenial(profile.copy(serverVK = current), failure))
                throw failure
            }
            if (failure.temporaryManagementFailure) {
                if (!canUseOfflinePool(current, profile.vkHashSource, observedPolicy)) throw failure
                // Server/catalog payloads already present on the profile are a
                // valid VK bootstrap. Continue with them and let the tunnel
                // reach the managed endpoint through VK instead of failing
                // before the transport exists.
                if (profile.vkHashSource == VKHashSource.SERVER || profile.vkHashSource == VKHashSource.CATALOG) {
                    val payload = profile.effectiveVkHashes("")
                    if (VkRoomPool.isValid(VkRoomPool.parse(payload), current.effectiveRoomPoolLimit(), allowEmpty = false)) {
                        return profile
                    }
                }
                val snapshot = ManagedVkSnapshotStore.recent(context, profile.id)
                val policy = profile.vkHashSource
                if (snapshot != null && snapshot.matches(current, endpoint, policy)) {
                    val fallback = profile.copy(
                        vkHashes = if (policy == VKHashSource.SERVER) "" else snapshot.hashes.joinToString(","),
                        useGlobalHashes = false,
                        serverVK = current.copy(
                            endpoint = endpoint,
                            enabled = policy == VKHashSource.SERVER,
                            hashes = if (policy == VKHashSource.SERVER) snapshot.hashes.joinToString(",") else current.hashes,
                            catalogHashes = if (policy == VKHashSource.CATALOG) snapshot.hashes.joinToString(",") else current.catalogHashes,
                            roomPoolLimit = snapshot.roomPoolLimit,
                            managedSource = if (localSourceOverride) current.managedSource else policy.storedValue,
                            lastVerifiedAt = snapshot.verifiedAt,
                        ),
                    )
                    persist(fallback)
                    return fallback
                }
            }
            throw failure
        } catch (failure: IllegalStateException) {
            val converted = ServerVKFailure("invalid_reply")
            val denied = profile.copy(serverVK = current.copy(
                endpoint = endpoint,
                deniedCode = converted.code,
                deniedMessage = converted.message ?: "Сервер вернул неполный ответ",
                deniedAt = System.currentTimeMillis(),
            ))
            persist(denied)
            throw converted
        } catch (failure: Exception) {
            // ServerVKClient normalises transport failures to ServerVKFailure.
            // Unknown exceptions are not assumed transient and therefore must
            // never activate a stale snapshot.
            throw failure
        }
    }
}
