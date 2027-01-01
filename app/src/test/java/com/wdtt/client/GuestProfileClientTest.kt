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
    fun subscriptionGuestSyncCannotBypassMoveApprovalOrRewriteItsIdentity() {
        val saved = profile("mine", VKHashSource.PERSONAL, "mine").copy(groupId = "group")
        val incoming = remote("shared-room-0001", VKHashSource.PROVIDED)
        assertEquals(saved, GuestProfileClient.merge(saved, incoming, subscription = true))
        val same = incoming.copy(endpointHost = "old.example")
        val updated = GuestProfileClient.merge(saved, same, subscription = true)
        assertEquals(saved.managedSubId, updated.managedSubId)
        assertEquals(same.workers, updated.workersPerHash)
        assertEquals("vpn.example:56000", GuestProfileClient.merge(saved, incoming).peer)
    }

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
    fun readyMadeLinksRequireExplicitSelectionAndDoNotReplacePersonalRooms() {
        val personal = "mineA,mineB,mineC,mineD"
        val refreshed = GuestProfileClient.merge(
            profile(personal, VKHashSource.PERSONAL, personal),
            remote("shared-room-0001,shared-room-0002", VKHashSource.PROVIDED),
        )
        assertEquals(VKHashSource.PERSONAL, refreshed.vkHashSource)
        assertEquals(personal, refreshed.effectiveVkHashes("unrelated"))
        assertEquals(personal, refreshed.vkHashes)
        assertEquals("provided", refreshed.serverVK.managedSource)
        val persisted = refreshed.copy(serverVK = ServerVKSettings.fromJson(refreshed.serverVK.toJson()))
        val provided = requireNotNull(persisted.selectProvidedLinks())
        assertEquals(VKHashSource.PROVIDED, provided.vkHashSource)
        assertEquals("shared-room-0001,shared-room-0002", provided.effectiveVkHashes("unrelated"))
        assertFalse(provided.useGlobalHashes)
        val restored = GuestProfileClient.merge(
            provided,
            remote("", VKHashSource.PERSONAL),
        )

        assertEquals(personal, provided.personalVkHashes)
        assertEquals(personal, restored.vkHashes)
        assertEquals("", restored.serverVK.providedHashes)
    }

    @Test
    fun emptyPersonalPoolNeverFallsBackToSharedLinksAndOnlyLatestAssignmentIsOffered() {
        val first = GuestProfileClient.merge(profile("", VKHashSource.PERSONAL),
            remote("shared-room-0001", VKHashSource.PROVIDED))
        val second = GuestProfileClient.merge(first, remote("shared-room-0002", VKHashSource.PROVIDED))
        assertEquals(VKHashSource.PERSONAL, second.vkHashSource)
        assertEquals("", second.effectiveVkHashes("global"))
        assertEquals("shared-room-0002", second.selectProvidedLinks()?.vkHashes)
        for (invalid in listOf("", "bad!")) {
            val cleared = GuestProfileClient.merge(second, remote(invalid, VKHashSource.PROVIDED))
            assertEquals(null, cleared.selectProvidedLinks())
        }
        assertEquals(null, second.copy(serverVK = second.serverVK.copy(deniedCode = "revoked")).selectProvidedLinks())
        assertEquals(null, GuestProfileClient.merge(second, remote("", VKHashSource.SERVER)).selectProvidedLinks())
    }

    @Test
    fun switchingFromImportedLinksToWorkspaceAndBackPreservesBoth() {
        val original = profile("shared-room-0001", VKHashSource.PROVIDED, "private-room-001")
        val local = original.copy(vkHashSource = VKHashSource.WORKSPACE, vkHashes = "",
            workspaceCallLink = "https://calls.myteam.mail.ru/join/local-room",
            serverVK = original.assignmentForLocalChoice())
        assertEquals("", local.effectiveVkHashes("global"))
        assertEquals(original.vkHashes, local.selectProvidedLinks()?.vkHashes)
        val refreshed = GuestProfileClient.merge(local, remote("shared-room-0002", VKHashSource.PROVIDED))
        assertEquals(VKHashSource.WORKSPACE, refreshed.vkHashSource)
        val provided = requireNotNull(refreshed.selectProvidedLinks())
        assertEquals("shared-room-0002", provided.vkHashes)
        assertEquals(original.personalVkHashes, provided.personalVkHashes)
        assertEquals(local.workspaceCallLink, provided.workspaceCallLink)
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
    fun workspaceOverrideSurvivesPersonalAssignmentAndSubsequentSync() {
        val current = profile("", VKHashSource.WORKSPACE, "mine").copy(
            workspaceCallLink = "https://calls.myteam.mail.ru/join/local-room",
        )
        for (source in listOf(VKHashSource.PERSONAL, VKHashSource.PROVIDED, VKHashSource.WORKSPACE)) {
            val updated = GuestProfileClient.merge(current, remote("", source).copy(
                workspaceCallLink = "https://calls.myteam.mail.ru/join/remote-room"))
            assertEquals(VKHashSource.WORKSPACE, updated.vkHashSource)
            assertEquals(current.workspaceCallLink, updated.workspaceCallLink)
            assertEquals("mine", updated.personalVkHashes)
        }
    }

    @Test
    fun localPersonalSurvivesWorkspaceAssignmentAndStaleServerFlagIsCleared() {
        val current = profile("mine", VKHashSource.PERSONAL, "mine").copy(
            serverVK = ServerVKSettings(endpoint = "https://vpn.example:8443/v1/vk", managedSource = "server", enabled = true))
        val updated = GuestProfileClient.merge(current, remote("", VKHashSource.WORKSPACE))
        assertEquals(VKHashSource.PERSONAL, updated.vkHashSource)
        assertEquals("mine", updated.effectiveVkHashes("other"))
        assertEquals("workspace", updated.serverVK.managedSource)
        assertFalse(updated.serverVK.enabled)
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
