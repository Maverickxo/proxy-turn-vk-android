package com.wdtt.client

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ManagedVkSnapshotTest {
    @Test fun serverSnapshotRoundTripsItsVerifiedTurnSet() {
        val snapshot = ManagedVkSnapshot(
            endpoint = "https://vpn.example:8443/v1/vk",
            source = VKHashSource.SERVER,
            hashes = listOf("hashAAAA"),
            catalogHashes = emptyList(),
            assignmentId = "assignment",
            revision = 7,
            verifiedAt = 1_800_000_000_000,
            turns = mapOf("hashAAAA" to ServerVKTurn("4102444800:key", "turn-secret", listOf("relay.example:3478"))),
        )
        val restored = ManagedVkSnapshot.fromJson(snapshot.toJson())
        assertEquals(snapshot, restored)
    }

    @Test fun corruptSnapshotCannotBecomeOfflineAuthorization() {
        val corrupt = JSONObject().apply {
            put("endpoint", "https://vpn.example:8443/v1/vk")
            put("source", "server")
            put("hashes", JSONArray(listOf("hashAAAA")))
            put("verifiedAt", 1_800_000_000_000)
            put("turns", JSONObject())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManagedVkSnapshot.fromJson(corrupt)
        }
    }

    @Test fun tenRoomSnapshotRoundTripsWithoutTruncation() {
        val hashes = (1..10).map { "hash%04d".format(it) }
        val snapshot = ManagedVkSnapshot(
            endpoint = "https://vpn.example:8443/v1/vk",
            source = VKHashSource.CATALOG,
            hashes = hashes,
            catalogHashes = hashes,
            assignmentId = "assignment",
            revision = 8,
            verifiedAt = 1_800_000_000_000,
            turns = emptyMap(),
            roomPoolLimit = 10,
        )

        val restored = ManagedVkSnapshot.fromJson(snapshot.toJson())
        assertEquals(snapshot, restored)
        assertEquals(10, restored.hashes.size)
    }

    @Test fun oversizedSnapshotIsRejectedRatherThanTruncated() {
        val hashes = (1..11).map { "hash%04d".format(it) }
        val value = JSONObject().apply {
            put("endpoint", "https://vpn.example:8443/v1/vk")
            put("source", "catalog")
            put("hashes", JSONArray(hashes))
            put("catalogHashes", JSONArray(hashes))
            put("verifiedAt", 1_800_000_000_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManagedVkSnapshot.fromJson(value)
        }
    }
}
