package com.wdtt.client

import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubscriptionFailureTest {
    private val request = ProfileSubscription("a", "Test", "https://example.invalid/sub/test", groupId = "g", lastSyncAt = 123L)
    private val url = stringPreferencesKey("sub_url_a")
    private val group = stringPreferencesKey("sub_group_id_a")
    private val lastSuccess = longPreferencesKey("sub_last_sync_a")
    private val error = stringPreferencesKey("sub_last_error_a")
    private fun snapshot() = mutablePreferencesOf(
        url to request.url, group to "g", lastSuccess to 123L, error to "",
        stringPreferencesKey("profile_workspace_call_link_p") to "local",
        stringPreferencesKey("profile_personal_vk_hashes_p") to "rooms",
        stringPreferencesKey("sub_name_a") to "Edited",
        stringPreferencesKey("sub_last_error_b") to "unrelated",
    )

    @Test fun failedRefreshUpdatesOnlyErrorAndPreservesLastSuccess() {
        val prefs = snapshot()
        val before = prefs.asMap().toMap()
        ProfilesStore.recordSubscriptionFailure(prefs, request, SubscriptionImport.UNAVAILABLE)
        assertEquals(SubscriptionImport.UNAVAILABLE, prefs[error])
        assertEquals(before - error, prefs.asMap() - error)
        ProfilesStore.recordSubscriptionFailure(prefs, request, LEGACY_PASSWORD_CHANGE)
        assertEquals(LEGACY_PASSWORD_CHANGE, prefs[error])
        assertEquals(before - error, prefs.asMap() - error)
    }

    @Test fun lateFailuresCannotResurrectDeletedOrMaskReplacementOrNewSuccess() {
        for (prefs in listOf(mutablePreferencesOf(), snapshot().apply { this[url] = "changed" },
                snapshot().apply { this[group] = "replaced" }, snapshot().apply { this[lastSuccess] = 456L })) {
            val before = prefs.asMap().toMap()
            ProfilesStore.recordSubscriptionFailure(prefs, request, SubscriptionImport.UNAVAILABLE)
            assertEquals(before, prefs.asMap())
        }
    }

    @Test fun realHttpFailuresStayNeutralAndLegacyFallbackStillWorks() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val valid = """{"profiles":[{"name":"Test","peer":"203.0.113.1:56000","password":"fixture","hashes":["room1234"]}]}"""
        server.createContext("/") { exchange ->
            val route = exchange.requestURI.path.removePrefix("/")
            val code = route.toIntOrNull() ?: if (exchange.requestURI.query == null) 200 else 404
            val data = (if (code == 200) valid else "access_disabled").toByteArray()
            exchange.sendResponseHeaders(code, data.size.toLong())
            exchange.responseBody.use { it.write(data) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            for (status in listOf(403, 404, 500)) {
                val failure = SubscriptionImport.fetch("$base/$status?key=private").exceptionOrNull()
                assertEquals("Не удалось обновить подписку. Повторите попытку позже или обратитесь к администратору.", failure?.message)
            }
            assertEquals(1, SubscriptionImport.fetch("$base/legacy").getOrThrow().profiles.size)
        } finally {
            server.stop(0)
        }
    }
}
