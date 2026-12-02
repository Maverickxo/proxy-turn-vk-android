package com.wdtt.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HashCheckAuthTest {
    @Test
    fun strictVkAuthRequiredClassification() {
        assertTrue(isVkAuthRequiredHashCheck(
            "VK authorization required (error_code=960): Call requires auth: anonymous calls are disabled"
        ))
        assertTrue(isVkAuthRequiredHashCheck(
            "error_code=9005: Call requires auth"
        ))
        assertFalse(isVkAuthRequiredHashCheck("error_code=9005: Call not found"))
        assertFalse(isVkAuthRequiredHashCheck("error_code=951: Call requires auth"))
    }
}
