package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class VKRoomRecord(val hash: String, val origin: String)

/** Historical room IDs only. Cookies, tokens, VPN passwords and TURN secrets are never stored here. */
object VKLocalRoomArchive {
    private const val PREFS = "shadow_link_vk_room_archive"
    private const val KEY = "records_v1"
    private val hashPattern = Regex("^[A-Za-z0-9_-]{8,512}$")

    fun records(context: Context): List<VKRoomRecord> = runCatching {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val hash = value.optString("hash")
                if (hashPattern.matches(hash)) add(VKRoomRecord(hash, value.optString("origin").take(256)))
            }
        }.distinctBy(VKRoomRecord::hash)
    }.getOrDefault(emptyList())

    fun record(context: Context, hashes: Iterable<String>, origin: String) {
        val saved = records(context).toMutableList()
        val known = saved.mapTo(mutableSetOf(), VKRoomRecord::hash)
        hashes.map(String::trim).filter(hashPattern::matches).forEach { hash ->
            if (known.add(hash)) saved += VKRoomRecord(hash, origin.take(256))
        }
        val encoded = JSONArray().apply {
            saved.forEach { item -> put(JSONObject().put("hash", item.hash).put("origin", item.origin)) }
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, encoded.toString()).apply()
    }

    fun record(context: Context, profile: ConnectionProfile) {
        val hashes = buildList {
            addAll(profile.vkHashes.split(Regex("[,;\\s]+")))
            addAll(profile.personalVkHashes.split(Regex("[,;\\s]+")))
            addAll(profile.serverVK.hashList())
            addAll(profile.serverVK.catalogHashList())
        }
        record(context, hashes, "android-profile:${profile.id}")
    }
}

/**
 * Durable, profile-bound foreground queue for uploading newly created personal rooms to that
 * profile's own VPS catalogue. It never uploads the global archive and never retries creation.
 */
object VKCreatedRoomSync {
    private const val PREFS = "shadow_link_vk_created_room_sync"
    private const val KEY = "pending_v1"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val hashPattern = Regex("^[A-Za-z0-9_-]{8,512}$")

    private data class Entry(val id: String, val profileId: String, val binding: String, val hash: String)

    fun capture(context: Context, profile: ConnectionProfile, hashes: Iterable<String>) {
        val app = context.applicationContext
        val connection = connection(app, profile) ?: return
        val identity = binding(profile, connection.deviceId)
        val entries = read(app).toMutableList()
        hashes.map(String::trim).filter(hashPattern::matches).forEach { hash ->
            if (entries.none { it.binding == identity && it.hash == hash }) {
                entries += Entry(UUID.randomUUID().toString(), profile.id, identity, hash)
            }
        }
        write(app, entries)
        kick(app)
    }

    fun kick(context: Context) {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try { drain(app) } finally { running.set(false) }
        }
    }

    internal suspend fun drain(context: Context, limit: Int = 64) {
        val store = ProfilesStore(context)
        val visited = mutableSetOf<String>()
        val unsupported = mutableSetOf<String>()
        while (visited.size < limit) {
            val entry = read(context).firstOrNull { it.id !in visited } ?: break
            visited += entry.id
            if (entry.binding in unsupported) continue
            val profile = store.getProfileOnce(entry.profileId) ?: continue
            val connection = connection(context, profile) ?: continue
            if (binding(profile, connection.deviceId) != entry.binding) continue
            try {
                val config = ServerVKClient.request(connection, "config")
                if (!config.catalogUploadSupported) {
                    unsupported += entry.binding
                    continue
                }
                val current = store.getProfileOnce(entry.profileId) ?: continue
                val currentConnection = connection(context, current) ?: continue
                if (binding(current, currentConnection.deviceId) != entry.binding) continue
                val reply = ServerVKClient.request(currentConnection, "archive", hash = entry.hash)
                if (!reply.ok || reply.code != "archived") throw ServerVKFailure("invalid_reply")
                write(context, read(context).filterNot { it.id == entry.id })
            } catch (_: Exception) {
                // Preserve the entry. A future foreground kick retries only upload, never calls.start.
                unsupported += entry.binding
            }
        }
    }

    private fun connection(context: Context, profile: ConnectionProfile): ServerVKConnection? {
        val endpoint = profile.serverVK.endpoint
        if (ServerVKClient.managedEndpoint(endpoint, profile.peer) == null || profile.password.isBlank()) return null
        val deviceId = profile.serverVK.deviceId.ifBlank { DeviceIdentity.stableUuid(context) }
        if (runCatching { UUID.fromString(deviceId) }.isFailure) return null
        return ServerVKConnection(profile.peer, endpoint, profile.password, deviceId, emptyList())
    }

    private fun binding(profile: ConnectionProfile, deviceId: String): String {
        val raw = listOf(profile.id, profile.peer, profile.serverVK.endpoint, deviceId, profile.password)
            .joinToString("\u0000").toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
    }

    private fun read(context: Context): List<Entry> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val entry = Entry(
                    value.optString("id"), value.optString("profileID"),
                    value.optString("binding"), value.optString("hash"),
                )
                if (entry.id.isNotBlank() && entry.profileId.isNotBlank() &&
                    entry.binding.length == 64 && hashPattern.matches(entry.hash)) add(entry)
            }
        }
    }.getOrDefault(emptyList())

    private fun write(context: Context, entries: List<Entry>) {
        val array = JSONArray().apply {
            entries.forEach { entry ->
                put(JSONObject().put("id", entry.id).put("profileID", entry.profileId)
                    .put("binding", entry.binding).put("hash", entry.hash))
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
    }
}
