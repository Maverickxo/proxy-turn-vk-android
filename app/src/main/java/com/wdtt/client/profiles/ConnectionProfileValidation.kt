package com.wdtt.client

/** Only the device identity survives a move. Rooms and pending operations belong to the old broker. */
internal fun ServerVKSettings.boundToPeer(peer: String): ServerVKSettings {
    if (endpoint.isNotBlank() && ServerVKClient.managedEndpoint(endpoint, peer) == null) {
        return ServerVKSettings(endpoint = ServerVKClient.defaultEndpoint(peer).orEmpty(), deviceId = deviceId)
    }
    if (pendingEndpoint.isNotBlank() && ServerVKClient.managedEndpoint(pendingEndpoint, peer) == null) {
        return copy(pendingRequest = "", pendingEndpoint = "", pendingOperation = "", pendingHash = "")
    }
    return this
}

internal fun ConnectionProfile.boundToServer(): ConnectionProfile {
    val bound = serverVK.boundToPeer(peer)
    if (bound == serverVK) return this
    val moved = serverVK.endpoint != bound.endpoint
    val source = if (moved && vkHashSource == VKHashSource.UNSPECIFIED && serverVK.enabled)
        VKHashSource.SERVER else vkHashSource
    return copy(
        serverVK = bound,
        vkHashSource = source,
        vkHashes = if (moved && (source == VKHashSource.SERVER || source == VKHashSource.CATALOG)) "" else vkHashes,
    )
}

internal fun validatedProvidedHashes(raw: String): String {
    val hashes = VkRoomPool.parse(raw)
    return if (VkRoomPool.isValid(hashes, allowEmpty = false)) hashes.joinToString(",") else ""
}

internal fun ConnectionProfile.assignmentForLocalChoice(): ServerVKSettings {
    val assigned = serverVK.managedSource.ifBlank { vkHashSource.storedValue }
    return serverVK.copy(
        managedSource = assigned,
        providedHashes = when {
            assigned != VKHashSource.PROVIDED.storedValue -> ""
            vkHashSource != VKHashSource.PROVIDED -> serverVK.providedHashes
            useGlobalHashes -> ""
            else -> validatedProvidedHashes(vkHashes)
        },
    )
}

/** Only an explicit user action can replace a local choice with ready-made links. */
internal fun ConnectionProfile.selectProvidedLinks(): ConnectionProfile? {
    if (!ManagedVkPolicyResolver.userSelectableSource(vkHashSource) ||
        serverVK.managedSource != VKHashSource.PROVIDED.storedValue || serverVK.deniedCode.isNotBlank()) return null
    val ready = validatedProvidedHashes(serverVK.providedHashes).ifBlank { return null }
    return copy(
        vkHashSource = VKHashSource.PROVIDED, vkHashes = ready, useGlobalHashes = false,
        personalVkHashes = personalVkHashes.ifBlank { if (vkHashSource == VKHashSource.PERSONAL) vkHashes else "" },
        serverVK = serverVK.copy(enabled = false),
    )
}

/** Build from the profile that the user opened, never a later subscription snapshot. */
internal fun ConnectionProfile.selectWorkspace(raw: String): ConnectionProfile? {
    val room = WorkspaceCallLink.validated(raw) ?: return null
    return copy(
        workspaceCallLink = room,
        vkHashSource = VKHashSource.WORKSPACE,
        useGlobalHashes = false,
        personalVkHashes = personalVkHashes.ifBlank { if (vkHashSource == VKHashSource.PERSONAL) vkHashes else "" },
        serverVK = assignmentForLocalChoice(),
    )
}

internal val ConnectionProfile.personalRoomHashes: String
    get() = personalVkHashes.ifBlank { if (vkHashSource == VKHashSource.PERSONAL) vkHashes else "" }

/** Creating or repairing rooms must not select a different source. */
internal fun ConnectionProfile.withPreparedPersonalRooms(hashes: String): ConnectionProfile {
    require(VkRoomPool.isValid(VkRoomPool.parse(hashes), allowEmpty = false)) { "Некорректные личные ссылки VK" }
    return if (vkHashSource == VKHashSource.PERSONAL) {
        copy(vkHashes = hashes, personalVkHashes = hashes, useGlobalHashes = false)
    } else copy(personalVkHashes = hashes)
}

/** Called only by the explicit choice, after activating this profile's session. */
internal fun ConnectionProfile.selectPreparedPersonalVK(authorized: Boolean): ConnectionProfile? {
    if (!authorized || vkHashSource == VKHashSource.PERSONAL) return null
    val hashes = VkRoomPool.parse(personalVkHashes)
    if (!VkRoomPool.isValid(hashes, allowEmpty = false)) return null
    return copy(
        vkHashes = personalVkHashes,
        useGlobalHashes = false,
        vkHashSource = VKHashSource.PERSONAL,
        serverVK = assignmentForLocalChoice(),
    ).takeIf { it.connectionValidationIssue("") == null }
}

internal val ConnectionProfile.needsWorkspaceRoom: Boolean
    get() = vkHashSource == VKHashSource.WORKSPACE && WorkspaceCallLink.validated(workspaceCallLink) == null

/** Interactive first start only. Stored sessions go through normal renewal.
 * The personal setup screen owns login and room creation for an empty pool. */
