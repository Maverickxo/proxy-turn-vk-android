package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceCallTest {
    @Test
    fun canonicalizesOnlyTheSupportedWorkspaceJoinShape() {
        assertEquals(
            "https://calls.myteam.mail.ru/join/room_ABC-123",
            WorkspaceCallLink.validated(" https://CALLS.MYTEAM.MAIL.RU/join/room_ABC-123 "),
        )
        assertNull(WorkspaceCallLink.validated("http://calls.myteam.mail.ru/join/room"))
        assertNull(WorkspaceCallLink.validated("https://calls.myteam.mail.ru/join/room?token=x"))
        assertNull(WorkspaceCallLink.validated("https://calls.myteam.mail.ru/room/room"))
        assertNull(WorkspaceCallLink.validated("https://calls.myteam.mail.ru/join/room/extra"))
    }

    @Test
    fun replacementChangesExactlyTheBlockedSlotAndKeepsPoolSize() {
        val old = listOf("hashAAAA", "hashBBBB", "hashCCCC", "hashDDDD")
        val replacement = listOf("hashAAAA", "hashNEW1", "hashCCCC", "hashDDDD")
        assertEquals(true, ServerVKClient.validSingleReplacement(old, replacement, "hashBBBB"))
        assertEquals(false, ServerVKClient.validSingleReplacement(old, replacement, "hashAAAA"))
        assertEquals(false, ServerVKClient.validSingleReplacement(old, old, "hashBBBB"))
        assertEquals(false, ServerVKClient.validSingleReplacement(old, replacement + "hashEEEE", "hashBBBB"))
    }
}
