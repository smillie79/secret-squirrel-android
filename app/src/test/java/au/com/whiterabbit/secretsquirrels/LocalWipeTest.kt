package au.com.whiterabbit.secretsquirrels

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
