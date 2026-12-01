package com.wdtt.client

/**
 * The single source of truth for owner/admin UI visibility.
 *
 * Only ids from the private VPS setup library may be supplied here. Imported
 * connection profiles, matching endpoints, diagnostic keys and subscriptions
 * never grant administrative access.
 */
internal class ManagedVpsAccess private constructor(
    private val ownedProfileIds: Set<String>,
) {
    val hasAdminFeatures: Boolean
        get() = ownedProfileIds.isNotEmpty()

    fun ownsProfile(profileId: String): Boolean =
        profileId.isNotBlank() && profileId in ownedProfileIds

    fun roleFor(
        profileId: String,
        invitationId: String,
        guestStatsToken: String,
    ): ConnectionRole = when {
        ownsProfile(profileId) -> ConnectionRole.OWNER
        invitationId.isNotBlank() || guestStatsToken.isNotBlank() -> ConnectionRole.GUEST
        else -> ConnectionRole.USER
    }

    companion object {
        fun fromServerIds(serverIds: Iterable<String>): ManagedVpsAccess =
            ManagedVpsAccess(serverIds.map(String::trim).filter(String::isNotEmpty).toSet())
    }
}

internal enum class ConnectionRole {
    USER,
    GUEST,
    OWNER;

    val showsServerAdministration: Boolean
        get() = this == OWNER

    val canShareConnection: Boolean
        get() = this != GUEST
}
