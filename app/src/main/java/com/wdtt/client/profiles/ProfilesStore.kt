package com.wdtt.client

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

enum class VKAuthorizationMode(val storedValue: String) {
    AUTOMATIC("automatic"),
    /**
     * Kept only so old snapshots can still be decoded.  Anonymous user
     * authorization is no longer a valid Android tunnel mode; callers must
     * normalize it before starting a tunnel.
     */
    @Deprecated("Anonymous VK calls are no longer supported")
    ANONYMOUS("anonymous"),
    AUTHORIZED("authorized");

    companion object {
        fun fromStored(value: String?): VKAuthorizationMode = when (value?.trim()?.lowercase()) {
            "automatic" -> AUTOMATIC
            "authorized", "account" -> AUTHORIZED
            // Legacy profiles used null/anonymous as the default.  Keep the
            // automatic state in the model so the user can be prompted for
            // VK login, but never silently fall back to anonymous calls.
            "anonymous", null, "" -> AUTOMATIC
            else -> AUTOMATIC
        }
    }
}

/**
 * Where this profile gets its VK call hashes.  Keep this separate from
 * [VKAuthorizationMode]: the source selects the calls, while authorization
 * selects how the client joins them.
 */
enum class VKHashSource(val storedValue: String) {
    UNSPECIFIED(""),
    PROVIDED("provided"),
    SERVER("server"),
    CATALOG("catalog"),
    PERSONAL("personal"),
    /** VK WorkSpace call link; it is independent of server/personal room hashes. */
    WORKSPACE("workspace");

    companion object {
        fun fromStored(value: String?): VKHashSource = when (value?.trim()?.lowercase()) {
            "provided" -> PROVIDED
            "server" -> SERVER
            "catalog" -> CATALOG
            "personal" -> PERSONAL
            "workspace", "work_space", "vk_workspace" -> WORKSPACE
            else -> UNSPECIFIED
        }
    }
}

data class ConnectionProfile(
    val id: String,
    val name: String,
    val peer: String,
    val vkHashes: String,
    val workersPerHash: Int,
    val listenPort: Int,
    val password: String,
    val trafficMb: Double = 0.0,
    val groupId: String = "",
    val useGlobalHashes: Boolean = vkHashes.isBlank(),
    /** Ключ диагностики сервера (dk= из ссылки бота), пусто — нет. */
    val diagKey: String = "",
    /** Optional server ports supplied by a managed Shadow Link subscription. */
    val serverWgPort: Int = 0,
    val serverRawPort: Int = 0,
    val serverDirectPort: Int = 0,
    /** Managed guest invitation metadata. The token is stored encrypted. */
    val invitationId: String = "",
    val guestStatsToken: String = "",
    val managedSubId: String = "",
    val managedConfigRevision: Int = 0,
    /** VK hash source is independent; this only selects how the call is joined. */
    val vkAuthorizationMode: VKAuthorizationMode = VKAuthorizationMode.AUTOMATIC,
    /** Managed server choice: legacy ready hashes, device-owned server pool, or personal VK. */
    val vkHashSource: VKHashSource = VKHashSource.UNSPECIFIED,
    /** Personal hashes survive switching temporarily back to server-provided hashes. */
    val personalVkHashes: String = "",
    /** Device-bound broker settings. Never exported or copied to another profile. */
    val serverVK: ServerVKSettings = ServerVKSettings(),
    /** VK WorkSpace call link, persisted and exported with the explicit source. */
    val workspaceCallLink: String = "",
    /** Existing enrollments keep their local key. Fresh subscription records use an isolated key. */
    val isolatedSubscriptionSync: Boolean = false,
    // Preserve restrictions when the original subscription identifiers are removed.
    val technicalSettingsLocked: Boolean = false,
) {
    fun canEditTechnicalSettings(ownsVps: Boolean = false): Boolean {
        if (technicalSettingsLocked || isolatedSubscriptionSync) return false
        return ownsVps || (invitationId.isBlank() && guestStatsToken.isBlank() && managedSubId.isBlank())
    }
}

data class ProfileGroup(
    val id: String,
    val name: String
)

data class ProfileSubscription(
    val id: String,
    val name: String,
    val url: String,
    val description: String = "",
    val groupId: String = "",
    val trafficLimitMb: Double = 0.0,
    val remoteTrafficUsedMb: Double = 0.0,
    val remoteUpdatedAt: String = "",
    val lastSyncAt: Long = 0L,
    val lastSyncError: String = ""
)

class ProfilesStore(context: Context) {
    private val appContext = context.applicationContext
    private val settings = SettingsStore(appContext)

