package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileSyncSchedulerTest {
    @Test fun failureBackoffIsBoundedAndResetsAfterSuccess() {
        assertEquals(20_000L, ProfileSyncScheduler.nextDelayMs(null, false))
        assertEquals(40_000L, ProfileSyncScheduler.nextDelayMs(20_000L, false))
        assertEquals(80_000L, ProfileSyncScheduler.nextDelayMs(40_000L, false))
        assertEquals(300_000L, ProfileSyncScheduler.nextDelayMs(300_000L, false))
        assertEquals(20_000L, ProfileSyncScheduler.nextDelayMs(300_000L, true))
    }

    @Test fun jitterCannotExceedTheBoundedWindow() {
        assertEquals(25_000L, ProfileSyncScheduler.nextDelayMs(null, false, 5_000L))
        assertEquals(20_000L, ProfileSyncScheduler.nextDelayMs(null, false, -10L))
    }
}
