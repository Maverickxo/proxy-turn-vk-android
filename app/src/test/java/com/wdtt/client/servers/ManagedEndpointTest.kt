package com.wdtt.client

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagedEndpointTest {
    private val endpoint = "https://vpn.example:8443/v1/vk"
    private val replacement = "https://new.example:8443/v1/vk"
    private val settings = ServerVKSettings(
        endpoint = endpoint, enabled = true, hashes = "old_server_room", catalogHashes = "old_catalog_room",
        pendingEndpoint = endpoint, pendingRequest = "old-request", pendingOperation = "create",
        deviceId = "11111111-1111-4111-8111-111111111111", managedSource = "server",
        assignmentId = "assignment", deniedCode = "inactive",
    )
    private val profile = ConnectionProfile(
        "profile", "Fixture", "vpn.example:56000", "", 4, 9000, "fixture",
        personalVkHashes = "my_personal_room", vkHashSource = VKHashSource.SERVER,
        workspaceCallLink = "https://calls.myteam.mail.ru/join/fixture",
        serverVK = settings, vkAuthorizationMode = VKAuthorizationMode.AUTHORIZED,
    )

    @Test fun hostChangeKeepsLocalChoicesButDiscardsOldServerState() {
        for (source in listOf(VKHashSource.PERSONAL, VKHashSource.WORKSPACE, VKHashSource.CATALOG, VKHashSource.SERVER)) {
            val current = profile.copy(peer = "new.example:56001", vkHashSource = source)
            val moved = current.boundToServer()
            assertEquals(current.copy(serverVK = ServerVKSettings(endpoint = replacement, deviceId = settings.deviceId)), moved)
            assertEquals(moved, moved.boundToServer())
            assertEquals(replacement, DeviceEnrollmentClient.brokerUrl(moved))
            assertEquals(replacement, AccessHeartbeatConfig.fromProfile(moved) { error("unexpected fallback") }?.url?.toString())
        }
        val catalog = profile.copy(peer = "new.example:56000", vkHashSource = VKHashSource.CATALOG, vkHashes = "old_catalog_room")
        assertTrue(catalog.boundToServer().effectiveVkHashes("").isEmpty())
    }

    @Test fun unchangedHostKeepsPoolAndPendingOperation() {
        for (peer in listOf("vpn.example:56000", "VPN.example:57000")) {
            val same = profile.copy(peer = peer)
            assertEquals(same, same.boundToServer())
        }
        assertEquals("https://[2001:db8::1]:8443/v1/vk", ServerVKClient.defaultEndpoint("[2001:db8::1]:56000"))
        assertEquals(ServerVKSettings(), profile.copy(serverVK = ServerVKSettings()).boundToServer().serverVK)
    }

    @Test fun rejectMismatchedHostOrPortBeforeHeartbeatRequestAndNativeStart() {
        for (address in listOf(replacement, "https://vpn.example:443/v1/vk", "https://vpn.example/v1/vk")) {
            val stale = profile.copy(serverVK = settings.copy(endpoint = address))
            assertNull(AccessHeartbeatConfig.fromProfile(stale) { error("unexpected fallback") })
            val connection = ServerVKConnection(stale.peer, address, "fixture", settings.deviceId, emptyList())
            assertThrows(IllegalArgumentException::class.java) { connection.coreJson() }
            val error = assertThrows(ServerVKFailure::class.java) {
                runBlocking { ServerVKClient.request(connection, "config") }
            }
            assertEquals("invalid_endpoint", error.code)
        }
    }

    @Test fun stalePendingActionIsDiscardedWithoutClearingCurrentPool() {
        val fixed = settings.copy(pendingEndpoint = replacement).boundToPeer(profile.peer)
        assertEquals(settings.copy(pendingOperation = "", pendingEndpoint = "", pendingRequest = ""), fixed)
    }

    @Test fun ownerRefreshRebindsOnlyOnHostChange() {
        val broker = stringPreferencesKey("profile_server_vk_profile")
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("profile_name_profile") to "Fixture",
            stringPreferencesKey("profile_peer_profile") to profile.peer,
            broker to settings.toJson(),
        )
        assertTrue(ProfilesStore.refreshOwnerProfile(prefs, profile, emptyList()) { "fixture" })
        assertEquals(settings.toJson(), prefs[broker])
        val moved = profile.copy(peer = "new.example:56000")
        assertTrue(ProfilesStore.refreshOwnerProfile(prefs, moved, emptyList()) { "fixture" })
        assertEquals(moved.boundToServer().serverVK, ServerVKSettings.fromJson(prefs[broker]))
    }

    @Test fun cachedTurnsMustBelongToThisHostAndRoomPool() {
        val turns = mapOf(settings.hashes to ServerVKTurn("temporary", "fixture", listOf("relay.example:3478")))
        val snapshot = ManagedVkSnapshot(endpoint, VKHashSource.SERVER, settings.hashList(), emptyList(), "a", 1, 1, turns)
        assertEquals(turns, snapshot.turnsFor(settings))
        assertTrue(snapshot.turnsFor(settings.copy(endpoint = replacement)).isEmpty())
        assertTrue(snapshot.turnsFor(settings.copy(hashes = "new_room")).isEmpty())
    }
}
