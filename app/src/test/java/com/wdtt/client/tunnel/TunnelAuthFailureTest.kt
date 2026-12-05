package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TunnelAuthFailureTest {
    @Test
    fun deactivatedCredentialIsShownAsAdministratorRevoke() {
        assertEquals(
            "Доступ отозван администратором",
            fatalAuthUiMessage("FATAL_AUTH: доступ запрещён (deactivated)", wasConnected = false),
        )
    }

    @Test
    fun removedCredentialAfterReadySessionIsShownAsRevoke() {
        assertEquals(
            "Доступ отозван администратором",
            fatalAuthUiMessage("FATAL_AUTH: неверный пароль подключения", wasConnected = true),
        )
    }

    @Test
    fun initialWrongPasswordKeepsSpecificMessage() {
        assertEquals(
            "Неверный пароль подключения",
            fatalAuthUiMessage("FATAL_AUTH: неверный пароль подключения", wasConnected = false),
        )
        assertNull(fatalAuthUiMessage("connection reset by peer", wasConnected = true))
    }
}
