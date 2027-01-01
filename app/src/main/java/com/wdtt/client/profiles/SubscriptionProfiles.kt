package com.wdtt.client

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class SubscriptionAddition(val subscription: ProfileSubscription, val updated: Boolean)

// The two add forms can be backed by different ProfilesStore instances.
// Reserve only this exact URL while looking it up and committing its result.
internal object SubscriptionAdder {
    private val pending = ConcurrentHashMap.newKeySet<String>()

    suspend fun submit(
        rawUrl: String,
        approval: SubscriptionAddressChange?,
        saved: suspend () -> List<ProfileSubscription>,
        create: suspend (String) -> ProfileSubscription,
        refresh: suspend (ProfileSubscription) -> ProfileSubscription,
    ): SubscriptionAddition {
        val url = rawUrl.trim()
        require(url.isNotEmpty()) { "Укажите адрес подписки" }
        check(pending.add(url)) { "Эта подписка уже загружается" }
        try {
            val matches = saved().filter { it.url.trim() == url }
            check(matches.size <= 1) {
                "Сохранено несколько подписок с этой ссылкой. Выберите нужную в разделе «Подписки» и нажмите «Обновить»."
            }
            val existing = matches.singleOrNull()
            check(approval == null || existing?.groupId == approval.groupId) {
                "Подписка изменилась или удалена. Повторите попытку."
            }
            return if (existing == null) SubscriptionAddition(create(url), updated = false)
            else SubscriptionAddition(refresh(existing), updated = true)
        } finally {
            pending.remove(url)
        }
    }
}

// Only the folder identifies a live subscription. Standalone invitations may
// have a managedSubId, and detached copies keep their technical restrictions.
internal fun ConnectionProfile.subscriptionIn(subscriptions: List<ProfileSubscription>): ProfileSubscription? =
    if (groupId.isBlank()) null else subscriptions.firstOrNull { it.groupId == groupId }

internal inline fun requireLocalIdentityChange(
    currentGroup: String,
    targetGroup: String,
    isSubscription: (String) -> Boolean,
) {
    require(!isSubscription(currentGroup)) { "Название и группу задаёт подписка" }
    require(!isSubscription(targetGroup)) { "В папку подписки нельзя добавлять профили вручную" }
}

internal const val LEGACY_PASSWORD_CHANGE =
    "В подписке изменился пароль без ID пользователя. Чтобы сохранить личные ссылки, оставьте старые подключения отдельными копиями. Новые подключения их не получат."

private fun ConnectionProfile.hasLegacyIdentity(): Boolean =
    listOf(invitationId, managedSubId).all { it.isBlank() || it.trim().equals("null", true) }

internal class DuplicateSubscriptionProfile : IllegalStateException(
    "В подписке обнаружены дублирующиеся подключения. Ваши настройки сохранены. Обратитесь к администратору."
)

// Use the very same identity for duplicate detection and ownership matching.
// Never include it in an error message: the legacy form contains a password.
private fun identity(p: ConnectionProfile): List<String>? {
    val invitation = p.invitationId.trim().lowercase().takeUnless { it == "null" }.orEmpty()
    val managed = p.managedSubId.trim().takeUnless { it.equals("null", true) }.orEmpty()
    return when {
        invitation.isNotEmpty() || managed.isNotEmpty() -> listOf("identified", invitation, managed)
        p.peer.isNotBlank() && p.password.isNotBlank() -> listOf("legacy", p.peer.trim().lowercase(), p.password)
        else -> null
    }
}

private fun requireUniqueProfiles(incoming: List<ConnectionProfile>) {
    val seen = HashSet<List<String>>()
    for (profile in incoming) {
        val key = identity(profile) ?: continue
        if (!seen.add(key)) throw DuplicateSubscriptionProfile()
    }
}

/** When the account is unknown, the only safe copy is the old record with
 * its original credentials. A background refresh cannot authorize this. */
internal fun legacySubscriptionCopies(
    previous: List<ConnectionProfile>,
    incoming: List<ConnectionProfile>,
    confirmed: Boolean,
): List<ConnectionProfile> {
    // A malformed batch must never trigger the "save old copies" prompt.
    requireUniqueProfiles(incoming)
    val legacy = incoming.filter { it.hasLegacyIdentity() }.groupBy { it.peer.trim().lowercase() }
    return previous.mapNotNull { old ->
        if (!old.hasLegacyIdentity() || old.password.isBlank()) return@mapNotNull null
        val peers = legacy[old.peer.trim().lowercase()] ?: return@mapNotNull null
        if (peers.any { it.password == old.password }) return@mapNotNull null
        if (old.personalVkHashes.isBlank() && !(old.vkHashSource == VKHashSource.PERSONAL && old.vkHashes.isNotBlank()) &&
            WorkspaceCallLink.validated(old.workspaceCallLink) == null) return@mapNotNull null
        check(confirmed) { LEGACY_PASSWORD_CHANGE }
        old.copy(groupId = "", technicalSettingsLocked = true, name = "${old.name} — до обновления")
    }
}

