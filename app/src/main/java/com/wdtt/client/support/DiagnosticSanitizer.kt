package com.wdtt.client.support

object DiagnosticSanitizer {
    private const val DEFAULT_MAXIMUM_BYTES = 480_000
    private const val SOURCE_TAIL_CHARS = 600_000

    private val assignment = Regex(
        """(?i)(\b(?:authorization|password|passwd|pass|passphrase|p12[_ -]?password|ssh[_ -]?password|token|access_token|refresh_token|cookie|set-cookie|private[_ -]?key|preshared[_ -]?key|api[_ -]?key|client[_ -]?secret|wrap[_ -]?password|stats[_ -]?token|admin[_ -]?token|vk[_ -]?hash|call[_ -]?hash)\b\s*[\"']?\s*[:=]\s*)(?:Bearer\s+)?(?:\"[^\"]*\"|'[^']*'|[^\s,;]+)"""
    )
    private val bearer = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/\-]+=*""")
    private val vkSessionCookie = Regex("""(?i)\b(remixsid|p)=([^;\s]+)""")
    private val accessTokenQuery = Regex("""(?i)(access_token=)[^&\s]+""")
    private val turnCredsCommand = Regex("""(?i)TURN_CREDS\|[^\r\n\s]+""")
    private val vkLink = Regex("""(?i)https?://(?:m\.)?vk\.com/call/join/[^\s\"'<>]+|https?://vk\.cc/[A-Za-z0-9_-]+""")
    private val connectionLink = Regex("""(?i)(?:qwdtt|wdtt|csqtt|freeturn|vkturnproxy)://[^\s\"'<>]+""")
    private val privateKey = Regex(
        """(?is)-----BEGIN(?: RSA| EC| OPENSSH)? PRIVATE KEY-----.*?-----END(?: RSA| EC| OPENSSH)? PRIVATE KEY-----"""
    )

    /** Keeps a valid UTF-8 tail with a visible marker when a report section is too large. */
    fun keepUtf8Tail(text: String, maximumBytes: Int, omittedMarker: String): String {
        require(maximumBytes > 0) { "maximumBytes must be positive" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maximumBytes) return text
        var start = bytes.size - maximumBytes
        while (start < bytes.size && (bytes[start].toInt() and 0xC0) == 0x80) start++
        return omittedMarker.trimEnd() + "\n" +
            bytes.copyOfRange(start, bytes.size).toString(Charsets.UTF_8)
    }

    /** Same on-device privacy boundary and byte budget used by the iOS client. */
    fun redactForUpload(text: String, maximumBytes: Int = DEFAULT_MAXIMUM_BYTES): String {
        if (text.isEmpty()) return ""
        var result = redactSecrets(text.takeLast(SOURCE_TAIL_CHARS))
        result = vkLink.replace(result, "<redacted-vk-link>")
        result = connectionLink.replace(result, "<redacted-connection-link>")

        val bytes = result.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maximumBytes) return result
        return keepUtf8Tail(
            result,
            maximumBytes,
            "[Ранние строки журнала не включены в отправку]",
        )
    }

    /** Redaction applied before a line ever reaches the on-device journal. */
    fun redactSecrets(text: String): String {
        var result = text
        result = assignment.replace(result, "$1<redacted>")
        result = bearer.replace(result, "Bearer <redacted>")
        result = vkSessionCookie.replace(result, "$1=<redacted>")
        result = accessTokenQuery.replace(result, "$1<redacted>")
        result = turnCredsCommand.replace(result, "TURN_CREDS|<redacted>")
        result = privateKey.replace(result, "<redacted-private-key>")
        return result
    }
}
