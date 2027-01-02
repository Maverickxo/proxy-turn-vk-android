package com.wdtt.client

import com.wdtt.client.RussianBypassRouteStore.FAILURE_RETRY_INTERVAL_MS
import com.wdtt.client.RussianBypassRouteStore.RefreshOutcome
import com.wdtt.client.RussianBypassRouteStore.SUCCESS_REFRESH_INTERVAL_MS
import com.wdtt.client.RussianBypassRouteStore.remaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RussianRouteRefreshTest {
    @Test fun persistedIntervalsSurviveReconnectionAndClockChanges() {
        val now = 1_700_000_000_000L
        assertEquals(0L, remaining(now, 0, 0))
        assertEquals(0L, remaining(now, now + 1, now + 1))
        assertEquals(12 * 60 * 60 * 1000L - 700, remaining(now, now - 700, now - 900))
        assertEquals(15 * 60 * 1000L - 50, remaining(now, 0, now - 50))
        assertEquals(0L, remaining(now, now - SUCCESS_REFRESH_INTERVAL_MS, now - FAILURE_RETRY_INTERVAL_MS))
    }

    @Test fun retriesOnceThenBacksOffAndOnlyAppliesChangedCopies() = runBlocking {
        var now = 0L
        var applied = 0
        val starts = mutableListOf<Long>()
        val outcomes = listOf(RefreshOutcome.FAILED, RefreshOutcome.FAILED, RefreshOutcome.UPDATED)
        try {
            RussianBypassRouteStore.watch(
                waitMillis = { 0L },
                refresh = {
                    if (starts.size == outcomes.size) throw CancellationException()
                    starts.add(now)
                    outcomes[starts.lastIndex]
                },
                onChange = { applied++ },
                wait = { now += it },
            )
            fail("must stop after cancellation")
        } catch (_: CancellationException) {
            assertEquals(listOf(0L, 900_000L, 900_000L + 43_200_000L), starts)
            assertEquals(1, applied)
        }
    }

    @Test fun unchangedResponseDoesNotReapplyAndCancellationEndsMonitoring() = runBlocking {
        var attempts = 0
        try {
            RussianBypassRouteStore.watch(
                waitMillis = { if (attempts == 0) 0L else SUCCESS_REFRESH_INTERVAL_MS },
                refresh = { attempts++; RefreshOutcome.NOT_DUE },
                onChange = { fail("unexpected reapply") },
                wait = { if (it > 0) throw CancellationException() },
            )
            fail("must stop after cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, attempts)
        }
    }

    @Test fun onlyReplaceableRoutesLeaveThePlatformTable() {
        val manual = Ipv4Cidr(0xcb007100, 24)
        val seed = Ipv4Cidr(0xc6336400, 24)
        val remote = Ipv4Cidr(0x2d0b0000, 16)
        val plan = BypassRoutes.Plan(listOf(manual), listOf(seed), listOf(manual, remote), emptyList(), listOf("domain:ru"))
        val live = plan.platformRoutes(native = true, live = true).direct
        assertEquals(setOf(manual, seed), live.toSet())
        assertTrue(remote in plan.platformRoutes(native = true, live = false).direct)
        assertEquals(2, plan.platformRoutes(native = false, live = true).excludeCount)
    }
}