internal fun ConnectionProfile.needsFirstVKLogin(hasStored: Boolean): Boolean {
    if (hasStored || serverVK.deniedCode.isNotBlank()) return false
    return when (vkHashSource) {
        VKHashSource.SERVER, VKHashSource.WORKSPACE -> false
        VKHashSource.PERSONAL -> !needsPersonalRooms
        VKHashSource.CATALOG, VKHashSource.PROVIDED -> true
        // Older iOS ready-room invitations do not declare a source.
        VKHashSource.UNSPECIFIED -> !serverVK.enabled && serverVK.managedSource != "server" &&
            !useGlobalHashes && vkHashes.isNotBlank()
    }
}

internal fun ConnectionProfile.matchesConnectionRequest(other: ConnectionProfile?): Boolean =
    other != null && id == other.id && peer == other.peer && password == other.password &&
        invitationId == other.invitationId && managedSubId == other.managedSubId &&
        vkHashSource == other.vkHashSource && workspaceCallLink == other.workspaceCallLink

internal val ConnectionProfile.needsPersonalRooms: Boolean
    get() = vkHashSource == VKHashSource.PERSONAL && VkRoomPool.parse(effectiveVkHashes("")).isEmpty()

/**
 * Returns the first problem that makes a saved profile unsafe to start.
 * Keep this gate beside the model so the home screen and future entry points
 * cannot disagree about whether the Connect action is available.
 */
fun ConnectionProfile.effectiveVkHashes(globalVkHashes: String): String = when (vkHashSource) {
    VKHashSource.SERVER -> serverVK.hashes
    VKHashSource.PERSONAL -> personalVkHashes.ifBlank { vkHashes }
    VKHashSource.CATALOG -> serverVK.catalogHashes.ifBlank { vkHashes }
    VKHashSource.WORKSPACE -> ""
    VKHashSource.PROVIDED -> if (useGlobalHashes) globalVkHashes else vkHashes
    VKHashSource.UNSPECIFIED -> when {
        // Compatibility with profiles saved before vkHashSource existed.
        serverVK.enabled && serverVK.hashList().isNotEmpty() -> serverVK.hashes
        useGlobalHashes -> globalVkHashes
        else -> vkHashes
    }
}

/** Server health is a managed-source concern, never a prerequisite for local VK. */
internal fun VKHashSource.requiresManagedServerStep(): Boolean = when (this) {
    VKHashSource.SERVER, VKHashSource.CATALOG, VKHashSource.UNSPECIFIED -> true
    VKHashSource.PERSONAL, VKHashSource.WORKSPACE, VKHashSource.PROVIDED -> false
}

internal fun ConnectionProfile.hasUsableVkBootstrap(globalVkHashes: String = ""): Boolean {
    if (vkHashSource == VKHashSource.WORKSPACE) return WorkspaceCallLink.validated(workspaceCallLink) != null
    val hashes = VkRoomPool.parse(effectiveVkHashes(globalVkHashes))
    return hashes.isNotEmpty() && hashes.all { it.length >= 16 }
}

fun ConnectionProfile.connectionValidationIssue(
    globalVkHashes: String,
    managedPolicyAlreadySynced: Boolean = false,
): String? {
    if (PeerAddress.host(peer).isBlank()) return "Укажите адрес сервера."
    if (password.isBlank()) return "Укажите пароль подключения."

    // The local source may be stale after an administrator changes it.  Let the
    // service fetch the authoritative policy before deciding whether hashes are
    // missing; otherwise the home button can lock the user out permanently.
    val managed = invitationId.isNotBlank() || serverVK.endpoint.isNotBlank()
    // Explicit local sources must never be blocked by an unavailable or stale
    // managed endpoint. Validate only the source the user selected.
    if (!vkHashSource.requiresManagedServerStep()) {
        if (vkHashSource == VKHashSource.WORKSPACE) {
            return if (WorkspaceCallLink.validated(workspaceCallLink) == null) "Создайте звонок WorkSpace или вставьте ссылку вида https://calls.myteam.mail.ru/join/…" else null
        }
        val localHashes = VkRoomPool.parse(effectiveVkHashes(globalVkHashes))
        if (localHashes.isEmpty()) return "Добавьте хотя бы одну ссылку VK."
        if (localHashes.none { it.length >= 16 }) return "Проверьте формат ссылок VK."
        return null
    }
    if (serverVK.endpoint.isNotBlank() && ServerVKClient.managedEndpoint(serverVK.endpoint, peer) == null)
        return "Адрес управления не соответствует серверу VPN. Обновите параметры подключения."
    if (managed && !managedPolicyAlreadySynced) return null

    if (vkHashSource == VKHashSource.SERVER) {
        val limit = serverVK.effectiveRoomPoolLimit()
        if (serverVK.hashList().isEmpty() || serverVK.hashList().size > limit) {
            return "Сервер не подготовил допустимый набор VK-хешей (до $limit)."
        }
        // A valid assigned VK payload is enough to bootstrap the tunnel. The
        // managed endpoint is reached through that VK transport afterwards.
        return null
    }

    if (vkHashSource == VKHashSource.CATALOG &&
        vkAuthorizationMode == VKAuthorizationMode.ANONYMOUS
    ) return "Для хешей из базы нужен вход в личный VK."

    val source = effectiveVkHashes(globalVkHashes)
    val hashes = source
        .split(Regex("[,;\\s]+"))
        .map(String::trim)
        .filter(String::isNotEmpty)
    if (hashes.isEmpty()) return "Добавьте хотя бы одну ссылку VK."
    if (hashes.none { it.length >= 16 }) return "Проверьте формат ссылок VK."

    return null
}
