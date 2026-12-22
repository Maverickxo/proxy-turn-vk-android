package com.wdtt.client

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
            return if (WorkspaceCallLink.validated(workspaceCallLink) == null) "Укажите ссылку вида https://calls.myteam.mail.ru/join/…" else null
        }
        val localHashes = VkRoomPool.parse(effectiveVkHashes(globalVkHashes))
        if (localHashes.isEmpty()) return "Добавьте хотя бы одну ссылку VK."
        if (localHashes.none { it.length >= 16 }) return "Проверьте формат ссылок VK."
        return null
    }
    if (managed && !managedPolicyAlreadySynced) {
        if (serverVK.endpoint.isNotBlank() && ServerVKClient.endpoint(serverVK.endpoint) == null) {
            return "Проверьте адрес VK сервера."
        }
        return null
    }

    if (vkHashSource == VKHashSource.SERVER) {
        val limit = serverVK.effectiveRoomPoolLimit()
        if (serverVK.hashList().isEmpty() || serverVK.hashList().size > limit) {
            if (!managedPolicyAlreadySynced && ServerVKClient.endpoint(serverVK.endpoint) != null) return null
            return "Сервер не подготовил допустимый набор VK-хешей (до $limit)."
        }
        // A valid assigned VK payload is enough to bootstrap the tunnel. The
        // managed endpoint is reached through that VK transport afterwards.
        return null
    }

    if (vkHashSource == VKHashSource.WORKSPACE) {
        return if (WorkspaceCallLink.validated(workspaceCallLink) == null) "Укажите ссылку вида https://calls.myteam.mail.ru/join/…" else null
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
