package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VkRoomPoolTest {
    @Test
    fun localParserKeepsAllTenDistinctRooms() {
        val raw = (1..10).joinToString(",") { "hash%04d".format(it) }
        assertEquals(10, VkRoomPool.parse(raw).size)
    }

    @Test
    fun capabilityFallsBackToLegacyFourWithoutExplicitAdvertisement() {
        assertEquals(VkRoomPool.LEGACY_MAX, VkRoomPool.effectiveLimit(0))
        assertEquals(VkRoomPool.LEGACY_MAX, VkRoomPool.effectiveLimit(4))
        assertEquals(VkRoomPool.MAX, VkRoomPool.effectiveLimit(10))
        assertFalse(VkRoomPool.isValid((1..11).map { "hash%04d".format(it) }))
        assertTrue(VkRoomPool.isValid((1..10).map { "hash%04d".format(it) }))
    }

    @Test
    fun partialServerReplyFillsStablePoolToTenWithoutDroppingExistingRooms() {
        val existing = (1..4).map { "hash%04d".format(it) }
        val incoming = (4..10).map { "hash%04d".format(it) }

        val merged = VkRoomPool.merge(existing, incoming, 10)

        assertEquals((1..10).map { "hash%04d".format(it) }, merged)
    }

    @Test
    fun mergeKeepsLegacyFourRoomCapWhenCapabilityIsNotAdvertised() {
        val existing = listOf("hash0001", "hash0002", "hash0003", "hash0004")
        val incoming = listOf("hash0005", "hash0006")

        assertEquals(existing, VkRoomPool.merge(existing, incoming, VkRoomPool.LEGACY_MAX))
    }
}
