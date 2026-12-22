package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PayloadCompatibilityFixtureTest {
    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/payloads/$name")) { name }
            .bufferedReader().use { it.readText() }

    @Test
    fun legacyPayloadStillImportsWithoutInventingASource() {
        val profile = SubscriptionImport.parsePayload(fixture("legacy_subscription.json"))!!.profiles.single()
        assertEquals(VKHashSource.UNSPECIFIED, profile.vkHashSource)
        assertEquals("hashAAAA,hashBBBB,hashCCCC,hashDDDD", profile.vkHashes)
    }

    @Test
    fun currentServerPayloadKeepsSourceAndInvitationMetadata() {
        val profile = SubscriptionImport.parsePayload(fixture("server_source_subscription.json"))!!.profiles.single()
        assertEquals(VKHashSource.SERVER, profile.vkHashSource)
        assertEquals("https://vpn.example:8443/v1/vk", profile.serverVK.endpoint)
        assertEquals("11111111-2222-4333-8444-555555555555", profile.invitationId)
        assertEquals("abcdefghijklmnopqrstuvwxyz012345", profile.guestStatsToken)
        assertNotNull(profile.serverVK)
    }

    @Test
    fun currentWorkspacePayloadCarriesNoRoomHashes() {
        val profile = SubscriptionImport.parsePayload(fixture("workspace_source_subscription.json"))!!.profiles.single()
        assertEquals(VKHashSource.WORKSPACE, profile.vkHashSource)
        assertEquals("", profile.vkHashes)
        assertEquals("https://calls.myteam.mail.ru/join/fixture-room", profile.workspaceCallLink)
    }
}
