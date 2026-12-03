package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.UUID

class DeviceIdentityTest {
    @Test
    fun identityIsStableAndValidUuid() {
        val first = DeviceIdentity.fromAndroidId("F22DF2FB6E8E4BBA")
        val second = DeviceIdentity.fromAndroidId("f22df2fb6e8e4bba")

        assertEquals(first, second)
        assertEquals(first, UUID.fromString(first).toString())
    }

    @Test
    fun differentAndroidIdsDoNotShareIdentity() {
        assertNotEquals(
            DeviceIdentity.fromAndroidId("phone-a"),
            DeviceIdentity.fromAndroidId("phone-b"),
        )
    }
}
