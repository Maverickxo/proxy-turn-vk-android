package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VpsProvisionRequestTest {
    private fun request(action: String) = VpsProvisionRequest(
        action = action,
        host = "48.103.229.231",
        endpoint = "vpn.example.org",
        password = "source-secret",
        privateKey = "source-key",
        passphrase = "source-passphrase",
        migration = VpsMigrationRequest(
            host = "48.103.229.232",
            endpoint = "new.example.org",
            password = "target-secret",
            privateKey = "target-key",
            passphrase = "target-passphrase",
        ),
    )

    @Test
    fun migrationFingerprintDoesNotSerializeAuthenticationMaterial() {
        val json = request("migration_fingerprint").toJson()
        assertEquals("", json.getString("password"))
        assertEquals("", json.getString("private_key"))
        assertEquals("", json.getString("passphrase"))
        val target = json.getJSONObject("migration")
        assertEquals("", target.getString("password"))
        assertEquals("", target.getString("private_key"))
        assertEquals("", target.getString("passphrase"))
    }

    @Test
    fun migrationSerializesBothAuthenticatedEndpoints() {
        val json = request("migrate").toJson()
        assertEquals("source-secret", json.getString("password"))
        assertEquals("target-secret", json.getJSONObject("migration").getString("password"))
        assertFalse(json.has("snapshot_path"))
    }

    @Test
    fun guestSettingsCarryQuotaSpeedAndIdempotencyKey() {
        val json = request("guests").copy(
            guest = VpsGuestRequest(
                operation = "settings", id = "guest-1", maxDevices = 3,
                trafficLimitBytes = 5L * 1024 * 1024 * 1024,
                downloadMbps = 25.0, uploadMbps = 10.0, mutationId = "mutation-1",
            ),
        ).toJson().getJSONObject("guest")

        assertEquals("settings", json.getString("operation"))
        assertEquals(3, json.getInt("max_devices"))
        assertEquals(25.0, json.getDouble("download_mbps"), 0.0)
        assertEquals("mutation-1", json.getString("mutation_id"))
    }
}
