package com.wdtt.client

internal data class LocalImport(val id: String, val alreadyAdded: Boolean)

/** An original QR can lack the subID assigned during the first sync.
 * Never match by server alone, or silently merge two known account IDs.
 * Optional ports absent from the invitation may have arrived during sync. */
internal fun ConnectionProfile.existingInvitation(saved: List<ConnectionProfile>): ConnectionProfile? {
    if (invitationId.isBlank() || password.isBlank() || peer.isBlank() || isolatedSubscriptionSync) return null
    val matches = saved.filter { old ->
        !old.isolatedSubscriptionSync && old.invitationId.equals(invitationId, ignoreCase = true) &&
            (managedSubId.isBlank() || managedSubId == old.managedSubId) &&
            old.peer.equals(peer, ignoreCase = true) && old.password == password &&
            (serverRawPort == 0 || serverRawPort == old.serverRawPort) &&
            (serverWgPort == 0 || serverWgPort == old.serverWgPort) &&
            (serverDirectPort == 0 || serverDirectPort == old.serverDirectPort)
    }
    if (matches.map { it.managedSubId }.distinct().size != 1) return null
    return matches.first()
}
