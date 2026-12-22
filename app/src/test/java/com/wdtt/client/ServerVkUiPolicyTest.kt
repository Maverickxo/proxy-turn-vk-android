package com.wdtt.client

import com.wdtt.client.ui.serverVkPolicyAllowed
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerVkUiPolicyTest {
    private fun profile(source: VKHashSource, managedSource: String = "") = ConnectionProfile(
        id = "profile",
        name = "Phone",
        peer = "vpn.example:56000",
        vkHashes = "",
        workersPerHash = 9,
        listenPort = 9000,
        password = "secret",
        vkHashSource = source,
        serverVK = ServerVKSettings(managedSource = managedSource),
    )

    @Test
    fun serverOperationsAreBlockedWhenBrokerAssignedLocalSource() {
        assertFalse(serverVkPolicyAllowed(profile(VKHashSource.PERSONAL, "personal")))
        assertFalse(serverVkPolicyAllowed(profile(VKHashSource.WORKSPACE, "workspace")))
        assertTrue(serverVkPolicyAllowed(profile(VKHashSource.PERSONAL, "server")))
    }

    @Test
    fun serverOperationsAreAllowedOnlyForAssignedServerSource() {
        assertTrue(serverVkPolicyAllowed(profile(VKHashSource.SERVER)))
        assertTrue(serverVkPolicyAllowed(profile(VKHashSource.UNSPECIFIED, "server")))
        assertFalse(serverVkPolicyAllowed(profile(VKHashSource.UNSPECIFIED, "personal")))
    }
}