    companion object {
        private val Context.dataStore by preferencesDataStore("profiles")
        private const val IDS_KEY = "profiles_ids"
        private fun idsKey() = stringPreferencesKey(IDS_KEY)

        private fun nameKey(id: String) = stringPreferencesKey("profile_name_$id")
        private fun peerKey(id: String) = stringPreferencesKey("profile_peer_$id")
        private fun hashesKey(id: String) = stringPreferencesKey("profile_hashes_$id")
        private fun workersKey(id: String) = intPreferencesKey("profile_workers_$id")
        private fun portKey(id: String) = intPreferencesKey("profile_port_$id")
        private fun passKey(id: String) = stringPreferencesKey("profile_pass_enc_$id")
        private fun useGlobalHashesKey(id: String) = booleanPreferencesKey("profile_use_global_hashes_$id")
        private fun trafficKey(id: String) = androidx.datastore.preferences.core.doublePreferencesKey("profile_traffic_$id")
        private fun groupIdKey(id: String) = stringPreferencesKey("profile_group_id_$id")
        private fun diagKeyKey(id: String) = stringPreferencesKey("profile_diag_key_enc_$id")
        private fun serverWgPortKey(id: String) = intPreferencesKey("profile_server_wg_port_$id")
        private fun serverRawPortKey(id: String) = intPreferencesKey("profile_server_raw_port_$id")
        private fun serverDirectPortKey(id: String) = intPreferencesKey("profile_server_direct_port_$id")
        private fun invitationIdKey(id: String) = stringPreferencesKey("profile_invitation_id_$id")
        private fun guestStatsTokenKey(id: String) = stringPreferencesKey("profile_guest_stats_token_enc_$id")
        private fun managedSubIdKey(id: String) = stringPreferencesKey("profile_managed_sub_id_$id")
        private fun managedConfigRevisionKey(id: String) = intPreferencesKey("profile_managed_config_revision_$id")
        private fun vkAuthorizationModeKey(id: String) = stringPreferencesKey("profile_vk_authorization_mode_$id")
        private fun vkHashSourceKey(id: String) = stringPreferencesKey("profile_vk_hash_source_$id")
        private fun personalVkHashesKey(id: String) = stringPreferencesKey("profile_personal_vk_hashes_$id")
        private fun serverVKKey(id: String) = stringPreferencesKey("profile_server_vk_$id")
        private fun workspaceCallLinkKey(id: String) = stringPreferencesKey("profile_workspace_call_link_$id")
        private fun technicalLockKey(id: String) = booleanPreferencesKey("profile_technical_lock_$id")
        private fun isolatedSyncKey(id: String) = booleanPreferencesKey("profile_isolated_subscription_sync_$id")

        /** Patch the latest stored values, including profiles with unreadable old secrets. */
        internal fun refreshOwnerProfile(
            prefs: MutablePreferences,
            remote: ConnectionProfile,
            previousServerHashes: List<String>,
            encrypt: (String) -> String,
        ): Boolean {
            val id = remote.id
            if (prefs[nameKey(id)] == null) return false
            val source = VKHashSource.fromStored(prefs[vkHashSourceKey(id)])
            val hashes = prefs[hashesKey(id)].orEmpty()
            val global = prefs[useGlobalHashesKey(id)] ?: hashes.isBlank()
            // Legacy personal and catalogue profiles can still use vkHashes as their only copy.
            val followsOwner = when (source) {
                VKHashSource.PROVIDED -> true
                VKHashSource.UNSPECIFIED -> !ServerVKSettings.fromJson(prefs[serverVKKey(id)]).enabled &&
                    (hashes.isBlank() || hashes.split(',').map(String::trim) == previousServerHashes)
                else -> false
            }
            if (!global && followsOwner) prefs[hashesKey(id)] = remote.vkHashes
            // The wizard reports the default port even for manually configured endpoints.
            val port = PeerAddress.port(prefs[peerKey(id)].orEmpty())
            prefs[peerKey(id)] = if (port != null && port in 1..65535 && PeerAddress.port(remote.peer) == 56000)
                PeerAddress.withPort(remote.peer, port) else remote.peer
            prefs[passKey(id)] = encrypt(remote.password)
            val previous = ServerVKSettings.fromJson(prefs[serverVKKey(id)])
            val current = previous.boundToPeer(remote.peer)
            if (previous != current) {
                prefs[serverVKKey(id)] = current.toJson()
                if (previous.endpoint != current.endpoint) {
                    if (source == VKHashSource.UNSPECIFIED && previous.enabled)
                        prefs[vkHashSourceKey(id)] = VKHashSource.SERVER.storedValue
                    if (source == VKHashSource.CATALOG || source == VKHashSource.SERVER) prefs[hashesKey(id)] = ""
                }
            }
            return true
        }

        private const val GROUPS_IDS_KEY = "groups_ids"
        private fun groupsIdsKey() = stringPreferencesKey(GROUPS_IDS_KEY)
        private fun groupNameKey(id: String) = stringPreferencesKey("group_name_$id")

        private const val SUBSCRIPTIONS_IDS_KEY = "subscriptions_ids"
        private fun subscriptionsIdsKey() = stringPreferencesKey(SUBSCRIPTIONS_IDS_KEY)
        private fun subNameKey(id: String) = stringPreferencesKey("sub_name_$id")
        private fun subUrlKey(id: String) = stringPreferencesKey("sub_url_$id")
        private fun subDescKey(id: String) = stringPreferencesKey("sub_desc_$id")
        private fun subGroupIdKey(id: String) = stringPreferencesKey("sub_group_id_$id")
        private fun subTrafficLimitKey(id: String) = androidx.datastore.preferences.core.doublePreferencesKey("sub_traffic_limit_$id")
        private fun subRemoteTrafficKey(id: String) = androidx.datastore.preferences.core.doublePreferencesKey("sub_remote_traffic_$id")
        private fun subRemoteUpdatedKey(id: String) = stringPreferencesKey("sub_remote_updated_$id")
        private fun subLastSyncKey(id: String) = androidx.datastore.preferences.core.longPreferencesKey("sub_last_sync_$id")
        private fun subLastErrorKey(id: String) = stringPreferencesKey("sub_last_error_$id")

        private fun isSubscriptionGroup(prefs: Preferences, groupId: String): Boolean {
            return groupId.isNotBlank() && prefs[subscriptionsIdsKey()].orEmpty().split(',').any {
                it.isNotBlank() && prefs[subGroupIdKey(it)] == groupId
            }
        }

        private fun removeProfilePrefs(prefs: MutablePreferences, id: String) {
            val ids = (prefs[idsKey()] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            ids.remove(id)
            prefs[idsKey()] = ids.joinToString(",")
            prefs.remove(nameKey(id)); prefs.remove(peerKey(id)); prefs.remove(hashesKey(id))
            prefs.remove(workersKey(id)); prefs.remove(portKey(id)); prefs.remove(passKey(id))
            prefs.remove(useGlobalHashesKey(id)); prefs.remove(trafficKey(id)); prefs.remove(groupIdKey(id))
            prefs.remove(diagKeyKey(id)); prefs.remove(serverWgPortKey(id)); prefs.remove(serverRawPortKey(id))
            prefs.remove(serverDirectPortKey(id)); prefs.remove(invitationIdKey(id)); prefs.remove(guestStatsTokenKey(id))
            prefs.remove(managedSubIdKey(id)); prefs.remove(managedConfigRevisionKey(id))
            prefs.remove(vkAuthorizationModeKey(id)); prefs.remove(vkHashSourceKey(id))
            prefs.remove(personalVkHashesKey(id)); prefs.remove(serverVKKey(id)); prefs.remove(workspaceCallLinkKey(id))
            prefs.remove(technicalLockKey(id))
            prefs.remove(isolatedSyncKey(id))
        }

        internal fun removeStandaloneProfile(prefs: MutablePreferences, id: String): Boolean {
            if (isSubscriptionGroup(prefs, prefs[groupIdKey(id)].orEmpty())) return false
            removeProfilePrefs(prefs, id)
            return true
        }

        private fun writeSubscriptionPrefs(prefs: MutablePreferences, sub: ProfileSubscription) {
            val idsRaw = prefs[subscriptionsIdsKey()] ?: ""
            val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            if (!ids.contains(sub.id)) ids.add(sub.id)
            prefs[subscriptionsIdsKey()] = ids.joinToString(",")
            prefs[subNameKey(sub.id)] = sub.name
            prefs[subUrlKey(sub.id)] = sub.url
            prefs[subDescKey(sub.id)] = sub.description
            prefs[subGroupIdKey(sub.id)] = sub.groupId
            prefs[subTrafficLimitKey(sub.id)] = sub.trafficLimitMb
            prefs[subRemoteTrafficKey(sub.id)] = sub.remoteTrafficUsedMb
            prefs[subRemoteUpdatedKey(sub.id)] = sub.remoteUpdatedAt
            prefs[subLastSyncKey(sub.id)] = sub.lastSyncAt
            prefs[subLastErrorKey(sub.id)] = sub.lastSyncError
        }

        // Check the whole set before deleting anything. A blank busy ID means
        // VPN is starting and its profile is not yet known.
        internal fun removeSubscriptionPrefs(
            prefs: MutablePreferences, id: String, busyProfileId: String?,
            beforeRemove: (String) -> Unit = {},
        ): Boolean {
            if (id.isBlank() || id !in prefs[subscriptionsIdsKey()].orEmpty().split(',')) return true
            val group = prefs[subGroupIdKey(id)].orEmpty()
            if (group.isNotBlank()) {
                val members = prefs[idsKey()].orEmpty().split(',').filter {
                    it.isNotBlank() && prefs[groupIdKey(it)] == group
                }
                if (busyProfileId != null && members.isNotEmpty() &&
                    (busyProfileId.isBlank() || busyProfileId in members)) return false
                members.forEach { profileId ->
                    beforeRemove(profileId)
                    removeProfilePrefs(prefs, profileId)
                }
                prefs[groupsIdsKey()] = prefs[groupsIdsKey()].orEmpty().split(',')
                    .filterNot { it == group }.joinToString(",")
                prefs.remove(groupNameKey(group))
            }
            val idsRaw = prefs[subscriptionsIdsKey()] ?: ""
            val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            ids.remove(id)
            prefs[subscriptionsIdsKey()] = ids.joinToString(",")
            prefs.remove(subNameKey(id))
            prefs.remove(subUrlKey(id))
            prefs.remove(subDescKey(id))
            prefs.remove(subGroupIdKey(id))
            prefs.remove(subTrafficLimitKey(id))
            prefs.remove(subRemoteTrafficKey(id))
            prefs.remove(subRemoteUpdatedKey(id))
            prefs.remove(subLastSyncKey(id))
            prefs.remove(subLastErrorKey(id))
            return true
        }

        internal fun matchesSubscriptionRequest(prefs: Preferences, request: ProfileSubscription): Boolean {
            val id = request.id
            return prefs[subUrlKey(id)] == request.url &&
                prefs[subGroupIdKey(id)].orEmpty() == request.groupId &&
                (prefs[subLastSyncKey(id)] ?: 0L) == request.lastSyncAt
        }

        internal fun recordSubscriptionFailure(prefs: MutablePreferences, request: ProfileSubscription, message: String) {
            val id = request.id
            // A delayed error must not restore a deleted subscription or mask a newer success.
            if (!matchesSubscriptionRequest(prefs, request)) return
            prefs[subLastErrorKey(id)] = message
        }
    }

    private val dataStore = appContext.dataStore
    private val secureStore = SecureStringStore(appContext)
    /** Subscription replacement is one logical operation.  Serialising it
     * prevents a manual refresh and the background refresh from interleaving
     * deletes/creates and losing the current profile. */
    private val subscriptionMutationMutex = Mutex()

    val profiles: Flow<List<ConnectionProfile>> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val idsRaw = prefs[idsKey()] ?: ""
            if (idsRaw.isBlank()) return@map emptyList()
            // Use identical defaults for legacy profiles in the UI and service.
            val ids = idsRaw.split(',').map(String::trim).filter(String::isNotEmpty)
            ids.mapNotNull { readProfile(prefs, it) }
        }

