package com.wdtt.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SubscriptionAdditionTest {
    private val feed = ProfileSubscription("feed", "Daily", "https://example.invalid/path?key=a", groupId = "g")
    private val remote = ConnectionProfile(
        "incoming", "Amsterdam", "vpn.example.org:56000", "", 30, 9000, "fixture",
        managedSubId = "same-user", vkHashSource = VKHashSource.PERSONAL,
    )

    @Test fun repeatUsesStoredFeedAndKeepsLocalChoices() = runBlocking {
        val old = subscriptionReplacements(feed.groupId, emptyList(), listOf(remote)).single().copy(
            vkHashSource = VKHashSource.WORKSPACE, personalVkHashes = "room",
            workspaceCallLink = "https://calls.myteam.mail.ru/join/test",
        )
        val result = SubscriptionAdder.submit("  " + feed.url + "  ", null, { listOf(feed) },
            create = { error("duplicate") }, refresh = { saved ->
                assertSame(feed, saved)
                val updated = subscriptionReplacements(saved.groupId, listOf(old), listOf(remote.copy(name = "New"))).single()
                assertEquals("New", updated.name)
                assertEquals(old.id, updated.id)
                assertEquals(old.vkHashSource, updated.vkHashSource)
                assertEquals(old.personalVkHashes, updated.personalVkHashes)
                assertEquals(old.workspaceCallLink, updated.workspaceCallLink)
                saved.copy(name = "Renamed feed")
            })
        assertTrue(result.updated)
        assertEquals(feed.id, result.subscription.id)
        assertEquals(feed.groupId, result.subscription.groupId)
    }

    @Test fun sameNameDifferentUrlStaysSeparate() = runBlocking {
        val url = feed.url.replace("key=a", "key=A")
        val result = SubscriptionAdder.submit(url, null, { listOf(feed) }, create = {
            feed.copy(id = "new", url = it, groupId = "other")
        }, refresh = { error("wrong feed") })
        assertFalse(result.updated)
        assertEquals(url, result.subscription.url)
    }

    @Test fun failedRefreshCannotFallBackToCreationAndAllowsRetry() = runBlocking {
        var created = false
        suspend fun submit(fail: Boolean) = SubscriptionAdder.submit(feed.url, null, { listOf(feed) },
            create = { created = true; feed }, refresh = {
                if (fail) throw IOException("offline")
                it
            })
        assertTrue(runCatching { submit(true) }.exceptionOrNull() is IOException)
        assertTrue(submit(false).updated)
        assertFalse(created)
    }

    @Test fun doubleTapCannotStartSecondCreation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var attempts = 0
        suspend fun submit() = SubscriptionAdder.submit(feed.url, null, { emptyList() }, create = {
            attempts++
            started.complete(Unit)
            finish.await()
            feed
        }, refresh = { error("unexpected refresh") })
        val first = async { submit() }
        try {
            withTimeout(5_000) {
                started.await()
                val error = runCatching { submit() }.exceptionOrNull()
                assertEquals("Эта подписка уже загружается", error?.message)
            }
        } finally {
            finish.complete(Unit)
        }
        assertFalse(first.await().updated)
        assertEquals(1, attempts)
    }

    @Test fun oldDuplicatesAndStaleMoveConfirmationCannotSelectAnAccountOrRecreateAFeed() = runBlocking {
        val other = feed.copy(id = "other", groupId = "g2")
        val move = SubscriptionAddressChange(feed.groupId, setOf(SubscriptionMove("p", "one", "two")))
        var writes = 0
        suspend fun attempt(saved: List<ProfileSubscription>, approval: SubscriptionAddressChange?) =
            runCatching { SubscriptionAdder.submit(feed.url, approval, { saved },
                create = { writes++; feed }, refresh = { writes++; it }) }.exceptionOrNull()
        assertTrue(attempt(listOf(feed, other), null) is IllegalStateException)
        assertTrue(attempt(emptyList(), move) is IllegalStateException)
        assertTrue(attempt(listOf(other), move) is IllegalStateException)
        assertEquals(0, writes)
    }
}
