package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDiagnosticsTest {
    @Test
    fun workspaceCheckUsesOnlyItsOwnCallAndSelectedTransport() {
        val profile = ConnectionProfile(
            id = "test", name = "WorkSpace", peer = "vpn.invalid:56000",
            vkHashes = "old-rooms", personalVkHashes = "private-rooms",
            workersPerHash = 30, listenPort = 9000, password = "test-password",
            vkHashSource = VKHashSource.WORKSPACE,
            workspaceCallLink = "https://calls.myteam.mail.ru/join/fixture",
        )
        val input = ProfileDiagnostics.workspaceRequest(profile, profile.peer, " relay.invalid:443 ", "tcp")!!
        val request = org.json.JSONObject(input)
        assertEquals(profile.workspaceCallLink, request.getString("link"))
        assertEquals("tcp", request.getString("transport"))
        assertEquals("relay.invalid:443", request.getString("turn"))
        assertTrue(!input.contains("rooms"))
        assertEquals(null, ProfileDiagnostics.workspaceRequest(profile.copy(workspaceCallLink = ""), profile.peer, "", "udp"))
        assertEquals(null, ProfileDiagnostics.workspaceRequest(profile.copy(vkHashSource = VKHashSource.PERSONAL), profile.peer, "", "udp"))
    }

    @Test
    fun workspaceVerdictWithoutPingStillCompletesTheCheck() {
        val events = listOf(
            """{"run":1,"ev":"start","mode":"workspace"}""",
            """{"run":1,"ev":"verdict","code":"workspace_connected","title":"Сервер доступен","sev":"ok","facts":{"handshake_ms":"150"}}""",
            """{"run":1,"ev":"end"}""",
        )
        val state = events.fold(DiagnosticsState(requested = true)) { st, event ->
            ConnectionDiagnostics.apply(st, "DIAG|$event")!!
        }
        assertTrue(!state.running && !state.requested && state.finishedAtMs > 0)
        assertEquals("150", state.verdict?.facts?.get("handshake_ms"))
        assertEquals(DiagSeverity.OK, state.verdict?.severity)
    }

    @Test
    fun nativeProcessWithoutDiagOutputProducesActionableVerdict() {
        val verdict = ProfileDiagnostics.nativeFailureVerdict(2, timedOut = false, output = "flag provided but not defined: -diag")

        assertEquals("native_no_output", verdict.code)
        assertEquals(DiagSeverity.ERROR, verdict.severity)
        assertTrue(verdict.text.contains("код 2"))
        assertTrue(verdict.text.contains("-diag"))
        assertEquals("2", verdict.facts["exit_code"])
    }

    @Test
    fun killedNativeProcessIsReportedAsTimeout() {
        val verdict = ProfileDiagnostics.nativeFailureVerdict(null, timedOut = true, output = null)

        assertEquals("native_timeout", verdict.code)
        assertTrue(verdict.text.contains("не завершилась"))
        assertEquals("unknown", verdict.facts["exit_code"])
    }
}
