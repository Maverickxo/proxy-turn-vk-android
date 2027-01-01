package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionImportTest {
    @Test
    fun parsesShadowLinkSchemaWithHashArrayAndManagedPorts() {
        val parsed = SubscriptionImport.parsePayload(
            """{
                "schema":2,
                "configRevision":42,
                "subscriptionName":"Shadow Link",
                "profiles":[{
                    "name":"Personal",
                    "peer":"203.0.113.8:57000",
                    "password":"subscriber-only",
                    "hashes":["hashAAAA","hashBBBB","hashCCCC","hashDDDD"],
                    "workers":30,
                    "port":9000,
                    "wgPort":57001,
                    "rawPort":57003
                }]
            }""".trimIndent()
        )

        assertNotNull(parsed)
        assertEquals(2, parsed!!.version)
        assertEquals("Shadow Link", parsed.subscriptionName)
        assertEquals("hashAAAA,hashBBBB,hashCCCC,hashDDDD", parsed.profiles.single().vkHashes)
        assertEquals(57001, parsed.profiles.single().serverWgPort)
        assertEquals(57003, parsed.profiles.single().serverRawPort)
    }

    @Test
    fun addsQwdttFormatWithoutDroppingQueryOrFragment() {
        assertEquals(
            "https://vpn.example/sub/abc?token=1&format=qwdtt#profile",
            SubscriptionImport.qwdttFormatUrl("https://vpn.example/sub/abc?token=1#profile")
        )
        assertEquals(
            "https://vpn.example/sub/abc?format=qwdtt",
            SubscriptionImport.qwdttFormatUrl("https://vpn.example/sub/abc?format=qwdtt")
        )
    }

    @Test
    fun keepsUnescapedAmpersandsInTrailingQwdttPassword() {
        val link = "qwdtt://config?name=Phone&peer=vpn.example:56000&pass=first&middle&last"

        assertEquals(
            "first&middle&last",
            SubscriptionImport.trailingRawQueryValue(link, "pass")
        )
    }

    @Test
    fun stopsIosInvitationPasswordBeforeInvitationMetadata() {
        val link = "qwdtt://config?name=Phone&peer=vpn.example:56000" +
            "&pass=correct%2Bpassword&invitationID=11111111-2222-4333-8444-555555555555" +
            "&statsToken=abcdefghijklmnopqrstuvwxyz012345"

        assertEquals("correct+password", SubscriptionImport.qwdttPassword(link))
    }

    @Test
    fun importsIosInvitationMetadataForSelfServiceStats() {
        val link = "qwdtt://config?name=Guest&peer=vpn.example:56000&hashes=hashAAAA" +
            "&workers=9&port=9000&pass=secret&invitationID=11111111-2222-4333-8444-555555555555" +
            "&statsToken=abcdefghijklmnopqrstuvwxyz012345"

        val profile = SubscriptionImport.parsePayload(link)!!.profiles.single()
        assertEquals("11111111-2222-4333-8444-555555555555", profile.invitationId)
        assertEquals("abcdefghijklmnopqrstuvwxyz012345", profile.guestStatsToken)
        assertEquals("secret", profile.password)
    }

    @Test
    fun importsPersonalVkSourceWithoutFallingBackToGlobalHashes() {
        val link = "qwdtt://config?name=Guest&peer=vpn.example:56000&hashes=" +
            "&workers=30&pass=secret&vkSource=personal" +
            "&invitationID=11111111-2222-4333-8444-555555555555"

        val profile = SubscriptionImport.parsePayload(link)!!.profiles.single()

        assertEquals(VKHashSource.PERSONAL, profile.vkHashSource)
        assertEquals(false, profile.useGlobalHashes)
        assertEquals("", profile.vkHashes)
    }

    @Test
    fun importsWorkspaceSourceAndCallLinkWithoutInventingHashes() {
        val profile = SubscriptionImport.parsePayload(
                "qwdtt://config?name=Workspace&peer=vpn.example:56000&hashes=" +
                "&workers=30&pass=secret&vkSource=workspace&workspaceCallLink=" +
                "https%3A%2F%2Fcalls.myteam.mail.ru%2Fjoin%2Fworkspace-room"
        )!!.profiles.single()
        assertEquals(VKHashSource.WORKSPACE, profile.vkHashSource)
        assertEquals("https://calls.myteam.mail.ru/join/workspace-room", profile.workspaceCallLink)
        assertEquals(false, profile.useGlobalHashes)
        assertNull(profile.connectionValidationIssue(""))
        assertEquals("", profile.vkHashes)
    }

    @Test
    fun rejectsWorkspacePayloadWithLegacyVkCallHost() {
        assertNull(SubscriptionImport.parsePayload(
            "qwdtt://config?name=Workspace&peer=vpn.example:56000&pass=secret" +
                "&vkSource=workspace&workspaceCallLink=https%3A%2F%2Fvk.com%2Fcall%2Fjoin%2Froom"
        ))
    }

    @Test
    fun rejectsWorkspacePayloadThatMixesRoomHashes() {
        assertNull(SubscriptionImport.parsePayload(
            "qwdtt://config?name=Workspace&peer=vpn.example:56000&pass=secret&hashes=hashAAAA" +
                "&vkSource=workspace&workspaceCallLink=https%3A%2F%2Fcalls.myteam.mail.ru%2Fjoin%2Froom"
        ))
    }

    @Test
    fun rejectsMixedValidAndMalformedProfilesInsteadOfPublishingPartialSet() {
        val parsed = SubscriptionImport.parsePayload("""{
            "subscriptionName":"broken",
            "profiles":[
              {"name":"ok","peer":"vpn.example:56000","password":"secret"},
              {"name":"missing-peer","password":"secret"}
            ]
        }""")
        assertNull(parsed)
    }

    @Test
    fun rejectsSemanticallyIncompleteProfile() {
        assertNull(SubscriptionImport.parsePayload("""{
            "profiles":[{"name":"bad","peer":"vpn.example:56000","password":"","workers":0}]
        }"""))
    }
}
