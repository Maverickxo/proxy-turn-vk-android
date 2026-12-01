package com.wdtt.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateVersionTest {
    @Test
    fun shadowLinkBuildSuffixIsCompared() {
        assertTrue(isNewerVersion("1.6.4-shadowlink.3", "v1.6.4-shadowlink.4"))
        assertFalse(isNewerVersion("1.6.4-shadowlink.4", "v1.6.4-shadowlink.3"))
    }

    @Test
    fun stableReleaseWinsOverPrerelease() {
        assertTrue(isNewerVersion("1.6.4-beta.2", "v1.6.4"))
        assertFalse(isNewerVersion("1.6.4", "v1.6.5-beta.1", includePrerelease = false))
        assertTrue(isNewerVersion("1.6.4", "v1.6.5-beta.1", includePrerelease = true))
    }

    @Test
    fun updateIntervalCanBeDisabled() {
        assertTrue(updateIntervalHoursToMillis(24) == 86_400_000L)
        assertTrue(updateIntervalHoursToMillis(UPDATE_CHECK_NEVER) == null)
    }
}
