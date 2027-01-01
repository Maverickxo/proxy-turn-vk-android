package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Cross-platform one-time link for adding another device to the same VPN user. */
data class DeviceEnrollmentLink(
    val name: String,
    val peer: String,
    val workers: Int,
    val rawMode: Boolean,
    val rawPort: Int,
    val vkSource: VKHashSource,
    val workspaceCallLink: String = "",
    val hashes: List<String>,
    val brokerUrl: String,
    val invitationId: String,
    val statsToken: String,
    val token: String,
    val expiresAt: Long,
    val vkKey: ByteArray,
) {
    val confirmationMessage: String
        get() = "Добавить это устройство к профилю «$name»? QR одноразовый, действует 10 минут и передаст этому устройству вход VK и личные хеши в сквозном шифровании. При повторной привязке сохраним местный выбор источника и звонок WorkSpace. Для нового устройства нужно свободное место."

    companion object {
        private val tokenPattern = Regex("^[A-Za-z0-9_-]{32,128}$")
        private val hashPattern = Regex("^[A-Za-z0-9_-]{8,512}$")

        fun parse(raw: String): DeviceEnrollmentLink? = runCatching {
            val uri = URI(raw.trim())
            require(uri.scheme.equals("qwdtt", true) && uri.host.equals("enroll", true))
            require(uri.userInfo == null && uri.port == -1 && uri.fragment == null && uri.path.orEmpty().isEmpty())
            val fields = parseQuery(uri.rawQuery.orEmpty())
            fun value(name: String): String = fields.entries
                .firstOrNull { it.key.equals(name, true) }?.value.orEmpty().trim()

            val peer = value("peer")
            val broker = value("broker")
            val invitation = value("invitationID").lowercase()
            val stats = value("statsToken")
            val token = value("token")
            val expiry = value("expiresAt").toLong()
            val source = VKHashSource.fromStored(value("vkSource"))
            val hashes = value("hashes").split(Regex("[,\\s]+"))
                .map(String::trim).filter(String::isNotEmpty).distinct()
            val key = decodeBase64Url(value("vkKey"))
            require(PeerAddress.host(peer).isNotBlank() && ServerVKClient.managedEndpoint(broker, peer) != null)
            require(runCatching { UUID.fromString(invitation) }.isSuccess)
            require(tokenPattern.matches(stats) && tokenPattern.matches(token))
            require(expiry > System.currentTimeMillis() / 1_000L - 30L)
            require(source in setOf(VKHashSource.PERSONAL, VKHashSource.SERVER, VKHashSource.CATALOG, VKHashSource.PROVIDED, VKHashSource.WORKSPACE))
            require(hashes.size <= 4 && hashes.all(hashPattern::matches))
            require((source == VKHashSource.PROVIDED) == hashes.isNotEmpty())
            require(value("workspaceCallLink").isEmpty() || value("callLink").isEmpty())
            val rawWorkspaceLink = value("workspaceCallLink").ifBlank { value("callLink") }
            val rawMode = value("mode").equals("raw", true)
            val workspace = if (source == VKHashSource.WORKSPACE) {
                require(!rawMode)
                requireNotNull(WorkspaceCallLink.validated(rawWorkspaceLink))
            } else {
                require(rawWorkspaceLink.isBlank())
                ""
            }
            require(key.size == 32)
            DeviceEnrollmentLink(
                name = value("name").ifBlank { "Shadow Link" }.take(100),
                peer = peer,
                workers = (value("workers").toIntOrNull() ?: 30).coerceIn(1, 128),
                rawMode = rawMode,
                rawPort = (value("rawPort").toIntOrNull() ?: 56003).coerceIn(1, 65535),
                vkSource = source,
                workspaceCallLink = workspace,
                hashes = hashes,
                brokerUrl = broker,
                invitationId = invitation,
                statsToken = stats,
                token = token,
                expiresAt = expiry,
                vkKey = key,
            )
        }.getOrNull()

        private fun parseQuery(query: String): Map<String, String> = query.split('&')
            .filter(String::isNotBlank)
            .map { item ->
                val parts = item.split('=', limit = 2)
                decode(parts[0]).lowercase() to decode(parts.getOrElse(1) { "" })
            }.let { pairs -> pairs.toMap().also { require(it.size == pairs.size) } }

        private fun decode(value: String): String = URLDecoder.decode(value, Charsets.UTF_8.name())
    }
}

