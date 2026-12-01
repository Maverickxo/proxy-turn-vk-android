package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Test

class TunInterfaceAddressTest {
    @Test
    fun parsesServerIpv4Cidr() {
        assertEquals(
            TunInterfaceAddress("10.66.66.12", 32),
            parseTunInterfaceAddress("10.66.66.12/32"),
        )
    }

    @Test
    fun defaultsBareIpv4ToHostPrefix() {
        assertEquals(
            TunInterfaceAddress("10.70.0.2", 32),
            parseTunInterfaceAddress("10.70.0.2"),
        )
    }
}
