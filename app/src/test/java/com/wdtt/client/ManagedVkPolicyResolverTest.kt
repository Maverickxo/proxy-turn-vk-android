package com.wdtt.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedVkPolicyResolverTest {
    @Test
    fun personalAndWorkspaceCanOverrideAdvertisedAdminSource() {
        assertTrue(ManagedVkPolicyResolver.userSelectableSource(VKHashSource.PERSONAL))
        assertTrue(ManagedVkPolicyResolver.userSelectableSource(VKHashSource.WORKSPACE))
        assertEquals(
            VKHashSource.PERSONAL,
            ManagedVkPolicyResolver.resolveRequestedSource(VKHashSource.PERSONAL, VKHashSource.SERVER),
        )
        assertEquals(
            VKHashSource.WORKSPACE,
            ManagedVkPolicyResolver.resolveRequestedSource(VKHashSource.WORKSPACE, VKHashSource.CATALOG),
        )
    }

    @Test
    fun serverAndCatalogRemainBrokerAssigned() {
        assertFalse(ManagedVkPolicyResolver.userSelectableSource(VKHashSource.SERVER))
        assertFalse(ManagedVkPolicyResolver.userSelectableSource(VKHashSource.CATALOG))
        assertEquals(
            VKHashSource.WORKSPACE,
            ManagedVkPolicyResolver.resolveRequestedSource(VKHashSource.SERVER, VKHashSource.WORKSPACE),
        )
        assertEquals(
            VKHashSource.SERVER,
            ManagedVkPolicyResolver.resolveRequestedSource(VKHashSource.SERVER, VKHashSource.SERVER),
        )
    }

    @Test
    fun unspecifiedFallsBackToAdvertisedOrStaysUnspecified() {
        assertEquals(
            VKHashSource.PERSONAL,
            ManagedVkPolicyResolver.resolveRequestedSource(VKHashSource.UNSPECIFIED, VKHashSource.PERSONAL),
        )
        assertEquals(
            VKHashSource.UNSPECIFIED,
            ManagedVkPolicyResolver.resolveRequestedSource(VKHashSource.UNSPECIFIED, VKHashSource.UNSPECIFIED),
        )
    }

    @Test
    fun localSourcesDoNotRequireManagedServerHealth() {
        assertFalse(ManagedVkPolicyResolver.requiresManagedServerStep(VKHashSource.PERSONAL))
        assertFalse(ManagedVkPolicyResolver.requiresManagedServerStep(VKHashSource.WORKSPACE))
        assertTrue(ManagedVkPolicyResolver.requiresManagedServerStep(VKHashSource.SERVER))
        assertTrue(ManagedVkPolicyResolver.requiresManagedServerStep(VKHashSource.CATALOG))
    }
}
