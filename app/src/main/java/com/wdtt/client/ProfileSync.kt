package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal enum class ProfileSyncFailureReason { CONFLICT, KEY_REQUIRED, STORAGE, INVALID, UPGRADE_REQUIRED }

internal class ProfileSyncFailure(
    val reason: ProfileSyncFailureReason,
    cause: Throwable? = null,
) : IllegalStateException(
    when (reason) {
        ProfileSyncFailureReason.CONFLICT -> "Профиль изменён на двух устройствах. Выберите нужные данные."
        ProfileSyncFailureReason.KEY_REQUIRED -> "На этом устройстве нет ключа синхронизации. Добавьте его через QR с уже связанного устройства."
        ProfileSyncFailureReason.STORAGE -> "Не удалось сохранить синхронизацию. Разблокируйте устройство и повторите."
        ProfileSyncFailureReason.INVALID -> "Не удалось проверить данные синхронизации. Сохранённый профиль не изменён."
        ProfileSyncFailureReason.UPGRADE_REQUIRED -> "Для синхронизации QR-входа обновите сервер и приложение на связанном устройстве. Сохранённые аккаунты и хеши не изменены."
    },
    cause,
)

internal object ProfileSyncCodec {
    private const val AAD_PREFIX = "shadowlink-profile-sync-v1:"

    fun seal(
        bundle: VKEnrollmentBundle,
        key: ByteArray,
        invitationID: String,
        syncID: String,
        revision: Long,
        nonce: ByteArray = ByteArray(12).also(SecureRandom()::nextBytes),
    ): String {
        val normalizedInvitation = normalizedUUID(invitationID) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        val normalizedSyncID = normalizedUUID(syncID) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        if (key.size != 32 || nonce.size != 12 || revision <= 0L) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        val clear = encodeSnapshot(bundle.withoutSyncFields().validated(requireFreshSession = false))
        if (clear.size > 96 * 1024) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad(normalizedInvitation, normalizedSyncID, revision))
            encodeBase64Url(nonce + cipher.doFinal(clear))
        } catch (failure: ProfileSyncFailure) {
            throw failure
        } catch (failure: Exception) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID, failure)
        }
    }

    fun open(
        payload: String,
        key: ByteArray,
        invitationID: String,
        syncID: String,
        revision: Long,
        nowSeconds: Long = System.currentTimeMillis() / 1_000L,
    ): VKEnrollmentBundle {
        val normalizedInvitation = normalizedUUID(invitationID) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        val normalizedSyncID = normalizedUUID(syncID) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        if (key.size != 32 || revision <= 0L || payload.length > 128 * 1024) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        }
        return try {
            val combined = decodeBase64Url(payload)
            if (combined.size !in 28..131_072) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, combined.copyOfRange(0, 12)))
            cipher.updateAAD(aad(normalizedInvitation, normalizedSyncID, revision))
            val bundle = VKEnrollmentBundle.fromJson(
                cipher.doFinal(combined, 12, combined.size - 12),
                requireFreshSession = false,
            )
            if (bundle.syncID != null || bundle.syncKey != null) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            bundle.syncNormalized(nowSeconds)
        } catch (failure: ProfileSyncFailure) {
            throw failure
        } catch (failure: Exception) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID, failure)
        }
    }

    fun merge(
        base: VKEnrollmentBundle,
        local: VKEnrollmentBundle,
        remote: VKEnrollmentBundle,
        chooseLocalOnConflict: Boolean? = null,
        resumingPersonalRooms: Boolean = false,
    ): VKEnrollmentBundle {
        fun <T> choose(b: T, l: T, r: T): T = when {
            l == b -> r
            r == b || l == r -> l
            chooseLocalOnConflict == true -> l
            chooseLocalOnConflict == false -> r
            else -> throw ProfileSyncFailure(ProfileSyncFailureReason.CONFLICT)
        }
        // While paused, the shared baseline can advance independently of the
        // locally prepared pool. It is not a common ancestor on first resume.
        val hashes = when {
            !resumingPersonalRooms -> choose(base.personalHashes, local.personalHashes, remote.personalHashes)
            local.personalHashes.isEmpty() -> remote.personalHashes
            remote.personalHashes.isEmpty() || local.personalHashes == remote.personalHashes -> local.personalHashes
            chooseLocalOnConflict == true -> local.personalHashes
            chooseLocalOnConflict == false -> remote.personalHashes
            else -> throw ProfileSyncFailure(ProfileSyncFailureReason.CONFLICT)
        }
        return choose(base.sessionOnly(), local.sessionOnly(), remote.sessionOnly()).replacingHashes(hashes)
    }

    fun requireExportCompatibility(bundle: VKEnrollmentBundle, supportedSchema: Int) {
        if (supportedSchema !in 1..2 || bundle.version > supportedSchema) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.UPGRADE_REQUIRED)
        }
    }

    private fun aad(invitationID: String, syncID: String, revision: Long): ByteArray =
        "$AAD_PREFIX$invitationID:$syncID:$revision".toByteArray(Charsets.UTF_8)

    /** Stable field order matches the shared CryptoKit interoperability vector. */
    private fun encodeSnapshot(bundle: VKEnrollmentBundle): ByteArray {
        val json = StringBuilder()
            .append("{\"version\":").append(bundle.version)
            .append(",\"personalHashes\":[")
        bundle.personalHashes.forEachIndexed { index, hash ->
            if (index > 0) json.append(',')
            json.append(quoted(hash))
        }
        json.append(']')
        bundle.cookie?.let {
            json.append(",\"cookie\":{\"header\":").append(quoted(it.header))
                .append(",\"expiresAt\":").append(it.expiresAt).append('}')
        }
        bundle.callToken?.let {
            json.append(",\"callToken\":{\"token\":").append(quoted(it.token))
                .append(",\"expiresAt\":").append(it.expiresAt).append('}')
        }
        bundle.identity?.let {
            json.append(",\"identity\":{\"displayName\":").append(quoted(it.displayName))
            it.userID?.let { id -> json.append(",\"userID\":").append(quoted(id)) }
            json.append('}')
        }
        bundle.browserProfile?.let {
            json.append(",\"browserProfile\":{\"device\":").append(quoted(it.device))
                .append(",\"browserFP\":").append(quoted(it.browserFP))
                .append(",\"userAgent\":").append(quoted(it.userAgent))
                .append(",\"capturedAt\":").append(it.capturedAt).append('}')
        }
        bundle.apiSession?.let {
            json.append(",\"apiSession\":{\"token\":").append(quoted(it.token))
                .append(",\"userID\":").append(quoted(it.userID))
                .append(",\"displayName\":").append(quoted(it.displayName))
            it.expiresAt?.let { expiry -> json.append(",\"expiresAt\":").append(jsonNumber(expiry)) }
            json.append(",\"verifiedAt\":").append(jsonNumber(it.verifiedAt)).append('}')
        }
        return json.append('}').toString().toByteArray(Charsets.UTF_8)
    }

    private fun jsonNumber(value: Double): String {
        if (!value.isFinite()) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        return value.toString()
    }

    private fun quoted(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.code < 0x20) append("\\u%04x".format(character.code)) else append(character)
            }
        }
        append('"')
    }

    private fun normalizedUUID(value: String): String? =
        runCatching { UUID.fromString(value).toString().lowercase() }.getOrNull()?.takeIf { it == value.lowercase() }
}

