package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ServerVkClientTest {
    @Test
    fun acceptsOnlyExactHttpsBrokerEndpoint() {
        assertNotNull(ServerVKClient.endpoint("https://vpn.example:8443/v1/vk"))
        assertNull(ServerVKClient.endpoint("http://vpn.example/v1/vk"))
        assertNull(ServerVKClient.endpoint("https://user@vpn.example/v1/vk"))
        assertNull(ServerVKClient.endpoint("https://vpn.example/v1/vk?token=x"))
        assertNull(ServerVKClient.endpoint("https://vpn.example/panel"))
    }

    @Test
    fun parsesFourDistinctHashesAndTurnCredentials() {
        val reply = ServerVKClient.parseReply(
            """{"ok":true,"hashes":["hashAAAA","hashBBBB","hashCCCC","hashDDDD"],"turn":{"username":"user","password":"secret","addresses":["203.0.113.1:3478"]}}"""
        )

        assertEquals(4, reply.hashes.size)
        assertEquals("203.0.113.1:3478", reply.turn!!.addresses.single())
    }

    @Test
    fun parsesTenRoomCapabilityWithoutTruncation() {
        val hashes = (1..10).joinToString(",") { "\"hash%04d\"".format(it) }
        val reply = ServerVKClient.parseReply(
            """{"ok":true,"roomPoolLimit":10,"hashes":[$hashes],"catalogHashes":[$hashes]}"""
        )

        assertEquals(10, reply.hashes.size)
        assertEquals(10, reply.catalogHashes.size)
        assertEquals(10, reply.roomPoolLimit)
    }

    @Test(expected = ServerVKFailure::class)
    fun rejectsAnEleventhRoomInsteadOfTruncating() {
        val hashes = (1..11).joinToString(",") { "\"hash%04d\"".format(it) }
        ServerVKClient.parseReply("""{"ok":true,"roomPoolLimit":10,"hashes":[$hashes]}""")
    }

    @Test
    fun parsesAuthoritativeServerSource() {
        val reply = ServerVKClient.parseReply("""{"ok":true,"vkSource":"server"}""")

        assertEquals(VKHashSource.SERVER, reply.source)
    }

    @Test
    fun parsesEnrollmentPayloadWithoutLoggingOrTransformingIt() {
        val reply = ServerVKClient.parseReply(
            """{"ok":true,"enrollmentToken":"${"T".repeat(32)}","enrollmentExpiresAt":4102444800,"enrollmentPassword":"vpn-secret","enrollmentPayload":"AAECAwQFBgcICQoL"}"""
        )

        assertEquals("AAECAwQFBgcICQoL", reply.enrollmentPayload)
        assertEquals("vpn-secret", reply.enrollmentPassword)
    }

    @Test
    fun parsesOpaqueProfileSyncSnapshot() {
        val reply = ServerVKClient.parseReply(
            """{"ok":true,"syncID":"22222222-2222-4222-8222-222222222222","syncRevision":7,"syncPayload":"AwMDAwMDAwMDAwMD"}"""
        )

        assertEquals("22222222-2222-4222-8222-222222222222", reply.syncID)
        assertEquals(7L, reply.syncRevision)
        assertEquals("AwMDAwMDAwMDAwMD", reply.syncPayload)
    }

    @Test
    fun parsesExplicitV2CapabilityAndStickySchema() {
        val reply = ServerVKClient.parseReply(
            """{"ok":true,"syncSupportedSchema":2,"syncSchema":2,"syncRevision":9}"""
        )

        assertEquals(2, reply.syncSupportedSchema)
        assertEquals(2, reply.syncSchema)
        assertEquals(9L, reply.syncRevision)
    }

    @Test
    fun legacyReplyHasNoImplicitV2Capability() {
        val reply = ServerVKClient.parseReply("""{"ok":true,"syncRevision":1}""")

        assertNull(reply.syncSupportedSchema)
        assertNull(reply.syncSchema)
    }

    @Test(expected = ServerVKFailure::class)
    fun rejectsDuplicateHashes() {
        ServerVKClient.parseReply("""{"ok":true,"hashes":["hashAAAA","hashAAAA"]}""")
    }

    @Test
    fun settingsJsonKeepsPendingReceiptAndStableDevice() {
        val source = ServerVKSettings(
            endpoint = "https://vpn.example:8443/v1/vk",
            enabled = true,
            hashes = "hashAAAA,hashBBBB",
            deviceId = "11111111-1111-4111-8111-111111111111",
            pendingRequest = "22222222-2222-4222-8222-222222222222",
            pendingOperation = "create",
            pendingEndpoint = "https://vpn.example:8443/v1/vk",
        )

        assertEquals(source, ServerVKSettings.fromJson(source.toJson()))
    }

    @Test
    fun settingsJsonRoundTripsTenRoomsAndCapability() {
        val hashes = (1..10).joinToString(",") { "hash%04d".format(it) }
        val source = ServerVKSettings(
            endpoint = "https://vpn.example:8443/v1/vk",
            enabled = true,
            hashes = hashes,
            deviceId = "11111111-1111-4111-8111-111111111111",
            roomPoolLimit = 10,
        )

        val restored = ServerVKSettings.fromJson(source.toJson())
        assertEquals(source, restored)
        assertEquals(10, restored.hashList().size)
    }
}
