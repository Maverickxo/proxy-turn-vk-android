package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSyncTest {
    private val invitation = "11111111-1111-4111-8111-111111111111"
    private val syncID = "22222222-2222-4222-8222-222222222222"

    @Test
    fun androidCodecMatchesCryptoKitDeterministicVector() {
        val bundle = emptyBundle(hashes = listOf("synthetic_room_a"))
        val payload = ProfileSyncCodec.seal(
            bundle = bundle,
            key = ByteArray(32) { 0x07 },
            invitationID = invitation,
            syncID = syncID,
            revision = 1L,
            nonce = ByteArray(12) { 0x03 },
        )

        assertEquals(
            "AwMDAwMDAwMDAwMDXtzVZihbNy0UYnltx3WPaZ9Pj4HV-dwRXLbiwsHfG5rC3hNW857RKa3XOWrio7gkBXluNVX3hU2DliG8Jfp1PN8ttg",
            payload,
        )
        assertEquals(
            bundle,
            ProfileSyncCodec.open(payload, ByteArray(32) { 0x07 }, invitation, syncID, 1L),
        )
    }

    @Test
    fun snapshotNeverContainsRecursiveSyncKey() {
        val bundle = emptyBundle(listOf("synthetic_room_a")).copy(
            syncID = syncID,
            syncKey = encodeBase64Url(ByteArray(32) { 9 }),
        )
        val payload = ProfileSyncCodec.seal(
            bundle, ByteArray(32) { 7 }, invitation, syncID, 1L, ByteArray(12) { 3 },
        )
        val opened = ProfileSyncCodec.open(payload, ByteArray(32) { 7 }, invitation, syncID, 1L)

        assertNull(opened.syncID)
        assertNull(opened.syncKey)
    }

    @Test
    fun threeWayMergeCombinesIndependentHashAndSessionEdits() {
        val base = emptyBundle(listOf("hashAAAA"))
        val local = base.copy(personalHashes = listOf("hashBBBB"))
        val remote = base.copy(
            cookie = VKEnrollmentBundle.Cookie("remixsid=sid; p=pval", 4_102_444_800),
            identity = VKEnrollmentBundle.Identity("Maverick", "123"),
        )

        val merged = ProfileSyncCodec.merge(base, local, remote)

        assertEquals(listOf("hashBBBB"), merged.personalHashes)
        assertEquals(remote.cookie, merged.cookie)
        assertEquals(remote.identity, merged.identity)
    }

    @Test
    fun conflictingSectionRequiresChoiceAndKeepsOtherMergedSection() {
        val base = emptyBundle(listOf("hashAAAA"))
        val local = base.copy(personalHashes = listOf("hashBBBB"))
        val remote = base.copy(
            personalHashes = listOf("hashCCCC"),
            cookie = VKEnrollmentBundle.Cookie("remixsid=sid; p=pval", 4_102_444_800),
        )
        var conflicted = false
        try {
            ProfileSyncCodec.merge(base, local, remote)
        } catch (failure: ProfileSyncFailure) {
            conflicted = failure.reason == ProfileSyncFailureReason.CONFLICT
        }
        assertTrue(conflicted)

        val localChoice = ProfileSyncCodec.merge(base, local, remote, chooseLocalOnConflict = true)
        assertEquals(listOf("hashBBBB"), localChoice.personalHashes)
        assertEquals(remote.cookie, localChoice.cookie)
    }

    @Test
    fun expiredCredentialsNormalizeToEmptyWithoutBecomingLogoutEdit() {
        val expired = emptyBundle().copy(
            cookie = VKEnrollmentBundle.Cookie("remixsid=sid; p=pval", 1_100),
            callToken = VKEnrollmentBundle.CallToken("token", 1_100),
            identity = VKEnrollmentBundle.Identity("Maverick", "123"),
        )

        val normalized = expired.syncNormalized(nowSeconds = 1_100)

        assertNull(normalized.cookie)
        assertNull(normalized.callToken)
        assertNull(normalized.identity)
    }

    private fun emptyBundle(hashes: List<String> = emptyList()) = VKEnrollmentBundle(
        version = 1,
        personalHashes = hashes,
        cookie = null,
        callToken = null,
        identity = null,
        browserProfile = null,
    )
}
