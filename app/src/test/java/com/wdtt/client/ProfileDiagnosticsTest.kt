package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDiagnosticsTest {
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
