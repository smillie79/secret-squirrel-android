package au.com.whiterabbit.secretsquirrels.transport.secure

import org.junit.Assert.assertEquals
import org.junit.Test

/** Stage B (0.4.1) migration/open decision tests; no Android dependencies. */
class MlsStatePlanTest {
    private fun files(
        database: Boolean = false,
        legacyBlob: Boolean = false,
        journalState: Boolean = false,
        keyFile: Boolean = false,
        setupMarker: Boolean = false,
        keystoreKey: Boolean = false,
    ) = MlsStateFiles(
        hasDatabase = database,
        hasLegacyBlob = legacyBlob,
        hasLegacyJournalState = journalState,
        hasKeyFile = keyFile,
        hasSetupMarker = setupMarker,
        keystoreKeyExists = keystoreKey,
    )

    @Test
    fun existingDatabaseWinsOverLeftoverLegacyBlob() {
        assertEquals(
            MlsStateOpenAction.OPEN_DATABASE,
            chooseMlsStateOpenAction(files(database = true, legacyBlob = true, keyFile = true, keystoreKey = true))
        )
    }

    @Test
    fun legacy040BlobMigratesOnce() {
        assertEquals(
            MlsStateOpenAction.MIGRATE_LEGACY,
            chooseMlsStateOpenAction(files(legacyBlob = true, keystoreKey = true))
        )
    }

    @Test
    fun pendingLegacyJournalStateMigratesWithoutBlob() {
        assertEquals(
            MlsStateOpenAction.MIGRATE_LEGACY,
            chooseMlsStateOpenAction(files(journalState = true, keystoreKey = true))
        )
    }

    @Test
    fun partialMigrationWithKeyFileAndBlobStillMigrates() {
        assertEquals(
            MlsStateOpenAction.MIGRATE_LEGACY,
            chooseMlsStateOpenAction(files(legacyBlob = true, keyFile = true, keystoreKey = true))
        )
    }

    @Test
    fun missingDatabaseWithWrappedKeyFailsClosed() {
        assertEquals(
            MlsStateOpenAction.FAIL_MISSING_STATE,
            chooseMlsStateOpenAction(files(keyFile = true, keystoreKey = true))
        )
    }

    @Test
    fun missingStateWithKeystoreKeyFailsClosed() {
        assertEquals(
            MlsStateOpenAction.FAIL_MISSING_STATE,
            chooseMlsStateOpenAction(files(keystoreKey = true))
        )
    }

    @Test
    fun unfinishedFirstSetupIsDiscarded() {
        assertEquals(
            MlsStateOpenAction.DISCARD_UNFINISHED_SETUP,
            chooseMlsStateOpenAction(files(keyFile = true, setupMarker = true, keystoreKey = true))
        )
    }

    @Test
    fun freshInstallCreatesNewIdentity() {
        assertEquals(
            MlsStateOpenAction.CREATE_NEW,
            chooseMlsStateOpenAction(files())
        )
    }

    @Test
    fun stateFileNamesDeriveFromLegacyBlobName() {
        assertEquals(
            "ss_secure_text_internet_state.db",
            mlsDatabaseFileName("ss_secure_text_internet_state.bin")
        )
        assertEquals(
            "ss_secure_text_internet_state.db.key",
            mlsKeyFileName("ss_secure_text_internet_state.bin")
        )
        assertEquals("custom.db", mlsDatabaseFileName("custom"))
        assertEquals("custom.db.key", mlsKeyFileName("custom"))
    }
}
