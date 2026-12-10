package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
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
    fun replacingVkSessionPreservesPersonalRoomsAndCommonTokenStaysDeviceLocal() {
        val old = VkApiSession(
            token = "old-api-token",
            commonToken = "device-only-common-token",
            userID = "42",
            displayName = "QR Identity",
            expiresAtSeconds = 4_102_444_800.0,
            verifiedAtSeconds = 1_800_000_000.0,
        )
        val replacement = old.copy(token = "new-api-token", verifiedAtSeconds = 1_800_000_100.0)
        val base = emptyBundle(listOf("personal_room_a", "personal_room_b")).copy(
            version = 2,
            identity = VKEnrollmentBundle.Identity(old.displayName, old.userID),
            apiSession = VKEnrollmentBundle.ApiSession.fromStored(old),
        )
        val local = base.copy(apiSession = VKEnrollmentBundle.ApiSession.fromStored(replacement))

        val merged = ProfileSyncCodec.merge(base, local, base)

        assertEquals(listOf("personal_room_a", "personal_room_b"), merged.personalHashes)
        assertEquals("new-api-token", merged.apiSession?.token)
        assertFalse(String(merged.toJson(false)).contains("device-only-common-token"))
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

    @Test
    fun iosV2FixtureUsesSwiftReferenceDateAndNeverMilliseconds() {
        val clear = """{
            "version":2,
            "personalHashes":["synthetic_room_a"],
            "identity":{"displayName":"QR Identity","userID":"42"},
            "apiSession":{
              "token":"synthetic-api-token",
              "userID":"42",
              "displayName":"QR Identity",
              "expiresAt":1121692800.5,
              "verifiedAt":1021692800.25
            }
        }""".trimIndent().toByteArray()

        val decoded = VKEnrollmentBundle.fromJson(clear, requireFreshSession = false)
        val stored = decoded.apiSession!!.toStored()

        assertEquals(2, decoded.version)
        assertEquals(2_100_000_000.5, stored.expiresAtSeconds!!, 0.0001)
        assertEquals(2_000_000_000.25, stored.verifiedAtSeconds, 0.0001)
        assertNull(decoded.cookie)
        assertNull(decoded.callToken)
        assertNull(decoded.browserProfile)
    }

    @Test
    fun androidV2FixtureRoundTripsToSwiftFieldNames() {
        val api = VKEnrollmentBundle.ApiSession(
            token = "synthetic-api-token",
            userID = "42",
            displayName = "QR Identity",
            expiresAt = 1121692800.5,
            verifiedAt = 1021692800.25,
        )
        val bundle = VKEnrollmentBundle(
            version = 2,
            personalHashes = listOf("synthetic_room_a"),
            cookie = null,
            callToken = null,
            identity = VKEnrollmentBundle.Identity("QR Identity", "42"),
            browserProfile = null,
            apiSession = api,
        )

        val json = org.json.JSONObject(bundle.validated(requireFreshSession = false).toJson(false).toString(Charsets.UTF_8))
        val encoded = json.getJSONObject("apiSession")
        assertEquals("synthetic-api-token", encoded.getString("token"))
        assertEquals("42", encoded.getString("userID"))
        assertEquals(1121692800.5, encoded.getDouble("expiresAt"), 0.0001)
        assertEquals(1021692800.25, encoded.getDouble("verifiedAt"), 0.0001)
        assertFalse(json.has("cookie"))
        assertFalse(json.has("callToken"))
        assertFalse(json.has("browserProfile"))

        val payload = ProfileSyncCodec.seal(
            bundle, ByteArray(32) { 7 }, invitation, syncID, 2L, ByteArray(12) { 4 },
        )
        assertEquals(
            bundle,
            ProfileSyncCodec.open(payload, ByteArray(32) { 7 }, invitation, syncID, 2L, nowSeconds = 2_000_000_000),
        )
    }

    @Test
    fun expiredTypedSessionIsSyncableButNotUsableOrFreshEnrollment() {
        val expired = typedBundle(expiresAtUnix = 1_900_000_000.0)
        val normalized = expired.syncNormalized(nowSeconds = 2_000_000_000)

        assertEquals(expired, normalized)
        assertFalse(normalized.apiSession!!.toStored().isUsable(2_000_000_000))
        assertEnrollmentFailure { expired.validated(nowSeconds = 2_000_000_000, requireFreshSession = true) }
    }

    @Test
    fun v2RejectsMixedCredentialsAndOldBrokerExport() {
        val typed = typedBundle()
        assertEnrollmentFailure {
            typed.copy(cookie = VKEnrollmentBundle.Cookie("remixsid=sid; p=pval", 4_102_444_800)).validated(requireFreshSession = false)
        }
        var upgradeRequired = false
        try {
            ProfileSyncCodec.requireExportCompatibility(typed, supportedSchema = 1)
        } catch (failure: ProfileSyncFailure) {
            upgradeRequired = failure.reason == ProfileSyncFailureReason.UPGRADE_REQUIRED
        }
        assertTrue(upgradeRequired)
        ProfileSyncCodec.requireExportCompatibility(typed, supportedSchema = 2)
    }

    @Test
    fun explicitLogoutWinsWithoutResurrectingTypedCredential() {
        val base = typedBundle()
        val logout = emptyBundle(base.personalHashes)
        assertEquals(logout, ProfileSyncCodec.merge(base, base, logout))
    }

    private fun typedBundle(expiresAtUnix: Double? = 2_100_000_000.0): VKEnrollmentBundle {
        val api = VkApiSession(
            token = "synthetic-api-token",
            userID = "42",
            displayName = "QR Identity",
            expiresAtSeconds = expiresAtUnix,
            verifiedAtSeconds = 2_000_000_000.0,
        )
        return VKEnrollmentBundle(
            version = 2,
            personalHashes = listOf("synthetic_room_a"),
            cookie = null,
            callToken = null,
            identity = VKEnrollmentBundle.Identity(api.displayName, api.userID),
            browserProfile = null,
            apiSession = VKEnrollmentBundle.ApiSession.fromStored(api),
        ).validated(requireFreshSession = false)
    }

    private fun assertEnrollmentFailure(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected VK transfer failure")
        } catch (failure: DeviceEnrollmentFailure) {
            assertEquals(DeviceEnrollmentFailure.Reason.VK_TRANSFER, failure.reason)
        }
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
