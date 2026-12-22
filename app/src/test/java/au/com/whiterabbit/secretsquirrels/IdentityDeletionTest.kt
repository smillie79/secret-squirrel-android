package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import au.com.whiterabbit.secretsquirrels.deletion.DeletionDirectoryTarget
import au.com.whiterabbit.secretsquirrels.deletion.DirectoryRemovalStatus
import au.com.whiterabbit.secretsquirrels.deletion.IdentityDeletion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityDeletionTest {
    private val fp = "ab".repeat(32)

    @Test
    fun unlockedIdentityUsesHandleAndFingerprint() {
        val target = IdentityDeletion.targetFor(
            sessionUnlocked = true,
            hasIdentity = true,
            handle = "#PinkElephant",
            fingerprint = fp.uppercase(),
            keystoreFingerprint = fp,
            keystoreHasKey = true,
        )
        assertEquals(DeletionDirectoryTarget.Remove("#pinkelephant", fp), target)
    }

    @Test
    fun coldStartLockedVaultStillAuthenticatesDirectoryRemoval() {
        // Cold start with a locked vault creates a placeholder identity with an empty
        // handle/fingerprint. Deletion must not skip the directory because the Keystore
        // identity key and public fingerprint are still available.
        val target = IdentityDeletion.targetFor(
            sessionUnlocked = false,
            hasIdentity = false,
            handle = "",
            fingerprint = "",
            keystoreFingerprint = fp,
            keystoreHasKey = true,
        )
        assertEquals(DeletionDirectoryTarget.Remove("", fp), target)
    }

    @Test
    fun automaticPinErasureWhileLockedAlsoRemovesDirectory() {
        val target = IdentityDeletion.targetFor(
            sessionUnlocked = false,
            hasIdentity = false,
            handle = "",
            fingerprint = "",
            keystoreFingerprint = fp.uppercase(),
            keystoreHasKey = true,
        )
        assertEquals(DeletionDirectoryTarget.Remove("", fp), target)
    }

    @Test
    fun neverRegisteredIdentityIsNotTreatedAsDirectoryRemoval() {
        val target = IdentityDeletion.targetFor(
            sessionUnlocked = true,
            hasIdentity = false,
            handle = "",
            fingerprint = "",
            keystoreFingerprint = null,
            keystoreHasKey = false,
        )
        assertEquals(DeletionDirectoryTarget.NeverRegistered, target)
    }

    @Test
    fun lockedVaultWithoutIdentityKeyCannotClaimConfirmedRemoval() {
        val target = IdentityDeletion.targetFor(
            sessionUnlocked = false,
            hasIdentity = false,
            handle = "",
            fingerprint = "",
            keystoreFingerprint = null,
            keystoreHasKey = false,
        )
        assertEquals(DeletionDirectoryTarget.CannotConfirm, target)
    }

    @Test
    fun statusMessagesDistinguishRemovedAbsentUnconfirmedAndUnavailable() {
        val statuses = DirectoryRemovalStatus.values().toList()
        val messages = statuses.map { IdentityDeletion.message(it) }
        assertEquals(statuses.size, messages.toSet().size)
        assertTrue(IdentityDeletion.message(DirectoryRemovalStatus.REMOVED).contains("removed"))
        assertTrue(IdentityDeletion.message(DirectoryRemovalStatus.ALREADY_ABSENT).contains("already absent"))
        assertTrue(IdentityDeletion.message(DirectoryRemovalStatus.UNCONFIRMED).contains("unconfirmed"))
        assertTrue(IdentityDeletion.message(DirectoryRemovalStatus.UNAVAILABLE).contains("unavailable"))
        assertTrue(IdentityDeletion.message(DirectoryRemovalStatus.UNCONFIRMED).contains("90 days"))
        assertTrue(IdentityDeletion.message(DirectoryRemovalStatus.UNAVAILABLE).contains("90 days"))
        assertNotEquals(
            IdentityDeletion.message(DirectoryRemovalStatus.UNCONFIRMED),
            IdentityDeletion.message(DirectoryRemovalStatus.UNAVAILABLE)
        )
    }
}