internal data class ProfileSyncRecord(
    val syncID: String,
    val key: String,
    val revision: Long,
    val baseline: VKEnrollmentBundle,
    val pendingSession: VKEnrollmentBundle? = null,
    val conflictLocal: VKEnrollmentBundle? = null,
    val conflictRemote: VKEnrollmentBundle? = null,
    val syncSchema: Int? = null,
    val brokerSupportsV2: Boolean? = null,
    val personalRoomsPaused: Boolean = false,
) {
    fun reviewedChoice(local: VKEnrollmentBundle, remote: VKEnrollmentBundle, choice: Boolean?): Boolean? =
        choice?.takeIf { conflictLocal == local && conflictRemote == remote }
}

internal object ProfileSyncVault {
    private const val PREFS = "profile_sync_secure_v1"
    private const val OWNER = "working_session_owner_enc"
    private const val RECORD_PREFIX = "record_"

    fun account(profile: ConnectionProfile): String {
        val scope = profile.peer.lowercase() + ":" + profile.invitationId.lowercase() +
            if (profile.isolatedSubscriptionSync) ":subscription:" + profile.id.lowercase() else ""
        return MessageDigest.getInstance("SHA-256").digest(scope.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun load(context: Context, profile: ConnectionProfile): ProfileSyncRecord? {
        val encrypted = prefs(context).getString(RECORD_PREFIX + account(profile), null) ?: return null
        val clear = SecureStringStore(context).decrypt(encrypted) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
        return try {
            val value = JSONObject(clear)
            fun bundle(name: String): VKEnrollmentBundle? = value.optJSONObject(name)?.let {
                VKEnrollmentBundle.fromJson(it.toString().toByteArray(), requireFreshSession = false)
            }
            val syncID = value.getString("syncID")
            val key = value.getString("key")
            val revision = value.getLong("revision")
            val storedSchema = value.optInt("syncSchema").takeIf { value.has("syncSchema") }
            if (runCatching { UUID.fromString(syncID).toString().lowercase() }.getOrNull() != syncID ||
                decodeBase64Url(key).size != 32 || revision < 0L || (storedSchema != null && storedSchema !in 1..2)
            ) throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
            ProfileSyncRecord(
                syncID = syncID,
                key = key,
                revision = revision,
                baseline = bundle("baseline") ?: throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE),
                pendingSession = bundle("pendingSession"),
                personalRoomsPaused = value.optBoolean("personalRoomsPaused", false),
                conflictLocal = bundle("conflictLocal"),
                conflictRemote = bundle("conflictRemote"),
                syncSchema = storedSchema,
                brokerSupportsV2 = value.optBoolean("brokerSupportsV2").takeIf { value.has("brokerSupportsV2") },
            )
        } catch (failure: ProfileSyncFailure) {
            throw failure
        } catch (failure: Exception) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE, failure)
        }
    }

    fun save(context: Context, profile: ConnectionProfile, record: ProfileSyncRecord) {
        if (runCatching { UUID.fromString(record.syncID).toString().lowercase() }.getOrNull() != record.syncID ||
            decodeBase64Url(record.key).size != 32 || record.revision < 0L ||
            (record.syncSchema != null && record.syncSchema !in 1..2)
        ) throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
        val value = JSONObject().apply {
            put("syncID", record.syncID)
            put("key", record.key)
            put("revision", record.revision)
            put("personalRoomsPaused", record.personalRoomsPaused)
            put("baseline", JSONObject(record.baseline.withoutSyncFields().toJson(false).toString(Charsets.UTF_8)))
            record.pendingSession?.let { put("pendingSession", JSONObject(it.withoutSyncFields().toJson(false).toString(Charsets.UTF_8))) }
            record.conflictLocal?.let { put("conflictLocal", JSONObject(it.withoutSyncFields().toJson(false).toString(Charsets.UTF_8))) }
            record.conflictRemote?.let { put("conflictRemote", JSONObject(it.withoutSyncFields().toJson(false).toString(Charsets.UTF_8))) }
            record.syncSchema?.let { put("syncSchema", it) }
            record.brokerSupportsV2?.let { put("brokerSupportsV2", it) }
        }
        val saved = prefs(context).edit().putString(
            RECORD_PREFIX + account(profile),
            SecureStringStore(context).encrypt(value.toString()),
        ).commit()
        if (!saved) throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
    }

    fun delete(context: Context, profile: ConnectionProfile) {
        prefs(context).edit().remove(RECORD_PREFIX + account(profile)).apply()
    }

    fun sessionOwner(context: Context): String? =
        SecureStringStore(context).decrypt(prefs(context).getString(OWNER, null))?.takeIf(String::isNotBlank)

    fun setSessionOwner(context: Context, owner: String?) {
        val editor = prefs(context).edit()
        if (owner.isNullOrBlank()) editor.remove(OWNER)
        else editor.putString(OWNER, SecureStringStore(context).encrypt(owner))
        if (!editor.commit()) throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

internal data class ProfileSyncConflict(
    val profileID: String,
    val profileName: String,
    val localRoomCount: Int?,
    val remoteRoomCount: Int?,
)

internal object ProfileSyncCoordinator {
    private val mutex = Mutex()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableConflicts = MutableStateFlow<Map<String, ProfileSyncConflict>>(emptyMap())
    val conflicts: StateFlow<Map<String, ProfileSyncConflict>> = mutableConflicts.asStateFlow()

    @Volatile private var editingProfileID: String? = null
    @Volatile private var applyingSession = false

    internal fun canBootstrapAfterManagedFailure(profile: ConnectionProfile): Boolean =
        (profile.serverVK.endpoint.isBlank() || ServerVKClient.managedEndpoint(profile.serverVK.endpoint, profile.peer) != null) &&
        profile.serverVK.deniedCode.isBlank() && profile.hasUsableVkBootstrap() &&
            (profile.vkHashSource == VKHashSource.SERVER || profile.vkHashSource == VKHashSource.CATALOG)

    private suspend fun workingProfileId(context: Context): String =
        TunnelManager.syncOwner(SettingsStore(context).currentProfileId.first())

    suspend fun synchronizeActive(context: Context) = mutex.withLock {
        if (editingProfileID != null) return@withLock
        val store = ProfilesStore(context)
        val id = workingProfileId(context).takeIf(String::isNotBlank) ?: return@withLock
        val profile = store.getProfileOnce(id) ?: return@withLock
        if (id != workingProfileId(context)) return@withLock
        activateWorkingCopyLocked(context, store, profile)
        performLocked(context, store, profile, null)
        Unit
    }

    suspend fun synchronize(
        context: Context,
        profilesStore: ProfilesStore,
        profile: ConnectionProfile,
        resolutionUseLocal: Boolean? = null,
    ): ConnectionProfile = mutex.withLock {
        activateWorkingCopyLocked(context, profilesStore, profile)
        performLocked(context, profilesStore, profile, resolutionUseLocal)
    }

    suspend fun beforeConnect(
        context: Context,
        profilesStore: ProfilesStore,
        profile: ConnectionProfile,
    ): ConnectionProfile = try {
        if (!profile.vkHashSource.requiresManagedServerStep()) {
            mutex.withLock { activateWorkingCopyLocked(context, profilesStore, profile) }
        }
        prepareManagedConnection(profile) { synchronize(context, profilesStore, profile) }
    } catch (failure: ServerVKFailure) {
        val denied = ManagedVkPolicyResolver.withDenial(profile, failure)
        if (denied != profile) profilesStore.saveIfUnchanged(profile, denied)
        throw failure
    }

    internal suspend fun prepareManagedConnection(
        profile: ConnectionProfile,
        sync: suspend () -> ConnectionProfile,
    ): ConnectionProfile {
        if (!profile.vkHashSource.requiresManagedServerStep()) return profile
        return try {
            sync()
        } catch (failure: ServerVKFailure) {
            if (!failure.temporaryManagementFailure || !canBootstrapAfterManagedFailure(profile)) throw failure
            profile
        }
    }

    suspend fun activateSelected(
        context: Context,
        profilesStore: ProfilesStore,
        profile: ConnectionProfile,
    ) = mutex.withLock {
        if (workingProfileId(context) == profile.id) activateWorkingCopyLocked(context, profilesStore, profile)
    }

    suspend fun prepareEnrollment(
        context: Context,
        profilesStore: ProfilesStore,
        profile: ConnectionProfile,
    ): ProfileSyncRecord = mutex.withLock {
        val remote = request(context, profile, "sync_get")
        var record = ProfileSyncVault.load(context, profile)
        if (record == null) {
            if (remote.syncRevision != 0L || remote.syncPayload.isNotBlank()) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.KEY_REQUIRED)
            }
            val currentID = workingProfileId(context)
            val currentOwner = ProfileSyncVault.sessionOwner(context)
            val targetOwner = ProfileSyncVault.account(profile)
            val safeBundle = if (currentID == profile.id && (currentOwner == null || currentOwner == targetOwner)) {
                if (currentOwner == null) {
                    ProfileSyncVault.setSessionOwner(context, ProfileSyncVault.account(profile))
                }
                VKEnrollmentBundle.current(context, profile).syncNormalized()
            } else {
                if (currentOwner == targetOwner) ProfileSyncVault.setSessionOwner(context, null)
                VKEnrollmentBundle.current(context, profile).copy(
                    version = 1,
                    cookie = null,
                    callToken = null,
                    identity = null,
                    browserProfile = null,
                    apiSession = null,
                ).syncNormalized()
            }
            ProfileSyncCodec.requireExportCompatibility(safeBundle, remote.syncSupportedSchema ?: 1)
            record = ProfileSyncRecord(
                syncID = UUID.randomUUID().toString().lowercase(),
                key = encodeBase64Url(ByteArray(32).also(SecureRandom()::nextBytes)),
                revision = 0L,
                baseline = safeBundle,
                pendingSession = safeBundle.sessionOnly(),
                syncSchema = remote.syncSchema,
                brokerSupportsV2 = remote.syncSupportedSchema == 2,
            )
            // Persist the group key before the first network publication.
            ProfileSyncVault.save(context, profile, record)
        }
        activateWorkingCopyLocked(context, profilesStore, profile)
        performLocked(context, profilesStore, profile, null)
        ProfileSyncVault.load(context, profile) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
    }

    internal fun requireSameEnrollmentAccount(local: VKEnrollmentBundle?, incoming: VKEnrollmentBundle) {
        if (local == null || (local.apiSession == null && local.cookie == null)) return
        val oldID = local.apiSession?.userID ?: local.identity?.userID
        val newID = incoming.apiSession?.userID ?: incoming.identity?.userID
        val same = if (!oldID.isNullOrBlank() && !newID.isNullOrBlank()) oldID == newID
            else local.cookie != null && local.cookie.header == incoming.cookie?.header
        if (!same) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.ACCOUNT_CONFLICT)
    }

    internal fun checkedEnrollmentSnapshot(
        record: ProfileSyncRecord, reply: ServerVKReply, invitation: String,
    ): VKEnrollmentBundle {
        val schema = maxOf(record.syncSchema ?: 1, reply.syncSchema ?: 1, record.baseline.version)
        if (schema > 2 || schema > (reply.syncSupportedSchema ?: 1)) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.UPGRADE_REQUIRED)
        }
        if (reply.syncRevision < record.revision) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        if (reply.syncRevision == 0L) return record.baseline
        if (reply.syncID != record.syncID || reply.syncPayload.isBlank()) {
            throw ProfileSyncFailure(ProfileSyncFailureReason.KEY_REQUIRED)
        }
        val latest = ProfileSyncCodec.open(reply.syncPayload, decodeBase64Url(record.key), invitation,
            record.syncID, reply.syncRevision)
        requireSameEnrollmentAccount(record.baseline, latest)
        return latest
    }

    suspend fun installEnrollment(
        context: Context, profilesStore: ProfilesStore, result: DeviceEnrollmentResult, previous: ConnectionProfile?,
    ) = mutex.withLock {
        if (editingProfileID != null) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED)
        var profile = result.profile
        val bundle = result.bundle
        val owner = ProfileSyncVault.sessionOwner(context)
        val scope = ProfileSyncVault.account(profile)
        val old = ProfileSyncVault.load(context, profile)
        var baseline = bundle.withoutSyncFields().syncNormalized()
        if ((bundle.syncID == null) != (bundle.syncKey == null)) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        var record = bundle.syncID?.let { id ->
            val key = bundle.syncKey ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            val prior = old?.takeIf { it.syncID == id }
            if (runCatching { UUID.fromString(id).toString().lowercase() }.getOrNull() != id ||
                decodeBase64Url(key).size != 32 || (prior != null && prior.key != key)) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            }
            ProfileSyncRecord(
                syncID = id, key = key, revision = prior?.revision ?: 0L,
                baseline = baseline, pendingSession = baseline.sessionOnly(),
                syncSchema = maxOf(prior?.syncSchema ?: 1, baseline.version),
                brokerSupportsV2 = prior?.brokerSupportsV2 == true || baseline.version >= 2,
                personalRoomsPaused = previous != null || !ownsPersonalHashes(profile),
            )
        }
        // Fetch before changing local storage. A QR may be older than the sender's login.
        val firstPull = record?.let { request(context, profile, "sync_get") }
        if (record != null && firstPull != null) {
            baseline = checkedEnrollmentSnapshot(record, firstPull, profile.invitationId)
            record = record.copy(baseline = baseline, pendingSession = baseline.sessionOnly())
            if (previous?.personalRoomHashes.isNullOrBlank()) {
                profile = applyingPersonalRooms(profile, baseline.personalHashes)
            }
        }
        if (previous != null) {
            val scoped = if (owner == scope || (owner == null && old == null && workingProfileId(context) == previous.id)) {
                VKEnrollmentBundle.current(context, previous)
            } else old?.pendingSession ?: old?.baseline
            requireSameEnrollmentAccount(scoped, baseline)
            if (previous.personalRoomHashes.isNotBlank() && scoped?.cookie == null && scoped?.apiSession == null &&
                (baseline.cookie != null || baseline.apiSession != null)) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.ACCOUNT_CONFLICT)
            }
            val rooms = VKEnrollmentBundle.activePersonalHashes(previous)
            if (record == null && (old != null || (rooms.isNotEmpty() &&
                    baseline.personalHashes.isNotEmpty() && rooms != baseline.personalHashes))) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.KEY_REQUIRED)
            }
        }
        if (owner != null && owner != scope) {
            profilesStore.profiles.first().firstOrNull { ProfileSyncVault.account(it) == owner }
                ?.let { captureWorkingCopyLocked(context, it) }
        }
        val saved = profilesStore.saveEnrollment(previous, profile)
        val conflictsBefore = mutableConflicts.value
        mutableConflicts.value = conflictsBefore - saved.id
        try {
            if (record != null) {
                ProfileSyncVault.save(context, saved, record)
                // Use the scoped record for the initial pull. applyProfile activates
                // the chosen session only after the import has been committed.
                if (owner == scope) ProfileSyncVault.setSessionOwner(context, null)
                performLocked(context, profilesStore, saved, null, enrollmentPull = firstPull)
            } else {
                applyingSession = true
                applySession(context, saved, baseline)
                ProfileSyncVault.setSessionOwner(context, scope)
            }
        } catch (failure: Exception) {
            // A reviewed choice is part of successful pairing, not a failed import.
            if (failure is ProfileSyncFailure && failure.reason == ProfileSyncFailureReason.CONFLICT &&
                saved.id in mutableConflicts.value) return@withLock
            withContext(NonCancellable) {
                mutableConflicts.value = conflictsBefore
                if (previous != null) profilesStore.saveIfUnchanged(saved, previous)
                else profilesStore.deleteProfile(saved.id, expected = saved)
                if (old == null) ProfileSyncVault.delete(context, saved) else ProfileSyncVault.save(context, saved, old)
                ProfileSyncVault.setSessionOwner(context, owner)
            }
            throw failure
        } finally {
            applyingSession = false
        }
        Unit
    }

    suspend fun <T> withSessionEditing(
        context: Context,
        profileID: String?,
        block: suspend () -> T,
    ): T {
        if (profileID.isNullOrBlank()) return block()
        beginSessionEditing(context, profileID)
        return try { block() } finally { endSessionEditing(context, profileID) }
    }

    suspend fun beginSessionEditing(context: Context, profileID: String) = mutex.withLock {
        val profilesStore = ProfilesStore(context)
        val profile = profilesStore.getProfileOnce(profileID) ?: return@withLock
        editingProfileID = profileID
        activateWorkingCopyLocked(context, profilesStore, profile)
        ProfileSyncVault.setSessionOwner(context, ProfileSyncVault.account(profile))
    }

    suspend fun endSessionEditing(context: Context, profileID: String) = mutex.withLock {
        val profilesStore = ProfilesStore(context)
        profilesStore.getProfileOnce(profileID)?.let { captureWorkingCopyLocked(context, it) }
        if (editingProfileID == profileID) editingProfileID = null
        val activeID = workingProfileId(context)
        profilesStore.getProfileOnce(activeID)?.let { activateWorkingCopyLocked(context, profilesStore, it) }
    }

    fun captureSessionChange(context: Context, profileID: String? = editingProfileID) {
        if (applyingSession) return
        appScope.launch {
            mutex.withLock {
                val store = ProfilesStore(context)
                val id = profileID ?: workingProfileId(context)
                store.getProfileOnce(id)?.let { captureWorkingCopyLocked(context, it) }
            }
        }
    }

    // Also cover a switch made entirely offline, before any WorkSpace sync.
    suspend fun markPersonalRoomSelection(context: Context, profile: ConnectionProfile) = mutex.withLock {
        val record = ProfileSyncVault.load(context, profile) ?: return@withLock
        ProfileSyncVault.save(context, profile, record.copy(
            personalRoomsPaused = true, conflictLocal = null, conflictRemote = null,
        ))
        mutableConflicts.value = mutableConflicts.value - profile.id
    }

    fun resolveConflict(context: Context, profileID: String, useLocal: Boolean) {
        appScope.launch {
            runCatching {
                val store = ProfilesStore(context)
                val profile = store.getProfileOnce(profileID) ?: return@runCatching
                synchronize(context, store, profile, useLocal)
            }
        }
    }

    fun captureOnBackground(context: Context) {
        captureSessionChange(context)
    }

    private suspend fun performLocked(
        context: Context,
        profilesStore: ProfilesStore,
        initialProfile: ConnectionProfile,
        resolutionUseLocal: Boolean?,
        enrollmentPull: ServerVKReply? = null,
    ): ConnectionProfile {
        var profile = profilesStore.getProfileOnce(initialProfile.id) ?: initialProfile
        var record = ProfileSyncVault.load(context, profile) ?: return profile
        val key = decodeBase64Url(record.key)
        if (key.size != 32 || profile.invitationId.isBlank()) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        val now = System.currentTimeMillis() / 1_000L
        val local = localSnapshot(context, profile, record, now)
        val personalActive = ownsPersonalHashes(profile)
        record = record.copy(
            pendingSession = local.sessionOnly(),
            personalRoomsPaused = record.personalRoomsPaused || !personalActive,
        )
        ProfileSyncVault.save(context, profile, record)

        repeat(3) { attempt ->
            val remoteReply = enrollmentPull?.takeIf { attempt == 0 } ?: request(context, profile, "sync_get")
            ProfileSyncCodec.requireExportCompatibility(local, remoteReply.syncSupportedSchema ?: 1)
            val schema = maxOf(record.syncSchema ?: 1, remoteReply.syncSchema ?: 1, local.version)
            if (schema > 2 || schema > (remoteReply.syncSupportedSchema ?: 1)) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.UPGRADE_REQUIRED)
            }
            val revision = remoteReply.syncRevision
            if (revision < record.revision) throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            val remote = if (revision == 0L) {
                record.baseline.syncNormalized(now)
            } else {
                if (remoteReply.syncID != record.syncID || remoteReply.syncPayload.isBlank()) {
                    throw ProfileSyncFailure(ProfileSyncFailureReason.KEY_REQUIRED)
                }
                ProfileSyncCodec.open(
                    remoteReply.syncPayload,
                    key,
                    profile.invitationId,
                    record.syncID,
                    revision,
                    now,
                )
            }
            val latest = profilesStore.getProfileOnce(profile.id) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            val latestLocal = localSnapshot(context, latest, record, now)
            if (latest.copy(trafficMb = profile.trafficMb) != profile || latestLocal != local) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.CONFLICT)
            }

            val base = record.baseline.syncNormalized(now)
            if (enrollmentPull != null && attempt > 0) {
                requireSameEnrollmentAccount(base, remote)
            }
            val merged = try {
                ProfileSyncCodec.merge(
                    base, local, remote, record.reviewedChoice(local, remote, resolutionUseLocal),
                    resumingPersonalRooms = personalActive && record.personalRoomsPaused,
                )
            } catch (failure: ProfileSyncFailure) {
                if (failure.reason == ProfileSyncFailureReason.CONFLICT) {
                    ProfileSyncVault.save(
                        context,
                        profile,
                        record.copy(conflictLocal = local, conflictRemote = remote),
                    )
                    val roomsOnly = personalActive && local.personalHashes != remote.personalHashes &&
                        (local.sessionOnly() == base.sessionOnly() || remote.sessionOnly() == base.sessionOnly() ||
                            local.sessionOnly() == remote.sessionOnly())
                    mutableConflicts.value = mutableConflicts.value + (profile.id to ProfileSyncConflict(
                        profile.id, profile.name, local.personalHashes.size.takeIf { roomsOnly },
                        remote.personalHashes.size.takeIf { roomsOnly },
                    ))
                }
                throw failure
            }

            var committedRevision = revision
            if (revision == 0L || merged != remote) {
                ProfileSyncCodec.requireExportCompatibility(merged, remoteReply.syncSupportedSchema ?: 1)
                val payload = ProfileSyncCodec.seal(
                    merged,
                    key,
                    profile.invitationId,
                    record.syncID,
                    revision + 1L,
                )
                try {
                    val saved = request(
                        context,
                        profile,
                        "sync_put",
                        syncID = record.syncID,
                        syncRevision = revision,
                        syncPayload = payload,
                        syncSchema = if (remoteReply.syncSupportedSchema == 2) maxOf(schema, merged.version) else null,
                    )
                    if (saved.syncID != record.syncID || saved.syncRevision != revision + 1L) {
                        throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
                    }
                    if (schema >= 2 && saved.syncSchema != 2) {
                        throw ProfileSyncFailure(ProfileSyncFailureReason.UPGRADE_REQUIRED)
                    }
                    committedRevision = saved.syncRevision
                } catch (failure: ServerVKFailure) {
                    if (failure.code == "sync_conflict" && attempt < 2) return@repeat
                    if (failure.code == "sync_key_required") throw ProfileSyncFailure(ProfileSyncFailureReason.KEY_REQUIRED, failure)
                    throw failure
                }
            }

            val current = profilesStore.getProfileOnce(profile.id) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
            if (current.copy(trafficMb = latest.trafficMb) != latest ||
                localSnapshot(context, current, record, now) != local) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.CONFLICT)
            }
            profile = applyMerged(context, profilesStore, current, merged, activate = enrollmentPull == null)
            record = record.copy(
                revision = committedRevision,
                baseline = merged,
                personalRoomsPaused = !personalActive,
                pendingSession = null,
                conflictLocal = null,
                conflictRemote = null,
                syncSchema = maxOf(schema, merged.version),
                brokerSupportsV2 = remoteReply.syncSupportedSchema == 2,
            )
            ProfileSyncVault.save(context, profile, record)
            mutableConflicts.value = mutableConflicts.value - profile.id
            return profile
        }
        throw ProfileSyncFailure(ProfileSyncFailureReason.CONFLICT)
    }

    private fun localSnapshot(
        context: Context,
        profile: ConnectionProfile,
        record: ProfileSyncRecord,
        now: Long,
    ): VKEnrollmentBundle {
        val current = VKEnrollmentBundle.current(context, profile).syncNormalized(now)
        val session = if (ProfileSyncVault.sessionOwner(context) == ProfileSyncVault.account(profile)) {
            current.sessionOnly()
        } else {
            (record.pendingSession ?: record.baseline).sessionOnly().syncNormalized(now)
        }
        val ownsPersonalHashes = ownsPersonalHashes(profile)
        val hashes = if (ownsPersonalHashes) current.personalHashes else record.baseline.personalHashes
        return session.replacingHashes(hashes).syncNormalized(now)
    }

    private suspend fun applyMerged(
        context: Context,
        profilesStore: ProfilesStore,
        profile: ConnectionProfile,
        merged: VKEnrollmentBundle,
        activate: Boolean = true,
    ): ConnectionProfile {
        val updated = applyingPersonalRooms(profile, merged.personalHashes)
        if (updated != profile && !profilesStore.saveIfUnchanged(profile, updated)) {
            error("Профиль изменился во время синхронизации. Повторите попытку.")
        }
        val activeID = workingProfileId(context)
        if (activate && activeID == profile.id && editingProfileID == null) {
            applyingSession = true
            try {
                applySession(context, updated, merged)
                ProfileSyncVault.setSessionOwner(context, ProfileSyncVault.account(updated))
            } finally {
                applyingSession = false
            }
        } else if (ProfileSyncVault.sessionOwner(context) == ProfileSyncVault.account(profile)) {
            // A pull for an inactive profile updated its encrypted scoped state,
            // not the global working cookie.  Do not let that stale working
            // copy look like a fresh local login during the next sync.
            ProfileSyncVault.setSessionOwner(context, null)
        }
        return updated
    }

    private suspend fun activateWorkingCopyLocked(
        context: Context,
        profilesStore: ProfilesStore,
        profile: ConnectionProfile,
    ) {
        val targetOwner = ProfileSyncVault.account(profile)
        val currentOwner = ProfileSyncVault.sessionOwner(context)
        val targetRecord = ProfileSyncVault.load(context, profile)
        if (targetRecord == null) {
            if (currentOwner != null && currentOwner != targetOwner) {
                profilesStore.profiles.first().firstOrNull { ProfileSyncVault.account(it) == currentOwner }
                    ?.let { captureWorkingCopyLocked(context, it) }
            }
            if (currentOwner != null) ProfileSyncVault.setSessionOwner(context, null)
            return
        }
        if (currentOwner == targetOwner) return

        if (currentOwner != null) {
            profilesStore.profiles.first().firstOrNull { ProfileSyncVault.account(it) == currentOwner }
                ?.let { captureWorkingCopyLocked(context, it) }
        }
        val scoped = (targetRecord.pendingSession ?: targetRecord.baseline).sessionOnly().syncNormalized()
        applyingSession = true
        try {
            applySession(context, profile, scoped)
            ProfileSyncVault.setSessionOwner(context, targetOwner)
        } finally {
            applyingSession = false
        }
    }

    private fun captureWorkingCopyLocked(context: Context, profile: ConnectionProfile) {
        val record = ProfileSyncVault.load(context, profile) ?: return
        if (ProfileSyncVault.sessionOwner(context) != ProfileSyncVault.account(profile)) return
        val session = VKEnrollmentBundle.current(context, profile).sessionOnly().syncNormalized()
        ProfileSyncVault.save(context, profile, record.copy(pendingSession = session))
    }

    private fun applySession(context: Context, profile: ConnectionProfile, bundle: VKEnrollmentBundle) {
        val session = VkSessionStore(context)
        val apiStore = VkApiSessionStore(context)
        val previousApi = apiStore.load()
        val previousCookie = session.cookieHeader().takeIf(String::isNotBlank)
        val previousCookieExpiry = previousCookie?.let { session.exportCookieExpirySeconds() }
        val previousCallToken = previousCookie?.let { session.exportCallToken() }
        val previousLabel = previousCookie?.let { session.accountLabel() }
        val previousID = previousCookie?.let { session.accountId() }
        val previousBrowser = VKTransferBrowserProfileStore.snapshot(context)

        fun restorePrevious() {
            if (previousApi != null) {
                session.clear()
                apiStore.save(previousApi, notify = false)
            } else if (previousCookie != null && previousCookieExpiry != null) {
                session.restoreTransferred(
                    cookieHeader = previousCookie,
                    cookieExpiresAtSeconds = previousCookieExpiry,
                    callToken = previousCallToken?.token,
                    callTokenExpiresAtSeconds = previousCallToken?.expiresAtSeconds,
                    accountLabel = previousLabel,
                    accountId = previousID,
                )
            } else {
                session.clear()
                apiStore.clear(notify = false)
            }
            VKTransferBrowserProfileStore.restore(context, previousBrowser)
        }

        try {
            bundle.validated(requireFreshSession = false)
            val api = bundle.apiSession
            val cookie = bundle.cookie
            when {
                api != null -> {
                    val incoming = api.toStored()
                    val localOnlyCommonToken = previousApi?.commonToken
                        ?.takeIf { previousApi.userID == incoming.userID && incoming.commonToken == null }
                    val selected = incoming.copy(commonToken = localOnlyCommonToken)
                    if (!session.clear(notify = false) || !apiStore.save(selected, notify = false)) {
                        throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
                    }
                }
                cookie != null -> {
                    val restored = session.restoreTransferred(
                        cookieHeader = cookie.header,
                        cookieExpiresAtSeconds = cookie.expiresAt,
                        callToken = bundle.callToken?.token,
                        callTokenExpiresAtSeconds = bundle.callToken?.expiresAt,
                        accountLabel = bundle.identity?.displayName,
                        accountId = bundle.identity?.userID?.toLongOrNull(),
                    )
                    if (!restored) throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
                }
                else -> {
                    if (!session.clear() || !apiStore.clear(notify = false)) {
                        throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
                    }
                }
            }
            if (!VKTransferBrowserProfileStore.save(context, bundle.browserProfile)) {
                throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE)
            }
        } catch (failure: Exception) {
            restorePrevious()
            if (failure is ProfileSyncFailure) throw failure
            throw ProfileSyncFailure(ProfileSyncFailureReason.STORAGE, failure)
        }
    }

    private suspend fun request(
        context: Context,
        profile: ConnectionProfile,
        operation: String,
        syncID: String? = null,
        syncRevision: Long? = null,
        syncPayload: String? = null,
        syncSchema: Int? = null,
    ): ServerVKReply {
        val endpoint = DeviceEnrollmentClient.brokerUrl(profile) ?: throw ProfileSyncFailure(ProfileSyncFailureReason.INVALID)
        val deviceID = profile.serverVK.deviceId.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
            ?: DeviceIdentity.stableUuid(context)
        return try {
            ServerVKClient.request(
                connection = ServerVKConnection(profile.peer, endpoint, profile.password, deviceID, profile.serverVK.hashList()),
                operation = operation,
                syncID = syncID,
                syncRevision = syncRevision,
                syncPayload = syncPayload,
                syncSchema = syncSchema,
            )
        } catch (failure: ServerVKFailure) {
            when (failure.code) {
                "sync_conflict" -> throw failure
                "sync_key_required" -> throw ProfileSyncFailure(ProfileSyncFailureReason.KEY_REQUIRED, failure)
                "sync_upgrade_required" -> throw ProfileSyncFailure(ProfileSyncFailureReason.UPGRADE_REQUIRED, failure)
                else -> throw failure
            }
        }
    }

    /** A live managed policy overrides legacy/local flags left on the profile. */
    internal fun applyingPersonalRooms(profile: ConnectionProfile, hashes: List<String>): ConnectionProfile {
        if (!ownsPersonalHashes(profile)) return profile
        val hashText = hashes.joinToString(",")
        return profile.copy(personalVkHashes = hashText, vkHashes = hashText)
    }

    private fun ownsPersonalHashes(profile: ConnectionProfile): Boolean {
        return profile.vkHashSource == VKHashSource.PERSONAL
    }
}