class DeviceEnrollmentFailure(
    val reason: Reason,
    cause: Throwable? = null,
) : IllegalStateException(messageFor(reason), cause) {
    enum class Reason { UNAVAILABLE, INVALID_LINK, INVALID_REPLY, EXPIRED, USED, LIMIT, DENIED, UNSUPPORTED, UPGRADE_REQUIRED, VK_TRANSFER, PROFILE_CHANGED, ACCOUNT_CONFLICT }

    companion object {
        private fun messageFor(reason: Reason): String = when (reason) {
            Reason.UNAVAILABLE -> "Сервер добавления устройства недоступен. Проверьте интернет и повторите."
            Reason.INVALID_LINK -> "QR добавления устройства повреждён или содержит неподдерживаемые параметры."
            Reason.INVALID_REPLY -> "Сервер вернул некорректный ответ. Устройство не добавлено."
            Reason.EXPIRED -> "Срок действия QR истёк. Создайте новый QR на уже подключённом устройстве."
            Reason.USED -> "Этот QR уже использован другим устройством. Создайте новый."
            Reason.LIMIT -> "Свободных мест нет. Администратору нужно увеличить лимит устройств или отвязать старое."
            Reason.DENIED -> "Сервер не разрешил добавление устройства. Проверьте доступ профиля у администратора."
            Reason.UNSUPPORTED -> "Сервер ещё не поддерживает добавление устройства. Обновите серверную часть."
            Reason.UPGRADE_REQUIRED -> "Для синхронизации QR-входа обновите приложение на связанном устройстве. Сохранённые аккаунты и хеши не изменены."
            Reason.PROFILE_CHANGED -> "Подключение изменилось или найдено несколько подходящих профилей. Проверьте адрес и список подключений."
            Reason.ACCOUNT_CONFLICT -> "Не удалось подтвердить совпадение VK-аккаунтов. Проверьте выбранный аккаунт на обоих устройствах. Личные хеши сохранены."
            Reason.VK_TRANSFER -> "Не удалось безопасно перенести вход VK и личные хеши. Создайте новый QR на исходном устройстве."
        }

        internal fun fromServer(failure: ServerVKFailure): DeviceEnrollmentFailure = DeviceEnrollmentFailure(
            when (failure.code) {
                "enrollment_expired" -> Reason.EXPIRED
                "enrollment_used" -> Reason.USED
                "device_limit" -> Reason.LIMIT
                "unauthorized", "device_bound", "access_expired", "access_disabled", "traffic_limit" -> Reason.DENIED
                "unsupported", "invalid_request" -> Reason.UNSUPPORTED
                "sync_upgrade_required" -> Reason.UPGRADE_REQUIRED
                "invalid_reply" -> Reason.INVALID_REPLY
                else -> Reason.UNAVAILABLE
            },
            failure,
        )
    }
}

