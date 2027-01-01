package com.wdtt.client

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class InvitationImportTest {
    private val original = ConnectionProfile(
        "new", "Guest", "vpn.example.org:56000", "", 4, 9000, "test-password",
        invitationId = "9a513967-b5da-4057-ab46-bc5121d04d81",
        vkHashSource = VKHashSource.PERSONAL,
    )
    private val local = original.copy(
        id = "existing", name = "My phone", vkHashSource = VKHashSource.WORKSPACE,
        managedSubId = "user-A", managedConfigRevision = 42, serverRawPort = 56003,
        personalVkHashes = "my-test-room", workspaceCallLink = "https://calls.myteam.mail.ru/join/local-room",
        guestStatsToken = "current-token", groupId = "personal",
    )

    @Test fun beforeAndAfterSync() {
        val first = original.copy(id = "first")
        assertSame(first, original.existingInvitation(listOf(first)))
        assertSame(local, original.existingInvitation(listOf(local)))
        assertSame(local, original.copy(invitationId = original.invitationId.uppercase(), managedSubId = "user-A")
            .existingInvitation(listOf(local)))
    }

    @Test fun differentIdentityOrEndpointDoesNotReuseLocalData() {
        for (different in listOf(
            original.copy(invitationId = ""), original.copy(invitationId = "different"),
            original.copy(peer = "other.example.org:56000"), original.copy(password = "another"),
            original.copy(serverRawPort = 56004), original.copy(managedSubId = "user-B"),
        )) assertNull(different.existingInvitation(listOf(local)))
        assertNull(original.existingInvitation(listOf(local.copy(isolatedSubscriptionSync = true))))
        assertNull(original.copy(password = "").existingInvitation(listOf(local.copy(password = ""))))
    }

    @Test fun missingAccountNeverGuessesBetweenConflictingIdentities() {
        val other = local.copy(managedSubId = "user-B", id = "other")
        val saved = listOf(local, other)
        assertNull(original.existingInvitation(saved))
        assertSame(other, original.copy(managedSubId = "user-B").existingInvitation(saved))
    }
}
