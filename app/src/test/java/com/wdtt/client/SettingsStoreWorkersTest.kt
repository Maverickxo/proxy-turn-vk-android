package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsStoreWorkersTest {
    @Test
    fun authorizedModeAllowsThirtyConnectionsRegardlessOfRoomCount() {
        assertEquals(30, SettingsStore.maxWorkers(true, 1))
        assertEquals(30, SettingsStore.maxWorkers(true, 10))
    }

    @Test
    fun legacyAnonymousCeilingStillScalesByRoomCount() {
        assertEquals(27, SettingsStore.maxWorkers(false, 1))
        assertEquals(162, SettingsStore.maxWorkers(false, 10))
    }
}
