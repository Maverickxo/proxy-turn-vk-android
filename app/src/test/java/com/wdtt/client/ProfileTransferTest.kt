package com.wdtt.client

import org.junit.Assert.*
import org.junit.Test

class ProfileTransferTest {
    private val room = "https://calls.myteam.mail.ru/join/workspace-test"
    private val peer = "example.test:56000"
    private val endpoint = "https://example.test:8443/v1/vk"
    private val local = ConnectionProfile(
        "local", "Phone", peer, "", 30, 9000, "test-password",
        trafficMb = 15.0, serverRawPort = 56003, managedSubId = "sub1",
        vkHashSource = VKHashSource.WORKSPACE, workspaceCallLink = room,
        personalVkHashes = "my-personal-room",
        serverVK = ServerVKSettings(endpoint = endpoint, managedSource = "server", deviceId = "device", hashes = "private-pool"),
    )
    private val remote = ConnectionProfile(
        "remote", "Renamed", peer, "", 30, 9000, "rotated",
        managedSubId = "sub1", vkHashSource = VKHashSource.SERVER,
        serverVK = ServerVKSettings(endpoint = endpoint),
    )

    @Test fun moveConfirmationIsScopedToTheWholeSetAndNeverRestoresOldServerCredentials() {
        val saved = local.copy(invitationId = "guest", guestStatsToken = "old-stats",
            workersPerHash = 17, listenPort = 9011, vkAuthorizationMode = VKAuthorizationMode.AUTHORIZED)
        val moved = remote.copy(invitationId = "guest", peer = "new.example:56000",
            serverVK = ServerVKSettings(endpoint = "https://new.example:8443/v1/vk"))
        val second = saved.copy(id = "second", managedSubId = "sub2")
        val next = moved.copy(managedSubId = "sub2", peer = "other.example:56000",
            serverVK = ServerVKSettings(endpoint = "https://other.example:8443/v1/vk"))
        fun apply(group: String = "group", feed: List<ConnectionProfile> = listOf(moved, next),
                  approve: SubscriptionAddressChange? = null) =
            subscriptionReplacements(group, listOf(saved, second), feed, approve)
        val prompt = assertThrows(SubscriptionAddressChange::class.java) { apply() }
        assertEquals(2, prompt.moves.size)
        assertThrows(DuplicateSubscriptionProfile::class.java) {
            apply(feed = listOf(moved, next, moved), approve = prompt)
        }
        assertFalse(prompt.details.contains(saved.password))
        assertThrows(SubscriptionAddressChange::class.java) { apply(group = "other", approve = prompt) }
        assertThrows(SubscriptionAddressChange::class.java) { apply(feed = listOf(moved), approve = prompt) }
        assertThrows(IllegalStateException::class.java) { apply(feed = listOf(remote), approve = prompt) }
        val updated = apply(feed = listOf(next, moved), approve = prompt).last()
        assertEquals(saved.id, updated.id)
        assertEquals(saved.trafficMb, updated.trafficMb, 0.0)
        assertEquals(saved.vkAuthorizationMode, updated.vkAuthorizationMode)
        assertEquals(saved.workspaceCallLink, updated.workspaceCallLink)
        assertEquals(saved.vkHashSource, updated.vkHashSource)
        assertEquals(saved.personalVkHashes, updated.personalVkHashes)
        assertEquals(saved.workersPerHash, updated.workersPerHash)
        assertEquals(saved.listenPort, updated.listenPort)
        assertEquals(moved.peer, updated.peer)
        assertEquals(moved.password, updated.password)
        assertEquals(moved.serverVK.endpoint, updated.serverVK.endpoint)
        assertEquals("", updated.guestStatsToken)
        assertEquals("", updated.serverVK.hashes)
    }

    @Test fun initialImportPreservesIncomingBrokerAndPersonalRooms() {
        val first = remote.copy(vkHashSource = VKHashSource.PERSONAL, personalVkHashes = "incoming-room")
        val stored = subscriptionReplacements("group", emptyList(), listOf(first)).single()
        assertTrue(stored.isolatedSubscriptionSync)
        assertEquals(first.copy(isolatedSubscriptionSync = true), stored.copy(id = first.id, groupId = first.groupId))
    }

    @Test fun rotationRetainsLocalRoomAndResetsDevicePool() {
        val stored = subscriptionReplacements("group", listOf(local), listOf(remote)).single()
        assertEquals(local.id, stored.id)
        assertEquals(local.trafficMb, stored.trafficMb, 0.0)
        assertEquals(remote.password, stored.password)
        assertEquals(VKHashSource.WORKSPACE, stored.vkHashSource)
        assertEquals(room, stored.workspaceCallLink)
        assertEquals("", stored.effectiveVkHashes("global"))
        assertEquals("server", stored.serverVK.managedSource)
        assertEquals("", stored.serverVK.deviceId)
        assertEquals("", stored.serverVK.hashes)
        assertEquals(local.personalVkHashes, stored.personalVkHashes)
    }

