package com.wdtt.client

import com.wdtt.client.support.DiagnosticSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSanitizerTest {
    @Test
    fun removesCredentialsLinksAndPrivateKeysBeforeUpload() {
        val source = """
            password=very-secret
            Authorization: Bearer abc.def-123
            qwdtt://config?token=secret
            https://vk.com/call/join/secret-hash
            -----BEGIN PRIVATE KEY-----
            hidden-key
            -----END PRIVATE KEY-----
        """.trimIndent()

        val result = DiagnosticSanitizer.redactForUpload(source)

        assertFalse(result.contains("very-secret"))
        assertFalse(result.contains("abc.def-123"))
        assertFalse(result.contains("secret-hash"))
        assertFalse(result.contains("hidden-key"))
        assertTrue(result.contains("<redacted>"))
        assertTrue(result.contains("<redacted-connection-link>"))
        assertTrue(result.contains("<redacted-vk-link>"))
        assertTrue(result.contains("<redacted-private-key>"))
    }

    @Test
    fun byteLimitKeepsValidUtf8Tail() {
        val result = DiagnosticSanitizer.redactForUpload("я".repeat(1_000), maximumBytes = 101)

        assertTrue(result.startsWith("[Ранние строки"))
        assertFalse(result.contains('\uFFFD'))
    }

    @Test
    fun journalRedactionRemovesVkAndTurnSecretsBeforeStorage() {
        val source = "Cookie: remixsid=session-secret; p=second-secret access_token=api-secret TURN_CREDS|hash|encoded-password"
        val result = DiagnosticSanitizer.redactSecrets(source)

        assertFalse(result.contains("session-secret"))
        assertFalse(result.contains("second-secret"))
        assertFalse(result.contains("api-secret"))
        assertFalse(result.contains("encoded-password"))
    }

    @Test
    fun sectionLimitKeepsUtf8TailAndMarker() {
        val result = DiagnosticSanitizer.keepUtf8Tail(
            "начало-" + "я".repeat(100) + "-конец",
            maximumBytes = 25,
            omittedMarker = "[сокращено]",
        )

        assertTrue(result.startsWith("[сокращено]\n"))
        assertTrue(result.endsWith("-конец"))
        assertFalse(result.contains('\uFFFD'))
        assertEquals(result, DiagnosticSanitizer.keepUtf8Tail(result, 10_000, "unused"))
    }
}
