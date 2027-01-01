package com.wdtt.client

import org.json.JSONObject

/** Defaults for a new owner. Existing profiles only take selected fields from this reply. */
internal fun adminConnectionProfileFromRemote(
    serverId: String,
    remote: JSONObject,
    fallbackName: String,
    fallbackEndpoint: String,
): ConnectionProfile? {
    if (serverId.isBlank()) return null
    val password = (remote.opt("password") as? String)?.takeIf { it.isNotBlank() } ?: return null
    val array = remote.optJSONArray("hashes") ?: return null
    if (array.length() !in 1..4) return null
    val hashes = (0 until array.length()).map { index ->
        val hash = (array.opt(index) as? String)?.trim() ?: return null
        if (!ownerHashPattern.matches(hash)) return null
        hash
    }
    if (hashes.distinct().size != hashes.size) return null
    val name = (remote.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: fallbackName
    val peer = if (remote.has("peer")) (remote.opt("peer") as? String)?.trim() ?: return null
        else "$fallbackEndpoint:56000"
    if (PeerAddress.host(peer).isBlank() || PeerAddress.port(peer) !in 1..65535) return null
    return ConnectionProfile(
        id = serverId,
        name = name,
        peer = peer,
        vkHashes = hashes.joinToString(","),
        workersPerHash = remote.optInt("workers", 30),
        listenPort = 9000,
        password = password,
        useGlobalHashes = false,
        serverWgPort = 56001,
        serverRawPort = 56003,
        serverDirectPort = 56002,
    )
}

// Matches validate_hashes in go_client/provision/server.py.
private val ownerHashPattern = Regex("[A-Za-z0-9_-]{8,512}")
