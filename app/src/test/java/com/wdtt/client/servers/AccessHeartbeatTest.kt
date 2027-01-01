package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccessHeartbeatTest {
    @Test
    fun explicitSupportedDenialStopsVpn() {
        val expected = mapOf(
            "access_disabled" to "Доступ приостановлен администратором. VPN отключён.",
            "unauthorized" to "Сервер отклонил доступ. VPN отключён.",
            "device_bound" to "Привязка этого устройства больше не действует. VPN отключён.",
            "access_expired" to "Срок доступа истёк. VPN отключён.",
            "traffic_limit" to "Лимит трафика исчерпан. VPN отключён.",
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
            """{"ok":false,"code":"access_disabled","heartbeatSupported":true}""",
        )
        assertEquals("access_disabled", denial?.code)
    }

    @Test
    fun incompleteOrAmbiguousResponsesKeepTheSession() {
        val denial = """{"heartbeatSupported":true,"ok":false,"code":"access_disabled"}"""
        for (invalid in listOf(
            denial.replace("\"ok\":false,", ""),
            denial.replace("false", "null"),
            denial.replace("false", "0"),
            denial.replace("false", "\"false\""),
            denial.replace("true", "1"),
            denial.replace("true", "\"true\""),
            denial + "{}",
            denial + " ".repeat(4096),
            denial.replace("access_disabled", "sync_conflict"),
            denial.replace("access_disabled", "device_limit"),
        )) {
            assertNull(AccessHeartbeatClient.denialDetails(403, invalid))
        }
        assertEquals("access_disabled", AccessHeartbeatClient.denialDetails(403, denial)?.code)
    }
}
