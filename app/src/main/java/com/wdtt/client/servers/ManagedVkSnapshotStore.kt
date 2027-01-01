package com.wdtt.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Encrypted, device-local last-known-good managed VK state.  It is deliberately
 * separate from profile export/sync: broker passwords and TURN credentials are
 * never copied to another device.  A snapshot is written only after config,
 * policy and all required TURN seeds have been verified.
 */
internal data class ManagedVkSnapshot(
    val endpoint: String,
    val source: VKHashSource,
    val hashes: List<String>,
    val catalogHashes: List<String>,
    val assignmentId: String,
    val revision: Long,
    val verifiedAt: Long,
    val turns: Map<String, ServerVKTurn>,
    val roomPoolLimit: Int = 0,
) {
    fun turnsFor(settings: ServerVKSettings): Map<String, ServerVKTurn> =
        if (source == VKHashSource.SERVER && endpoint == settings.endpoint && hashes == settings.hashList())
            turns.filterKeys { it in hashes } else emptyMap()

    fun effectiveRoomPoolLimit(): Int = VkRoomPool.effectiveLimit(roomPoolLimit)

    fun matches(settings: ServerVKSettings, endpointValue: String, sourceValue: VKHashSource): Boolean =
        endpoint == endpointValue && source == sourceValue &&
            settings.managedSource == sourceValue.storedValue

    fun toJson(): JSONObject = JSONObject().apply {
        put("endpoint", endpoint)
        put("source", source.storedValue)
        put("hashes", JSONArray(hashes))
        put("catalogHashes", JSONArray(catalogHashes))
        if (roomPoolLimit > 0) put("roomPoolLimit", roomPoolLimit)
        put("assignmentID", assignmentId)
        put("revision", revision)
        put("verifiedAt", verifiedAt)
        put("turns", JSONObject().also { all ->
            turns.forEach { (hash, turn) -> all.put(hash, JSONObject().apply {
                put("username", turn.username)
                put("password", turn.password)
                put("addresses", JSONArray(turn.addresses))
            }) }
        })
    }

    companion object {
        fun fromJson(value: JSONObject): ManagedVkSnapshot {
            fun strings(name: String): List<String> {
                val array = value.optJSONArray(name) ?: JSONArray()
                return VkRoomPool.parseJson(array)
            }
            val turns = buildMap {
                val objectValue = value.optJSONObject("turns") ?: JSONObject()
                objectValue.keys().forEach { hash ->
                    val turn = objectValue.optJSONObject(hash) ?: return@forEach
                    val addresses = turn.optJSONArray("addresses") ?: return@forEach
                    if (turn.optString("username").isBlank() || turn.optString("password").isBlank() || addresses.length() == 0) return@forEach
                    put(hash, ServerVKTurn(
                        turn.optString("username"),
                        turn.optString("password"),
                        (0 until addresses.length()).map { addresses.getString(it) },
                    ))
                }
            }
            return ManagedVkSnapshot(
                endpoint = value.optString("endpoint"),
                source = VKHashSource.fromStored(value.optString("source")),
                hashes = strings("hashes"),
                catalogHashes = strings("catalogHashes"),
                roomPoolLimit = value.optInt("roomPoolLimit").takeIf { it in 1..VkRoomPool.MAX } ?: 0,
                assignmentId = value.optString("assignmentID"),
                revision = value.optLong("revision"),
                verifiedAt = value.optLong("verifiedAt"),
                turns = turns,
            ).also {
                require(it.endpoint.isNotBlank())
                require(it.source != VKHashSource.UNSPECIFIED)
                require(it.hashes.isNotEmpty())
                require(it.verifiedAt > 0L)
                if (it.source == VKHashSource.SERVER) require(it.turns.keys.containsAll(it.hashes))
            }
        }
    }
}

internal object ManagedVkSnapshotStore {
    private const val PREFS = "managed_vk_verified_snapshots"
    private const val MAX_AGE_MS = 7L * 24L * 60L * 60L * 1_000L

    private fun key(profileId: String) = "snapshot_$profileId"

    fun save(context: Context, profileId: String, snapshot: ManagedVkSnapshot) {
        val encrypted = SecureStringStore(context.applicationContext).encrypt(snapshot.toJson().toString())
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(key(profileId), encrypted).commit()
    }

    fun load(context: Context, profileId: String): ManagedVkSnapshot? {
        val encrypted = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key(profileId), null) ?: return null
        val raw = SecureStringStore(context.applicationContext).decrypt(encrypted) ?: return null
        return runCatching { ManagedVkSnapshot.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun recent(context: Context, profileId: String, now: Long = System.currentTimeMillis()): ManagedVkSnapshot? =
        load(context, profileId)?.takeIf { it.verifiedAt > 0L && now - it.verifiedAt in 0..MAX_AGE_MS }

    fun clear(context: Context, profileId: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(key(profileId)).commit()
    }
}
