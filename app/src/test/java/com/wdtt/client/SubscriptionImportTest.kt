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
    fun ordinaryPersonalImportsIgnoreSuppliedRoomsIncludingLegacyFallback() {
        val foreign = "incoming-room-0001"
        val fields = """"peer":"vpn.example:56000","password":"fixture","vkSource":"personal""""
        val inputs = listOf(
            """{$fields,"hashes":["$foreign"],"personalVkHashes":"$foreign","useGlobalHashes":true}""",
            """{"profiles":[{$fields,"vkHashes":"$foreign"}]}""",
            """[{$fields,"hashes":"$foreign"}]""",
            "qwdtt://config?peer=vpn.example:56000&hashes=$foreign&vkSource=personal&pass=fixture",
        )
        for (raw in inputs) {
            val p = requireNotNull(SubscriptionImport.parsePayload(raw)).profiles.single()
            assertEquals(VKHashSource.PERSONAL, p.vkHashSource)
            assertEquals("", p.vkHashes)
            assertEquals("", p.personalVkHashes)
            assertEquals(false, p.useGlobalHashes)
            assertEquals("", p.effectiveVkHashes("unrelated-global"))
            assertEquals(true, p.needsPersonalRooms)
            assertEquals("", p.serverVK.providedHashes)
            assertNull(p.selectProvidedLinks())
        }
    }

    @Test
    fun personalRefreshKeepsOnlyExistingLocalRooms() {
        val incoming = SubscriptionImport.parsePayload(
            """{"peer":"vpn.example:56000","password":"new","subID":"same-account",
                "vkSource":"personal","hashes":["incoming-room-0001"]}"""
        )!!.profiles.single()
        for (own in listOf("", "my-local-room-0001,my-local-room-0002")) {
            val previous = incoming.copy(id = "saved-id", password = "old", personalVkHashes = own, vkHashes = own)
            val updated = subscriptionReplacements("group", listOf(previous), listOf(incoming)).single()
            assertEquals(previous.id, updated.id)
            assertEquals("new", updated.password)
            assertEquals(own, updated.personalVkHashes)
            assertEquals(own, updated.effectiveVkHashes("global"))
            assertEquals(own.isEmpty(), updated.needsPersonalRooms)
        }
    }

    @Test
    fun explicitProvidedRoomsStillWork() {
        val ready = "shared-room-0001"
        val p = SubscriptionImport.parsePayload(
            "qwdtt://config?peer=vpn.example:56000&hashes=$ready&vkSource=provided&pass=fixture"
        )!!.profiles.single()
        assertEquals(VKHashSource.PROVIDED, p.vkHashSource)
        assertEquals(ready, p.effectiveVkHashes("global"))
        assertEquals("", p.personalVkHashes)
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
    fun iosWorkspaceInvitationCanDeferRoomUntilFirstConnect() {
        val id = "11111111-2222-4333-8444-555555555555"
        val token = "A".repeat(40)
        val base = "qwdtt://config?name=Guest&peer=example.test:56000&hashes=&workers=30&port=9000&pass=fixture&vkSource=workspace"
        val url = "$base&invitationID=$id&statsToken=$token"
        val json = """{"name":"Guest","peer":"example.test:56000","hashes":[],"workers":30,"password":"fixture",
            "mode":"wg","vkSource":"workspace","invitationID":"$id","statsToken":"$token"}"""
        val vpsJson = json.dropLast(1) + ""","workspaceCallLink":null,"serverVKURL":null}"""
        for (input in listOf(url, json, vpsJson)) {
            val profile = SubscriptionImport.parsePayload(input)!!.profiles.single()
            assertEquals(VKHashSource.WORKSPACE, profile.vkHashSource)
            assertEquals("", profile.workspaceCallLink)
            assertEquals("fixture", profile.password)
            assertEquals(id, profile.invitationId)
            assertEquals(token, profile.guestStatsToken)
            assertEquals(false, profile.canEditTechnicalSettings())
            assertEquals(false, profile.useGlobalHashes)
            assertNotNull(profile.connectionValidationIssue("unused"))
            assertNull(profile.copy(workspaceCallLink = "https://calls.myteam.mail.ru/join/test").connectionValidationIssue(""))
        }
        for (bad in listOf(base, "$url&workspaceCallLink=bad", "$url&mode=raw", "$url&serverVKURL=https://example.test:8443/v1/vk",
            url.replace(id, "bad"), url.replace(token, "bad"), json.replace("\"wg\"", "\"raw\""))) {
            assertNull(SubscriptionImport.parsePayload(bad))
        }
    }

    @Test
    fun workspaceRoomSurvivesSubscriptionRefreshAndCannotMoveToAnotherRecipient() {
        val input = SubscriptionImport.parsePayload(
            "qwdtt://config?name=Guest&peer=example.test:56000&hashes=&workers=30&port=9000&pass=fixture" +
                "&vkSource=workspace&invitationID=11111111-2222-4333-8444-555555555555&statsToken=${"A".repeat(40)}"
        )!!.profiles.single()
        val before = subscriptionReplacements("group", emptyList(), listOf(input)).single()
        val created = "https://calls.myteam.mail.ru/join/synthetic_room"
        val pasted = "https://calls.myteam.mail.ru/join/replacement"
        val ready = requireNotNull(before.selectWorkspace(created))
        assertEquals(false, ready.needsWorkspaceRoom)
        assertNull(ready.connectionValidationIssue(""))
        assertNull(ready.selectWorkspace("$created?bad"))
        val changed = requireNotNull(ready.selectWorkspace("  $pasted  "))
        val refresh = subscriptionReplacements("group", listOf(changed),
            listOf(input.copy(workspaceCallLink = created))).single()
        assertEquals(before.id, refresh.id)
        assertEquals(pasted, refresh.workspaceCallLink)
        assertEquals(VKHashSource.WORKSPACE, refresh.vkHashSource)
        assertEquals(false, refresh.canEditTechnicalSettings())
        assertEquals(before.peer, refresh.peer)
        assertEquals(before.password, refresh.password)
        assertEquals(before.listenPort, refresh.listenPort)
        assertEquals(before.workersPerHash, refresh.workersPerHash)
        val other = input.copy(invitationId = "22222222-2222-4333-8444-555555555555")
        val unrelated = subscriptionReplacements("group", listOf(refresh), listOf(other)).single()
        assertEquals(true, unrelated.needsWorkspaceRoom)
        assertEquals(false, unrelated.id == refresh.id)
    }

    @Test
    fun switchingToWorkspacePreservesLegacyPersonalRoomsWithoutUsingThem() {
        val profile = SubscriptionImport.parsePayload(
            "qwdtt://config?name=Guest&peer=example.test:56000&pass=fixture&hashes=legacy-personal-room"
        )!!.profiles.single().copy(vkHashSource = VKHashSource.PERSONAL, personalVkHashes = "")
        val selected = requireNotNull(profile.selectWorkspace("https://calls.myteam.mail.ru/join/test"))
        assertEquals("legacy-personal-room", selected.personalVkHashes)
        assertEquals("", selected.effectiveVkHashes("other"))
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

    @Test fun noSecondParserForIncompleteInvitations() {
        val base = "qwdtt://config?peer=vpn.example:56000"
        val broker = "https://vpn.example:8443/v1/vk"
        for (bad in listOf(
            "$base&vkSource=personal", "$base&pass=%20&vkSource=server&serverVKURL=$broker",
            "$base&vkSource=personal#&pass=fake", "$base&pass=fixture&vkSource=server",
            "$base&pass=fixture&vkSource=catalog&hashes=testroom01",
            "$base&pass=fixture&vkSource=catalog&serverVKURL=$broker&hashes=",
            """{"peer":"vpn.example:56000","vkSource":"server","password":"fixture"}""",
            """{"peer":"vpn.example:56000","vkSource":"catalog","serverVKURL":"$broker","password":"fixture","hashes":[]}""",
            """{"peer":"vpn.example:56000","password":null}""",
            """{"peer":"vpn.example:56000","password":" "}""",
        )) {
            assertNull(SubscriptionImport.parseLocalPayload(bad))
            assertNull(SubscriptionImport.parsePayload(bad))
        }
    }

    @Test fun invalidGuestCannotReplaceGroupWithPartialSnapshot() {
        val good = """{"peer":"vpn.example:56000","password":"fixture","vkSource":"personal"}"""
        val bad = """{"peer":"vpn.example:56000","password":"fixture","vkSource":"server"}"""
        for (group in listOf("[$good,$bad]", """{"profiles":[$good,$bad]}""", """{"servers":[$good,$bad]}""")) {
            assertNull(SubscriptionImport.parseLocalPayload(group))
            assertNull(SubscriptionImport.parsePayload(group))
        }
    }

    @Test fun localImportKeepsLegacyWdttAndCompleteCatalog() {
        val legacy = "wdtt://vpn.example:56000:56001:9000:fixture:https://vk.ru/call/join/testroom01"
        assertEquals("https://vk.ru/call/join/testroom01",
            SubscriptionImport.parseLocalPayload(legacy)!!.profiles.single().vkHashes)
        assertNull(SubscriptionImport.parseLocalPayload(legacy.replace("fixture","")))
        val catalog = "qwdtt://config?peer=vpn.example:56000&pass=fixture&serverVKURL=https://vpn.example:8443/v1/vk&vkSource=catalog&hashes=testroom01"
        val p = SubscriptionImport.parseLocalPayload(catalog)!!.profiles.single()
        assertEquals("fixture", p.password)
        assertEquals(VKHashSource.CATALOG, p.vkHashSource)
    }
}
