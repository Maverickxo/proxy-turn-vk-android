package com.wdtt.client

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceEnrollmentTest {
    private val invitation = "11111111-1111-4111-8111-111111111111"
    private val key = ByteArray(32) { it.toByte() }
    private val nonce = ByteArray(12) { it.toByte() }
    private val bundle = VKEnrollmentBundle(
        version = 1,
        personalHashes = listOf("hashAAAA", "hashBBBB"),
        cookie = VKEnrollmentBundle.Cookie("remixsid=sid; p=pval", 4_102_444_800),
        callToken = VKEnrollmentBundle.CallToken("calls-token", 4_102_444_700),
        identity = VKEnrollmentBundle.Identity("Maverick", "12345"),
        browserProfile = VKEnrollmentBundle.BrowserProfile("{}", "fp-test", "ua-test", 1_893_456_000),
    )

    @Test
    fun androidSealMatchesCryptoKitFixtureAndOpensIosFormat() {
        // Generated independently with CryptoKit AES.GCM.SealedBox on iOS/macOS.
        val iosFixture = "AAECAwQFBgcICQoLPCCgfreWq3TjY626ncsICPGl6FqRFxcdSw-A9j9TW5Bpcd2U7oBT2VaIXYXp9EB6rBsirwf6gblQ-EFwfcHPldJUoxu3tFRDJnbYC4LmdptR7vQRHwdoSI3A7roZnJuh6Z0hls0zrWnfaByIfEQRTY5TVpPT9Vi2b5w2oe6yAWXePCL8z_W_PGOEJoMH-C-jWpiQGEF--C_ifcRVn6qZh-Hy7VSd3fZKllPvzuu0sYuts-YA4s8W0hG2tL5T_8zRdyX5imG8r4dWO7bEgGOU5Zcbih9ea5jdU-TpojMBy9h5AeWd1RQ2By9rmmrHfgsizeHpB_JW4MlySV0Iqfgn932yl7Kn-DNDVfNQZcVCTXm_xoydorGjyQECGTR5gJhnI3atLciEqXL8SBhgKODB_uyvKCpruO10-UFpY-VYIai9t0Ubs1lL3ZbWSxBtrmD7HnL4ZrvhfS06iMRn3O08"
        // Android's JSONObject orders keys differently; this vector was opened
        // successfully by CryptoKit with the same key, nonce and AAD.
        val androidFixture = "AAECAwQFBgcICQoLPCC0aaqSsX7_EeXk14AUCKHs_BaSCTALSwKXw01LOpBnYIOIyrJmuliGHIz4811Kiz0h-XjskuIGpB4sLtPF3tweswm2o2cGeTreTNWte4kV_qwRAkF_SpmY6KUblZu36YMkxNlt6mr7bk3dJhRNN9sUCs6Q5x_Bb5c2vuqnL0_6cCzk3La4O0qjCuMfh2DgVZWPWWF--C_ifdIM2LeRnvrl-2aoi-5Ek1LtyOu0soyt_uYA_8QY2Qv9-uUSpNufYGH-lWa4uOtKevGF1S6y7YRcwg0faN-QFfTo5Xtq_Z8uSqzcj0Q-VjsjgyjFLAwnyf-bWb9V8dV-GQIAyuhguyDgwqKp7nwGR-8PK5VEXm-0wKO5-am71FNLBCJ6mNsyT2KzLZj_7FrzSl8oY_bL8bToLi0s5oZTugs_J6UOcdzr6FMI_QUKmsqPFQJn4mC_T7UoffaFWngJg-rOQbKV"

        assertEquals(androidFixture, VKEnrollmentCrypto.seal(bundle, invitation, key, nonce).payload)
        assertEquals(bundle, VKEnrollmentCrypto.open(iosFixture, key, invitation))
    }

    @Test
    fun v2TypedSessionOpensIosFixtureAndProducesStableAndroidFixture() {
        val api = VkApiSession(
            token = "synthetic-api-token",
            userID = "42",
            displayName = "QR Identity",
            expiresAtSeconds = 2_100_000_000.5,
            verifiedAtSeconds = 2_000_000_000.25,
        )
        val v2 = VKEnrollmentBundle(
            version = 2,
            personalHashes = listOf("synthetic_room_a"),
            cookie = null,
            callToken = null,
            identity = VKEnrollmentBundle.Identity(api.displayName, api.userID),
            browserProfile = null,
            apiSession = VKEnrollmentBundle.ApiSession.fromStored(api),
        )
        val iosFixture = "AAECAwQFBgcICQoLPCC_f6CLtnL5OLWxysscBPCm61WJNT4RXUXfp0w7IPtldcCIxrVruliGCp7t9WF8zGNCuWj03vYd4U9ra4qagNIG9FbxoUMTbzvED4PHb5tQ77pATDhxG4ST6qQdhNDulIo2ickeqTjDMBzTOBxyGskUC8SN5x_hb4s4pueITDSZIXmowL-uJ2GCZcBNs2G2WZ-GWxc9sS_0L4EFn6GomrGtryTbzvpHlVvtyvG1qpn5p7lS58oK8gSypeVL5-ahMwXun2Opv71OdP_EzzK89qg62kwfNIjTXbPsojMh6ZMmR5XbxBoyFWB2jjGHKUxhhqGMCODb0HLgBUdz2Onww8CmJfam"

        assertEquals(v2, VKEnrollmentCrypto.open(iosFixture, key, invitation))
        // This Android-produced fixture is decoded by the Swift harness below;
        // the different ciphertext from [iosFixture] is only JSON key order.
        val androidFixture = "AAECAwQFBgcICQoLPCCmfreWrXXsLd_qwoEdHqHs3BaDAjEIUAKR7H42ct1uffGdjZw-uhXUFr7t9FtRgTdCtyH0x7NM50Z4Ya2Ug5Ue_FiCgwYoeDHEGob7d8oUqL8HBAo1AZiZ37hayoij-8po0J1z8CquLgv3cVkDCskCEOKn5x-4ec114aCDFn7SIGW19aPpaTnPeZMM7HXwDsTTAHAov2j4MIMSlPDTzODu8GGBmrgXxE68irat8tT2q6QA9odR1QG6rrMYsc7RKTeonmSupqVWL52H1yT7vsMvqlZ0ZN-fBfjuvmNkrY8wRqbmogI5B2Z1mnWZMwo02uDQGvMSs5dqL9WdL18UuLBA2dscmq3hlw"
        assertEquals(androidFixture, VKEnrollmentCrypto.seal(v2, invitation, key, nonce).payload)
    }

    @Test
    fun rejectsTamperingWrongKeyWrongAadAndExpiredSession() {
        val payload = VKEnrollmentCrypto.seal(bundle, invitation, key, nonce).payload
        assertVkTransferFailure { VKEnrollmentCrypto.open(payload.dropLast(1) + "A", key, invitation) }
        assertVkTransferFailure { VKEnrollmentCrypto.open(payload, ByteArray(32) { 7 }, invitation) }
        assertVkTransferFailure { VKEnrollmentCrypto.open(payload, key, "22222222-2222-4222-8222-222222222222") }
        assertVkTransferFailure {
            bundle.copy(cookie = bundle.cookie!!.copy(expiresAt = 1)).validated()
        }
    }

    @Test
    fun enrollmentLinkRoundTripsWithoutVpnOrVkSecrets() {
        val link = sampleLink()
        val uri = DeviceEnrollmentClient.buildUri(link)
        val parsed = DeviceEnrollmentLink.parse(uri)

        assertNotNull(parsed)
        assertArrayEquals(key, parsed!!.vkKey)
        assertEquals(link.invitationId, parsed.invitationId)
        assertFalse(uri.contains("vpn-password"))
        assertFalse(uri.contains("remixsid"))
        assertFalse(uri.contains("deviceID", ignoreCase = true))
        assertFalse(uri.contains("calls-token"))
    }

    @Test
    fun workspaceEnrollmentLinkRoundTripsSourceAndCanonicalCallLink() {
        val link = sampleLink().copy(
            vkSource = VKHashSource.WORKSPACE,
            workspaceCallLink = "https://calls.myteam.mail.ru/join/workspace-fixture",
            hashes = emptyList(),
        )
        val parsed = DeviceEnrollmentLink.parse(DeviceEnrollmentClient.buildUri(link))

        assertNotNull(parsed)
        assertEquals(VKHashSource.WORKSPACE, parsed!!.vkSource)
        assertEquals(link.workspaceCallLink, parsed.workspaceCallLink)
        assertTrue(parsed.hashes.isEmpty())
    }

    @Test
    fun brokerMustMatchPeerAndFixedPort() {
        assertNotNull(ServerVKClient.managedEndpoint("https://48.103.229.231:8443/v1/vk", "48.103.229.231:56000"))
        assertEquals(null, ServerVKClient.managedEndpoint("https://evil.example:8443/v1/vk", "48.103.229.231:56000"))
        assertEquals(null, ServerVKClient.managedEndpoint("https://48.103.229.231/v1/vk", "48.103.229.231:56000"))
    }

    @Test
    fun staleProfileIsReplacedOnlyAfterRedeemAndSameDeviceIsRetried() = runBlocking {
        val old = ConnectionProfile(
            id = "old-profile", name = "old", peer = "48.103.229.231:56000", vkHashes = "",
            workersPerHash = 9, listenPort = 9000, password = "old-password", invitationId = invitation,
        )
        val payload = VKEnrollmentCrypto.seal(bundle, invitation, key, nonce).payload
        val reply = ServerVKReply(
            ok = true, code = "ok", source = VKHashSource.PERSONAL, hashes = emptyList(), turn = null,
            enrollmentPassword = "new-password", enrollmentPayload = payload,
        )
        val seen = mutableListOf<String>()
        val result = DeviceEnrollmentClient.redeemWithDevice(sampleLink(), "33333333-3333-4333-8333-333333333333", old) {
            seen += it.deviceId
            reply
        }

        assertEquals(listOf("33333333-3333-4333-8333-333333333333"), seen)
        assertEquals(old.id, result.profile.id)
        assertEquals("new-password", result.profile.password)
        assertEquals(bundle.personalHashes.joinToString(","), result.profile.personalVkHashes)
        assertEquals(VKHashSource.PERSONAL, result.profile.vkHashSource)
    }

    @Test
    fun serverErrorCodesAreExplained() {
        assertEquals(DeviceEnrollmentFailure.Reason.EXPIRED, DeviceEnrollmentFailure.fromServer(ServerVKFailure("enrollment_expired")).reason)
        assertEquals(DeviceEnrollmentFailure.Reason.USED, DeviceEnrollmentFailure.fromServer(ServerVKFailure("enrollment_used")).reason)
        assertEquals(DeviceEnrollmentFailure.Reason.LIMIT, DeviceEnrollmentFailure.fromServer(ServerVKFailure("device_limit")).reason)
        assertEquals(DeviceEnrollmentFailure.Reason.UPGRADE_REQUIRED, DeviceEnrollmentFailure.fromServer(ServerVKFailure("sync_upgrade_required")).reason)
    }

    @Test fun rejectInvalidGuestQrBeforeRedeem() {
        val guest = sampleLink().copy(vkSource = VKHashSource.WORKSPACE,
            workspaceCallLink = "https://calls.myteam.mail.ru/join/workspace-test")
        val raw = DeviceEnrollmentClient.buildUri(guest)
        for (invalid in listOf(raw.replace("mode=wg", "mode=raw"), raw + "&hashes=aaaaaaaa",
            raw.replace("vkSource=workspace", "vkSource=personal"), raw.substringBefore("&workspaceCallLink="),
            raw + "&VKSOURCE=personal", raw + "&callLink=another")) {
            assertEquals(null, DeviceEnrollmentLink.parse(invalid))
        }
    }

    @Test fun redeemSeparatesAssignmentFromSelectedSourceAndAcceptsDeferredServerPool() {
        val reply = ServerVKReply(true, "ok", VKHashSource.SERVER, emptyList(), null, enrollmentPassword = "test")
        for (source in listOf(VKHashSource.PERSONAL, VKHashSource.WORKSPACE, VKHashSource.SERVER)) {
            val link = sampleLink().copy(vkSource = source, workspaceCallLink =
                if (source == VKHashSource.WORKSPACE) "https://calls.myteam.mail.ru/join/workspace-test" else "")
            val result = DeviceEnrollmentClient.profileFromReply(link, "device", reply, bundle)
            assertEquals(source, result.vkHashSource)
            assertEquals("server", result.serverVK.managedSource)
            assertEquals(link.workspaceCallLink, result.workspaceCallLink)
            assertEquals("", result.serverVK.hashes)
            if (source == VKHashSource.SERVER) assertEquals(null, result.connectionValidationIssue(""))
        }
    }

    private fun localProfile() = ConnectionProfile(
        id = "local-id", name = "Local", peer = sampleLink().peer, vkHashes = "",
        workersPerHash = 9, listenPort = 9011, password = "old-password", invitationId = invitation,
        groupId = "group", trafficMb = 15.0, vkHashSource = VKHashSource.WORKSPACE,
        workspaceCallLink = "https://calls.myteam.mail.ru/join/workspace-test",
        personalVkHashes = "synthetic_local_room", managedConfigRevision = 42,
    )

    @Test
    fun repeatEnrollmentKeepsWorkspaceAndPreparedPoolAndRefreshesBinding() {
        val old = localProfile()
        val reply = ServerVKReply(true, "ok", VKHashSource.PERSONAL, emptyList(), null, enrollmentPassword = "new-password")
        val device = "33333333-3333-4333-8333-333333333333"
        val after = DeviceEnrollmentClient.profileFromReply(sampleLink(), device, reply, bundle, old)
        assertEquals(old.id, after.id)
        assertEquals(old.name, after.name)
        assertEquals(old.groupId, after.groupId)
        assertEquals(old.listenPort, after.listenPort)
        assertEquals(old.trafficMb, after.trafficMb, 0.0)
        assertEquals(42, after.managedConfigRevision)
        assertEquals("new-password", after.password)
        assertEquals(device, after.serverVK.deviceId)
        assertEquals(old.workspaceCallLink, after.workspaceCallLink)
        assertEquals(VKHashSource.WORKSPACE, after.vkHashSource)
        assertEquals(old.personalVkHashes, after.personalVkHashes)
        assertTrue(VKEnrollmentBundle.activePersonalHashes(after).isEmpty())
        assertEquals(after, DeviceEnrollmentClient.profileFromReply(sampleLink(), device, reply, bundle, after)
            .copy(serverVK = after.serverVK))
    }

    @Test
    fun repeatEnrollmentDoesNotChooseBetweenDifferentPersonalPools() {
        val old = localProfile().copy(vkHashSource = VKHashSource.PERSONAL)
        val reply = ServerVKReply(true, "ok", VKHashSource.PERSONAL, emptyList(), null, enrollmentPassword = "new-password")
        val after = DeviceEnrollmentClient.profileFromReply(sampleLink(), "device", reply, bundle, old)
        assertEquals(old.workspaceCallLink, after.workspaceCallLink)
        assertEquals(old.personalVkHashes, after.vkHashes)
        val local = bundle.replacingHashes(VKEnrollmentBundle.activePersonalHashes(after))
        val failed = runCatching { ProfileSyncCodec.merge(bundle, local, bundle, resumingPersonalRooms = true) }
        assertEquals(ProfileSyncFailureReason.CONFLICT, (failed.exceptionOrNull() as ProfileSyncFailure).reason)
        assertEquals(local, ProfileSyncCodec.merge(bundle, local, bundle, true, true))
        assertEquals(bundle, ProfileSyncCodec.merge(bundle, local, bundle, false, true))
    }

    @Test
    fun repeatEnrollmentRequiresExactPeerUniqueInvitationAndCompatibleMode() {
        val old = localProfile()
        val link = sampleLink()
        assertEquals(old, DeviceEnrollmentClient.findExisting(listOf(old), link))
        assertEquals(null, DeviceEnrollmentClient.findExisting(listOf(old.copy(invitationId = "other")), link))
        assertEquals(null, DeviceEnrollmentClient.findExisting(listOf(old.copy(isolatedSubscriptionSync = true)), link))
        for ((profiles, qr) in listOf(
            listOf(old, old.copy(id = "duplicate")) to link,
            listOf(old) to link.copy(peer = link.peer.substringBeforeLast(':') + ":56001"),
            listOf(old) to link.copy(rawMode = true),
        )) {
            val failure = runCatching { DeviceEnrollmentClient.findExisting(profiles, qr) }.exceptionOrNull()
            assertEquals(DeviceEnrollmentFailure.Reason.PROFILE_CHANGED, (failure as DeviceEnrollmentFailure).reason)
        }
    }

    @Test
    fun rebindUsesVerifiedAccountNotDisplayName() {
        val refreshed = bundle.copy(cookie = bundle.cookie!!.copy(header = "synthetic-refreshed"))
        ProfileSyncCoordinator.requireSameEnrollmentAccount(bundle, refreshed)
        ProfileSyncCoordinator.requireSameEnrollmentAccount(bundle.copy(identity = null), bundle)
        for (incoming in listOf(bundle.copy(identity = bundle.identity!!.copy(userID = "99999")),
                refreshed.copy(identity = null))) {
            val failure = runCatching { ProfileSyncCoordinator.requireSameEnrollmentAccount(bundle, incoming) }.exceptionOrNull()
            assertEquals(DeviceEnrollmentFailure.Reason.ACCOUNT_CONFLICT, (failure as DeviceEnrollmentFailure).reason)
        }
    }

    @Test
    fun staleQrCannotRebindAfterAccountSwitchOrReplay() {
        val sync = "44444444-4444-4444-8444-444444444444"
        val record = ProfileSyncRecord(sync, encodeBase64Url(key), 3L, bundle)
        fun reply(remote: VKEnrollmentBundle) = ServerVKReply(
            true, "ok", VKHashSource.PERSONAL, emptyList(), null,
            syncID = sync, syncRevision = 4L,
            syncPayload = ProfileSyncCodec.seal(remote, key, invitation, sync, 4L),
        )
        val updated = bundle.replacingHashes(listOf("synthetic_new_room"))
        assertEquals(updated, ProfileSyncCoordinator.checkedEnrollmentSnapshot(record, reply(updated), invitation))
        val other = updated.copy(identity = updated.identity!!.copy(userID = "99999"))
        val mismatch = runCatching { ProfileSyncCoordinator.checkedEnrollmentSnapshot(record, reply(other), invitation) }
        assertEquals(DeviceEnrollmentFailure.Reason.ACCOUNT_CONFLICT,
            (mismatch.exceptionOrNull() as DeviceEnrollmentFailure).reason)
        val replay = runCatching {
            ProfileSyncCoordinator.checkedEnrollmentSnapshot(record.copy(revision = 5), reply(updated), invitation)
        }
        assertEquals(ProfileSyncFailureReason.INVALID, (replay.exceptionOrNull() as ProfileSyncFailure).reason)
    }

    private fun sampleLink() = DeviceEnrollmentLink(
        name = "Samsung", peer = "48.103.229.231:56000", workers = 30, rawMode = false,
        rawPort = 56003, vkSource = VKHashSource.PERSONAL, hashes = emptyList(),
        brokerUrl = "https://48.103.229.231:8443/v1/vk", invitationId = invitation,
        statsToken = "S".repeat(32), token = "T".repeat(32), expiresAt = 4_102_444_800, vkKey = key,
    )

    private fun assertVkTransferFailure(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected VK transfer failure")
        } catch (failure: DeviceEnrollmentFailure) {
            assertEquals(DeviceEnrollmentFailure.Reason.VK_TRANSFER, failure.reason)
        }
    }
}
