package com.wdtt.client.ui

import com.wdtt.client.ConnectionProfile
import com.wdtt.client.ProfileGroup
import com.wdtt.client.ProfileSubscription

/** A display-only section. It never copies or mutates a stored profile. */
internal data class ConnectionsSection(
    val routeKey: String,
    val title: String,
    val profiles: List<ConnectionProfile>,
)

internal data class ConnectionMarkers(
    val selectedForNextStart: Boolean,
    val activeSession: Boolean,
    val sessionStarting: Boolean,
)

internal fun connectionMarkers(
    profileId: String,
    selectedProfileId: String,
    activeProfileId: String,
    running: Boolean,
    connecting: Boolean,
): ConnectionMarkers = ConnectionMarkers(
    selectedForNextStart = profileId == selectedProfileId,
    activeSession = (running || connecting) && profileId == activeProfileId,
    sessionStarting = connecting && !running && profileId == activeProfileId,
)

/**
 * Builds the root hierarchy from stable store identifiers. Subscription names
 * are labels only; a subscription section is keyed by its subscription UUID.
 */
internal fun buildConnectionsSections(
    profiles: List<ConnectionProfile>,
    groups: List<ProfileGroup>,
    subscriptions: List<ProfileSubscription>,
    focusedGroupId: String? = null,
): List<ConnectionsSection> {
    val visible = focusedGroupId?.let { id -> profiles.filter { it.groupId == id } } ?: profiles
    if (visible.isEmpty()) return emptyList()
    if (visible.size == 1) {
        return listOf(ConnectionsSection("profile:${visible.single().id}", "", visible))
    }

    val groupById = groups.associateBy(ProfileGroup::id)
    val subscriptionByGroupId = subscriptions
        .filter { it.groupId.isNotBlank() }
        .associateBy(ProfileSubscription::groupId)

    return visible.groupBy(ConnectionProfile::groupId)
        .map { (groupId, sectionProfiles) ->
            val subscription = subscriptionByGroupId[groupId]
            ConnectionsSection(
                routeKey = when {
                    groupId.isBlank() -> "local"
                    subscription != null -> "subscription:${subscription.id}"
                    else -> "group:$groupId"
                },
                title = when {
                    groupId.isBlank() -> "Локальные"
                    subscription != null -> "Подписка · ${subscription.name}"
                    else -> groupById[groupId]?.name ?: "Локальная группа"
                },
                profiles = sectionProfiles,
            )
        }
        .sortedWith(compareBy(
            { section -> when {
                section.routeKey == "local" -> 0
                section.routeKey.startsWith("group:") -> 1
                else -> 2
            } },
            ConnectionsSection::title,
        ))
}
