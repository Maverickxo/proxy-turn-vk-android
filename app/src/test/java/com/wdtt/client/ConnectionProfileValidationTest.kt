package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionProfileValidationTest {
    private fun profile(
        peer: String = "vpn.example:56000",
        hashes: String = "1234567890abcdef",
        password: String = "secret",
        useGlobal: Boolean = false,
    ) = ConnectionProfile(
        id = "profile",
        name = "Shadow Link",
        peer = peer,
        vkHashes = hashes,
        workersPerHash = 9,
        listenPort = 9000,
        password = password,
        useGlobalHashes = useGlobal,
    )

    @Test fun validLocalProfileCanStart() {
        assertNull(profile().connectionValidationIssue(""))
    }

    @Test fun globalHashModeUsesGlobalValue() {
        val value = profile(hashes = "local-is-ignored", useGlobal = true)
        assertEquals("Добавьте хотя бы одну ссылку VK.", value.connectionValidationIssue(""))
        assertNull(value.connectionValidationIssue("1234567890abcdef"))
    }

    @Test fun missingRequiredFieldsAreBlocked() {
        assertEquals("Укажите адрес сервера.", profile(peer = "").connectionValidationIssue(""))
        assertEquals("Проверьте формат ссылок VK.", profile(hashes = "short").connectionValidationIssue(""))
        assertEquals("Укажите пароль подключения.", profile(password = "").connectionValidationIssue(""))
    }
}