internal data class VKEnrollmentBundle(
    val version: Int,
    val personalHashes: List<String>,
    val cookie: Cookie?,
    val callToken: CallToken?,
    val identity: Identity?,
    val browserProfile: BrowserProfile?,
    val apiSession: ApiSession? = null,
    val syncID: String? = null,
    val syncKey: String? = null,
) {
    data class Cookie(val header: String, val expiresAt: Long)
    data class CallToken(val token: String, val expiresAt: Long)
    data class Identity(val displayName: String, val userID: String?)
    data class BrowserProfile(val device: String, val browserFP: String, val userAgent: String, val capturedAt: Long)
    data class ApiSession(
        val token: String,
        val userID: String,
        val displayName: String,
        val expiresAt: Double?,
        val verifiedAt: Double,
    ) {
        fun toStored(): VkApiSession = VkApiSession(
            token = token,
            userID = userID,
            displayName = displayName,
            expiresAtSeconds = expiresAt?.plus(SWIFT_REFERENCE_TO_UNIX_SECONDS),
            verifiedAtSeconds = verifiedAt + SWIFT_REFERENCE_TO_UNIX_SECONDS,
        )

        companion object {
            fun fromStored(value: VkApiSession): ApiSession = ApiSession(
                token = value.token,
                userID = value.userID,
                displayName = value.displayName,
                expiresAt = value.expiresAtSeconds?.minus(SWIFT_REFERENCE_TO_UNIX_SECONDS),
                verifiedAt = value.verifiedAtSeconds - SWIFT_REFERENCE_TO_UNIX_SECONDS,
            )
        }
    }

    fun toJson(includeSyncFields: Boolean = true): ByteArray = JSONObject().apply {
        put("version", version)
        put("personalHashes", org.json.JSONArray(personalHashes))
        cookie?.let { put("cookie", JSONObject().put("header", it.header).put("expiresAt", it.expiresAt)) }
        callToken?.let { put("callToken", JSONObject().put("token", it.token).put("expiresAt", it.expiresAt)) }
        identity?.let { put("identity", JSONObject().put("displayName", it.displayName).apply {
            it.userID?.let { value -> put("userID", value) }
        }) }
        browserProfile?.let { put("browserProfile",
            JSONObject().put("device", it.device).put("browserFP", it.browserFP)
                .put("userAgent", it.userAgent).put("capturedAt", it.capturedAt)
        ) }
        apiSession?.let { api ->
            put("apiSession", JSONObject()
                .put("token", api.token)
                .put("userID", api.userID)
                .put("displayName", api.displayName)
                .put("verifiedAt", api.verifiedAt)
                .apply { api.expiresAt?.let { put("expiresAt", it) } })
        }
        if (includeSyncFields) {
            syncID?.let { put("syncID", it) }
            syncKey?.let { put("syncKey", it) }
        }
    }.toString().toByteArray(Charsets.UTF_8)

    fun withoutSyncFields(): VKEnrollmentBundle = copy(syncID = null, syncKey = null)

    fun replacingHashes(hashes: List<String>): VKEnrollmentBundle =
        copy(personalHashes = hashes, syncID = null, syncKey = null)

    fun sessionOnly(): VKEnrollmentBundle = replacingHashes(emptyList())

    /** Expiry is not a user logout; normalize all merge inputs at the same instant. */
    fun syncNormalized(nowSeconds: Long = System.currentTimeMillis() / 1_000L): VKEnrollmentBundle {
        if (apiSession != null) {
            return copy(syncID = null, syncKey = null)
                .validated(nowSeconds, requireFreshSession = false)
        }
        val validCookie = cookie?.takeIf { it.expiresAt > nowSeconds + 30L }
        val validToken = callToken?.takeIf { validCookie != null && it.expiresAt > nowSeconds + 30L }
        return copy(
            cookie = validCookie,
            callToken = validToken,
            identity = identity.takeIf { validCookie != null },
            syncID = null,
            syncKey = null,
        ).validated(nowSeconds)
    }

    fun validated(
        nowSeconds: Long = System.currentTimeMillis() / 1_000L,
        requireFreshSession: Boolean = true,
    ): VKEnrollmentBundle {
        val hashPattern = Regex("^[A-Za-z0-9_-]{8,512}$")
        if (version != (if (apiSession == null) 1 else 2) || personalHashes.size > VkRoomPool.MAX || personalHashes.distinct().size != personalHashes.size ||
            personalHashes.any { !hashPattern.matches(it) }
        ) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        apiSession?.let { api ->
            val stored = api.toStored()
            if (!stored.hasValidStructure() || (requireFreshSession && !stored.isUsable(nowSeconds)) ||
                cookie != null || callToken != null || browserProfile != null ||
                identity?.userID != api.userID || identity.displayName != api.displayName
            ) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        }
        cookie?.let {
            if (!VkCookieHeader.isComplete(it.header) || it.header.toByteArray().size > 32_768 ||
                it.expiresAt <= if (requireFreshSession) nowSeconds + 30L else 0L
            ) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            }
        }
        if (cookie == null && (callToken != null || (identity != null && apiSession == null))) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        }
        callToken?.let {
            if (it.token.isBlank() || it.token.toByteArray().size > 16_384 ||
                it.expiresAt <= if (requireFreshSession) nowSeconds + 30L else 0L
            ) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            }
        }
        identity?.let {
            val name = it.displayName.trim()
            if (name.length !in 2..120 || (it.userID?.length ?: 0) > 64 || it.userID?.toLongOrNull()?.let { id -> id <= 0L } == true) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            }
        }
        browserProfile?.let {
            if (it.device.toByteArray().size > 32_768 || it.browserFP.toByteArray().size > 32_768 ||
                it.userAgent.toByteArray().size > 2_048
            ) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        }
        if ((syncID == null) != (syncKey == null)) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        syncID?.let { id ->
            if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id.lowercase() || id != id.lowercase() ||
                decodeBase64Url(syncKey.orEmpty()).size != 32
            ) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        }
        return this
    }

    companion object {
        internal fun activePersonalHashes(profile: ConnectionProfile): List<String> {
            if (profile.vkHashSource != VKHashSource.PERSONAL) return emptyList()
            val hashes = VkRoomPool.parse(profile.personalRoomHashes)
            if (!VkRoomPool.isValid(hashes)) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            return hashes
        }

        fun current(context: Context, profile: ConnectionProfile): VKEnrollmentBundle {
            val hashes = activePersonalHashes(profile)
            VkApiSessionStore(context).load()?.let { api ->
                return VKEnrollmentBundle(
                    version = 2,
                    personalHashes = hashes,
                    cookie = null,
                    callToken = null,
                    identity = Identity(api.displayName, api.userID),
                    browserProfile = null,
                    apiSession = ApiSession.fromStored(api),
                ).validated(requireFreshSession = false)
            }
            val store = VkSessionStore(context)
            val header = store.cookieHeader()
            val expiry = store.exportCookieExpirySeconds()
            val cookie = if (header.isNotBlank() && expiry != null) Cookie(header, expiry) else null
            val storedToken = cookie?.let { store.exportCallToken() }
            val token = storedToken?.let { CallToken(it.token, it.expiresAtSeconds) }
            val identity = cookie?.let {
                store.accountLabel()?.let { label -> Identity(label, store.accountId()?.toString()) }
            }
            return VKEnrollmentBundle(1, hashes, cookie, token, identity, VKTransferBrowserProfileStore.load(context)).validated()
        }

        fun fromJson(
            clear: ByteArray,
            requireFreshSession: Boolean = true,
        ): VKEnrollmentBundle {
            if (clear.size > 96 * 1024) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            try {
                val value = JSONObject(clear.toString(Charsets.UTF_8))
                val array = value.getJSONArray("personalHashes")
                val hashes = (0 until array.length()).map { array.getString(it) }
                val cookie = value.optJSONObject("cookie")?.let { Cookie(it.getString("header"), it.getLong("expiresAt")) }
                val token = value.optJSONObject("callToken")?.let { CallToken(it.getString("token"), it.getLong("expiresAt")) }
                val identity = value.optJSONObject("identity")?.let {
                    Identity(it.getString("displayName"), it.optString("userID").takeIf(String::isNotBlank))
                }
                val browser = value.optJSONObject("browserProfile")?.let {
                    BrowserProfile(it.getString("device"), it.getString("browserFP"), it.getString("userAgent"), it.getLong("capturedAt"))
                }
                val api = value.optJSONObject("apiSession")?.let {
                    ApiSession(
                        token = it.getString("token"),
                        userID = it.getString("userID"),
                        displayName = it.getString("displayName"),
                        expiresAt = if (it.has("expiresAt") && !it.isNull("expiresAt")) it.getDouble("expiresAt") else null,
                        verifiedAt = it.getDouble("verifiedAt"),
                    )
                }
                return VKEnrollmentBundle(
                    value.getInt("version"), hashes, cookie, token, identity, browser,
                    api,
                    value.optString("syncID").takeIf(String::isNotBlank),
                    value.optString("syncKey").takeIf(String::isNotBlank),
                ).validated(requireFreshSession = requireFreshSession)
            } catch (failure: DeviceEnrollmentFailure) {
                throw failure
            } catch (_: Exception) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            }
        }

        private const val SWIFT_REFERENCE_TO_UNIX_SECONDS = 978_307_200.0
    }
}

