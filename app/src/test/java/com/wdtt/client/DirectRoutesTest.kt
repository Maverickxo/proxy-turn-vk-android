package com.wdtt.client

import org.junit.Assert.*
import org.junit.Test

class DirectRoutesTest {
    private fun cidr(raw: String) = requireNotNull(RussianBypassRouteStore.parseCanonicalCidr(raw))
    private fun plan() = BypassRoutes.Plan(
        manual = listOf(cidr("203.0.113.0/24"), cidr("8.8.8.8/32")),
        seeds = listOf(cidr("77.88.55.1/32")),
        snapshot = List(1641) { cidr("45.${it / 256}.${it % 256}.0/25") } + cidr("8.8.8.0/24"),
        protected = listOf(cidr("8.8.8.8/32")),
        suffixes = listOf("domain:ru"),
    )

    @Test fun nativeExclusionsPreserveTheEntireSnapshotAndProtectDns() {
        val routes = plan().build(true)
        assertFalse(routes.truncated)
        assertEquals(1643, routes.excludeCount)
        assertTrue(cidr("45.6.104.0/25") in routes.direct)
        assertFalse(routes.direct.any { it.contains(cidr("8.8.8.8/32")) })
        assertFalse(routes.direct.any { it.contains(cidr("1.1.1.1/32")) })
    }

    @Test fun legacyPrioritizesUsersAndKnownHostsBeforeSnapshot() {
        val result = plan().build(false)
        assertTrue(result.truncated)
        val included = result.allowedIps.split(", ").map(::cidr)
        assertTrue(included.size <= 2000)
        for (ip in listOf("203.0.113.12/32","77.88.55.1/32"))
            assertFalse(included.any { it.contains(cidr(ip)) })
        for (ip in listOf("1.1.1.1/32","8.8.8.8/32"))
            assertTrue(included.any { it.contains(cidr(ip)) })
    }

    @Test fun manualRulesSurviveRuToggleAndCidrRoundtrip() {
        val raw = "203.0.113.0/24\n*.Example.org\nhttps://www.example.net/x"
        assertEquals(listOf("203.0.113.0/24","*.example.org","www.example.net"), BypassRoutes.parseRules(raw))
        assertEquals(listOf("example.org"), BypassRoutes.suffixes(raw, false))
        val rules = BypassRoutes.suffixes(raw, true)
        assertTrue(rules.containsAll(listOf("domain:ru","domain:xn--p1ai","domain:su","domain:vk.com","example.org")))
        assertFalse("domain:example.org" in rules)
        assertTrue(BypassRoutes.suffixes("", false).isEmpty())
    }

    @Test fun standaloneWildcardSurvivesWithNoStaticRules() {
        val (rules, suffixes) = BypassRoutes.domainPlan("*.example.org", false, null, dynamic = true)
        assertTrue(rules.isEmpty())
        assertEquals(listOf("example.org"), suffixes)
        val legacy = BypassRoutes.domainPlan("*.example.org", false, null, dynamic = false)
        assertEquals(listOf("*.example.org"), legacy.first)
        assertTrue(legacy.second.isEmpty())
    }

    @Test fun duplicatesAndSiblingsNeverBroadenExclusions() {
        val plan = plan().copy(manual = listOf(cidr("203.0.113.0/25")), seeds = listOf(cidr("203.0.113.128/25")),
            snapshot = listOf(cidr("203.0.113.42/32"),cidr("203.0.113.128/25")))
        assertEquals(listOf(cidr("203.0.113.0/24")),plan.build(true).direct)
        val all = plan.copy(manual = listOf(cidr("0.0.0.0/1"),cidr("128.0.0.0/1")), protected = emptyList())
        assertTrue(all.build(true).direct.isEmpty())
        assertEquals("0.0.0.0/0",all.build(false).allowedIps)
    }
}

class RussianDomainPresetTest {
    private val raw = """{"schema":1,"version":2,"domains":["ru","VK.COM","su","xn--p1ai","example.org"],"seed_hosts":["ya.ru"]}"""

    @Test fun compatiblePresetKeepsManualSuffixAndRequiresOptIn() {
        val preset = requireNotNull(RussianBypassRouteStore.decodePreset(raw))
        assertEquals(2L,preset.version)
        assertTrue("domain:vk.com" in BypassRoutes.suffixes("",true,preset))
        assertTrue("domain:example.org" in BypassRoutes.suffixes("",true,preset))
        assertEquals(listOf("site.org"),BypassRoutes.suffixes("*.site.org",false,preset))
        assertTrue("ya.ru" in BypassRoutes.effectiveRules("",true,preset))
        assertTrue(BypassRoutes.effectiveRules("",false,preset).isEmpty())
    }

    @Test fun invalidPresetsAreRejectedAsAWhole() {
        for (invalid in listOf("com","0.0.0.0","*.example.org","a..ru","foo/24","https://site.org","-foo.ru")) {
            assertNull(RussianBypassRouteStore.decodePreset(raw.replace("example.org",invalid)))
        }
        assertNull(RussianBypassRouteStore.decodePreset(raw.replace("ya.ru","ru")))
        assertNull(RussianBypassRouteStore.decodePreset(raw.replace("schema\":1","schema\":2")))
        assertNull(RussianBypassRouteStore.decodePreset(raw.replace("version\":2","version\":-1")))
        assertNull(RussianBypassRouteStore.decodePreset(raw + " ".repeat(32768)))
    }
}