    @Test fun missingRoomCanBeFilledWithoutChangingLocalPersonalSource() {
        val previous = local.copy(vkHashSource = VKHashSource.PERSONAL, workspaceCallLink = "")
        val feed = remote.copy(vkHashSource = VKHashSource.WORKSPACE, workspaceCallLink = room)
        val stored = subscriptionReplacements("group", listOf(previous), listOf(feed)).single()
        assertEquals(VKHashSource.PERSONAL, stored.vkHashSource)
        assertEquals(local.personalVkHashes, stored.effectiveVkHashes(""))
        assertEquals(room, stored.workspaceCallLink)
    }

    @Test fun unrelatedInvitationAndAmbiguousEntriesCannotInheritLocalRooms() {
        val old = local.copy(invitationId = "first", guestStatsToken = "private")
        val next = remote.copy(invitationId = "second", password = old.password, name = old.name)
        val fresh = subscriptionReplacements("group", listOf(old), listOf(next)).single()
        assertNotEquals(old.id, fresh.id)
        assertEquals("", fresh.guestStatsToken)
        assertEquals("", fresh.workspaceCallLink)
        for (previous in listOf(emptyList(), listOf(local))) {
            assertThrows(DuplicateSubscriptionProfile::class.java) {
                subscriptionReplacements("group", previous, listOf(remote, remote))
            }
        }
        val corrected = subscriptionReplacements("group", listOf(local), listOf(remote)).single()
        assertEquals(local.id, corrected.id)
        assertEquals(local.workspaceCallLink, corrected.workspaceCallLink)
        assertEquals(local.personalVkHashes, corrected.personalVkHashes)
        assertEquals(remote.password, corrected.password)
    }

    @Test fun oldPasswordConsentDoesNotPermitAmbiguousUpdates() {
        val saved = local.copy(managedSubId = "")
        val changed = remote.copy(managedSubId = "")
        for (confirmed in listOf(false, true)) {
            val failure = assertThrows(DuplicateSubscriptionProfile::class.java) {
                legacySubscriptionCopies(listOf(saved), listOf(changed, changed), confirmed)
            }
            assertFalse(failure.message.orEmpty().contains(changed.password))
        }
    }

    @Test fun singleUserReplacementOnSamePeerCannotInheritPreviousRoom() {
        fun feed(password: String, suffix: String) = SubscriptionImport.parsePayload(
            """{"peer":"$peer","password":"$password","vkSource":"workspace","workspaceCallLink":"$room-$suffix"}"""
        )!!.profiles.single()
        val first = feed("one", "first").copy(personalVkHashes = "old-personal-room")
        val second = feed("two", "second")
        val stored = subscriptionReplacements("group", listOf(first), listOf(second)).single()
        assertEquals(second.password, stored.password)
        assertEquals(second.workspaceCallLink, stored.workspaceCallLink)
        assertEquals("", stored.personalVkHashes)
        assertNotEquals(first.id, stored.id)
    }

    @Test fun inactiveRoomSurvivesServerRefreshWithoutSwitchingSource() {
        val incoming = SubscriptionImport.parsePayload(
            """{"peer":"$peer","password":"one","vkSource":"server","serverVKURL":"$endpoint"}"""
        )!!.profiles.single()
        val old = incoming.copy(workspaceCallLink = room)
        val stored = subscriptionReplacements("group", listOf(old), listOf(incoming)).single()
        assertEquals(old.id, stored.id)
        assertEquals(VKHashSource.SERVER, stored.vkHashSource)
        assertEquals(room, stored.workspaceCallLink)
    }

    @Test fun differentManagedIdsCannotMatchOnSamePasswordAndNullIdIsNotAnAccount() {
        val other = remote.copy(managedSubId = "sub2", password = local.password)
        val stored = subscriptionReplacements("group", listOf(local), listOf(other)).single()
        assertNotEquals(local.id, stored.id)
        assertEquals("", stored.workspaceCallLink)
        val feed = SubscriptionImport.parsePayload(
            """{"peer":"$peer","password":"one","managedSubID":null,"subId":"account-1"}"""
        )!!.profiles.single()
        assertEquals("account-1", feed.managedSubId)
        val noId = local.copy(managedSubId = "null")
        val next = remote.copy(managedSubId = "null")
        assertEquals("", subscriptionReplacements("group", listOf(noId), listOf(next)).single().workspaceCallLink)
    }