internal object VKEnrollmentCrypto {
    private const val AAD_PREFIX = "shadowlink-vk-transfer-v1:"
    data class Sealed(val payload: String, val key: ByteArray)

    fun seal(
        bundle: VKEnrollmentBundle,
        invitationId: String,
        key: ByteArray = ByteArray(32).also(SecureRandom()::nextBytes),
        nonce: ByteArray = ByteArray(12).also(SecureRandom()::nextBytes),
    ): Sealed {
        if (key.size != 32 || nonce.size != 12) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        val clear = bundle.validated().toJson()
        if (clear.size > 95 * 1024) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad(invitationId))
            Sealed(encodeBase64Url(nonce + cipher.doFinal(clear)), key.copyOf())
        } catch (_: Exception) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        }
    }

    fun open(payload: String, key: ByteArray, invitationId: String): VKEnrollmentBundle {
        if (key.size != 32 || payload.length > 128 * 1024) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        return try {
            val combined = decodeBase64Url(payload)
            if (combined.size !in 28..131_072) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, combined.copyOfRange(0, 12)))
            cipher.updateAAD(aad(invitationId))
            VKEnrollmentBundle.fromJson(cipher.doFinal(combined, 12, combined.size - 12))
        } catch (failure: DeviceEnrollmentFailure) {
            throw failure
        } catch (_: Exception) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        }
    }

    private fun aad(invitationId: String): ByteArray {
        val normalized = UUID.fromString(invitationId).toString().lowercase()
        return "$AAD_PREFIX$normalized".toByteArray(Charsets.UTF_8)
    }
}

