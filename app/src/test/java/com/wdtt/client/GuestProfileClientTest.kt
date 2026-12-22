package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GuestProfileClientTest {
    private fun profile(
        hashes: String,
        source: VKHashSource,
        personal: String = "",
    ) = ConnectionProfile(
        id = "profile-id",
        name = "Samsung",
        peer = "old.example:56000",
        vkHashes = hashes,
        workersPerHash = 9,
        listenPort = 9000,
        password = "guest-password",
        invitationId = "11111111-2222-4333-8444-555555555555",
        vkHashSource = source,
        personalVkHashes = personal,
    )

    private fun remote(hashes: String, source: VKHashSource) = ManagedProfileConfig(
        endpointHost = "vpn.example",
        dtlsPort = 56000,
        rawPort = 56003,
        hashes = hashes,
        workers = 30,
        subId = "subscriber1",
        configRevision = 42,
        vkHashSource = source,
    )

    @Test
    fun switchingToPersonalNeverKeepsPreviouslyProvidedHashes() {
        val updated = GuestProfileClient.merge(
            profile("sharedA,sharedB", VKHashSource.PROVIDED),
            remote("", VKHashSource.PERSONAL),
        )

        assertEquals(VKHashSource.PERSONAL, updated.vkHashSource)
        assertEquals("", updated.vkHashes)
        assertFalse(updated.useGlobalHashes)
    }

    @Test
    fun personalHashesSurviveTemporarySwitchBackToProvided() {
        val personal = "mineA,mineB,mineC,mineD"
        val provided = GuestProfileClient.merge(
            profile(personal, VKHashSource.PERSONAL, personal),
            remote("sharedA,sharedB", VKHashSource.PROVIDED),
        )
        val restored = GuestProfileClient.merge(
            provided,
            remote("", VKHashSource.PERSONAL),
        )

        assertEquals("sharedA,sharedB", provided.vkHashes)
        assertEquals(personal, provided.personalVkHashes)
        assertEquals(personal, restored.vkHashes)
    }

    @Test
    fun legacyServerWithoutSourceKeepsExistingHashesWhenPoolIsEmpty() {
        val updated = GuestProfileClient.merge(
            profile("legacyA", VKHashSource.UNSPECIFIED),
            remote("", VKHashSource.UNSPECIFIED),
        )

        assertEquals("legacyA", updated.vkHashes)
    }

    @Test
    fun serverSourceNeverReusesSharedOrPersonalHashes() {
        val updated = GuestProfileClient.merge(
            profile("sharedA,sharedB", VKHashSource.PROVIDED, "mineA,mineB"),
            remote("", VKHashSource.SERVER).copy(serverVkUrl = "https://vpn.example:8443/v1/vk"),
        )

        assertEquals(VKHashSource.SERVER, updated.vkHashSource)
        assertEquals("", updated.vkHashes)
        assertEquals("mineA,mineB", updated.personalVkHashes)
        assertEquals("https://vpn.example:8443/v1/vk", updated.serverVK.endpoint)
    }

    @Test
    fun workspaceSourceDropsAllRoomHashesAndKeepsOnlyCanonicalGuestLink() {
        val updated = GuestProfileClient.merge(
            profile("serverA,serverB", VKHashSource.SERVER, "mineA,mineB").copy(
                workspaceCallLink = "https://calls.myteam.mail.ru/join/old-room",
            ),
            remote("", VKHashSource.WORKSPACE).copy(
                workspaceCallLink = "https://calls.myteam.mail.ru/join/new-room",
            ),
        )

        assertEquals(VKHashSource.WORKSPACE, updated.vkHashSource)
        assertEquals("", updated.vkHashes)
        assertEquals("https://calls.myteam.mail.ru/join/new-room", updated.workspaceCallLink)
        assertFalse(updated.useGlobalHashes)
    }

    @Test
    fun managedRefreshDoesNotReplaceExplicitPersonalOverride() {
        val updated = GuestProfileClient.merge(
            profile("mineA,mineB", VKHashSource.PERSONAL, "mineA,mineB"),
            remote("serverA,serverB", VKHashSource.SERVER).copy(
                serverVkUrl = "https://vpn.example:8443/v1/vk",
            ),
        )

        assertEquals(VKHashSource.PERSONAL, updated.vkHashSource)
        assertEquals("mineA,mineB", updated.vkHashes)
        assertEquals("mineA,mineB", updated.personalVkHashes)
        assertEquals("server", updated.serverVK.managedSource)
    }

    @Test
    fun managedRefreshDoesNotReplaceExplicitWorkspaceOverride() {
        val current = profile("", VKHashSource.WORKSPACE).copy(
            workspaceCallLink = "https://calls.myteam.mail.ru/join/local-room",
        )
        val updated = GuestProfileClient.merge(
            current,
            remote("serverA,serverB", VKHashSource.SERVER).copy(
                serverVkUrl = "https://vpn.example:8443/v1/vk",
            ),
        )

        assertEquals(VKHashSource.WORKSPACE, updated.vkHashSource)
        assertEquals("", updated.vkHashes)
        assertEquals("https://calls.myteam.mail.ru/join/local-room", updated.workspaceCallLink)
        assertEquals("server", updated.serverVK.managedSource)
    }
}
