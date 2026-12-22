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
        val value = profile(hashes = "").copy(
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
        assertEquals("Укажите ссылку вида https://calls.myteam.mail.ru/join/…", missing.connectionValidationIssue("", managedPolicyAlreadySynced = true))
        val ready = missing.copy(workspaceCallLink = "https://calls.myteam.mail.ru/join/workspace-room")
        assertNull(ready.connectionValidationIssue("", managedPolicyAlreadySynced = true))
        assertEquals("", ready.effectiveVkHashes("ignored"))
    }
}
