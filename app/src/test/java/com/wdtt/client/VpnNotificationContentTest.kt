package com.wdtt.client

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnNotificationContentTest {
    @Test
    fun profileNameIsSingleLineAndEmptyNamesStayEmpty() {
        assertEquals("Сервер у друзей", VpnNotificationContent.cleanProfileName("  Сервер\n\tу   друзей  "))
        assertEquals("", VpnNotificationContent.cleanProfileName(" \n\t "))
    }

    @Test
    fun trafficIsHiddenUntilTheCurrentSessionHasBytes() {
        assertFalse(VpnNotificationContent.hasTraffic(ShadowLiveStats()))
        assertTrue(VpnNotificationContent.hasTraffic(ShadowLiveStats(rxBytes = 1L)))
        assertTrue(VpnNotificationContent.hasTraffic(ShadowLiveStats(txBytes = 1L)))
    }

    @Test
    fun trafficFormattingUsesLocaleAndOneFractionDigit() {
        val bytesFor24_8MiB = 26_004_684L
        assertEquals("24,8 МБ", VpnNotificationContent.formatBytes(bytesFor24_8MiB, Locale("ru")))
        assertEquals("24.8 МБ", VpnNotificationContent.formatBytes(bytesFor24_8MiB, Locale.US))
    }

    @Test
    fun stateResolutionUsesRestoringBeforeConnected() {
        assertEquals(
            VpnNotificationPhase.RESTORING,
            VpnNotificationContent.phaseFor("Ожидание сети...", true, false, false),
        )
        assertEquals(
            VpnNotificationPhase.RESTORING,
            VpnNotificationContent.phaseFor("Туннель активен", true, false, true),
        )
        assertEquals(
            VpnNotificationPhase.CONNECTED,
            VpnNotificationContent.phaseFor("Туннель активен", true, false, false),
        )
        assertEquals(
            VpnNotificationPhase.CONNECTING,
            VpnNotificationContent.phaseFor("Подключение...", false, true, false),
        )
        assertEquals(
            VpnNotificationPhase.ERROR,
            VpnNotificationContent.phaseFor("VPN недоступен", false, false, false),
        )
    }

    @Test
    fun elapsedRealtimeStartIsConvertedToWallClock() {
        assertEquals(
            1_700_000_000_000L,
            VpnNotificationContent.wallClockStartMs(
                rawStartMs = 5_000L,
                nowWallClockMs = 1_700_000_010_000L,
                nowElapsedMs = 15_000L,
            ),
        )
        assertEquals(
            1_700_000_000_000L,
            VpnNotificationContent.wallClockStartMs(
                rawStartMs = 1_700_000_000_000L,
                nowWallClockMs = 1_700_000_010_000L,
                nowElapsedMs = 15_000L,
            ),
        )
    }
}
