package com.wdtt.client

import org.json.JSONArray

/**
 * Shared limits for the managed VK room pool.
 *
 * The broker negotiates the larger pool through an HTTP capability header;
 * legacy QR/guest/backup payloads deliberately keep their four-room limit.
 * Parsing never truncates an input: callers either get the complete distinct
 * list or reject it against the negotiated limit.
 */
object VkRoomPool {
    const val LEGACY_MAX = 4
    const val MAX = 10
    const val CAPABILITY_HEADER_VALUE = "10"

    private val hashPattern = Regex("^[A-Za-z0-9_-]{8,512}$")

    /** Normalize a local text field without silently dropping entries. */
    fun parse(raw: String): List<String> = raw
        .split(Regex("[,;\\s]+"))
        .map { stripVkUrlStatic(it) }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()

    /** Parse a JSON room array, rejecting malformed or over-sized data. */
    fun parseJson(array: JSONArray?, max: Int = MAX): List<String> {
        val value = array ?: JSONArray()
        require(value.length() <= max) { "too many VK rooms" }
        val parsed = buildList {
            for (index in 0 until value.length()) {
                val hash = value.getString(index).trim()
                require(hashPattern.matches(hash)) { "invalid VK room" }
                add(hash)
            }
        }
        require(parsed.distinct().size == parsed.size) { "duplicate VK room" }
        return parsed
    }

    fun isValid(hashes: List<String>, max: Int = MAX, allowEmpty: Boolean = true): Boolean =
        (allowEmpty || hashes.isNotEmpty()) && hashes.size <= max &&
            hashes.distinct().size == hashes.size && hashes.all(hashPattern::matches)

    fun isReady(hashes: List<String>, limit: Int): Boolean =
        hashes.size >= LEGACY_MAX && isValid(hashes, limit, allowEmpty = false)

    /**
     * Reconcile a partial broker response with the locally retained pool.
     * Existing room order is stable, new server rooms are appended, and the
     * negotiated cap is enforced without silently accepting malformed data.
     */
    fun merge(existing: List<String>, incoming: List<String>, limit: Int): List<String> {
        require(limit in LEGACY_MAX..MAX) { "invalid VK room limit" }
        require(isValid(existing, MAX) && isValid(incoming, MAX)) { "invalid VK room pool" }
        return (existing.take(limit) + incoming).distinct().take(limit).also {
            require(isValid(it, limit)) { "invalid merged VK room pool" }
        }
    }

    /** Missing/invalid advertisements are treated as the old four-room lane. */
    fun effectiveLimit(advertised: Int): Int =
        if (advertised in (LEGACY_MAX + 1)..MAX) advertised else LEGACY_MAX
}
