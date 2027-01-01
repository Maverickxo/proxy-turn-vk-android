package com.wdtt.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AccessHeartbeatScheduleTest {
    private val forbidden = """{"heartbeatSupported":true,"ok":false,"code":"access_expired"}"""

    @Test fun firstRequestIsImmediateAndDenialNeverSleeps() = runBlocking {
        var requests = 0
        val denial = AccessHeartbeatClient.monitor(
            sessionActive = { true },
            request = {
                check(++requests == 1)
                AccessHeartbeatClient.outcome(403, forbidden)
            },
            waitMillis = { error("unexpected wait") },
        )
        assertEquals("access_expired", denial?.code)
    }

    @Test fun failuresCapAtFiveMinutesThenRecoveryResetsTheSchedule() = runBlocking {
        val codes = listOf(200, 500, 301, 404, 403, 503, 401, 204, 500, 299)
        val waits = mutableListOf<Long>()
        var index = 0
        assertNull(AccessHeartbeatClient.monitor(
            sessionActive = { waits.size < codes.size },
            request = {
                assertEquals(index, waits.size)
                AccessHeartbeatClient.outcome(codes[index++], "invalid")
            },
            waitMillis = { waits.add(it) },
        ))
        assertEquals(listOf(60, 30, 60, 120, 240, 300, 300, 60, 30, 60).map { it * 1000L }, waits)
    }

    @Test fun cancellationDuringBackoffStopsPollingAndNextSessionStartsFresh() = runBlocking {
        val sleeping = CompletableDeferred<Unit>()
        val waits = mutableListOf<Long>()
        val job = launch {
            AccessHeartbeatClient.monitor({ true }, { AccessHeartbeatClient.Retry }) {
                waits.add(it)
                if (waits.size == 3) {
                    sleeping.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
            }
        }
        sleeping.await()
        job.cancelAndJoin()
        val denied = AccessHeartbeatClient.monitor({ true }, {
            if (waits.size == 3) AccessHeartbeatClient.Retry else AccessHeartbeatClient.outcome(403, forbidden)
        }) { check(waits.size == 3); waits.add(it) }
        assertEquals("access_expired", denied?.code)
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 30_000L), waits)
    }

    @Test fun responseAfterSessionEndedIsIgnored() = runBlocking {
        var active = true
        assertNull(AccessHeartbeatClient.monitor({ active }, {
            active = false
            AccessHeartbeatClient.outcome(403, forbidden)
        }) { error("session ended") })
    }
}
