package com.wdtt.client

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SessionProfileTest {
    private val first = ConnectionProfile("a", "Amsterdam", "one.example:56000", "", 4, 9000, "sample")
    private val next = first.copy(id = "b", name = "Berlin", peer = "two.example:56000")

    @Test fun changingBeforeServiceDispatchCannotSubstituteTheOtherProfile() {
        val failure = assertThrows(IllegalStateException::class.java) {
            SessionTarget.start(next.id, first.id)
        }
        assertEquals(PROFILE_CHANGED, failure.message)
    }

    @Test fun changingDuringPreparationCancelsTheOriginalAttempt() {
        for (request in listOf(first.id, null)) {
            val target = SessionTarget.start(first.id, request)
            target.checkSelection(first.id)
            assertFalse(target.acceptsSelection(next.id))
            assertThrows(IllegalStateException::class.java) { target.checkSelection(next.id) }
            assertThrows(IllegalStateException::class.java) { target.checkSelection("") }
        }
    }

    @Test fun liveNotificationsCountersAndSyncStayWithTheOriginalOwner() = runBlocking {
        val target = SessionTarget.restore(first.id, next.id)
        val profile = requireNotNull(target.load { id -> listOf(first, next).single { it.id == id } })
        target.checkSelection(next.id)
        val params = TunnelParams(peer = profile.peer, vkHashes = "", workersPerHash = 4, port = 9000,
            profileId = profile.id, profileName = profile.name, launchTarget = target)
        assertEquals(first.id, params.profileId)
        assertEquals(first.peer, params.peer)
        assertEquals(first.name, VpnNotificationContent.cleanProfileName(params.profileName))
        assertEquals(first.id, SessionTarget.syncOwner(next.id, params.profileId, busy = true))
        assertEquals("", SessionTarget.syncOwner(next.id, "", busy = true))
        assertEquals(next.id, SessionTarget.syncOwner(next.id, first.id, busy = false))
    }

    @Test fun missingSessionOrDeletedProfileNeverFallsBackToNextChoice() = runBlocking {
        assertThrows(IllegalStateException::class.java) { SessionTarget.restore(null, next.id) }
        val recovery = SessionTarget.restore(first.id, next.id)
        assertTrue(runCatching { recovery.load { null } }.isFailure)
        assertTrue(runCatching { recovery.load { next } }.isFailure)
        assertTrue(runCatching { SessionTarget.start(first.id, first.id).load { null } }.isFailure)
    }

    @Test fun profilelessManualSessionCannotBeRestoredAsADifferentProfile() = runBlocking {
        assertNull(SessionTarget.restore("", "").load { error("unexpected lookup") })
        assertThrows(IllegalStateException::class.java) { SessionTarget.restore("", next.id) }
        Unit
    }
}
