package com.wdtt.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Audit105Test {
    private val profile = ConnectionProfile("id", "sample", "vpn.invalid:56000", "fixture_room",
        30, 9000, "private-fixture", vkHashSource = VKHashSource.PERSONAL)

    @Test fun resultIsBoundToSourceAndEndpoint() {
        fun key(p: ConnectionProfile) = ProfileDiagnostics.key(p, p.effectiveVkHashes(""))
        assertEquals(key(profile), key(profile.copy(trafficMb = 15.0)))
        listOf(profile.copy(peer = "new.invalid:56000"), profile.copy(vkHashSource = VKHashSource.PROVIDED),
            profile.copy(personalVkHashes = "other_room"), profile.copy(workspaceCallLink = "other"),
            profile.copy(password = "rotated")).forEach { assertNotEquals(key(profile), key(it)) }
        assertFalse(key(profile).contains("fixture"))
    }

    @Test fun onlySelectedSessionIsUsedForAccountProbe() {
        fun message(c: VkSelectedCredential) = JSONObject(ProfileDiagnostics.accountRequest(profile.peer,
            profile.password, "", "udp", listOf("room_fixture"), c))
        val api = message(VkSelectedCredential.Api(VkApiSession("fixture", "rotation", "123", "test", 1910000000.0, 5.0)))
        assertEquals("fixture", api.getString("token"))
        assertEquals(1910000000L, api.getLong("expiry"))
        assertFalse(api.has("cookie") || api.toString().contains("rotation"))
        val cookie = message(VkSelectedCredential.Cookie("fixture"))
        assertEquals("fixture", cookie.getString("cookie"))
        assertFalse(cookie.has("token") || cookie.has("expiry"))
    }

    @Test fun negativeAndEmptyDnsResponsesCannotPass() {
        val message = byteArrayOf(0, 3, 0x81.toByte(), 0x83.toByte(), 0,1,0,0,0,0,0,0)
        assertFalse(GoDnsProbe.validateDnsResponse(message, 3))
        message[3] = 0x80.toByte()
        assertFalse(GoDnsProbe.validateDnsResponse(message, 3))
    }

    @Test fun onlyAnswerForQuestionOrItsAliasIsAccepted() {
        val query = byteArrayOf(0,3,1,0,0,1,0,0,0,0,0,0,1,97,2,114,117,0,0,1,0,1)
        val alias = byteArrayOf(-64,12,0,5,0,1,0,0,0,30,0,4,1,98,-64,14)
        val response = query + alias + byteArrayOf(-64,34,0,1,0,1,0,0,0,30,0,4,1,2,3,4)
        response[2] = 0x81.toByte()
        response[7] = 2
        fun parse(bytes: ByteArray) = AppDnsResolver.parseDnsARecords(bytes, bytes.size, 3, query)
        assertEquals("1.2.3.4/32", parse(response).single().toString())
        assertTrue(parse(response.copyOf(response.size - 1)).isEmpty())
        response[39] = 14
        assertTrue(parse(response).isEmpty())
        response[39] = 38
        assertTrue(parse(response).isEmpty())
    }
}
