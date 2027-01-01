package com.wdtt.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class AccessHeartbeatSessionTest {
    private val a = ConnectionProfile(
        "a", "Germany", "vpn.example:56000", "synthetic-room-0001", 1, 9000, "fixture",
        invitationId = "invitation-a", managedSubId = "subscription-a",
        serverVK = ServerVKSettings(
            endpoint = "https://vpn.example:8443/v1/vk",
            deviceId = "12345678-1234-1234-1234-123456789012",
        ),
    )
    private val b = a.copy(id = "b", name = "Netherlands")
    private val config = requireNotNull(AccessHeartbeatConfig.fromProfile(a) { error("unexpected fallback") })
    private val denial = AccessHeartbeatClient.Denial("access_disabled", "paused")

    @Test fun changingSelectionDoesNotRedirectTheWrite() = runBlocking {
        val edited = a.copy(name = "edited", trafficMb = 15.0,
            serverVK = a.serverVK.copy(hashes = "updated-room-0001"))
        val records = mutableMapOf(a.id to edited, b.id to b)
        var stopped = 0
        AccessHeartbeatClient.applyDenial(config, denial, { owner, result, job ->
            assertTrue(job.isActive)
            val row = records.getValue(owner.profileId)
            records[owner.profileId] = row.copy(serverVK = requireNotNull(owner.deniedSettings(row, result, 10)))
        }, { stopped++ })
        assertEquals(1, stopped)
        assertEquals(b, records[b.id])
        assertEquals(edited.copy(serverVK = edited.serverVK.copy(
            deniedAt = 10, deniedCode = denial.code, deniedMessage = denial.message)), records[a.id])
    }

    @Test fun deletedOrReplacedProfileIsNeverWritten() {
        listOf(null, b, a.copy(password = "new"), a.copy(peer = "new.example:56000"),
            a.copy(invitationId = "new"), a.copy(managedSubId = "new"),
            a.copy(serverVK = a.serverVK.copy(deviceId = "new")),
            a.copy(serverVK = a.serverVK.copy(endpoint = "https://new.example/v1/vk"))
        ).forEach { assertNull(config.deniedSettings(it, denial, 1)) }
    }

    @Test fun cancellationDuringStoreWaitCannotStopReplacementEvenOnSameProfile() = runBlocking {
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var writes = 0
        var stops = 0
        val old = launch {
            AccessHeartbeatClient.applyDenial(config, denial, { _, _, job ->
                saving.complete(Unit)
                withContext(NonCancellable) { release.await() }
                if (job.isActive) writes++
            }, { stops++ })
        }
        saving.await()
        old.cancel()
        release.complete(Unit)
        old.join()
        assertEquals(0, writes)
        assertEquals(0, stops)
        AccessHeartbeatClient.applyDenial(config, denial, { _, _, _ -> writes++ }, { stops++ })
        assertEquals(1, writes)
        assertEquals(1, stops)
    }

    @Test fun responseAfterStopIsIgnored() = runBlocking {
        var writes = 0
        var stops = 0
        val old = launch {
            coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            AccessHeartbeatClient.applyDenial(config, denial, { _, _, _ -> writes++ }, { stops++ })
        }
        old.join()
        assertEquals(0, writes)
        assertEquals(0, stops)
    }

    @Test fun storageErrorDoesNotKeepDeniedSessionAlive() = runBlocking {
        var stops = 0
        AccessHeartbeatClient.applyDenial(config, denial,
            { _, _, _ -> throw java.io.IOException("storage") }, { stops++ })
        assertEquals(1, stops)
    }
}
