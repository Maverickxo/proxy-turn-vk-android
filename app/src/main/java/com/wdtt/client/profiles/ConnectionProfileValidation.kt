package com.wdtt.client

/**
 * Returns the first problem that makes a saved profile unsafe to start.
 * Keep this gate beside the model so the home screen and future entry points
 * cannot disagree about whether the Connect action is available.
 */
fun ConnectionProfile.effectiveVkHashes(globalVkHashes: String): String = when {
    serverVK.enabled && serverVK.hashList().isNotEmpty() -> serverVK.hashes
    useGlobalHashes -> globalVkHashes
    else -> vkHashes
}

fun ConnectionProfile.connectionValidationIssue(globalVkHashes: String): String? {
    if (PeerAddress.host(peer).isBlank()) return "Укажите адрес сервера."

    val source = effectiveVkHashes(globalVkHashes)
    val hashes = source
        .split(Regex("[,;\\s]+"))
        .map(String::trim)
        .filter(String::isNotEmpty)
    if (hashes.isEmpty()) return "Добавьте хотя бы одну ссылку VK."
    if (hashes.none { it.length >= 16 }) return "Проверьте формат ссылок VK."

    if (password.isBlank()) return "Укажите пароль подключения."
    return null
}
