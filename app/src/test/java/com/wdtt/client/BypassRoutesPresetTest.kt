package com.wdtt.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BypassRoutesPresetTest {
    @Test fun russianPresetIsAbsentWhenDisabled() {
        val rules = BypassRoutes.effectiveRules("example.org", russianSitesDirect = false)

        assertTrue("example.org" in rules)
        assertFalse("yandex.ru" in rules)
        assertFalse("vk.com" in rules)
    }

    @Test fun russianPresetAddsIosSeedHostsAndServices() {
        val rules = BypassRoutes.effectiveRules("example.org", russianSitesDirect = true)

        assertTrue("example.org" in rules)
        assertTrue("yandex.ru" in rules)
        assertTrue("vk.com" in rules)
        assertTrue("wildberries.ru" in rules)
        assertTrue("lezhitli.ru" in rules)
        assertTrue("reg.ru" in rules)
        assertFalse("ru" in rules)
        assertFalse("xn--p1ai" in rules)
    }
}
