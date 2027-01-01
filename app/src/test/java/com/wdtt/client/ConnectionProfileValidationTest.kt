package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionProfileValidationTest {
    private fun profile(
        peer: String = "vpn.example:56000",
        hashes: String = "1234567890abcdef",
        password: String = "secret",
        useGlobal: Boolean = false,
    ) = ConnectionProfile(
        id = "profile",
        name = "Shadow Link",
        peer = peer,
        vkHashes = hashes,
        workersPerHash = 9,
        listenPort = 9000,
        password = password,
        useGlobalHashes = useGlobal,
    )

    @Test fun workspaceActivationRequiresExplicitPersonalRoomsAndCurrentLogin() {
        val link = "https://calls.myteam.mail.ru/join/saved_workspace"
        val guest = profile().copy(
            groupId = "sub", technicalSettingsLocked = true, isolatedSubscriptionSync = true,
            vkHashSource = VKHashSource.WORKSPACE, workspaceCallLink = link,
            serverVK = ServerVKSettings(hashes = "server-synthetic-room"),
        )
        assertNull(guest.selectPreparedPersonalVK(true))
        assertNull(guest.copy(personalVkHashes = "invalid!").selectPreparedPersonalVK(true))
        val ready = guest.withPreparedPersonalRooms("prepared-personal-room")
        assertEquals(guest.copy(personalVkHashes = "prepared-personal-room"), ready)
        assertEquals("", ready.effectiveVkHashes("unrelated-global"))
        assertNull(ready.selectPreparedPersonalVK(false))
        val repaired = ready.withPreparedPersonalRooms("repaired-personal-room")
        assertEquals(VKHashSource.WORKSPACE, repaired.vkHashSource)
        val active = requireNotNull(repaired.selectPreparedPersonalVK(true))
        assertEquals(VKHashSource.PERSONAL, active.vkHashSource)
        assertEquals("repaired-personal-room", active.effectiveVkHashes(""))
        assertEquals(link, active.workspaceCallLink)
        assertEquals(guest.password, active.password)
        assertEquals(guest.peer, active.peer)
        assertEquals(guest.serverVK.hashes, active.serverVK.hashes)
        assertEquals(false, active.canEditTechnicalSettings())
        assertNull(active.selectPreparedPersonalVK(true))
        val refreshed = subscriptionReplacements("sub", listOf(active), listOf(guest)).single()
        assertEquals(VKHashSource.PERSONAL, refreshed.vkHashSource)
        assertEquals(link, refreshed.workspaceCallLink)
        assertEquals(active.personalVkHashes, refreshed.personalVkHashes)
    }

    @Test fun activationNeverCopiesServerOrGlobalRoomsIntoAPersonalPool() {
        for (source in listOf(VKHashSource.SERVER, VKHashSource.CATALOG, VKHashSource.PROVIDED)) {
            val item = profile().copy(vkHashSource = source, serverVK = ServerVKSettings(hashes = "server-room"))
            assertNull(item.selectPreparedPersonalVK(true))
            val prepared = item.withPreparedPersonalRooms("only-private-room")
            assertEquals(source, prepared.vkHashSource)
            assertEquals("only-private-room", prepared.selectPreparedPersonalVK(true)?.effectiveVkHashes("global"))
        }
    }

    @Test fun validLocalProfileCanStart() {
        assertNull(profile().connectionValidationIssue(""))
    }

    @Test fun globalHashModeUsesGlobalValue() {
        val value = profile(hashes = "local-is-ignored", useGlobal = true)
        assertEquals("Добавьте хотя бы одну ссылку VK.", value.connectionValidationIssue(""))
        assertNull(value.connectionValidationIssue("1234567890abcdef"))
    }

    @Test fun missingRequiredFieldsAreBlocked() {
        assertEquals("Укажите адрес сервера.", profile(peer = "").connectionValidationIssue(""))
        assertEquals("Проверьте формат ссылок VK.", profile(hashes = "short").connectionValidationIssue(""))
        assertEquals("Укажите пароль подключения.", profile(password = "").connectionValidationIssue(""))
    }

    @Test fun enabledServerVkUsesItsOwnHashes() {
        val value = profile(hashes = "").copy(
            serverVK = ServerVKSettings(
                endpoint = "https://vpn.example:8443/v1/vk",
                enabled = true,
                hashes = "serverHashAAAA1234",
                deviceId = "11111111-1111-4111-8111-111111111111",
            )
        )
        assertNull(value.connectionValidationIssue(""))
    }

    @Test fun managedServerSourceMayFetchPoolBeforeStart() {
        val value = profile(hashes = "").copy(
            vkHashSource = VKHashSource.SERVER,
            serverVK = ServerVKSettings(endpoint = "https://vpn.example:8443/v1/vk"),
        )

        assertNull(value.connectionValidationIssue(""))
    }

    @Test fun staleManagedPersonalStateDoesNotDisableRefresh() {
        val value = profile(hashes = "").copy(
            vkHashSource = VKHashSource.PERSONAL,
            personalVkHashes = "",
            serverVK = ServerVKSettings(endpoint = "https://vpn.example:8443/v1/vk"),
        )

        assertEquals("Добавьте хотя бы одну ссылку VK.", value.connectionValidationIssue(""))
        assertEquals(
            "Добавьте хотя бы одну ссылку VK.",
            value.connectionValidationIssue("", managedPolicyAlreadySynced = true),
        )
    }

    @Test fun personalVkDoesNotRequireUnavailableManagedEndpoint() {
        val value = profile(hashes = "personalHashAAAA1234").copy(
            vkHashSource = VKHashSource.PERSONAL,
            personalVkHashes = "personalHashAAAA1234",
            serverVK = ServerVKSettings(endpoint = "https://old-vps.invalid:8443/v1/vk"),
        )
        assertNull(value.connectionValidationIssue("", managedPolicyAlreadySynced = true))
        assertTrue(value.hasUsableVkBootstrap())
    }

    @Test fun assignedServerPayloadBootstrapsWithoutServerHealthProbe() {
        val value = profile(peer = "old-vps.invalid:56000", hashes = "").copy(
            vkHashSource = VKHashSource.SERVER,
            serverVK = ServerVKSettings(
                endpoint = "https://old-vps.invalid:8443/v1/vk",
                hashes = "serverHashAAAA1234,serverHashBBBB1234,serverHashCCCC1234,serverHashDDDD1234",
                enabled = true,
            ),
        )
        assertNull(value.connectionValidationIssue("", managedPolicyAlreadySynced = true))
        assertTrue(value.hasUsableVkBootstrap())
        assertTrue(ProfileSyncCoordinator.canBootstrapAfterManagedFailure(value))
        val moved = value.copy(peer = "new-vps.invalid:56000")
        assertTrue(moved.connectionValidationIssue("", managedPolicyAlreadySynced = true) != null)
        assertTrue(!ProfileSyncCoordinator.canBootstrapAfterManagedFailure(moved))
    }

    @Test fun explicitServerSourceIgnoresLegacyEnabledFlag() {
        val value = profile(hashes = "personalHashAAAA1234").copy(
            vkHashSource = VKHashSource.SERVER,
            personalVkHashes = "personalHashAAAA1234",
            serverVK = ServerVKSettings(
                endpoint = "https://vpn.example:8443/v1/vk",
                enabled = false,
                hashes = "serverHashAAAA1234,serverHashBBBB1234,serverHashCCCC1234,serverHashDDDD1234",
            ),
        )

        assertEquals(value.serverVK.hashes, value.effectiveVkHashes("globalHashAAAA1234"))
        assertNull(value.connectionValidationIssue("", managedPolicyAlreadySynced = true))
    }

    @Test fun personalSourceNeverFallsBackToCachedServerPool() {
        val value = profile(hashes = "").copy(
            vkHashSource = VKHashSource.PERSONAL,
            personalVkHashes = "personalHashAAAA1234",
            serverVK = ServerVKSettings(
                endpoint = "https://vpn.example:8443/v1/vk",
                enabled = true,
                hashes = "serverHashAAAA1234,serverHashBBBB1234,serverHashCCCC1234,serverHashDDDD1234",
            ),
        )

        assertEquals("personalHashAAAA1234", value.effectiveVkHashes(""))
        assertNull(value.connectionValidationIssue("", managedPolicyAlreadySynced = true))
    }

    @Test fun negotiatedTenRoomServerPoolIsAccepted() {
        val hashes = (1..10).joinToString(",") { "serverHash%04d".format(it) }
        val value = profile(hashes = "").copy(
            vkHashSource = VKHashSource.SERVER,
            serverVK = ServerVKSettings(
                endpoint = "https://vpn.example:8443/v1/vk",
                enabled = true,
                hashes = hashes,
                roomPoolLimit = 10,
            ),
        )

        assertNull(value.connectionValidationIssue("", managedPolicyAlreadySynced = true))
    }

    @Test fun oldServerLaneRejectsMoreThanFourRooms() {
        val hashes = (1..5).joinToString(",") { "serverHash%04d".format(it) }
        val value = profile(hashes = "").copy(
            vkHashSource = VKHashSource.SERVER,
            serverVK = ServerVKSettings(
                endpoint = "https://vpn.example:8443/v1/vk",
                enabled = true,
                hashes = hashes,
            ),
        )

        assertEquals(
            "Сервер не подготовил допустимый набор VK-хешей (до 4).",
            value.connectionValidationIssue("", managedPolicyAlreadySynced = true),
        )
    }

    @Test fun workspaceSourceRequiresCallLinkAndDoesNotUseHashes() {
        val missing = profile(hashes = "").copy(vkHashSource = VKHashSource.WORKSPACE)
        assertEquals("Создайте звонок WorkSpace или вставьте ссылку вида https://calls.myteam.mail.ru/join/…", missing.connectionValidationIssue("", managedPolicyAlreadySynced = true))
        val ready = missing.copy(workspaceCallLink = "https://calls.myteam.mail.ru/join/workspace-room")
        assertNull(ready.connectionValidationIssue("", managedPolicyAlreadySynced = true))
        assertEquals("", ready.effectiveVkHashes("ignored"))
    }

    @Test fun workspaceStartsAsGuestAndNeverFallsBackToPersonalHashes() {
        val link = "https://calls.myteam.mail.ru/join/guest-room"
        val params = TunnelParams(peer = "example.test:56000", vkHashes = "personal", secondaryVkHash = "backup",
            workersPerHash = 30, port = 9000, vkSource = "workspace", vkAuthMode = "authorized",
            workspaceCallLink = link)
        assertEquals(VKAuthorizationMode.AUTOMATIC, params.coreAuthorization)
        assertEquals(link, params.callInput(false))
        assertEquals(link, params.callInput(true))
        assertEquals("", params.copy(workspaceCallLink = "").callInput(false))
        assertEquals("", params.copy(workspaceCallLink = "https://vk.ru/call/join/test").callInput(false))
        val personal = params.copy(vkSource = "personal", vkAuthMode = "automatic")
        assertEquals(VKAuthorizationMode.AUTHORIZED, personal.coreAuthorization)
        assertEquals("personal", personal.callInput(false))
    }

    @Test fun firstConnectionUsesOnlyTheSelectedSource() {
        val retained = profile(hashes = "").copy(
            serverVK = ServerVKSettings(enabled = true, managedSource = "server"),
            vkHashSource = VKHashSource.PERSONAL,
        )
        assertTrue(retained.needsPersonalRooms)
        assertTrue(!retained.needsWorkspaceRoom && !retained.needsFirstVKLogin(false))
        val personal = retained.copy(personalVkHashes = "my-own-room-0001")
        assertTrue(!personal.needsPersonalRooms && personal.needsFirstVKLogin(false))
        val workspace = personal.copy(vkHashSource = VKHashSource.WORKSPACE)
        assertTrue(workspace.needsWorkspaceRoom && !workspace.needsPersonalRooms && !workspace.needsFirstVKLogin(false))
        val ready = workspace.copy(workspaceCallLink = "https://calls.myteam.mail.ru/join/test-call")
        assertTrue(!ready.needsWorkspaceRoom && !ready.needsFirstVKLogin(false))
        val server = ready.copy(vkHashSource = VKHashSource.SERVER)
        assertTrue(!server.needsWorkspaceRoom && !server.needsPersonalRooms && !server.needsFirstVKLogin(false))
        for (source in listOf(VKHashSource.CATALOG, VKHashSource.PROVIDED, VKHashSource.UNSPECIFIED)) {
            val assigned = profile().copy(vkHashSource = source)
            assertTrue(assigned.needsFirstVKLogin(false))
            assertTrue(!assigned.needsFirstVKLogin(true))
            assertTrue(!assigned.needsPersonalRooms && !assigned.needsWorkspaceRoom)
        }
    }

    @Test fun staleLoginCannotStartAnotherConnection() {
        val requested = profile().copy(vkHashSource = VKHashSource.CATALOG)
        assertTrue(requested.matchesConnectionRequest(requested.copy(name = "Renamed")))
        assertTrue(!requested.matchesConnectionRequest(null))
        for (changed in listOf(requested.copy(id = "other"), requested.copy(peer = "other.example:56000"),
            requested.copy(password = "new-password"), requested.copy(invitationId = "other"),
            requested.copy(managedSubId = "another-account"), requested.copy(vkHashSource = VKHashSource.SERVER))) {
            assertTrue(!requested.matchesConnectionRequest(changed))
        }
    }
}
