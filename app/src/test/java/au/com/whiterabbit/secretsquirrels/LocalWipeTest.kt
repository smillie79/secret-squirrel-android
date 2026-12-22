package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import au.com.whiterabbit.secretsquirrels.deletion.CleanupBlockState
import au.com.whiterabbit.secretsquirrels.deletion.CleanupPendingRecord
import au.com.whiterabbit.secretsquirrels.deletion.DirectoryRemovalStatus
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionMessages
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionOutcome
import au.com.whiterabbit.secretsquirrels.deletion.LocalWipeResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWipeTest {
    private fun completeWipe() = LocalWipeResult(
        vaultFilesRemoved = true,
        mediaRemoved = true,
        unreadableVaultRemoved = true,
        unreadableMediaRemoved = true,
        pinAttemptsRemoved = true,
        lockPrefsRemoved = true,
        tempRemoved = true,
        identityKeyAbsent = true,
        vaultKeyAbsent = true,
        pendingMarkerCleared = true,
    )

    @Test
    fun successRequiresEveryDeletionCheck() {
        assertTrue(completeWipe().success)
        assertTrue(completeWipe().failedItems.isEmpty())

        val missingIdentityKey = completeWipe().copy(identityKeyAbsent = false)
        assertFalse(missingIdentityKey.success)
        assertTrue(missingIdentityKey.failedItems.contains("identity Keystore key"))

        val missingVaultKey = completeWipe().copy(vaultKeyAbsent = false)
        assertFalse(missingVaultKey.success)
        assertTrue(missingVaultKey.failedItems.contains("vault Keystore key"))

        val mediaLeft = completeWipe().copy(mediaRemoved = false)
        assertFalse(mediaLeft.success)
        assertTrue(mediaLeft.failedItems.contains("media files"))

        val markerLeft = completeWipe().copy(pendingMarkerCleared = false)
        assertFalse(markerLeft.success)
        assertTrue(markerLeft.failedItems.contains("cleanup marker"))
    }

    @Test
    fun successfulDeletionMessageIsVerifiedAndIncludesDirectoryOutcome() {
        val outcome = LocalDeletionOutcome(
            directoryStatus = DirectoryRemovalStatus.UNAVAILABLE,
            wipe = completeWipe(),
            cleanupPendingSaved = false,
        )
        val message = LocalDeletionMessages.complete(outcome)
        assertTrue(message.contains("deleted and verified"))
        assertTrue(message.contains("absent"))
        assertTrue(message.contains("directory service was unavailable"))
        assertTrue(message.contains("90 days"))
        assertFalse(message.contains("incomplete"))
    }

    @Test
    fun failedDeletionMessageListsRemainingItemsAndRetryState() {
        val failed = completeWipe().copy(mediaRemoved = false, identityKeyAbsent = false)
        val saved = LocalDeletionMessages.complete(
            LocalDeletionOutcome(DirectoryRemovalStatus.REMOVED, failed, cleanupPendingSaved = true)
        )
        assertTrue(saved.contains("Local deletion is incomplete"))
        assertTrue(saved.contains("media files"))
        assertTrue(saved.contains("identity Keystore key"))
        assertTrue(saved.contains("Cleanup retry is saved"))
        assertTrue(saved.contains("Directory removal confirmed"))

        val notSaved = LocalDeletionMessages.complete(
            LocalDeletionOutcome(DirectoryRemovalStatus.REMOVED, failed, cleanupPendingSaved = false)
        )
        assertTrue(notSaved.contains("could not be saved"))
    }

    @Test
    fun recoveredCleanupMessageReportsCompletionOrIncompleteRetry() {
        val success = LocalDeletionMessages.recovered(
            LocalDeletionOutcome(DirectoryRemovalStatus.ALREADY_ABSENT, completeWipe(), cleanupPendingSaved = false)
        )
        assertTrue(success.contains("Previous deletion completed"))
        assertTrue(success.contains("already absent"))

        val failed = LocalDeletionMessages.recovered(
            LocalDeletionOutcome(
                DirectoryRemovalStatus.UNCONFIRMED,
                completeWipe().copy(vaultKeyAbsent = false),
                cleanupPendingSaved = true,
            )
        )
        assertTrue(failed.contains("still incomplete"))
        assertTrue(failed.contains("vault Keystore key"))
        assertTrue(failed.contains("remains saved"))
        assertTrue(failed.contains("unconfirmed"))
    }

    @Test
    fun blockedCleanupMessageExplainsMarkerAndOnboardingState() {
        val markerFailure = LocalDeletionMessages.blocked(
            CleanupBlockState(
                directoryStatus = DirectoryRemovalStatus.UNCONFIRMED,
                wipe = null,
                markerSaved = false,
            )
        )
        assertTrue(markerFailure.contains("did not start"))
        assertTrue(markerFailure.contains("left untouched"))
        assertTrue(markerFailure.contains("cleanup marker could not be saved"))
        assertTrue(markerFailure.contains("New identity creation is blocked"))

        val failedSaved = LocalDeletionMessages.blocked(
            CleanupBlockState(
                directoryStatus = DirectoryRemovalStatus.REMOVED,
                wipe = completeWipe().copy(mediaRemoved = false),
                markerSaved = true,
            )
        )
        assertTrue(failedSaved.contains("Local deletion is incomplete"))
        assertTrue(failedSaved.contains("media files"))
        assertTrue(failedSaved.contains("Cleanup retry is saved"))
        assertTrue(failedSaved.contains("New identity creation is blocked"))

        val failedUnsaved = LocalDeletionMessages.blocked(
            CleanupBlockState(
                directoryStatus = DirectoryRemovalStatus.UNAVAILABLE,
                wipe = completeWipe().copy(vaultFilesRemoved = false),
                markerSaved = false,
            )
        )
        assertTrue(failedUnsaved.contains("could not be saved"))
        assertTrue(failedUnsaved.contains("New identity creation is blocked"))
        assertTrue(failedUnsaved.contains("directory service was unavailable"))
    }

    @Test
    fun cleanupPendingRecordRoundTripsAndDefaultsSafely() {
        val record = CleanupPendingRecord(DirectoryRemovalStatus.REMOVED.name, 123456L)
        val parsed = CleanupPendingRecord.fromJson(JSONObject(record.toJson().toString()))
        assertEquals(record, parsed)

        val defaults = CleanupPendingRecord.fromJson(JSONObject())
        assertEquals(DirectoryRemovalStatus.UNCONFIRMED.name, defaults.directoryStatus)
        assertEquals(0L, defaults.startedAt)
        assertEquals(
            DirectoryRemovalStatus.UNCONFIRMED,
            LocalDeletionMessages.parseDirectoryStatus("not-a-status"),
        )
        assertEquals(
            DirectoryRemovalStatus.ALREADY_ABSENT,
            LocalDeletionMessages.parseDirectoryStatus("ALREADY_ABSENT"),
        )
    }
}
