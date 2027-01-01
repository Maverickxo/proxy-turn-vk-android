package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.json.JSONObject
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

    private fun guestReply(host: String = "old.example") = JSONObject()
        .put("ok", true).put("endpointHost", host).put("dtlsPort", 56000)
        .put("rawPort", 56003).put("workers", 30).put("configRevision", 42)
        .put("subID", "subscriber1").put("vkSource", "server")
        .put("serverVKURL", "https://old.example:8443/v1/vk")

    @Test
    fun guestReplyCannotOverrideSubscriptionEvenOnTheSameServer() {
        for (source in VKHashSource.entries) {
            val saved = profile("mine", source, "mine").copy(
                groupId = "group", serverRawPort = 59003, managedConfigRevision = 8,
                workspaceCallLink = "https://calls.myteam.mail.ru/join/local-room",
            )
            for (host in listOf("old.example", "other.example")) {
                assertSame(saved, GuestProfileClient.applySyncReply(saved, guestReply(host), subscription = true))
            }
        }
        val standalone = profile("mine", VKHashSource.PERSONAL, "mine")
        val updated = GuestProfileClient.merge(standalone, remote("shared-room-0001", VKHashSource.PROVIDED))
        assertEquals("vpn.example:56000", updated.peer)
        assertEquals(30, updated.workersPerHash)
        assertEquals("subscriber1", updated.managedSubId)
    }

    @Test
    fun onlyAFeedRefreshChangesWorkerCountAndPreservesLocalState() {
        val input = profile("", VKHashSource.PERSONAL)
        val saved = subscriptionReplacements("group", emptyList(), listOf(input)).single()
            .copy(personalVkHashes = "my-saved-room", trafficMb = 15.0)
        val connected = GuestProfileClient.applySyncReply(saved, guestReply(), subscription = true)
        val next = subscriptionReplacements("group", listOf(connected), listOf(input)).single()
        assertEquals(listOf(9, 9, 9), listOf(saved, connected, next).map { it.workersPerHash })
        val changed = subscriptionReplacements("group", listOf(next),
            listOf(input.copy(workersPerHash = 17, serverRawPort = 58003))).single()
        assertEquals(17, changed.workersPerHash)
        assertEquals(58003, changed.serverRawPort)
        assertEquals(saved.id, changed.id)
        assertEquals("", changed.managedSubId)
        assertEquals(saved.personalVkHashes, changed.personalVkHashes)
        assertEquals(saved.trafficMb, changed.trafficMb, 0.0)
    }

    @Test
    fun subscriptionStillHonoursExplicitDenialsBeforeUsingSavedRooms() {
        val saved = profile("", VKHashSource.SERVER).copy(groupId = "feed",
            serverVK = ServerVKSettings(hashes = "synthetic-room-0001"))
        for (code in listOf("unauthorized", "inactive", "access_disabled", "access_expired",
                "traffic_limit", "device_bound", "device_limit")) {
            val reply = JSONObject().put("ok", false).put("error", code)
            val denial = assertThrows(ServerVKFailure::class.java) {
                GuestProfileClient.applySyncReply(saved, reply, subscription = true)
            }
            assertEquals(code, denial.code)
            val denied = ManagedVkPolicyResolver.withDenial(saved, denial)
            assertFalse(ManagedVkPolicyResolver.canUseOfflinePool(denied.serverVK, VKHashSource.SERVER, null))
        }
    }

    @Test
    fun successfulAccessCheckPreservesBrokerEndpointAndDeviceRooms() {
        for (source in listOf(VKHashSource.SERVER, VKHashSource.CATALOG)) {
            val saved = profile("", source).copy(groupId = "feed", serverVK = ServerVKSettings(
                endpoint = "https://old.example:8443/v1/vk", hashes = "server-room-0001",
                catalogHashes = "catalog-room-0001"))
            val result = GuestProfileClient.applySyncReply(saved, guestReply(), subscription = true)
            assertEquals(saved.serverVK, result.serverVK)
            assertEquals(saved.effectiveVkHashes(""), result.effectiveVkHashes(""))
            assertEquals(true, result.vkHashSource.requiresManagedServerStep())
        }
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
