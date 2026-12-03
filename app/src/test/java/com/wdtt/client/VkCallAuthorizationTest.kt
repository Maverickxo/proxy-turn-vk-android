package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VkCallAuthorizationTest {
    @Test fun extractsTokenAndLifetimeFromFragment() {
        val result = VkCallHashGenerator.extractOAuthToken(
            "https://oauth.vk.ru/blank.html#access_token=secret-token&expires_in=3600&user_id=1",
        )
        assertEquals("secret-token", result?.token)
        assertEquals("3600", result?.expiresIn)
    }

    @Test fun tokenLifetimeIsCappedAndUnknownLifetimeIsNotReusable() {
        assertEquals(3_600_000L, VkSessionStore.callTokenLifetimeMillis("3600"))
        assertEquals(86_400_000L, VkSessionStore.callTokenLifetimeMillis("0"))
        assertEquals(86_400_000L, VkSessionStore.callTokenLifetimeMillis("999999"))
        assertNull(VkSessionStore.callTokenLifetimeMillis(null))
        assertNull(VkSessionStore.callTokenLifetimeMillis("15"))
    }
}
