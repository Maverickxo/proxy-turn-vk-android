package com.wdtt.client

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class VpsAdminProfileSyncTest {
    @Test
    fun installedVpsPayloadCreatesOwnerProfileWithStableIdentity() {
        val remote = JSONObject("""{
            "name":"My VPS",
            "peer":"vpn.example.org:56000",
            "hashes":["room_a","room_b"],
            "workers":4,
            "password":"vpn-pass"
        }""")

        val first = adminConnectionProfileFromRemote("server-1", remote, "Fallback", "vpn.example.org")
        val second = adminConnectionProfileFromRemote("server-1", remote, "Fallback", "vpn.example.org")

        assertNotNull(first)
        assertEquals(first, second)
        assertEquals("server-1", first!!.id)
        assertEquals("room_a,room_b", first.vkHashes)
        assertEquals("vpn.example.org:56000", first.peer)
    }
}
