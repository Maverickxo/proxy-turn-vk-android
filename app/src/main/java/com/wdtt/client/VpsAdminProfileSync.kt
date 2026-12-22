package com.wdtt.client

import org.json.JSONObject

/** Builds the local owner profile returned by the installed VPS over SSH. */
internal fun adminConnectionProfileFromRemote(
    serverId: String,
    remote: JSONObject,
    fallbackName: String,
    fallbackEndpoint: String,
): ConnectionProfile? {
    val hashes = buildList {
        val array = remote.optJSONArray("hashes") ?: return@buildList
        for (index in 0 until array.length()) {
            array.optString(index).trim().takeIf { it.isNotBlank() }?.let(::add)
        }
    }
    if (serverId.isBlank() || hashes.isEmpty()) return null
    val name = remote.optString("name").ifBlank { fallbackName }
    return ConnectionProfile(
        id = serverId,
        name = name,
        peer = remote.optString("peer", "$fallbackEndpoint:56000"),
        vkHashes = hashes.joinToString(","),
        workersPerHash = remote.optInt("workers", 30),
        listenPort = 9000,
        password = remote.optString("password"),
        useGlobalHashes = false,
        serverWgPort = 56001,
        serverRawPort = 56003,
        serverDirectPort = 56002,
    )
}
