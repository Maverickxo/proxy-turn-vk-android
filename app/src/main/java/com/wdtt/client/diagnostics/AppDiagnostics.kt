package com.wdtt.client

/** Values on the About/Diagnostics screen are deliberately derived from
 * locally persisted state so they remain available while the VPN is down. */
internal fun latestProfileSyncAt(
    profile: ConnectionProfile?,
    subscriptions: List<ProfileSubscription>,
): Long {
    if (profile == null) return 0L
    val subscriptionSync = subscriptions.asSequence()
        .filter { profile.groupId.isNotBlank() && it.groupId == profile.groupId }
        .map { it.lastSyncAt }
        .maxOrNull()
        ?: 0L
    return maxOf(profile.serverVK.lastSyncAt, subscriptionSync)
}

internal fun serverContractLabel(settings: ServerVKSettings): String {
    val parts = buildList {
        if (settings.clientProtocol > 0) add("API ${settings.clientProtocol}")
        if (settings.bootstrapVersion > 0) add("bootstrap ${settings.bootstrapVersion}")
    }
    return parts.joinToString(" · ").ifBlank { "Сервер ещё не сообщал" }
}
