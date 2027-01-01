package com.wdtt.client

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpsAdminProfileSyncTest {
    private val id = "server-1"
    private val old = listOf("room_old")
    private fun payload() = JSONObject("""{
        "name":"Remote", "peer":"vpn.example.org:56000",
        "hashes":["room_new"], "workers":30, "password":"new-pass"
    }""")
    private fun parse(json: JSONObject = payload()) =
        adminConnectionProfileFromRemote(id, json, "Fallback", "vpn.example.org")

    private fun profile(field: String) = stringPreferencesKey("profile_${field}_$id")
    private fun server(field: String) = stringPreferencesKey("server_${field}_$id")

    @Test
    fun installedVpsPayloadCreatesOwnerProfileWithStableIdentity() {
        val remote = JSONObject("""{
            "name":"My VPS",
            "peer":"vpn.example.org:56000",
            "hashes":["room_alpha","room_beta"],
            "workers":4,
            "password":"vpn-pass"
        }""")

        val first = adminConnectionProfileFromRemote("server-1", remote, "Fallback", "vpn.example.org")
        val second = adminConnectionProfileFromRemote("server-1", remote, "Fallback", "vpn.example.org")

        assertNotNull(first)
        assertEquals(first, second)
        assertEquals("server-1", first!!.id)
        assertEquals("room_alpha,room_beta", first.vkHashes)
        assertEquals("vpn.example.org:56000", first.peer)
    }

    @Test
    fun repeatedSyncOnlyChangesEndpointAndEncryptedPasswordForLocalAndDeviceSources() {
        for (source in listOf("personal", "workspace", "server", "catalog")) {
            val prefs = mutablePreferencesOf(
                profile("name") to "Моё подключение",
                profile("peer") to "old.example.org:57000",
                profile("pass_enc") to "encrypted-old",
                profile("vk_hash_source") to source,
                profile("vk_authorization_mode") to "authorized",
                profile("personal_vk_hashes") to "personal_room",
                profile("hashes") to "room_old",
                profile("workspace_call_link") to "https://calls.myteam.mail.ru/join/test-link",
                profile("server_vk") to ServerVKSettings(enabled = true, deviceId = "fixture",
                    hashes = "device_room", catalogHashes = "catalog_room").toJson(),
                profile("group_id") to "group",
                profile("diag_key_enc") to "encrypted-diag",
                intPreferencesKey("profile_workers_$id") to 6,
                intPreferencesKey("profile_port_$id") to 9111,
                intPreferencesKey("profile_server_wg_port_$id") to 57001,
                stringPreferencesKey("profile_hashes_other") to "another_room",
            )
            val expected = prefs.toMutablePreferences().apply {
                this[profile("peer")] = "vpn.example.org:57000"
                this[profile("pass_enc")] = "encrypted-new-pass"
            }
            repeat(2) {
                assertTrue(ProfilesStore.refreshOwnerProfile(prefs, parse()!!, old) { "encrypted-$it" })
                assertEquals(source, expected.asMap(), prefs.asMap())
            }
        }
    }

    @Test
    fun refreshOnlyRotatesOwnerHashesWhenProfileFollowsThem() {
        fun result(source: String, hashes: String, global: Boolean = false, broker: Boolean = false): String? {
            val prefs = mutablePreferencesOf(
                profile("name") to "Local",
                profile("vk_hash_source") to source,
                profile("hashes") to hashes,
                booleanPreferencesKey("profile_use_global_hashes_$id") to global,
                profile("server_vk") to ServerVKSettings(enabled = broker, hashes = "device_room_0123456789").toJson(),
            )
            ProfilesStore.refreshOwnerProfile(prefs, parse()!!, old) { "encrypted" }
            return prefs[profile("hashes")]
        }
        assertEquals("room_new", result("", "room_old"))
        assertEquals("room_new", result("provided", "room_old"))
        assertEquals("personal_only", result("", "personal_only"))
        assertEquals("room_old", result("personal", "room_old"))
        assertEquals("room_old", result("", "room_old", broker = true))
        assertEquals("room_old", result("provided", "room_old", global = true))
    }

    @Test
    fun refreshLeavesServerAccessDnsPortsAndSelectionUntouched() {
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("servers_ids") to "other,$id",
            stringPreferencesKey("selected_server_id") to "other",
            server("setup_step") to "ready",
            server("vk_hashes") to "room_old",
            server("name") to "Свой VPS",
            server("ssh_key_name") to "local-key",
            server("ssh_private_key_enc") to "encrypted-key",
            server("ssh_fingerprint") to "fixture",
            server("admin_password_enc") to "encrypted-password",
            server("admin_api_token_enc") to "encrypted-token",
            server("admin_cert_pin") to "pin",
            server("dns1") to "192.0.2.1",
            server("dns2") to "192.0.2.2",
            booleanPreferencesKey("server_manual_ports_$id") to true,
            intPreferencesKey("server_dtls_port_$id") to 57000,
            intPreferencesKey("server_wg_port_$id") to 57001,
        )
        val expected = prefs.toMutablePreferences().apply { this[server("vk_hashes")] = "room_new" }
        repeat(2) {
            assertTrue(ServersStore.refreshOwnerHashes(prefs, id, listOf("room_new")))
            assertEquals(expected.asMap(), prefs.asMap())
        }
    }

    @Test
    fun missingRecordsAreNotPartiallyWrittenByRefresh() {
        val prefs = mutablePreferencesOf()
        assertFalse(ServersStore.refreshOwnerHashes(prefs, id, listOf("room_new")))
        assertFalse(ProfilesStore.refreshOwnerProfile(prefs, parse()!!, old) { error("unexpected") })
        assertTrue(prefs.asMap().isEmpty())
    }

    @Test
    fun rejectsIncompleteRepliesBeforeWritingAnything() {
        assertNull(parse(payload().put("password", JSONObject.NULL)))
        assertNull(parse(payload().put("password", " ")))
        assertNull(parse(payload().put("peer", "")))
        assertNull(parse(payload().put("hashes", JSONArray())))
        assertNull(parse(payload().put("hashes", JSONArray("""["room_new",null]"""))))
        assertNull(parse(payload().put("hashes", JSONArray("""["room_new","room_new"]"""))))
    }
}
