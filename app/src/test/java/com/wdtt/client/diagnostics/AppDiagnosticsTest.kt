package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Test

class AppDiagnosticsTest {
    @Test
    fun latestSyncUsesNewestCachedProfileOrSubscriptionValue() {
        val profile = ConnectionProfile(
            id = "profile-1",
            name = "Samsung",
            peer = "example.org:56000",
            vkHashes = "",
            workersPerHash = 1,
            listenPort = 9000,
            password = "secret",
            groupId = "group-1",
            serverVK = ServerVKSettings(lastSyncAt = 100L),
        )
        val subscriptions = listOf(
            ProfileSubscription("sub-1", "Main", "https://example.org", groupId = "group-1", lastSyncAt = 250L),
            ProfileSubscription("sub-2", "Other", "https://other.example", groupId = "group-2", lastSyncAt = 900L),
        )

        assertEquals(250L, latestProfileSyncAt(profile, subscriptions))
    }

    @Test
    fun serverContractUsesPersistedValuesWithoutNetwork() {
        assertEquals(
            "API 3 · bootstrap 2",
            serverContractLabel(ServerVKSettings(clientProtocol = 3, bootstrapVersion = 2)),
        )
        assertEquals("Сервер ещё не сообщал", serverContractLabel(ServerVKSettings()))
    }
}