internal data class SubscriptionMove(val profileId: String, val from: String, val to: String)

internal class SubscriptionAddressChange(
    val groupId: String,
    val moves: Set<SubscriptionMove>,
) : IllegalStateException("Изменился адрес сервера. Нажмите «Обновить», чтобы проверить изменения.") {
    val details: String get() = moves.joinToString("\n\n") {
        "Старый адрес\n${it.from}\nНовый адрес\n${it.to}"
    } + "\n\nОбновить подписку и сохранить личные настройки?"
}

/** Match both ways. A shared address, name or duplicated feed entry cannot
 * select one user's locally stored rooms on behalf of another user. */
internal fun subscriptionReplacements(
    groupId: String,
    previous: List<ConnectionProfile>,
    incoming: List<ConnectionProfile>,
    approvedMove: SubscriptionAddressChange? = null,
): List<ConnectionProfile> {
    requireUniqueProfiles(incoming)
    val indexed = previous.groupBy(::identity)

    val matched = incoming.map { p ->
        val key = identity(p)
        if (key != null) indexed[key]?.singleOrNull() else null
    }
    // Compare the configured endpoints only. A DNS change does not change the peer.
    val moves = incoming.indices.mapNotNull { i ->
        val old = matched[i] ?: return@mapNotNull null
        val from = old.peer.trim().lowercase()
        val to = incoming[i].peer.trim().lowercase()
        if (from == to) return@mapNotNull null
        require(listOf(from, to).all { peer -> peer.isNotEmpty() && peer.none {
            it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT || it in "/?#@"
        } }) { "Некорректный адрес сервера" }
        SubscriptionMove(old.id, from, to)
    }.toSet()
    if (moves.isNotEmpty() && (approvedMove?.groupId != groupId || approvedMove.moves != moves)) {
        throw SubscriptionAddressChange(groupId, moves)
    }
    check(approvedMove == null || moves.isNotEmpty()) { "Подписка изменилась. Обновите её заново." }

    return incoming.mapIndexed { index, p ->
        val old = matched[index]
        if (old == null) return@mapIndexed p.copy(id = UUID.randomUUID().toString(), groupId = groupId, isolatedSubscriptionSync = true)
        val source = ManagedVkPolicyResolver.resolveRequestedSource(old.vkHashSource, p.vkHashSource)
        val local = ManagedVkPolicyResolver.userSelectableSource(old.vkHashSource)
        val personal = old.personalVkHashes.ifBlank {
            old.vkHashes.takeIf { old.vkHashSource == VKHashSource.PERSONAL }.orEmpty()
        }
        val samePeer = old.peer.trim().equals(p.peer.trim(), ignoreCase = true)
        val endpoint = p.serverVK.endpoint.ifBlank { old.serverVK.endpoint.takeIf { samePeer }.orEmpty() }
        val canReuse = samePeer && old.password == p.password && old.serverVK.endpoint == endpoint
        val broker = if (canReuse) old.serverVK else p.serverVK
        val advertised = p.vkHashSource.takeUnless { it == VKHashSource.UNSPECIFIED }?.storedValue
        p.copy(
            id = old.id, groupId = groupId, trafficMb = old.trafficMb,
            workersPerHash = if (samePeer) p.workersPerHash else old.workersPerHash,
            listenPort = if (samePeer) p.listenPort else old.listenPort,
            isolatedSubscriptionSync = old.isolatedSubscriptionSync,
            vkHashSource = source, vkAuthorizationMode = if (local || !samePeer) old.vkAuthorizationMode else p.vkAuthorizationMode,
            vkHashes = when (source) {
                VKHashSource.PERSONAL -> personal
                VKHashSource.WORKSPACE, VKHashSource.SERVER -> ""
                else -> p.vkHashes
            },
            useGlobalHashes = source in setOf(VKHashSource.UNSPECIFIED, VKHashSource.PROVIDED) && p.useGlobalHashes,
            personalVkHashes = personal,
            workspaceCallLink = WorkspaceCallLink.validated(old.workspaceCallLink) ?: p.workspaceCallLink,
            serverVK = broker.copy(
                endpoint = endpoint,
                enabled = source == VKHashSource.SERVER && broker.enabled,
                managedSource = advertised ?: broker.managedSource,
                providedHashes = if (p.vkHashSource == VKHashSource.PROVIDED && !p.useGlobalHashes)
                    validatedProvidedHashes(p.vkHashes) else "",
                catalogHashes = if (p.vkHashSource == VKHashSource.CATALOG) p.vkHashes else broker.catalogHashes,
            ),
            guestStatsToken = p.guestStatsToken.ifBlank { old.guestStatsToken.takeIf { samePeer }.orEmpty() },
        )
    }
}