internal object VKTransferBrowserProfileStore {
    private const val FILE_NAME = "vk_profile.json"

    fun load(context: Context): VKEnrollmentBundle.BrowserProfile? = runCatching {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile || file.length() !in 1..65_536) return null
        val value = JSONObject(file.readText())
        val device = value.optString("device").ifBlank { value.optString("device_json") }
        val fp = value.optString("browserFP").ifBlank { value.optString("browser_fp") }
        val ua = value.optString("userAgent").ifBlank { value.optString("user_agent") }
        if (device.isBlank() && fp.isBlank() && ua.isBlank()) return null
        VKEnrollmentBundle.BrowserProfile(device, fp, ua, value.optLong("capturedAt", System.currentTimeMillis() / 1_000L))
    }.getOrNull()

    fun save(context: Context, profile: VKEnrollmentBundle.BrowserProfile?): Boolean {
        if (profile == null) return true
        return runCatching {
            val destination = File(context.filesDir, FILE_NAME)
            val temp = File(context.filesDir, "$FILE_NAME.enrollment.tmp")
            val value = JSONObject().put("device_json", profile.device).put("browser_fp", profile.browserFP)
                .put("user_agent", profile.userAgent).put("captured_at", profile.capturedAt)
            temp.writeText(value.toString())
            if (!temp.renameTo(destination)) {
                destination.writeText(temp.readText())
                temp.delete()
            }
            true
        }.getOrDefault(false)
    }

    fun snapshot(context: Context): ByteArray? = runCatching {
        File(context.filesDir, FILE_NAME).takeIf { it.isFile && it.length() <= 65_536 }?.readBytes()
    }.getOrNull()

    fun restore(context: Context, snapshot: ByteArray?) {
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (snapshot == null) file.delete() else file.writeBytes(snapshot)
        }
    }
}

internal data class DeviceEnrollmentResult(val profile: ConnectionProfile, val bundle: VKEnrollmentBundle)

internal object DeviceEnrollmentClient {
    private val tokenPattern = Regex("^[A-Za-z0-9_-]{32,128}$")

    fun brokerUrl(profile: ConnectionProfile): String? {
        profile.serverVK.endpoint.takeIf { ServerVKClient.managedEndpoint(it, profile.peer) != null }?.let { return it }
        return ServerVKClient.defaultEndpoint(profile.peer)
    }

    internal data class EnrollmentSource(val source: VKHashSource, val workspace: String, val hashes: List<String>)

    internal fun enrollmentSource(profile: ConnectionProfile, rawMode: Boolean, global: String): EnrollmentSource {
        val source = ManagedVkPolicyResolver.resolveRequestedSource(
            profile.vkHashSource, VKHashSource.fromStored(profile.serverVK.managedSource)
        ).takeUnless { it == VKHashSource.UNSPECIFIED } ?: VKHashSource.PROVIDED
        val workspace = if (source == VKHashSource.WORKSPACE) {
            require(!rawMode) { "Для WorkSpace выберите режим WG." }
            requireNotNull(WorkspaceCallLink.validated(profile.workspaceCallLink)) {
                "Сначала создайте звонок WorkSpace или вставьте ссылку на него."
            }
        } else ""
        val hashes = if (source == VKHashSource.PROVIDED) {
            val values = VkRoomPool.parse(profile.effectiveVkHashes(global))
            require(values.size in 1..4 && values.all { it.matches(Regex("^[A-Za-z0-9_-]{8,512}$")) }) {
                "Для передачи профиля укажите от одной до четырёх ссылок VK."
            }
            values
        } else emptyList()
        return EnrollmentSource(source, workspace, hashes)
    }

