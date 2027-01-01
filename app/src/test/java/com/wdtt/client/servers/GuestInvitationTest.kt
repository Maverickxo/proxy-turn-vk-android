package com.wdtt.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GuestInvitationTest {
    private val id = "11111111-2222-4333-8444-555555555555"
    private val host = "vpn.example.com"
    private val endpoint = "https://$host:8443/v1/vk"
    private val room = "https://calls.myteam.mail.ru/join/Sample-room_1"
    private val hashes = (1..10).map { "synthetic_room_00$it" }

    private fun reply(source: VKHashSource) = JSONObject().apply {
        put("invitationID", id)
        put("statsToken", "t".repeat(36))
        put("name", "Тест + &")
        put("password", "test+pass&other=value")
        put("mode", "wg")
        put("peer", "$host:56000")
        put("workers", 30)
        put("vkSource", source.storedValue)
        put("hashes", if (source in listOf(VKHashSource.CATALOG, VKHashSource.PROVIDED)) JSONArray(hashes) else JSONArray())
        if (source in listOf(VKHashSource.SERVER, VKHashSource.CATALOG, VKHashSource.PERSONAL)) put("serverVKURL", endpoint)
        put("cookieHeader", "synthetic-private")
        put("sshPassword", "synthetic-private")
    }

    @Test fun explicitSourceSurvivesCreateAndLinkImport() {
        for (source in VKHashSource.entries.filterNot { it == VKHashSource.UNSPECIFIED }) {
            val payload = reply(source)
            val request = VpsGuestRequest("create", id = id, vkSource = source,
                hashes = VkRoomPool.parseJson(payload.getJSONArray("hashes"))).toJson()
            assertEquals(source.storedValue, request.getString("vkSource"))
            val issued = GuestInvitation.fromReply(payload,host,id)
            assertFalse(issued.link.contains("synthetic-private"))
            val p = SubscriptionImport.parsePayload(issued.link)!!.profiles.single()
            assertEquals(source,p.vkHashSource)
            assertEquals("Тест + &",p.name)
            assertEquals("test+pass&other=value",p.password)
            assertEquals(id,p.invitationId)
            assertEquals(source == VKHashSource.PERSONAL,p.needsPersonalRooms)
            assertEquals(payload.optionalSourceField("serverVKURL"),p.serverVK.endpoint)
            assertEquals(VkRoomPool.parseJson(payload.getJSONArray("hashes")), VkRoomPool.parse(p.effectiveVkHashes("")))
        }
    }

    @Test fun workspaceRoomIsOptionalAndIndependentOfVk() {
        val payload = reply(VKHashSource.WORKSPACE).put("workspaceCallLink", room)
        val issued = GuestInvitation.fromReply(payload,host,id)
        assertFalse(issued.link.contains("serverVKURL"))
        assertEquals(room, SubscriptionImport.parsePayload(issued.link)!!.profiles.single().workspaceCallLink)
        assertEquals(room, VpsGuestRequest("create",id=id,vkSource=issued.source,workspaceCallLink=room).toJson().getString("workspaceCallLink"))
        assertFalse(VpsGuestRequest("list").toJson().has("vkSource"))
        assertEquals(50, VpsGuestRequest("catalog",catalogOffset=50).toJson().getInt("catalogOffset"))
    }

    @Test fun malformedOrMixedServerRepliesCannotBeShared() {
        for (payload in listOf(
            reply(VKHashSource.UNSPECIFIED),
            reply(VKHashSource.PERSONAL).put("hashes",JSONArray(hashes)),
            reply(VKHashSource.SERVER).put("serverVKURL",JSONObject.NULL),
            reply(VKHashSource.SERVER).put("serverVKURL","https://other.example.com:8443/v1/vk"),
            reply(VKHashSource.CATALOG).put("hashes",JSONArray()),
            reply(VKHashSource.WORKSPACE).put("serverVKURL",endpoint),
            reply(VKHashSource.WORKSPACE).put("workspaceCallLink","https://wrong.example.org/join/test"),
            reply(VKHashSource.PROVIDED).put("invitationID","22222222-2222-4333-8444-555555555555"),
            reply(VKHashSource.PROVIDED).put("password",""),
        )) assertTrue(runCatching { GuestInvitation.fromReply(payload,host,id) }.isFailure)
    }

    @Test fun roomInputNeverSilentlyDropsDuplicatesOrExcessRooms() {
        assertEquals(hashes, invitationHashes(hashes.joinToString("\n") { "https://vk.ru/call/join/$it" }))
        assertNull(invitationHashes(""))
        assertNull(invitationHashes(hashes.joinToString(",") + ",synthetic_extra_room"))
        assertNull(invitationHashes(hashes[0]+" "+hashes[0]))
    }
}
