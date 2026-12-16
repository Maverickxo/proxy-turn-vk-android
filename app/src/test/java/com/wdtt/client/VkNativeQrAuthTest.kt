package com.wdtt.client

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VkNativeQrAuthTest {
    private class FakeTransport(replies: List<VkQrReply>) : VkQrTransport {
        val requests = mutableListOf<VkQrEndpoint>()
        private val replies = ArrayDeque(replies)
        override suspend fun request(endpoint: VkQrEndpoint, values: Map<String, String>): VkQrReply {
            requests += endpoint
            return replies.removeFirst()
        }
    }

    @Test
    fun qrFlowWaitsForProviderConfirmationAndNeverCompletesOnScan() = runBlocking {
        var now = 1_800_000_000_000L
        val transport = FakeTransport(listOf(
            VkQrReply(token = "synthetic-anonymous"),
            VkQrReply(status = 1, expiresInSeconds = 60.0, pollingDelaySeconds = 3.0),
            VkQrReply(status = 1),
            VkQrReply(status = 2, token = "synthetic-api", userID = "12345", expiresInSeconds = 3_600.0),
        ))
        val flow = VkNativeQrFlow(transport) { now }
        val first = flow.start("https://qr.vk.com/w2a?q=synthetic%2Bopaque%2Fqr%3D")
        assertTrue(first is VkNativeQrFlow.Step.Pending)
        assertEquals(listOf(VkQrEndpoint.ANONYMOUS, VkQrEndpoint.START), transport.requests)

        assertEquals(first, flow.poll())
        assertEquals(2, transport.requests.size)
        now += 3_000
        assertTrue(flow.poll() is VkNativeQrFlow.Step.Pending)
        now += 3_000
        val completed = flow.poll() as VkNativeQrFlow.Step.Candidate
        assertEquals("12345", completed.userID)
        assertEquals("synthetic-api", completed.token)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun onlyExactVkLoginQrIsAccepted() {
        assertEquals("opaque", VkNativeQrFlow.parseQr("https://qr.vk.com/w2a?q=opaque"))
        for (invalid in listOf(
            "https://evil.invalid/w2a?q=opaque",
            "https://qr.vk.com/w2a?q=one&q=two",
            " https://qr.vk.com/w2a?q=opaque",
            "https://qr.vk.com/other?q=opaque",
        )) assertEquals(null, VkNativeQrFlow.parseQr(invalid))
    }

    @Test
    fun differentVkIdentityIsRejectedBeforeCommit() {
        var failed = false
        try {
            VkLoginReplacement.requireSameUser("12345", "54321")
        } catch (failure: VkQrFailure) {
            failed = failure.reason == VkQrFailureReason.ACCOUNT_MISMATCH
        }
        assertTrue(failed)
    }

    @Test
    fun expiredSessionRequiresRenewalAndCannotBeUsedAfterFailure() {
        val now = 1_800_000_000L
        val expired = VkApiSession(
            token = "synthetic-api",
            commonToken = "synthetic-common",
            userID = "12345",
            displayName = "Synthetic VK",
            expiresAtSeconds = (now - 1).toDouble(),
            verifiedAtSeconds = (now - 3_600).toDouble(),
        )
        assertTrue(VkSessionRenewalPolicy.needsRefresh(expired, now))
        assertFalse(VkSessionRenewalPolicy.canUseAfterRefreshFailure(expired, now))
        val valid = expired.copy(expiresAtSeconds = (now + 300).toDouble())
        assertTrue(VkSessionRenewalPolicy.canUseAfterRefreshFailure(valid, now))
        assertTrue(VkSessionRenewalPolicy.shouldForceRefreshAfterCallError(1117, false))
        assertFalse(VkSessionRenewalPolicy.shouldForceRefreshAfterCallError(1117, true))
        assertFalse(VkSessionRenewalPolicy.shouldForceRefreshAfterCallError(9005, false))
    }

    @Test
    fun providerReplyParsingKeepsPendingDistinctFromSuccess() {
        val pending = VkQrHttpTransport.decodeReply(
            """{"response":{"status":1,"expires_in":60,"polling_delay":3}}""",
            VkQrEndpoint.START,
        )
        val success = VkQrHttpTransport.decodeReply(
            """{"response":{"status":2,"access_token":"synthetic-api","user_id":12345}}""",
            VkQrEndpoint.POLL,
        )
        assertEquals(1, pending.status)
        assertEquals(null, pending.token)
        assertEquals(2, success.status)
        assertEquals("12345", success.userID)
    }
}
