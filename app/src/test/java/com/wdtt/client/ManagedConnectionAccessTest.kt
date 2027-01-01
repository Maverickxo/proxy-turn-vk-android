package com.wdtt.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagedConnectionAccessTest {
    private val hash = "synthetic-room-0001"
    private val profile = ConnectionProfile("a", "fixture", "vpn.example:56000", hash, 9, 9000, "fixture",
        vkHashSource = VKHashSource.SERVER,
        serverVK = ServerVKSettings(hashes = hash, catalogHashes = hash))

    @Test fun onlyTransientFailuresUseVerifiedData() = runBlocking {
        for (source in listOf(VKHashSource.SERVER, VKHashSource.CATALOG)) {
            val p = profile.copy(vkHashSource = source)
            for (error in listOf(
                ServerVKFailure("access_disabled", httpStatus = 503),
                ServerVKFailure("unavailable", httpStatus = 403),
                ServerVKFailure("sync_conflict"), ServerVKFailure("sync_upgrade_required"),
                ServerVKFailure("invalid_reply"), ServerVKFailure("unknown", httpStatus = 500),
                ProfileSyncFailure(ProfileSyncFailureReason.STORAGE), CancellationException(),
            )) {
                var attempts = 0
                val thrown = runCatching {
                    ProfileSyncCoordinator.prepareManagedConnection(p) { attempts++; throw error }
                }.exceptionOrNull()
                assertSame(error, thrown)
                assertEquals(1, attempts)
            }
            val outage = ServerVKFailure("server_timeout")
            assertSame(p, ProfileSyncCoordinator.prepareManagedConnection(p) { throw outage })
            val denied = ManagedVkPolicyResolver.withDenial(p, ServerVKFailure("access_disabled"))
            assertEquals(p, denied.copy(serverVK = p.serverVK))
            assertSame(outage, runCatching {
                ProfileSyncCoordinator.prepareManagedConnection(denied) { throw outage }
            }.exceptionOrNull())
            assertSame(p, ProfileSyncCoordinator.prepareManagedConnection(denied) { p })
            val empty = p.copy(vkHashes = "", serverVK = ServerVKSettings())
            assertSame(outage, runCatching {
                ProfileSyncCoordinator.prepareManagedConnection(empty) { throw outage }
            }.exceptionOrNull())
        }
    }

    @Test fun localSourcesSkipManagedSync() = runBlocking {
        for (source in listOf(VKHashSource.WORKSPACE, VKHashSource.PERSONAL, VKHashSource.PROVIDED)) {
            val p = profile.copy(vkHashSource = source)
            assertSame(p, ProfileSyncCoordinator.prepareManagedConnection(p) { error("unexpected sync") })
        }
    }
}
