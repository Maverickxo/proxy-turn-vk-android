package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VkCookieHeaderTest {
    @Test
    fun profileModeMigrationKeepsOldProfilesAnonymous() {
        assertEquals(VKAuthorizationMode.ANONYMOUS, VKAuthorizationMode.fromStored(null))
        assertEquals(VKAuthorizationMode.AUTHORIZED, VKAuthorizationMode.fromStored("account"))
        assertEquals(VKAuthorizationMode.AUTOMATIC, VKAuthorizationMode.fromStored("automatic"))
    }

    @Test
    fun requiresBothCookiesAndUsesStableOrder() {
        val header = VkCookieHeader.fromCookieStrings(
            listOf("foo=x; p=second", "remixsid=first; another=y")
        )
        assertEquals("remixsid=first; p=second", header)
        assertTrue(VkCookieHeader.isComplete(header))
    }

    @Test
    fun rejectsIncompleteCookieSet() {
        assertNull(VkCookieHeader.fromCookieStrings(listOf("remixsid=only")))
        assertFalse(VkCookieHeader.isComplete("p=only"))
    }
}
