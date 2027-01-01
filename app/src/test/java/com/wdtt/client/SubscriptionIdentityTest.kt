package com.wdtt.client

import org.junit.Assert.*
import org.junit.Test

class SubscriptionIdentityTest {
    private val feed = ProfileSubscription("feed", "VPN", "https://example.org/feed", groupId = "sub")
    private val other = feed.copy(id = "other", groupId = "sub2")
    private val folders = listOf(other, feed)
    private val remote = ConnectionProfile(
        "input", "Amsterdam", "vpn.example.org:56000", "", 30, 9000, "fixture",
        managedSubId = "account-A", vkHashSource = VKHashSource.PERSONAL,
    )

    private fun edit(profile: ConnectionProfile, target: String) {
        requireLocalIdentityChange(profile.groupId, target) { group ->
            folders.any { it.groupId == group }
        }
    }

    @Test fun resolvesExactFeedEvenForLegacyProfilesWithoutAnAccountId() {
        val legacy = remote.copy(groupId = feed.groupId, managedSubId = "")
        assertEquals(feed, legacy.subscriptionIn(folders))
        assertEquals(other, legacy.copy(groupId = other.groupId).subscriptionIn(folders))
        assertThrows(IllegalArgumentException::class.java) { edit(legacy, legacy.groupId) }
    }

    @Test fun subscriptionCannotBeRenamedMovedOrDetachedByLocalEditor() {
        val profile = subscriptionReplacements(feed.groupId, emptyList(), listOf(remote)).single()
        for (target in listOf(profile.groupId, "", "local", other.groupId)) {
            assertThrows(IllegalArgumentException::class.java) { edit(profile, target) }
        }
    }

    @Test fun standaloneInvitationsAndCopiesKeepLocalNamesAndFolders() {
        val invitation = remote.copy(invitationId = "guest")
        val detached = remote.copy(technicalSettingsLocked = true, isolatedSubscriptionSync = true)
        for (profile in listOf(invitation, detached, remote.copy(managedSubId = "", groupId = "local"))) {
            assertNull(profile.subscriptionIn(folders + feed.copy(groupId = "")))
            edit(profile, profile.groupId)
            edit(profile, "new-folder")
            edit(profile, "")
            assertThrows(IllegalArgumentException::class.java) { edit(profile, feed.groupId) }
        }
        assertFalse(detached.canEditTechnicalSettings())
    }

    @Test fun adminCanRenameOnRefreshWithoutReplacingLocalRoomsOrCreatingADuplicate() {
        val first = subscriptionReplacements(feed.groupId, emptyList(), listOf(remote))
            .single().copy(personalVkHashes = "my-room")
        val updated = subscriptionReplacements(feed.groupId, listOf(first), listOf(remote.copy(name = "New name"))).single()
        assertEquals(first.id, updated.id)
        assertEquals(first.groupId, updated.groupId)
        assertEquals("New name", updated.name)
        assertEquals(first.personalVkHashes, updated.personalVkHashes)
    }
}