    private fun fromFeed(fields: String) = SubscriptionImport.parsePayload(
        """{"peer":"$peer","password":"one","vkSource":"server","serverVKURL":"$endpoint",$fields}"""
    )!!.profiles.single()

    private fun refreshed(before: String, after: String): ConnectionProfile {
        val saved = fromFeed(before).copy(id = "original", personalVkHashes = "first-user-personal",
            workspaceCallLink = room, serverVK = local.serverVK)
        return subscriptionReplacements("group", listOf(saved), listOf(fromFeed(after))).single()
    }

    @Test fun conflictingAccountIdsNeverReuseInvitationOrDeviceState() {
        val invite = """"invitationID":"11111111-2222-4333-8444-555555555555""""
        for ((old, next) in listOf(
            """$invite,"subID":"account-A"""" to """$invite,"subID":"account-B"""",
            """$invite,"subID":123""" to invite,
            """"subId":12345678""" to """"subID":98765432""",
            """"managedSubId":9007199254740992""" to """"subID":9007199254740993""",
        )) {
            val stored = refreshed(old, next)
            assertNotEquals("original", stored.id)
            assertEquals("", stored.workspaceCallLink)
            assertEquals("", stored.personalVkHashes)
            assertEquals("", stored.serverVK.deviceId)
            assertEquals("", stored.serverVK.hashes)
        }
    }

    @Test fun invitationReuseCannotReadTheOldSyncRecord() {
        val invitation = """"invitationID":"11111111-2222-4333-8444-555555555555""""
        fun feed(id: Int) = listOf(fromFeed("""$invitation,"subID":$id"""))
        val first = subscriptionReplacements("group", emptyList(), feed(1))
        val same = subscriptionReplacements("group", first, feed(1))
        val next = subscriptionReplacements("group", same, feed(2))
        val key = ProfileSyncVault.account(first.single())
        assertEquals(key, ProfileSyncVault.account(same.single()))
        assertNotEquals(key, ProfileSyncVault.account(next.single()))
        val legacy = feed(1)
        val upgraded = subscriptionReplacements("group", legacy, feed(1))
        assertEquals(ProfileSyncVault.account(legacy.single()), ProfileSyncVault.account(upgraded.single()))
        assertNotEquals(ProfileSyncVault.account(legacy.single()), ProfileSyncVault.account(next.single()))
    }

    @Test fun exactNumericIdsRoundTripAsStrings() {
        val stored = refreshed(""""subID":9007199254740993""", """"managedSubID":"9007199254740993"""")
        assertEquals("9007199254740993", stored.managedSubId)
        assertEquals("original", stored.id)
        assertEquals(room, stored.workspaceCallLink)
        assertEquals("first-user-personal", stored.personalVkHashes)
    }

    @Test fun legacyChangePausesAndConfirmedCopyKeepsOnlyPreviousCredentials() {
        val previous = local.copy(managedSubId = "", groupId = "group")
        val next = remote.copy(managedSubId = "")
        val before = listOf(previous)
        val after = listOf(next)
        val error = runCatching { legacySubscriptionCopies(before, after, false) }.exceptionOrNull()
        assertEquals(LEGACY_PASSWORD_CHANGE, error?.message)
        val copy = legacySubscriptionCopies(before, after, true).single()
        assertFalse(copy.canEditTechnicalSettings())
        assertEquals(previous.copy(technicalSettingsLocked = true), copy.copy(groupId = previous.groupId, name = previous.name))
        assertEquals("", copy.groupId)
        val fresh = subscriptionReplacements("group", before, after).single()
        assertNotEquals(copy.id, fresh.id)
        assertEquals(next.password, fresh.password)
        assertEquals("", fresh.personalVkHashes)
        assertEquals("", fresh.workspaceCallLink)
        assertTrue(legacySubscriptionCopies(listOf(fresh), after, false).isEmpty())
        assertTrue(legacySubscriptionCopies(before, before + next, false).isEmpty())
        assertTrue(legacySubscriptionCopies(listOf(local), listOf(remote), false).isEmpty())
    }

    @Test fun invalidAliasesCannotFallBackToLegacyIdentity() {
        for (fields in listOf(""""subID":true""", """"subId":12.5""", """"subID":{}""",
            """"subID":"a","managedSubID":"b"""", """"invitationID":"bad"""")) {
            assertNull(SubscriptionImport.parsePayload("""{"peer":"$peer","password":"one",$fields}"""))
        }
        val base = "qwdtt://config?peer=$peer&pass=fixture&subID=123"
        assertNull(SubscriptionImport.parsePayload("$base&managedSubID=456"))
        assertNull(SubscriptionImport.parsePayload("$base&subId=456"))
        assertEquals("123", SubscriptionImport.parsePayload("$base&subId=123")!!.profiles.single().managedSubId)
    }

    @Test fun samePeerWithTwoPasswordsKeepsBothIdentitiesAcrossReorder() {
        val first = local.copy(managedSubId = "")
        val second = first.copy(id = "two", password = "other", workspaceCallLink = "$room-2")
        val incoming = listOf(second, first).map { it.copy(workspaceCallLink = "") }
        val stored = subscriptionReplacements("group", listOf(first, second), incoming)
        assertEquals(listOf(second.id, first.id), stored.map { it.id })
        assertEquals(listOf(second.workspaceCallLink, room), stored.map { it.workspaceCallLink })
    }

    @Test fun standaloneAndGroupExportsRoundTripOnlySelectedRoom() {
        val json = local.portableProfileJson().toString()
        assertFalse(json.contains("my-personal-room"))
        assertFalse(json.contains("private-pool"))
        for (text in listOf(json, "[$json]", """{"profiles":[$json]}""")) {
            val stored = SubscriptionImport.parsePayload(text)!!.profiles.single()
            assertEquals(room, stored.workspaceCallLink)
            assertEquals(VKHashSource.WORKSPACE, stored.vkHashSource)
            assertEquals("", stored.effectiveVkHashes("other"))
        }
        assertFalse(local.copy(vkHashSource = VKHashSource.PERSONAL).portableProfileJson().has("workspaceCallLink"))
        assertTrue(runCatching { local.copy(invitationId = "bound").portableProfileJson() }.isFailure)
    }

    @Test fun bothDiagnosticKeyPositionsPreservePassword() {
        for (query in listOf("dk=key&pass=a%20b%2Bc%26d", "pass=a%20b%2Bc%26d&dk=key")) {
            val profile = SubscriptionImport.parsePayload("qwdtt://config?peer=$peer&$query")!!.profiles.single()
            assertEquals("a b+c&d", profile.password)
            assertEquals("key", profile.diagKey)
        }
    }

    @Test fun enrollmentValidatesActiveTransportAndOmitsInactiveRoom() {
        val guest = DeviceEnrollmentClient.enrollmentSource(local, false, "global")
        assertEquals(VKHashSource.WORKSPACE, guest.source)
        assertEquals(room, guest.workspace)
        assertTrue(guest.hashes.isEmpty())
        assertTrue(runCatching { DeviceEnrollmentClient.enrollmentSource(local, true, "") }.isFailure)
        assertTrue(runCatching { DeviceEnrollmentClient.enrollmentSource(local.copy(workspaceCallLink = ""), false, "") }.isFailure)
        val personal = DeviceEnrollmentClient.enrollmentSource(local.copy(vkHashSource = VKHashSource.PERSONAL), false, "")
        assertEquals(VKHashSource.PERSONAL, personal.source)
        assertEquals("", personal.workspace)
    }

    @Test fun deniedOrChangedAssignmentNeverBootstrapsFromStoredPool() {
        val source = VKHashSource.SERVER
        assertTrue(ManagedVkPolicyResolver.canUseOfflinePool(local.serverVK, source, null))
        assertFalse(ManagedVkPolicyResolver.canUseOfflinePool(local.serverVK, source, VKHashSource.CATALOG))
        val denied = local.serverVK.copy(deniedCode = "access_disabled")
        assertFalse(ManagedVkPolicyResolver.canUseOfflinePool(denied, source, source))
        assertFalse(ManagedVkPolicyResolver.canUseOfflinePool(denied, source, null))
    }

    @Test fun newPersonalProfileHasSetupActionUntilFirstRoomExists() {
        val personal = local.copy(vkHashSource = VKHashSource.PERSONAL, personalVkHashes = "")
        assertTrue(personal.needsPersonalRooms)
        assertFalse(personal.copy(personalVkHashes = "valid-personal-room").needsPersonalRooms)
        assertFalse(local.needsPersonalRooms)
    }

    @Test fun rejectMismatchedBrokerAndNullPassword() {
        val json = """{"peer":"example.test:56000","vkSource":"server","password":"fixture","serverVKURL":"https://other.example:8443/v1/vk"}"""
        assertNull(SubscriptionImport.parsePayload(json))
        assertNull(SubscriptionImport.parsePayload("""{"peer":"example.test","password":null}"""))
    }
}
