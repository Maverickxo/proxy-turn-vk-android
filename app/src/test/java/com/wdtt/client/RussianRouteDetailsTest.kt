package com.wdtt.client

import com.wdtt.client.ui.russianRouteDetails
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class RussianRouteDetailsTest {
    private val now = Instant.parse("2027-01-02T13:45:00Z").toEpochMilli()
    private val zone = ZoneOffset.ofHours(4)
    private val status = RussianBypassRouteStore.Status(1642, now, now, false, false, now + 43_200_000L)

    @Test fun distinguishesSavedFromEngineAcknowledgedAndUsesLocalTime() {
        val text = russianRouteDetails(status, 1641, false, zone)
        assertTrue("активно 1641 из 1642" in text)
        assertTrue("Подсети Amnezia" in text)
        assertFalse("GitHub" in text)
        assertTrue("обновлён 02.01 в 17:45" in text)
        assertTrue("Следующая проверка 03.01 в 05:45" in text)
        val stopped = russianRouteDetails(status.copy(nextAt = null), null, false, zone)
        assertTrue("сохранено 1642" in stopped)
        assertFalse("активно" in stopped || "Следующая проверка" in stopped)
    }

    @Test fun successfulRecheckDoesNotChangeTheUpdateTime() {
        val text = russianRouteDetails(status.copy(checkedAt = now + 300_000), 1641, false, zone)
        assertTrue("обновлён 02.01 в 17:45" in text)
        assertTrue("Проверено 02.01 в 17:50" in text)
    }

    @Test fun failurePendingAndEmptyStatesDoNotClaimAWorkingNewList() {
        val failure = status.copy(failed = true, nextAt = now + 900_000L)
        val text = russianRouteDetails(failure, 1641, false, zone)
        assertTrue("предыдущая версия" in text)
        assertTrue("Повторная попытка 02.01 в 18:00" in text)
        val empty = russianRouteDetails(failure.copy(saved = 0, updatedAt = 0, checkedAt = 0), 0, false, zone)
        assertTrue("встроенные домены" in empty)
        assertFalse("обновлён" in empty)
        val pending = russianRouteDetails(status, 1650, true, zone)
        assertTrue("при переподключении" in pending)
        assertFalse("1650 из 1642" in pending)
        val loading = russianRouteDetails(status.copy(checking = true), 1641, false, zone)
        assertTrue("Проверяем список" in loading)
        assertFalse("Следующая проверка" in loading)
    }
}
