package com.wdtt.client.ui

import com.wdtt.client.ConnectionProfile
import com.wdtt.client.ProfileGroup
import com.wdtt.client.ProfileSubscription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsInformationArchitectureTest {
    private fun profile(id: String, groupId: String = "") = ConnectionProfile(
        id = id,
        name = "Profile $id",
        peer = "192.0.2.1:56000",
        vkHashes = "hash-value-123456",
        workersPerHash = 9,
        listenPort = 9000,
        password = "test-password",
        groupId = groupId,
    )

    @Test
    fun oneProfileHasNoRedundantGroupHeading() {
        val sections = buildConnectionsSections(listOf(profile("one")), emptyList(), emptyList())
        assertEquals(1, sections.size)
        assertEquals("", sections.single().title)
        assertEquals("one", sections.single().profiles.single().id)
    }

    @Test
    fun subscriptionsWithSameNameRemainSeparatedByStableId() {
        val profiles = listOf(profile("a", "group-a"), profile("b", "group-b"))
        val subscriptions = listOf(
            ProfileSubscription("sub-a", "Same name", "https://a.example/sub", groupId = "group-a"),
            ProfileSubscription("sub-b", "Same name", "https://b.example/sub", groupId = "group-b"),
        )

        val sections = buildConnectionsSections(profiles, emptyList(), subscriptions)

        assertEquals(setOf("subscription:sub-a", "subscription:sub-b"), sections.map { it.routeKey }.toSet())
        assertEquals(setOf(setOf("a"), setOf("b")), sections.map { it.profiles.map(ConnectionProfile::id).toSet() }.toSet())
    }

    @Test
    fun focusUsesGroupIdAndDoesNotCopyProfiles() {
        val source = listOf(profile("local"), profile("remote", "sub-group"))
        val sections = buildConnectionsSections(source, emptyList(), emptyList(), focusedGroupId = "sub-group")
        assertEquals(listOf("remote"), sections.flatMap { it.profiles }.map(ConnectionProfile::id))
        assertTrue(sections.single().profiles.single() === source[1])
    }

    @Test
    fun selectedAndActiveMarkersAreIndependent() {
        val active = connectionMarkers("a", selectedProfileId = "b", activeProfileId = "a", running = true, connecting = false)
        val selected = connectionMarkers("b", selectedProfileId = "b", activeProfileId = "a", running = true, connecting = false)
        assertTrue(active.activeSession)
        assertFalse(active.selectedForNextStart)
        assertTrue(selected.selectedForNextStart)
        assertFalse(selected.activeSession)
    }
}
