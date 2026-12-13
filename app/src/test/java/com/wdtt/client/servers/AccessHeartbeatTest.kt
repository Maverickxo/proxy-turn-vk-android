package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccessHeartbeatTest {
    @Test
    fun explicitSupportedDenialStopsVpn() {
        val expected = mapOf(
            "access_disabled" to "Доступ отозван администратором. VPN отключён.",
            "unauthorized" to "Доступ отозван администратором. VPN отключён.",
            "device_bound" to "Привязка этого устройства больше не действует. VPN отключён.",
            "access_expired" to "Срок доступа истёк. VPN отключён.",
            "traffic_limit" to "Лимит трафика исчерпан. VPN отключён.",
            "device_limit" to "Достигнут лимит устройств. VPN отключён.",
        )
        expected.forEach { (code, message) ->
            assertEquals(
                message,
                AccessHeartbeatClient.denial(
                    403,
                    """{"ok":false,"code":"$code","heartbeatSupported":true}""",
                ),
            )
        }
    }

    @Test
    fun oldServerAndNetworkErrorsCannotRevokeAccess() {
        assertNull(AccessHeartbeatClient.denial(400, """{"code":"invalid_request"}"""))
        assertNull(AccessHeartbeatClient.denial(403, """{"ok":false,"code":"unauthorized"}"""))
        assertNull(AccessHeartbeatClient.denial(500, """{"heartbeatSupported":true,"code":"unauthorized"}"""))
    }

    @Test
    fun unknownSupportedFailureCannotRevokeAccess() {
        assertNull(
            AccessHeartbeatClient.denial(
                403,
                """{"ok":false,"code":"storage_unavailable","heartbeatSupported":true}""",
            ),
        )
        assertNull(
            AccessHeartbeatClient.denial(
                403,
                """{"ok":true,"code":"access_disabled","heartbeatSupported":true}""",
            ),
        )
    }

    @Test
    fun denialDetailsPreserveCodeForPersistedFailClosedState() {
        val denial = AccessHeartbeatClient.denialDetails(
            403,
            """{"ok":false,"code":"sync_conflict","heartbeatSupported":true}""",
        )
        assertEquals("sync_conflict", denial?.code)
    }
}
