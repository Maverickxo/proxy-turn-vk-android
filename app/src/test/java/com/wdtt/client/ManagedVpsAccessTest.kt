package com.wdtt.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedVpsAccessTest {
    private val manual = ConnectionProfile("a", "Manual", "test.example:56000", "", 9, 9000, "test")

    @Test
    fun onlyLocalOrOwnedConnectionsAreEditable() {
        val owners = ManagedVpsAccess.fromServerIds(listOf("b"))
        assertTrue(manual.canEditTechnicalSettings())
        for (issued in listOf(manual.copy(invitationId = "invited"),
            manual.copy(guestStatsToken = "synthetic"), manual.copy(managedSubId = "managed"))) {
            assertFalse(issued.canEditTechnicalSettings(owners.ownsProfile(issued.id)))
            assertTrue(issued.copy(id = "b").canEditTechnicalSettings(owners.ownsProfile("b")))
        }
    }

    @Test
    fun subscriptionsAndDetachedCopiesStayLocked() {
        assertFalse(manual.copy(isolatedSubscriptionSync = true).canEditTechnicalSettings(true))
        val copy = manual.copy(technicalSettingsLocked = true, groupId = "")
        assertFalse(copy.canEditTechnicalSettings())
        assertFalse(copy.copy(name = "Local", vkHashSource = VKHashSource.WORKSPACE).canEditTechnicalSettings())
    }

    @Test
    fun importedProfilesDoNotGrantAdminAccess() {
        val access = ManagedVpsAccess.fromServerIds(emptyList())

        assertFalse(access.hasAdminFeatures)
        assertFalse(access.ownsProfile("imported-profile"))
    }

    @Test
    fun privateSetupGrantsAccessOnlyToExplicitlyAssociatedProfile() {
        val access = ManagedVpsAccess.fromServerIds(listOf("owned-profile", "", "  "))

        assertTrue(access.hasAdminFeatures)
        assertTrue(access.ownsProfile("owned-profile"))
        assertFalse(access.ownsProfile("same-endpoint-but-imported"))
        assertFalse(access.ownsProfile(""))
    }

    @Test
    fun guestProfileCannotExposeAdminOrSharing() {
        val role = ManagedVpsAccess.fromServerIds(emptyList()).roleFor(
            profileId = "guest-profile",
            invitationId = "invitation",
            guestStatsToken = "token",
        )

        assertTrue(role == ConnectionRole.GUEST)
        assertFalse(role.showsServerAdministration)
        assertFalse(role.canShareConnection)
    }

    @Test
    fun endpointMetadataNeverTurnsRegularProfileIntoOwner() {
        val role = ManagedVpsAccess.fromServerIds(listOf("owned-profile")).roleFor(
            profileId = "imported-profile",
            invitationId = "",
            guestStatsToken = "",
        )

        assertTrue(role == ConnectionRole.USER)
        assertFalse(role.showsServerAdministration)
        assertTrue(role.canShareConnection)
    }

    @Test
    fun explicitOwnerAssociationHasPriority() {
        val role = ManagedVpsAccess.fromServerIds(listOf("owned-profile")).roleFor(
            profileId = "owned-profile",
            invitationId = "stale-invitation-metadata",
            guestStatsToken = "",
        )

        assertTrue(role == ConnectionRole.OWNER)
        assertTrue(role.showsServerAdministration)
        assertTrue(role.canShareConnection)
    }
}