    val groups: Flow<List<ProfileGroup>> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val idsRaw = prefs[groupsIdsKey()] ?: ""
            if (idsRaw.isBlank()) return@map emptyList()
            val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val list = mutableListOf<ProfileGroup>()
            for (id in ids) {
                val name = prefs[groupNameKey(id)] ?: ""
                list.add(ProfileGroup(id, name))
            }
            list
        }

    val subscriptions: Flow<List<ProfileSubscription>> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val idsRaw = prefs[subscriptionsIdsKey()] ?: ""
            if (idsRaw.isBlank()) return@map emptyList()
            val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            ids.mapNotNull { id ->
                val name = prefs[subNameKey(id)] ?: return@mapNotNull null
                val url = prefs[subUrlKey(id)] ?: ""
                ProfileSubscription(
                    id = id,
                    name = name,
                    url = url,
                    description = prefs[subDescKey(id)] ?: "",
                    groupId = prefs[subGroupIdKey(id)] ?: "",
                    trafficLimitMb = prefs[subTrafficLimitKey(id)] ?: 0.0,
                    remoteTrafficUsedMb = prefs[subRemoteTrafficKey(id)] ?: 0.0,
                    remoteUpdatedAt = prefs[subRemoteUpdatedKey(id)] ?: "",
                    lastSyncAt = prefs[subLastSyncKey(id)] ?: 0L,
                    lastSyncError = prefs[subLastErrorKey(id)] ?: ""
                )
        }
    }

    private suspend fun saveSubscription(sub: ProfileSubscription) = withContext(Dispatchers.IO) {
        dataStore.edit { writeSubscriptionPrefs(it, sub) }
    }

    private fun busyProfileId(): String? =
        if (TunnelManager.running.value || TunnelManager.isConnecting.value || TunnelManager.isReconnecting.value)
            TunnelManager.activeProfileId.value
        else null

    suspend fun deleteSubscription(id: String): Boolean = withContext(Dispatchers.IO) {
        val removed = mutableListOf<ConnectionProfile>()
        val removedIds = mutableSetOf<String>()
        var deleted = false
        dataStore.edit { prefs ->
            deleted = removeSubscriptionPrefs(prefs, id, busyProfileId()) { profileId ->
                removedIds.add(profileId)
                readProfile(prefs, profileId)?.let(removed::add)
            }
        }
        if (deleted) cleanupRemovedProfiles(removed, removedIds)
        deleted
    }

    internal suspend fun belongsToSubscription(profile: ConnectionProfile): Boolean {
        if (profile.groupId.isBlank()) return false
        // Detached copies retain their isolated sync key, even in a local folder.
        return isSubscriptionGroup(dataStore.data.first(), profile.groupId)
    }

    suspend fun getSubscriptionOnce(id: String): ProfileSubscription? {
        val prefs = dataStore.data.first()
        val name = prefs[subNameKey(id)] ?: return null
        return ProfileSubscription(
            id = id,
            name = name,
            url = prefs[subUrlKey(id)] ?: "",
            description = prefs[subDescKey(id)] ?: "",
            groupId = prefs[subGroupIdKey(id)] ?: "",
            trafficLimitMb = prefs[subTrafficLimitKey(id)] ?: 0.0,
            remoteTrafficUsedMb = prefs[subRemoteTrafficKey(id)] ?: 0.0,
            remoteUpdatedAt = prefs[subRemoteUpdatedKey(id)] ?: "",
            lastSyncAt = prefs[subLastSyncKey(id)] ?: 0L,
            lastSyncError = prefs[subLastErrorKey(id)] ?: ""
        )
    }

    internal suspend fun addSubscription(
        url: String,
        approvedMove: SubscriptionAddressChange? = null,
    ): Result<SubscriptionAddition> = withContext(Dispatchers.IO) {
        try {
            Result.success(SubscriptionAdder.submit(
                url, approvedMove, saved = { subscriptions.first() },
                create = { saveRemoteSubscription(it, null).first },
                refresh = { saveRemoteSubscription(it.url, it, approvedMove = approvedMove).first },
            ))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal suspend fun refreshSubscription(
        id: String,
        keepLegacyCopies: Boolean = false,
        approvedMove: SubscriptionAddressChange? = null,
    ): Result<Int> = withContext(Dispatchers.IO) {
        val sub = getSubscriptionOnce(id) ?: return@withContext Result.failure(IllegalStateException("Подписка не найдена"))
        if (sub.url.isBlank()) return@withContext Result.failure(IllegalStateException("Адрес подписки пуст"))
        try {
            Result.success(saveRemoteSubscription(sub.url, sub, keepLegacyCopies, approvedMove).second)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun saveRemoteSubscription(
        url: String,
        existing: ProfileSubscription?,
        keepLegacyCopies: Boolean = false,
        approvedMove: SubscriptionAddressChange? = null,
    ): Pair<ProfileSubscription, Int> {
        try {
            val parsed = SubscriptionImport.fetch(url).getOrThrow()
            val name = parsed.subscriptionName?.trim()?.takeIf(String::isNotEmpty)
                ?: existing?.name ?: throw IllegalArgumentException("В подписке не указано название")
            val sub = existing ?: ProfileSubscription(UUID.randomUUID().toString(), name, url)
            val groupId = sub.groupId.ifBlank { UUID.randomUUID().toString() }
            val updated = sub.copy(
                name = name,
                description = parsed.description.ifBlank { sub.description },
                groupId = groupId,
                trafficLimitMb = parsed.trafficLimitMb,
                remoteTrafficUsedMb = parsed.trafficUsedMb,
                remoteUpdatedAt = parsed.updatedAt,
                lastSyncAt = System.currentTimeMillis(),
                lastSyncError = ""
            )
            subscriptionMutationMutex.withLock {
                importSubscriptionProfiles(groupId, name, parsed.profiles, keepLegacyCopies, approvedMove,
                    subscription = updated, request = existing)
            }
            return updated to parsed.profiles.size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (existing != null) dataStore.edit { prefs ->
                recordSubscriptionFailure(prefs, existing, e.message ?: SubscriptionImport.UNAVAILABLE)
            }
            throw e
        }
    }

    data class SubscriptionAutoRefreshResult(
        val refreshedOk: Int,
        val failed: Int,
        val skippedFresh: Int,
    )

    /**
     * Тихое автообновление: только «устаревшие» по интервалу, либо все при [SettingsStore.SUB_AUTO_REFRESH_EVERY_OPEN].
     * Не трогает свежие подписки. Вызывать когда туннель не запущен.
     */
    suspend fun autoRefreshSubscriptionsIfDue(intervalHours: Int): SubscriptionAutoRefreshResult =
        withContext(Dispatchers.IO) {
            if (intervalHours == SettingsStore.SUB_AUTO_REFRESH_NEVER) {
                return@withContext SubscriptionAutoRefreshResult(0, 0, 0)
            }
            val all = subscriptions.first()
            if (all.isEmpty()) return@withContext SubscriptionAutoRefreshResult(0, 0, 0)

            val now = System.currentTimeMillis()
            val due = if (intervalHours == SettingsStore.SUB_AUTO_REFRESH_EVERY_OPEN) {
                all
            } else {
                val minAgeMs = intervalHours.coerceAtLeast(1) * 60L * 60L * 1000L
                all.filter { now - it.lastSyncAt >= minAgeMs }
            }
            val skipped = all.size - due.size
            var ok = 0
            var fail = 0
            due.forEach { sub ->
                if (refreshSubscription(sub.id).isSuccess) ok++ else fail++
            }
            SubscriptionAutoRefreshResult(ok, fail, skipped)
        }

    suspend fun isSubscriptionGroup(groupId: String): Boolean {
        if (groupId.isBlank()) return false
        return subscriptions.first().any { it.groupId == groupId }
    }

    // Check and insert inside one DataStore transaction. A second intent or
    // double tap must see the first import even before the UI flow updates.
    internal suspend fun importLocalProfile(
        profile: ConnectionProfile,
        folder: String = "",
    ): LocalImport = withContext(Dispatchers.IO) {
        var existing: ConnectionProfile? = null
        dataStore.edit { prefs ->
            if (profile.invitationId.isNotBlank()) {
                val candidates = prefs[idsKey()].orEmpty().split(',').asSequence()
                    .filter { prefs[invitationIdKey(it)].equals(profile.invitationId, ignoreCase = true) }
                    .mapNotNull { readProfile(prefs, it) }
                    .filterNot { isSubscriptionGroup(prefs, it.groupId) }
                    .toList()
                existing = profile.existingInvitation(candidates)
                if (existing != null) return@edit
            }
            // Resolve folders only for genuinely new profiles. An invitation
            // batch must never clear a folder before checking its members.
            val name = folder.trim()
            val group = if (name.isEmpty()) profile.groupId else {
                val ids = prefs[groupsIdsKey()].orEmpty().split(',').filter(String::isNotBlank)
                ids.firstOrNull { prefs[groupNameKey(it)].equals(name, ignoreCase = true) }
                    ?: UUID.randomUUID().toString().also {
                        prefs[groupsIdsKey()] = (ids + it).joinToString(",")
                        prefs[groupNameKey(it)] = name
                    }
            }
            requireLocalIdentityChange(prefs[groupIdKey(profile.id)].orEmpty(), group) { isSubscriptionGroup(prefs, it) }
            writeProfilePrefs(prefs, profile.copy(groupId = group))
        }
        if (existing == null) VKLocalRoomArchive.record(appContext, profile)
        LocalImport(existing?.id ?: profile.id, existing != null)
    }

    /** Re-check the target after redeem, in the same edit that writes the new credentials. */
    internal suspend fun saveEnrollment(previous: ConnectionProfile?, incoming: ConnectionProfile): ConnectionProfile {
        var saved = incoming
        dataStore.edit { prefs ->
            val candidates = prefs[idsKey()].orEmpty().split(',').mapNotNull { id ->
                if (id.isBlank() || isSubscriptionGroup(prefs, prefs[groupIdKey(id)].orEmpty())) null
                else readProfile(prefs, id)
            }
            val current = DeviceEnrollmentClient.enrollmentTarget(candidates, incoming.invitationId, incoming.peer)
            if (current?.copy(trafficMb = previous?.trafficMb ?: 0.0) != previous ||
                (previous != null && previous.id != incoming.id)) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED)
            }
            saved = incoming.copy(trafficMb = current?.trafficMb ?: incoming.trafficMb)
            requireLocalIdentityWrite(prefs, saved)
            writeProfilePrefs(prefs, saved)
        }
        return saved
    }

    suspend fun saveProfile(profile: ConnectionProfile, fromSubscriptionSync: Boolean = false) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            if (!fromSubscriptionSync) requireLocalIdentityWrite(prefs, profile)
            writeProfilePrefs(prefs, profile)
        }
        VKLocalRoomArchive.record(appContext, profile)
    }

    /** Returns true only for the first insertion. Refreshing must not activate a profile. */
    internal suspend fun saveOwnerProfile(remote: ConnectionProfile, previousServerHashes: List<String>): Boolean =
        withContext(Dispatchers.IO) {
            var created = false
            dataStore.edit { prefs ->
                created = !refreshOwnerProfile(prefs, remote, previousServerHashes, secureStore::encrypt)
                if (created) writeProfilePrefs(prefs, remote)
            }
            VKLocalRoomArchive.record(appContext, remote)
            created
        }

    private fun writeProfilePrefs(prefs: MutablePreferences, value: ConnectionProfile) {
        val profile = value.boundToServer()
        val idsRaw = prefs[idsKey()] ?: ""
        val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (!ids.contains(profile.id)) ids.add(profile.id)
        prefs[idsKey()] = ids.joinToString(",")
        prefs[nameKey(profile.id)] = profile.name
        prefs[peerKey(profile.id)] = profile.peer
        prefs[hashesKey(profile.id)] = profile.vkHashes
        prefs[workersKey(profile.id)] = profile.workersPerHash
        prefs[portKey(profile.id)] = profile.listenPort
        prefs[passKey(profile.id)] = secureStore.encrypt(profile.password)
        prefs[trafficKey(profile.id)] = profile.trafficMb
        prefs[groupIdKey(profile.id)] = profile.groupId
        prefs[useGlobalHashesKey(profile.id)] = profile.useGlobalHashes
        if (profile.diagKey.isBlank()) prefs.remove(diagKeyKey(profile.id))
        else prefs[diagKeyKey(profile.id)] = secureStore.encrypt(profile.diagKey)
        prefs[serverWgPortKey(profile.id)] = profile.serverWgPort
        prefs[serverRawPortKey(profile.id)] = profile.serverRawPort
        prefs[serverDirectPortKey(profile.id)] = profile.serverDirectPort
        if (profile.invitationId.isBlank()) prefs.remove(invitationIdKey(profile.id))
        else prefs[invitationIdKey(profile.id)] = profile.invitationId
        if (profile.guestStatsToken.isBlank()) prefs.remove(guestStatsTokenKey(profile.id))
        else prefs[guestStatsTokenKey(profile.id)] = secureStore.encrypt(profile.guestStatsToken)
        if (profile.managedSubId.isBlank()) prefs.remove(managedSubIdKey(profile.id))
        else prefs[managedSubIdKey(profile.id)] = profile.managedSubId
        prefs[managedConfigRevisionKey(profile.id)] = profile.managedConfigRevision
        prefs[vkAuthorizationModeKey(profile.id)] = profile.vkAuthorizationMode.storedValue
        if (profile.vkHashSource == VKHashSource.UNSPECIFIED) prefs.remove(vkHashSourceKey(profile.id))
        else prefs[vkHashSourceKey(profile.id)] = profile.vkHashSource.storedValue
        if (profile.personalVkHashes.isBlank()) prefs.remove(personalVkHashesKey(profile.id))
        else prefs[personalVkHashesKey(profile.id)] = profile.personalVkHashes
        if (profile.serverVK == ServerVKSettings()) prefs.remove(serverVKKey(profile.id))
        else prefs[serverVKKey(profile.id)] = profile.serverVK.toJson()
        if (profile.workspaceCallLink.isBlank()) prefs.remove(workspaceCallLinkKey(profile.id))
        else prefs[workspaceCallLinkKey(profile.id)] = profile.workspaceCallLink
        if (profile.technicalSettingsLocked) prefs[technicalLockKey(profile.id)] = true
        if (profile.isolatedSubscriptionSync) prefs[isolatedSyncKey(profile.id)] = true
        else prefs.remove(isolatedSyncKey(profile.id))
    }

    /**
     * Creates a genuinely local, independent duplicate. Subscription ownership
     * metadata is deliberately removed: otherwise saveProfile rejects the new
     * id inside a read-only subscription folder and the UI appears to do
     * nothing. Access credentials remain so the duplicate can connect.
     */
    suspend fun duplicateProfile(source: ConnectionProfile): ConnectionProfile = withContext(Dispatchers.IO) {
        val existingNames = profiles.first().map { it.name.trim() }.toSet()
        val baseName = "${source.name.trim().ifBlank { "Подключение" }} — копия"
        var copyName = baseName
        var suffix = 2
        while (copyName in existingNames) {
            copyName = "$baseName $suffix"
            suffix++
        }
        val copy = source.copy(
            technicalSettingsLocked = !source.canEditTechnicalSettings(),
            id = UUID.randomUUID().toString(),
            name = copyName,
            trafficMb = 0.0,
            groupId = "",
            managedSubId = "",
            managedConfigRevision = 0,
            serverVK = ServerVKSettings(
                endpoint = source.serverVK.endpoint,
                managedSource = source.serverVK.managedSource,
                catalogHashes = source.serverVK.catalogHashes,
            ),
        )
        saveProfile(copy)
        copy
    }

    suspend fun saveGroup(group: ProfileGroup) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            val idsRaw = prefs[groupsIdsKey()] ?: ""
            val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            if (!ids.contains(group.id)) ids.add(group.id)
            prefs[groupsIdsKey()] = ids.joinToString(",")
            prefs[groupNameKey(group.id)] = group.name
        }
    }

    suspend fun deleteProfile(id: String, expected: ConnectionProfile? = null): Boolean = withContext(Dispatchers.IO) {
        var removed: ConnectionProfile? = null
        var deleted = false
        dataStore.edit { prefs ->
            val current = readProfile(prefs, id)
            if (expected != null && current?.copy(trafficMb = expected.trafficMb) != expected) return@edit
            deleted = removeStandaloneProfile(prefs, id)
            if (deleted) removed = current
        }
        if (deleted) cleanupRemovedProfiles(listOfNotNull(removed), setOf(id))
        deleted
    }

    private suspend fun cleanupRemovedProfiles(
        removed: List<ConnectionProfile>,
        removedIds: Set<String> = removed.mapTo(mutableSetOf()) { it.id },
    ) {
        if (removedIds.isEmpty()) return
        removed.forEach { profile ->
            if (ProfileSyncVault.sessionOwner(appContext) == ProfileSyncVault.account(profile)) {
                VkSelectedCredential.logout(appContext)
                ProfileSyncVault.setSessionOwner(appContext, null)
            }
            ProfileSyncVault.delete(appContext, profile)
        }
        settings.clearSelectionIfRemoved(removedIds)
    }

    suspend fun findGroupByName(name: String): ProfileGroup? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        return groups.first().find { it.name.equals(trimmed, ignoreCase = true) }
    }

    suspend fun deleteProfilesInGroup(groupId: String) = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext
        val toDelete = profiles.first().filter { it.groupId == groupId }
        if (toDelete.isEmpty()) return@withContext
        toDelete.forEach { deleteProfile(it.id) }
    }

    /** Существующая папка с тем же именем: профили в ней удаляются, затем импортируются новые. */
    suspend fun resolveGroupIdForImport(groupName: String, fromSubscription: Boolean = false): String = withContext(Dispatchers.IO) {
        val trimmed = groupName.trim()
        if (trimmed.isEmpty()) return@withContext ""
        val existing = findGroupByName(trimmed)
        if (existing != null) {
            if (!fromSubscription && isSubscriptionGroup(existing.id)) {
                throw IllegalArgumentException("Папка «$trimmed» — подписка, добавлять профили вручную нельзя")
            }
            deleteProfilesInGroup(existing.id)
            return@withContext existing.id
        }
        val newId = UUID.randomUUID().toString()
        saveGroup(ProfileGroup(newId, trimmed))
        newId
    }

    suspend fun importProfilesToGroup(groupName: String, profiles: List<ConnectionProfile>, fromSubscription: Boolean = false) = withContext(Dispatchers.IO) {
        require(profiles.isNotEmpty()) { "Нет подключений для импорта" }
        if (fromSubscription) {
            val groupId = findGroupByName(groupName)?.id ?: UUID.randomUUID().toString()
            importSubscriptionProfiles(groupId, groupName, profiles)
            return@withContext
        }
        importLocalGroup(groupName, profiles)
    }

    internal suspend fun importLocalGroup(groupName: String, profiles: List<ConnectionProfile>): Int {
        val hasInvitations = profiles.any { it.invitationId.isNotBlank() }
        val groupId = if (hasInvitations) "" else resolveGroupIdForImport(groupName)
        var added = 0
        for (profile in profiles) {
            val result = importLocalProfile(
                profile.copy(id = UUID.randomUUID().toString(), groupId = groupId),
                if (hasInvitations) groupName else "",
            )
            if (!result.alreadyAdded) added++
        }
        return added
    }

    /**
     * Synchronises profiles into the stable group owned by one subscription.
     * The display name may collide with another subscription and may change on
     * refresh; neither case changes identity or mixes profile records.
     */
    private suspend fun importSubscriptionProfiles(
        groupId: String,
        groupName: String,
        incomingProfiles: List<ConnectionProfile>,
        keepLegacyCopies: Boolean = false,
        approvedMove: SubscriptionAddressChange? = null,
        subscription: ProfileSubscription? = null,
        request: ProfileSubscription? = null,
    ) = withContext(Dispatchers.IO) {
        require(groupId.isNotBlank()) { "Не указан идентификатор подписки" }
        require(incomingProfiles.isNotEmpty()) { "В подписке нет профилей" }
        // Publish the group, every replacement and stale-record removals in a
        // single DataStore transaction.  A refresh must never expose a half
        // written feed (for example a new ids list with only some profile
        // fields), nor delete the old set before the replacement is durable.
        var replacements = emptyList<ConnectionProfile>()
        var staleProfiles = emptyList<ConnectionProfile>()
        dataStore.edit { prefs ->
            // The request may have finished after deletion, even in another store instance.
            check(request == null || matchesSubscriptionRequest(prefs, request)) {
                "Подписка удалена или уже обновлена"
            }
            if (subscription != null && request == null) {
                check(prefs[subscriptionsIdsKey()].orEmpty().split(',').none {
                    it.isNotBlank() && prefs[subUrlKey(it)]?.trim() == subscription.url
                }) { "Подписка уже добавлена. Откройте её в разделе «Подписки»." }
            }
            val previousProfiles = prefs[idsKey()].orEmpty().split(',')
                .filter { it.isNotBlank() && prefs[groupIdKey(it)] == groupId }
                .map { readProfile(prefs, it) ?: error("Не удалось прочитать подключение. Подписка не изменена.") }
            val copies = legacySubscriptionCopies(previousProfiles, incomingProfiles, keepLegacyCopies)
            replacements = subscriptionReplacements(groupId, previousProfiles, incomingProfiles, approvedMove)
            val retained = (copies + replacements).map { it.id }.toSet()
            staleProfiles = previousProfiles.filterNot { it.id in retained }
            copies.forEach { writeProfilePrefs(prefs, it) }
            val groupIds = (prefs[groupsIdsKey()] ?: "")
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            if (!groupIds.contains(groupId)) groupIds.add(groupId)
            prefs[groupsIdsKey()] = groupIds.joinToString(",")
            prefs[groupNameKey(groupId)] = groupName.trim()
            replacements.forEach { writeProfilePrefs(prefs, it) }
            staleProfiles.forEach { removeProfilePrefs(prefs, it.id) }
            subscription?.let { writeSubscriptionPrefs(prefs, it) }
        }
        replacements.forEach { VKLocalRoomArchive.record(appContext, it) }
        cleanupRemovedProfiles(staleProfiles)
    }

    suspend fun deleteGroup(id: String): Boolean = withContext(Dispatchers.IO) {
        val subscription = subscriptions.first().find { it.groupId == id && id.isNotBlank() }
        if (subscription != null) return@withContext deleteSubscription(subscription.id)
        deleteProfilesInGroup(id)
        dataStore.edit { prefs ->
            if (isSubscriptionGroup(prefs, id)) return@edit
            val idsRaw = prefs[groupsIdsKey()] ?: ""
            val ids = idsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            ids.remove(id)
            prefs[groupsIdsKey()] = ids.joinToString(",")
            prefs.remove(groupNameKey(id))
        }
        true
    }

    suspend fun createProfile(name: String, peer: String, vkHashes: String, workers: Int, listenPort: Int, password: String, groupId: String = ""): ConnectionProfile {
        val id = UUID.randomUUID().toString()
        val authMode = if (VkSelectedCredential.hasStored(appContext)) {
            VKAuthorizationMode.AUTHORIZED
        } else {
            VKAuthorizationMode.AUTOMATIC
        }
        val p = ConnectionProfile(
            id, name, peer, vkHashes, workers, listenPort, password, 0.0, groupId,
            vkAuthorizationMode = authMode,
        )
        saveProfile(p)
        return p
    }

    suspend fun getProfileOnce(id: String): ConnectionProfile? = readProfile(dataStore.data.first(), id)

    internal suspend fun recordAccessDenial(
        config: AccessHeartbeatConfig,
        denial: AccessHeartbeatClient.Denial,
        session: kotlinx.coroutines.Job,
    ) {
        dataStore.edit { prefs ->
            val current = readProfile(prefs, config.profileId)
            val updated = config.deniedSettings(current, denial, System.currentTimeMillis()) ?: return@edit
            if (session.isActive) prefs[serverVKKey(config.profileId)] = updated.toJson()
        }
    }

    private fun requireLocalIdentityWrite(prefs: Preferences, profile: ConnectionProfile) {
        val group = prefs[groupIdKey(profile.id)].orEmpty()
        if (group == profile.groupId && prefs[nameKey(profile.id)] == profile.name) return
        requireLocalIdentityChange(group, profile.groupId) { isSubscriptionGroup(prefs, it) }
    }

    // A rename or group change must never replay old credentials from a retained screen.
    internal suspend fun updateLocalIdentity(id: String, groupId: String, name: String? = null) {
        dataStore.edit { prefs ->
            val current = readProfile(prefs, id) ?: error("Подключение удалено")
            requireLocalIdentityChange(current.groupId, groupId) { isSubscriptionGroup(prefs, it) }
            if (current.technicalSettingsLocked) prefs[technicalLockKey(id)] = true
            if (name != null) prefs[nameKey(id)] = name
            prefs[groupIdKey(id)] = groupId
        }
    }

    /** Only for interactive editors. Managed refresh uses its own snapshot checks. */
    internal suspend fun saveTechnicalEdit(before: ConnectionProfile, after: ConnectionProfile) {
        check(settings.advancedMode.first()) { "Расширенный режим выключен" }
        val ownsVps = ServersStore(appContext).getServerOnce(before.id) != null
        check(before.canEditTechnicalSettings(ownsVps) && after.canEditTechnicalSettings(ownsVps)) {
            "Параметры подключения задаёт администратор"
        }
        check(saveIfUnchanged(before, after)) { "Подключение изменилось. Откройте его заново" }
    }

    /** A response may arrive after an edit, sync or deletion. Never recreate
     * the record or roll back the user's newer source, credentials or rooms. */
    internal suspend fun saveIfUnchanged(before: ConnectionProfile, after: ConnectionProfile): Boolean {
        require(before.id == after.id)
        var saved: ConnectionProfile? = null
        dataStore.edit { prefs ->
            val current = readProfile(prefs, before.id) ?: return@edit
            if (current.copy(trafficMb = before.trafficMb) != before) return@edit
            requireLocalIdentityWrite(prefs, after)
            saved = after.copy(trafficMb = current.trafficMb).also { writeProfilePrefs(prefs, it) }
        }
        saved?.let { VKLocalRoomArchive.record(appContext, it) }
        return saved != null
    }

    private fun readProfile(prefs: Preferences, id: String): ConnectionProfile? {
        val name = prefs[nameKey(id)] ?: return null
        val peer = prefs[peerKey(id)] ?: ""
        val hashes = prefs[hashesKey(id)] ?: ""
        val workers = prefs[workersKey(id)] ?: 9
        val port = prefs[portKey(id)] ?: 9000
        val enc = prefs[passKey(id)] ?: ""
        val pass = secureStore.decrypt(enc)
        if (enc.startsWith("v1:") && pass == null) return null
        val traffic = prefs[trafficKey(id)] ?: 0.0
        val groupId = prefs[groupIdKey(id)] ?: ""
        val useGlobal = prefs[useGlobalHashesKey(id)] ?: hashes.isBlank()
        val diagKey = secureStore.decrypt(prefs[diagKeyKey(id)] ?: "") ?: ""
        return ConnectionProfile(
            id, name, peer, hashes, workers, port, pass ?: "", traffic, groupId, useGlobal, diagKey,
            prefs[serverWgPortKey(id)] ?: 0,
            prefs[serverRawPortKey(id)] ?: 0,
            prefs[serverDirectPortKey(id)] ?: 0,
            prefs[invitationIdKey(id)] ?: "",
            secureStore.decrypt(prefs[guestStatsTokenKey(id)] ?: "") ?: "",
            prefs[managedSubIdKey(id)] ?: "",
            prefs[managedConfigRevisionKey(id)] ?: 0,
            VKAuthorizationMode.fromStored(prefs[vkAuthorizationModeKey(id)]),
            VKHashSource.fromStored(prefs[vkHashSourceKey(id)]),
            prefs[personalVkHashesKey(id)] ?: "",
            ServerVKSettings.fromJson(prefs[serverVKKey(id)]),
            prefs[workspaceCallLinkKey(id)] ?: "",
            prefs[isolatedSyncKey(id)] ?: false,
            prefs[technicalLockKey(id)] == true || isSubscriptionGroup(prefs, groupId),
        ).boundToServer()
    }

    /** Переносимый бэкап пользовательских подключений. Содержит секреты и должен храниться как пароль. */
    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        // Guest invitations are deliberately device-bound on iOS. Exporting
        // their password without the invitation token would turn them into an
        // ordinary shareable profile after restore, so omit them here too.
        val profileList = profiles.first().filter { it.invitationId.isBlank() }
        val groupList = groups.first()
        val subscriptionList = subscriptions.first()
        val portableSettings = settings.exportPortableSettings()
        val currentId = settings.currentProfileId.first().takeIf { id -> profileList.any { it.id == id } }.orEmpty()
        val globalHashes = settings.globalVkHashes.first().lineSequence().map(::stripVkUrlStatic).filter(String::isNotBlank).toList()
        val iosServers = JSONArray().apply { profileList.forEach { p ->
            put(JSONObject().apply {
                if (!p.canEditTechnicalSettings()) put("technicalSettingsLocked", true)
                put("serverName", p.name)
                put("peerAddress", p.peer)
                put("numConnections", p.workersPerHash)
                put("useCsqtt", true)
                put("csqttPassword", p.password)
                put("csqttGeneration", "2.5")
                if (p.serverRawPort > 0) put("rawPort", p.serverRawPort)
            })
        } }
        val iosSettings = JSONObject().apply {
            put("vkLink", globalHashes.joinToString("\n") { "https://vk.com/call/join/$it" })
            put("servers", iosServers)
            put("activeServer", profileList.firstOrNull { it.id == currentId }?.name ?: profileList.firstOrNull()?.name)
            put("useWrap", JSONObject.NULL); put("wrapKeyHex", JSONObject.NULL); put("useSrtp", JSONObject.NULL)
            put("useUDP", settings.turnTransport.first() == SettingsStore.TURN_TRANSPORT_UDP)
            put("useWrapA", JSONObject.NULL); put("wrapAPassword", JSONObject.NULL); put("turnServerOverride", settings.turnHosts.first().ifBlank { null })
            // Authorization is per profile. No VK session cookie is ever exported.
            put("vkAuth", profileList.firstOrNull { it.id == currentId }?.vkAuthorizationMode == VKAuthorizationMode.AUTHORIZED)
            put("shadowLiveStyle", settings.vpnCardStyle.first())
            put("shadowLivePalette", settings.vpnCardPalette.first())
            put("shadowLiveSyncPalette", settings.vpnCardSyncPalette.first())
            put("shadowLiveShowTimer", settings.vpnCardTimer.first())
            put("shadowLiveShowName", settings.vpnCardName.first())
            put("shadowLiveShowRoute", settings.vpnCardRoute.first())
            put("bypassRoutes", settings.bypassRoutes.first())
            put("russianSitesDirect", settings.russianSitesDirect.first())
        }
        val android = JSONObject().apply {
            put("version", 2)
            put("currentProfileId", currentId)
            put("settings", portableSettings)
            put("groups", JSONArray().apply { groupList.forEach { g -> put(JSONObject().put("id", g.id).put("name", g.name)) } })
            put("profiles", JSONArray().apply { profileList.forEach { p ->
                put(JSONObject().apply {
                    val exportedHashes = p.vkHashes.takeIf {
                        p.vkHashSource == VKHashSource.PROVIDED || p.vkHashSource == VKHashSource.UNSPECIFIED
                    }.orEmpty()
                    if (!p.canEditTechnicalSettings()) put("technicalSettingsLocked", true)
                    put("id", p.id); put("name", p.name); put("peer", p.peer); put("vkHashes", exportedHashes)
                    put("workers", p.workersPerHash); put("listenPort", p.listenPort); put("password", p.password)
                    put("trafficMb", p.trafficMb); put("groupId", p.groupId); put("useGlobalHashes", p.useGlobalHashes)
                    put("diagKey", p.diagKey); put("serverWgPort", p.serverWgPort); put("serverRawPort", p.serverRawPort)
                    put("serverDirectPort", p.serverDirectPort)
                    put("vkAuthorizationMode", p.vkAuthorizationMode.storedValue)
                    put("vkSource", p.vkHashSource.storedValue)
                    if (p.vkHashSource == VKHashSource.WORKSPACE && p.workspaceCallLink.isNotBlank()) {
                        put("workspaceCallLink", p.workspaceCallLink)
                    }
                    put("personalVkHashes", "")
                    if (p.vkHashSource == VKHashSource.SERVER && p.serverVK.endpoint.isNotBlank()) {
                        put("serverVKURL", p.serverVK.endpoint)
                    }
                })
            } })
            put("subscriptions", JSONArray().apply { subscriptionList.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id); put("name", s.name); put("url", s.url); put("description", s.description)
                    put("groupId", s.groupId); put("trafficLimitMb", s.trafficLimitMb); put("remoteTrafficUsedMb", s.remoteTrafficUsedMb)
                    put("remoteUpdatedAt", s.remoteUpdatedAt); put("lastSyncAt", s.lastSyncAt); put("lastSyncError", s.lastSyncError)
                })
            } })
        }
        JSONObject().apply {
            // The outer shape is a valid iOS AppConfig; iOS ignores the Android
            // extension, Android uses it for groups/subscriptions/VPS/settings.
            put("format", "shadow-link-universal-backup")
            put("version", 1)
            put("type", "full")
            put("exported_at", System.currentTimeMillis() / 1000L)
            put("settings", iosSettings)
            put("turn_pool", JSONObject.NULL)
            put("vk_profile", JSONObject.NULL)
            put("android", android)
        }.toString(2)
    }

    /** Полностью заменяет библиотеку подключений данными из проверенного бэкапа. */
    suspend fun restoreBackupJson(raw: String): Int = withContext(Dispatchers.IO) {
        val root = JSONObject(raw)
        val legacyAndroid = root.optString("format") == "shadow-link-android-backup"
        val android = root.optJSONObject("android") ?: if (legacyAndroid) root else null
        val iosSettings = root.optJSONObject("settings")
        require(android != null || (root.optString("type") == "full" && iosSettings != null)) { "Это не резервная копия Shadow Link" }
        if (android != null) require(android.optInt("version", 1) in 1..2) { "Версия резервной копии не поддерживается" }

        val source = android ?: JSONObject().apply {
            put("currentProfileId", "")
            put("groups", JSONArray())
            put("subscriptions", JSONArray())
            val vkLink = iosSettings?.optString("vkLink").orEmpty()
            val hashes = vkLink.lineSequence().map(::stripVkUrlStatic).filter(String::isNotBlank).distinct().joinToString("\n")
            val servers = iosSettings?.optJSONArray("servers") ?: JSONArray().apply {
                iosSettings?.optString("peerAddress")?.takeIf(String::isNotBlank)?.let { peer ->
                    put(JSONObject().put("serverName", "Server1").put("peerAddress", peer)
                        .put("csqttPassword", iosSettings.optString("csqttPassword", iosSettings.optString("wrapAPassword")))
                        .put("numConnections", iosSettings.optInt("numConnections", 9)))
                }
            }
            put("profiles", JSONArray().apply {
                for (i in 0 until servers.length()) {
                    val server = servers.optJSONObject(i) ?: continue
                    val peer = server.optString("peerAddress")
                    val password = server.optString("csqttPassword", server.optString("wrapAPassword"))
                    if (peer.isBlank() || password.isBlank()) continue
                    put(JSONObject().apply {
                        put("id", UUID.randomUUID().toString()); put("name", server.optString("serverName", "Server${i + 1}"))
                        put("peer", peer); put("vkHashes", hashes); put("workers", server.optInt("numConnections", 9))
                        put("listenPort", 9000); put("password", password); put("useGlobalHashes", true)
                        put("technicalSettingsLocked", server.optBoolean("technicalSettingsLocked"))
                        put("serverRawPort", server.optInt("rawPort"))
                    })
                }
            })
        }

        val restoredGroups = buildList {
            val arr = source.optJSONArray("groups") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(ProfileGroup(it.optString("id"), it.optString("name"))) }
        }.filter { it.id.isNotBlank() }
        val restoredProfiles = buildList {
            val arr = source.optJSONArray("profiles") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                add(ConnectionProfile(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() }, name = o.optString("name"), peer = o.optString("peer"),
                    vkHashes = o.optString("vkHashes"), workersPerHash = o.optInt("workers", 9), listenPort = o.optInt("listenPort", 9000),
                    password = o.optString("password"), trafficMb = o.optDouble("trafficMb", 0.0), groupId = o.optString("groupId"),
                    useGlobalHashes = o.optBoolean("useGlobalHashes", false), diagKey = o.optString("diagKey"),
                    serverWgPort = o.optInt("serverWgPort"), serverRawPort = o.optInt("serverRawPort"), serverDirectPort = o.optInt("serverDirectPort"),
                    // Missing means an old backup/profile and must remain anonymous.
                    vkAuthorizationMode = VKAuthorizationMode.fromStored(o.optString("vkAuthorizationMode", "anonymous")),
                    vkHashSource = VKHashSource.fromStored(o.optString("vkSource")),
                    personalVkHashes = o.optString("personalVkHashes"),
                    serverVK = ServerVKSettings(
                        endpoint = o.optString("serverVKURL").takeIf { ServerVKClient.endpoint(it) != null }.orEmpty(),
                    ),
                    technicalSettingsLocked = o.optBoolean("technicalSettingsLocked"),
                    workspaceCallLink = o.optString("workspaceCallLink"),
                ))
            }
        }
        val restoredSubscriptions = buildList {
            val arr = source.optJSONArray("subscriptions") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                add(ProfileSubscription(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() }, name = o.optString("name"), url = o.optString("url"),
                    description = o.optString("description"), groupId = o.optString("groupId"), trafficLimitMb = o.optDouble("trafficLimitMb"),
                    remoteTrafficUsedMb = o.optDouble("remoteTrafficUsedMb"), remoteUpdatedAt = o.optString("remoteUpdatedAt"),
                    lastSyncAt = o.optLong("lastSyncAt"), lastSyncError = o.optString("lastSyncError"),
                ))
            }
        }

        val existingSubscriptions = subscriptions.first()
        // Check before replacing the first feed so a busy subscription cannot
        // leave a partially restored backup.
        if (existingSubscriptions.isNotEmpty()) {
            check(busyProfileId() == null) { "Перед восстановлением подписок отключите VPN" }
            existingSubscriptions.forEach {
                check(deleteSubscription(it.id)) { "Перед восстановлением подписок отключите VPN" }
            }
        }
        groups.first().forEach { deleteGroup(it.id) }
        profiles.first().forEach { deleteProfile(it.id) }
        restoredGroups.forEach { saveGroup(it) }
        restoredProfiles.forEach { saveProfile(it, fromSubscriptionSync = true) }
        restoredSubscriptions.forEach { saveSubscription(it) }
        android?.optJSONObject("settings")?.let { restoredSettings: JSONObject -> settings.importPortableSettings(restoredSettings) }
        if (android == null && iosSettings != null) {
            val hashes = iosSettings.optString("vkLink").lineSequence().map(::stripVkUrlStatic).filter(String::isNotBlank).distinct().joinToString("\n")
            settings.saveGlobalVkHashes(hashes)
            iosSettings.optString("bypassRoutes").takeIf(String::isNotBlank)?.let { settings.saveBypassRoutes(it) }
            if (iosSettings.has("russianSitesDirect")) settings.saveRussianSitesDirect(iosSettings.optBoolean("russianSitesDirect"))
            if (iosSettings.has("useUDP")) settings.saveTurnTransport(if (iosSettings.optBoolean("useUDP")) SettingsStore.TURN_TRANSPORT_UDP else SettingsStore.TURN_TRANSPORT_TCP)
            iosSettings.optString("turnServerOverride").takeIf(String::isNotBlank)?.let { settings.saveTurnHosts(it) }
            iosSettings.optString("shadowLiveStyle").takeIf(String::isNotBlank)?.let { settings.saveVpnCardStyle(it) }
            iosSettings.optString("shadowLivePalette").takeIf(String::isNotBlank)?.let { settings.saveVpnCardPalette(it) }
            if (iosSettings.has("shadowLiveSyncPalette")) settings.saveVpnCardSyncPalette(iosSettings.optBoolean("shadowLiveSyncPalette"))
            if (iosSettings.has("shadowLiveShowTimer")) settings.saveVpnCardTimer(iosSettings.optBoolean("shadowLiveShowTimer"))
            if (iosSettings.has("shadowLiveShowName")) settings.saveVpnCardName(iosSettings.optBoolean("shadowLiveShowName"))
            if (iosSettings.has("shadowLiveShowRoute")) settings.saveVpnCardRoute(iosSettings.optBoolean("shadowLiveShowRoute"))
        }
        val selected = source.optString("currentProfileId")
        val selectedProfile = restoredProfiles.firstOrNull { it.id == selected } ?: restoredProfiles.firstOrNull()
        if (selectedProfile != null) applyProfile(appContext, selectedProfile.id) else settings.saveCurrentProfile("", "")
        restoredProfiles.size
    }

    suspend fun incrementProfileTraffic(id: String, additionalTrafficMb: Double) = withContext(Dispatchers.IO) {
        if (id.isBlank() || additionalTrafficMb <= 0.0) return@withContext
        dataStore.edit { prefs ->
            val key = trafficKey(id)
            val current = prefs[key] ?: 0.0
            prefs[key] = current + additionalTrafficMb
        }
    }

    suspend fun reorderProfiles(newOrderForSubset: List<String>) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            val actualIdsRaw = prefs[stringPreferencesKey("profiles_ids")] ?: ""
            val actualIds = actualIdsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            
            val subsetIndices = actualIds.mapIndexedNotNull { index, id -> if (newOrderForSubset.contains(id)) index else null }.sorted()
            if (subsetIndices.size == newOrderForSubset.size) {
                for (i in subsetIndices.indices) {
                    actualIds[subsetIndices[i]] = newOrderForSubset[i]
                }
                prefs[stringPreferencesKey("profiles_ids")] = actualIds.joinToString(",")
            } else if (actualIds.isEmpty() || newOrderForSubset.containsAll(actualIds)) {
                prefs[stringPreferencesKey("profiles_ids")] = newOrderForSubset.joinToString(",")
            }
        }
    }

    // Apply profile: save to SettingsStore
    suspend fun applyProfile(context: Context, id: String) {
        val p = getProfileOnce(id) ?: return
        // save to settings
        val finalHashes = p.effectiveVkHashes(settings.globalVkHashes.first())
        val manualPorts = settings.manualPortsEnabled.first()
        val serverDtlsPort = if (manualPorts) settings.serverDtlsPort.first() else 56000
        val peerWithPort = PeerAddress.ensurePort(p.peer, serverDtlsPort)
        settings.save(peerWithPort, finalHashes, "", p.workersPerHash, "udp", p.listenPort)
        val profileDtlsPort = PeerAddress.port(peerWithPort) ?: serverDtlsPort
        if (p.serverWgPort > 0 || p.serverRawPort > 0 || p.serverDirectPort > 0) {
            settings.saveManualPortsEnabled(true)
            settings.savePorts(
                profileDtlsPort,
                p.serverWgPort.takeIf { it > 0 } ?: (profileDtlsPort + 1).coerceAtMost(65535),
                p.listenPort,
            )
            if (p.serverRawPort > 0) settings.saveServerRawPort(p.serverRawPort)
            settings.saveServerDirectPort(
                p.serverDirectPort.takeIf { it > 0 } ?: (profileDtlsPort + 2).coerceAtMost(65535)
            )
        }
        settings.saveConnectionPassword(p.password)
        settings.saveDiagKey(p.diagKey)
        settings.saveCurrentProfile(p.id, p.name)
        ProfileSyncCoordinator.activateSelected(context.applicationContext, this, p)
    }
}
