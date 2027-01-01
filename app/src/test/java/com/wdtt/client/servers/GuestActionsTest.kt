package com.wdtt.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GuestActionsTest {
    private val guest = ManagedGuest(
        id = "77777777-7777-4777-8777-777777777777", name = "Fixture", maxDevices = 2,
        devicesBound = 1, expiresAt = 0, active = true, online = true, pending = false,
        personalVk = true, revoked = false, downloadMbps = 10.0, uploadMbps = 5.0,
        mutationsSupported = true, deleteSupported = true, devices = emptyList(),
        uploadBytes = 10, downloadBytes = 20, trafficLimitBytes = 100, disconnectSupported = true,
    )
    private fun actions(user: ManagedGuest) = GuestAction.values().filter { user.allows(it, 1000) }.toSet()

    @Test fun activeAndSuspendedHaveDifferentActions() {
        assertEquals(GuestAction.values().toSet() - GuestAction.RESUME, actions(guest))
        val paused = guest.copy(active = false, paused = true)
        assertEquals("Приостановлен", paused.statusTitle())
        assertEquals(setOf(GuestAction.RESUME, GuestAction.RESET, GuestAction.DELETE), actions(paused))
        assertTrue(paused.editable)
        assertFalse(paused.canConnect())
        assertFalse(guest.copy(disconnectSupported = false).allows(GuestAction.DISCONNECT))
    }

    @Test fun revokedIsReadOnlyExceptDeletionEvenIfStatusIsStale() {
        for (active in listOf(true, false)) {
            val revoked = guest.copy(revoked = true, active = active, paused = true)
            assertEquals(setOf(GuestAction.DELETE), actions(revoked))
            assertFalse(revoked.editable || revoked.canDetach || revoked.canConnect())
            assertEquals("Доступ отозван", revoked.statusTitle())
            assertTrue(actions(revoked.copy(deleteSupported = false)).isEmpty())
        }
        val pending = guest.copy(pending = true)
        assertEquals(setOf(GuestAction.REVOKE, GuestAction.DELETE), actions(pending))
        assertFalse(pending.editable || pending.canDetach || pending.canConnect())
    }

    @Test fun expiryAndQuotaNeedTheirOwnCorrection() {
        val expired = guest.copy(active = false, expiresAt = 1000)
        val limited = guest.copy(active = false, trafficLimitBytes = 30)
        assertEquals("Срок истёк", expired.statusTitle(1000))
        assertEquals("Лимит исчерпан", limited.statusTitle())
        for (user in listOf(expired, limited)) {
            assertFalse(user.allows(GuestAction.RESUME, 1000))
            assertTrue(user.editable)
        }
        assertFalse(guest.copy(active = false, trafficLimitBytes = null).allows(GuestAction.RESUME))
        assertFalse(guest.copy(downloadBytes = null).allows(GuestAction.RESET))
    }

    @Test fun receiptAndReplyMustMatchAction() {
        for (action in GuestAction.values()) {
            val id = if (action.requiresReceipt) "22222222-2222-4222-8222-222222222222" else ""
            val payload = VpsGuestRequest(action.operation, id = guest.id, mutationId = id).toJson()
            assertEquals(guest.id, payload.getString("id"))
            assertEquals(action in setOf(GuestAction.DELETE, GuestAction.RESET, GuestAction.DISCONNECT), payload.has("mutation_id"))
            assertFalse(action.confirmed(JSONObject()))
        }
        val paused = JSONObject("""{"updated":true,"paused":true}""")
        assertTrue(GuestAction.PAUSE.confirmed(paused))
        assertFalse(GuestAction.RESUME.confirmed(paused))
        assertFalse(GuestAction.DISCONNECT.confirmed(paused))
        assertTrue(GuestAction.RESUME.confirmed(paused.put("paused",false)))
        assertTrue(GuestAction.DISCONNECT.confirmed(JSONObject("""{"updated":true,"disconnected":true}""")))
        assertFalse(GuestAction.DELETE.confirmed(JSONObject("""{"revoked":true}""")))
    }
}