    suspend fun create(context: Context, profile: ConnectionProfile, serverDtlsPort: Int): DeviceEnrollmentLink {
        if (profile.invitationId.isBlank() || profile.guestStatsToken.isBlank() || profile.password.isBlank()) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.DENIED)
        }
        val endpoint = brokerUrl(profile) ?: throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.DENIED)
        val settings = SettingsStore(context)
        val rawMode = settings.connectionMode.first() == SettingsStore.CONNECTION_MODE_RAWTUN
        val (source, workspace, hashes) = enrollmentSource(profile, rawMode, settings.globalVkHashes.first())
        require(runCatching { UUID.fromString(profile.invitationId) }.isSuccess && tokenPattern.matches(profile.guestStatsToken)) {
            "Проверьте данные приглашения профиля."
        }
        val deviceId = profile.serverVK.deviceId.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
            ?: DeviceIdentity.stableUuid(context)
        val connection = ServerVKConnection(profile.peer, endpoint, profile.password, deviceId, profile.serverVK.hashList())
        try {
            ServerVKClient.request(connection, operation = "enroll_check")
        } catch (failure: ServerVKFailure) {
            throw DeviceEnrollmentFailure.fromServer(failure)
        }
        val sync = ProfileSyncCoordinator.prepareEnrollment(context, ProfilesStore(context), profile)
        val transfer = VKEnrollmentCrypto.seal(
            sync.baseline.copy(syncID = sync.syncID, syncKey = sync.key),
            profile.invitationId,
        )
        val enrollmentSchema = if (sync.brokerSupportsV2 == true) {
            maxOf(sync.syncSchema ?: 1, sync.baseline.version)
        } else null
        val reply = try {
            ServerVKClient.request(
                connection,
                operation = "enroll_create",
                enrollmentPayload = transfer.payload,
                syncSchema = enrollmentSchema,
            )
        } catch (failure: ServerVKFailure) {
            throw DeviceEnrollmentFailure.fromServer(failure)
        }
        if (!tokenPattern.matches(reply.enrollmentToken) || reply.enrollmentExpiresAt <= System.currentTimeMillis() / 1_000L) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        }
        if (enrollmentSchema == 2 && (reply.syncSupportedSchema != 2 || reply.syncSchema != 2)) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.UPGRADE_REQUIRED)
        }
        val link = DeviceEnrollmentLink(
            name = profile.name,
            peer = PeerAddress.ensurePort(profile.peer, serverDtlsPort),
            workers = profile.workersPerHash,
            rawMode = rawMode,
            rawPort = profile.serverRawPort.takeIf { it > 0 } ?: 56003,
            vkSource = source,
            workspaceCallLink = workspace,
            hashes = hashes,
            brokerUrl = endpoint,
            invitationId = profile.invitationId.lowercase(),
            statsToken = profile.guestStatsToken,
            token = reply.enrollmentToken,
            expiresAt = reply.enrollmentExpiresAt,
            vkKey = transfer.key,
        )
        return DeviceEnrollmentLink.parse(buildUri(link))
            ?: throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
    }

    suspend fun redeem(context: Context, link: DeviceEnrollmentLink, existing: ConnectionProfile? = null): DeviceEnrollmentResult =
        redeemWithDevice(link, existing?.serverVK?.deviceId?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
            ?: DeviceIdentity.stableUuid(context), existing) { connection ->
            ServerVKClient.request(connection, operation = "enroll_redeem", enrollmentToken = link.token)
        }

    internal suspend fun redeemWithDevice(
        link: DeviceEnrollmentLink,
        deviceId: String,
        existing: ConnectionProfile? = null,
        requester: suspend (ServerVKConnection) -> ServerVKReply,
    ): DeviceEnrollmentResult {
        if (link.expiresAt <= System.currentTimeMillis() / 1_000L) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.EXPIRED)
        if (ServerVKClient.managedEndpoint(link.brokerUrl, link.peer) == null || runCatching { UUID.fromString(deviceId) }.isFailure) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_LINK)
        }
        if (existing != null && findExisting(listOf(existing), link) == null) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED)
        }
        val reply = try {
            requester(ServerVKConnection(link.peer, link.brokerUrl, "", deviceId, emptyList()))
        } catch (failure: DeviceEnrollmentFailure) {
            throw failure
        } catch (failure: ServerVKFailure) {
            throw DeviceEnrollmentFailure.fromServer(failure)
        }
        val payload = reply.enrollmentPayload.takeIf(String::isNotBlank)
            ?: throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.VK_TRANSFER)
        val bundle = VKEnrollmentCrypto.open(payload, link.vkKey, link.invitationId)
        val replySchema = reply.syncSchema ?: 1
        if (bundle.version > replySchema || (replySchema >= 2 && reply.syncSupportedSchema != 2)) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.UPGRADE_REQUIRED)
        }
        return DeviceEnrollmentResult(profileFromReply(link, deviceId, reply, bundle, existing), bundle)
    }

    internal fun profileFromReply(
        link: DeviceEnrollmentLink,
        deviceId: String,
        reply: ServerVKReply,
        bundle: VKEnrollmentBundle,
        existing: ConnectionProfile? = null,
    ): ConnectionProfile {
        val password = reply.enrollmentPassword
        if (password.isBlank() || password.length > 128) throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        val source = ManagedVkPolicyResolver.resolveRequestedSource(link.vkSource, reply.source)
        if (source !in setOf(VKHashSource.PERSONAL, VKHashSource.SERVER, VKHashSource.CATALOG, VKHashSource.PROVIDED, VKHashSource.WORKSPACE)) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        }
        val hashes = when (source) {
            VKHashSource.CATALOG -> reply.catalogHashes
            VKHashSource.PROVIDED -> link.hashes
            VKHashSource.PERSONAL -> bundle.personalHashes
            VKHashSource.WORKSPACE -> emptyList()
            else -> emptyList()
        }
        // Personal rooms use the encrypted bundle limit. Provided links retain
        // their QR limit. Only broker-assigned pools use the advertised limit.
        val poolLimit = VkRoomPool.effectiveLimit(reply.roomPoolLimit ?: 0)
        if (source == VKHashSource.CATALOG && hashes.size !in 1..poolLimit) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        }
        val serverHashes = reply.assignedHashes.takeIf { source == VKHashSource.SERVER }.orEmpty()
        // enroll_redeem returns the assignment only. The first managed refresh
        // obtains the device's pool. Never borrow the sender's assigned rooms.
        if (serverHashes.isNotEmpty() && !VkRoomPool.isReady(serverHashes, poolLimit)) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        }
        val workspaceLink = if (source == VKHashSource.WORKSPACE) {
            if (link.rawMode || link.hashes.isNotEmpty() || link.workspaceCallLink.isBlank()) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
            }
            WorkspaceCallLink.validated(link.workspaceCallLink)
                ?: throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        } else ""
        val incoming = ConnectionProfile(
            id = existing?.id ?: UUID.randomUUID().toString(), name = link.name, peer = link.peer,
            vkHashes = hashes.joinToString(","), workersPerHash = link.workers,
            listenPort = existing?.listenPort ?: 9000, password = password,
            trafficMb = existing?.trafficMb ?: 0.0, groupId = existing?.groupId.orEmpty(), useGlobalHashes = false,
            serverRawPort = link.rawPort.takeIf { link.rawMode } ?: 0,
            invitationId = link.invitationId, guestStatsToken = link.statsToken,
            vkAuthorizationMode = if (source == VKHashSource.CATALOG || source == VKHashSource.PERSONAL) VKAuthorizationMode.AUTHORIZED else VKAuthorizationMode.AUTOMATIC,
            vkHashSource = source, personalVkHashes = bundle.personalHashes.joinToString(","),
            workspaceCallLink = workspaceLink,
            serverVK = ServerVKSettings(
                endpoint = link.brokerUrl, enabled = source == VKHashSource.SERVER && serverHashes.isNotEmpty(),
                hashes = serverHashes.joinToString(","), deviceId = deviceId,
                catalogHashes = reply.catalogHashes.takeIf { reply.source == VKHashSource.CATALOG || source == VKHashSource.CATALOG }.orEmpty().joinToString(","),
                assignmentId = reply.assignmentId, managedSource = reply.source.takeUnless { it == VKHashSource.UNSPECIFIED }?.storedValue ?: source.storedValue,
                clientProtocol = reply.clientProtocol, bootstrapVersion = reply.bootstrapVersion,
                roomPoolLimit = reply.roomPoolLimit ?: 0,
                lastSyncAt = System.currentTimeMillis(),
            ),
        )
        if (existing == null) return incoming
        if (findExisting(listOf(existing), link) == null) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED)
        }
        val personal = existing.personalRoomHashes
        val selected = when {
            existing.vkHashSource == VKHashSource.WORKSPACE && !link.rawMode -> VKHashSource.WORKSPACE
            existing.vkHashSource == VKHashSource.PERSONAL -> VKHashSource.PERSONAL
            existing.vkHashSource == reply.source && reply.source in setOf(VKHashSource.SERVER, VKHashSource.CATALOG) ->
                reply.source
            else -> source
        }
        val localRoom = WorkspaceCallLink.validated(existing.workspaceCallLink)
        val activeHashes = when (selected) {
            VKHashSource.PERSONAL -> personal.ifBlank { bundle.personalHashes.joinToString(",") }
            VKHashSource.WORKSPACE, VKHashSource.SERVER -> ""
            VKHashSource.CATALOG -> reply.catalogHashes.joinToString(",")
            else -> incoming.vkHashes
        }
        if (selected == VKHashSource.CATALOG && reply.catalogHashes.size !in 1..poolLimit) {
            throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.INVALID_REPLY)
        }
        return incoming.copy(
            name = existing.name, technicalSettingsLocked = existing.technicalSettingsLocked,
            managedSubId = existing.managedSubId, managedConfigRevision = existing.managedConfigRevision,
            vkAuthorizationMode = existing.vkAuthorizationMode, diagKey = existing.diagKey,
            vkHashSource = selected, vkHashes = activeHashes,
            personalVkHashes = if (selected == VKHashSource.PERSONAL) activeHashes else personal,
            workspaceCallLink = localRoom ?: incoming.workspaceCallLink,
        )
    }

    suspend fun storeResult(context: Context, profilesStore: ProfilesStore, result: DeviceEnrollmentResult, previous: ConnectionProfile?) {
        ProfileSyncCoordinator.installEnrollment(context, profilesStore, result, previous)
        profilesStore.getProfileOnce(result.profile.id)?.let { VKLocalRoomArchive.record(context, it) }
    }

    fun findExisting(profiles: List<ConnectionProfile>, link: DeviceEnrollmentLink): ConnectionProfile? =
        enrollmentTarget(profiles, link.invitationId, link.peer)?.also {
            if (it.vkHashSource == VKHashSource.WORKSPACE && link.rawMode) {
                throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED)
            }
        }

    internal fun enrollmentTarget(profiles: List<ConnectionProfile>, invitation: String, peer: String): ConnectionProfile? {
        val matches = profiles.filter {
            !it.isolatedSubscriptionSync && it.invitationId.equals(invitation, ignoreCase = true)
        }
        if (matches.isEmpty()) return null
        return matches.singleOrNull()?.takeIf { it.peer.trim().equals(peer.trim(), ignoreCase = true) }
            ?: throw DeviceEnrollmentFailure(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED)
    }

    fun buildUri(link: DeviceEnrollmentLink): String {
        val fields = mutableListOf(
            "v" to "1", "name" to link.name, "peer" to link.peer,
            "workers" to link.workers.toString(), "mode" to if (link.rawMode) "raw" else "wg",
            "vkSource" to link.vkSource.storedValue, "broker" to link.brokerUrl,
            "invitationID" to link.invitationId, "statsToken" to link.statsToken,
            "token" to link.token, "expiresAt" to link.expiresAt.toString(), "vkKey" to encodeBase64Url(link.vkKey),
        )
        if (link.rawMode) fields += "rawPort" to link.rawPort.toString()
        if (link.vkSource == VKHashSource.WORKSPACE) fields += "workspaceCallLink" to link.workspaceCallLink
        if (link.hashes.isNotEmpty()) fields += "hashes" to link.hashes.joinToString(",")
        return "qwdtt://enroll?" + fields.joinToString("&") { (key, value) -> encode(key) + "=" + encode(value) }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}

internal fun encodeBase64Url(value: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value)

internal fun decodeBase64Url(value: String): ByteArray {
    if (value.isBlank() || !value.matches(Regex("^[A-Za-z0-9_-]+$"))) return ByteArray(0)
    return runCatching { Base64.getUrlDecoder().decode(value) }.getOrDefault(ByteArray(0))
}
