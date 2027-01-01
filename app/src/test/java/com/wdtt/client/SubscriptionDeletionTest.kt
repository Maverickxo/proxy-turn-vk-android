package com.wdtt.client

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey as key
import org.junit.Assert.*
import org.junit.Test

class SubscriptionDeletionTest {
    private val request = ProfileSubscription("feed", "Daily", "https://example.invalid/feed", groupId = "g")
    private fun snapshot() = mutablePreferencesOf(
        key("profiles_ids") to "a,b,other,copy",
        key("groups_ids") to "g,g2",
        key("subscriptions_ids") to "feed,feed2",
        key("sub_name_feed") to "Daily", key("sub_name_feed2") to "Daily",
        key("sub_url_feed") to request.url,
        key("sub_group_id_feed") to "g", key("sub_group_id_feed2") to "g2",
        key("group_name_g") to "Daily", key("group_name_g2") to "Daily",
        key("profile_group_id_a") to "g", key("profile_group_id_b") to "g",
        key("profile_group_id_other") to "g2", key("profile_group_id_copy") to "",
        key("profile_personal_vk_hashes_a") to "local-room",
        key("profile_workspace_call_link_b") to "local-call",
        key("profile_workspace_call_link_copy") to "standalone",
        key("profile_workspace_call_link_other") to "other",
    )

    @Test fun staleIndividualDeletionIsRejectedWithoutAnyWrites() {
        val prefs = snapshot()
        val before = prefs.asMap().toMap()
        assertFalse(ProfilesStore.removeStandaloneProfile(prefs, "a"))
        assertEquals(before, prefs.asMap())
        assertTrue(ProfilesStore.removeStandaloneProfile(prefs, "copy"))
        assertEquals("a,b,other", prefs[key("profiles_ids")])
        assertEquals("local-room", prefs[key("profile_personal_vk_hashes_a")])
    }

    @Test fun deleteWholeSubscriptionPreservesCopiesAndOtherFeedWithTheSameName() {
        for (busy in listOf(null, "other", "copy")) {
            val prefs = snapshot()
            val removed = mutableListOf<String>()
            assertTrue(ProfilesStore.matchesSubscriptionRequest(prefs, request))
            assertTrue(ProfilesStore.removeSubscriptionPrefs(prefs, "feed", busy) { removed.add(it) })
            assertEquals(listOf("a", "b"), removed)
            assertEquals("other,copy", prefs[key("profiles_ids")])
            assertEquals("g2", prefs[key("groups_ids")])
            assertEquals("feed2", prefs[key("subscriptions_ids")])
            assertEquals("Daily", prefs[key("sub_name_feed2")])
            assertNull(prefs[key("sub_url_feed")])
            assertNull(prefs[key("group_name_g")])
            assertNull(prefs[key("profile_personal_vk_hashes_a")])
            assertNull(prefs[key("profile_workspace_call_link_b")])
            assertEquals("other", prefs[key("profile_workspace_call_link_other")])
            assertEquals("standalone", prefs[key("profile_workspace_call_link_copy")])
            assertFalse(ProfilesStore.matchesSubscriptionRequest(prefs, request))
            val after = prefs.asMap().toMap()
            assertTrue(ProfilesStore.removeSubscriptionPrefs(prefs, "feed", null) { fail() })
            assertEquals(after, prefs.asMap())
        }
    }

    @Test fun activeOrUnresolvedTunnelStopsEntireDeletionBeforeTheFirstRemoval() {
        for (busy in listOf("a", "b", "")) {
            val prefs = snapshot()
            val before = prefs.asMap().toMap()
            assertFalse(ProfilesStore.removeSubscriptionPrefs(prefs, "feed", busy) { fail() })
            assertEquals(before, prefs.asMap())
        }
    }

    @Test fun missingSubscriptionGroupNeverMatchesUngroupedProfiles() {
        val prefs = snapshot()
        prefs[key("sub_group_id_feed")] = ""
        assertTrue(ProfilesStore.removeSubscriptionPrefs(prefs, "feed", null) { fail() })
        assertEquals("a,b,other,copy", prefs[key("profiles_ids")])
        assertEquals("standalone", prefs[key("profile_workspace_call_link_copy")])
    }
}
