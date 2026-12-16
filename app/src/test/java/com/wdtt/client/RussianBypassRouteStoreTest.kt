package com.wdtt.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RussianBypassRouteStoreTest {
    @Test
    fun acceptsTheValidatedAmneziaShapeAndMinimumRouteCount() {
        val routes = (1..256).map { "203.0.113.${it - 1}/32" }

        val decoded = RussianBypassRouteStore.decodeAmnezia(remotePayload(routes))

        assertNotNull(decoded)
        assertEquals(256, decoded!!.size)
        assertEquals("203.0.113.0/32", decoded.first())
        assertTrue(decoded.contains("203.0.113.255/32"))
    }

    @Test
    fun rejectsUnsafeRoutesAndMalformedOrTooSmallSnapshots() {
        val unsafe = (1..256).map { if (it == 1) "10.0.0.0/8" else "203.0.113.${it - 2}/32" }
        val nonCanonical = (1..256).map { if (it == 1) "203.0.113.1/24" else "203.0.113.${it - 2}/32" }
        val tooSmall = listOf("203.0.113.1/32")

        assertNull(RussianBypassRouteStore.decodeAmnezia(remotePayload(unsafe)))
        assertNull(RussianBypassRouteStore.decodeAmnezia(remotePayload(nonCanonical)))
        assertNull(RussianBypassRouteStore.decodeAmnezia(remotePayload(tooSmall)))
    }

    @Test
    fun lastKnownGoodCacheSurvivesAProcessRestart() {
        val routes = listOf("198.51.100.1/32", "203.0.113.1/32")
        val saved = RussianBypassRouteStore.Snapshot(routes, confirmedAtMillis = 1_700_000_000_000L)

        // A new decoder represents a new process reading the one complete
        // persisted value. A failed subsequent refresh must not replace it.
        val persisted = RussianBypassRouteStore.encodeCache(saved)
        val restored = RussianBypassRouteStore.decodeCache(persisted, minimumRoutes = 2)

        assertEquals(saved, restored)
        assertTrue(restored!!.routes.contains("198.51.100.1/32"))
        val failedRefreshCandidate = RussianBypassRouteStore.encodeCache(
            RussianBypassRouteStore.Snapshot(
                listOf("10.0.0.0/8", "203.0.113.1/32"),
                confirmedAtMillis = 1_700_000_000_001L,
            )
        )
        assertNull(RussianBypassRouteStore.decodeCache(failedRefreshCandidate, minimumRoutes = 2))
        assertEquals(saved, RussianBypassRouteStore.decodeCache(persisted, minimumRoutes = 2))
    }

    private fun remotePayload(routes: List<String>): String {
        val array = JSONArray()
        routes.forEach { route ->
            array.put(JSONObject().put("hostname", route).put("ip", ""))
        }
        return array.toString()
    }
}
