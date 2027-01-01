package com.wdtt.client

import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/** An administrator-issued payload. A saved guest profile cannot be shared through this path. */
class GuestInvitation private constructor(val source: VKHashSource, val link: String) {
    companion object {
        internal fun fromReply(data: JSONObject, endpoint: String, invitationId: String): GuestInvitation {
            val invalid = "Сервер вернул неполное приглашение. Обновите список пользователей."
            val id = data.optionalSourceField("invitationID")
            val token = data.optionalSourceField("statsToken")
            val name = data.optionalSourceField("name")
            val peer = data.optionalSourceField("peer")
            val password = data.opt("password") as? String ?: error(invalid)
            val source = VKHashSource.fromStored(data.optString("vkSource"))
            val broker = data.optionalSourceField("serverVKURL")
            val room = data.workspaceRoomValue()
            require(id.equals(invitationId, true) && runCatching { UUID.fromString(id).toString().equals(id, true) }.getOrDefault(false) &&
                token.matches(Regex("[A-Za-z0-9_-]{32,128}")) && name.isNotEmpty() &&
                peer.equals(endpoint.trim().trimEnd('.') + ":56000", true) &&
                password.isNotBlank() && password.length <= 128 && data.optInt("workers") == 30 &&
                data.optString("mode") == "wg") { invalid }
            val hashes = runCatching { VkRoomPool.parseJson(data.getJSONArray("hashes")) }.getOrNull()
                ?: error(invalid)
            require(source != VKHashSource.UNSPECIFIED &&
                hashes.isNotEmpty() == (source == VKHashSource.PROVIDED || source == VKHashSource.CATALOG)) { invalid }
            if (source == VKHashSource.WORKSPACE) {
                require(broker.isBlank() && (room.isBlank() || WorkspaceCallLink.validated(room) == room)) { invalid }
            } else {
                require(room.isBlank()) { invalid }
                if (source == VKHashSource.SERVER || source == VKHashSource.CATALOG || broker.isNotBlank()) {
                    require(ServerVKClient.managedEndpoint(broker, peer) != null) { invalid }
                }
            }
            val fields = linkedMapOf(
                "name" to name, "peer" to peer, "hashes" to hashes.joinToString(","),
                "workers" to "30", "port" to "9000", "pass" to password,
                "vkSource" to source.storedValue, "invitationID" to id, "statsToken" to token,
            )
            if (broker.isNotEmpty()) fields["serverVKURL"] = broker
            if (room.isNotEmpty()) fields["workspaceCallLink"] = room
            val link = fields.entries.joinToString("&", prefix = "qwdtt://config?") { (key, value) ->
                key + "=" + URLEncoder.encode(value, "UTF-8").replace("+", "%20")
            }
            return GuestInvitation(source, link)
        }
    }
}

internal data class GuestCatalogPage(val hashes: List<String>, val more: Boolean)

internal fun invitationHashes(raw: String): List<String>? {
    val hashes = raw.trim().split(Regex("[,;\\s]+")).filter(String::isNotEmpty).map(::stripVkUrlStatic)
    return hashes.takeIf { VkRoomPool.isValid(it, allowEmpty = false) && it.all { hash -> hash.length >= 16 } }
}
