package au.com.whiterabbit.secretsquirrels.transport.secure

/**
 * Pure decision logic for [MlsStateStore] (kept free of Android imports so it
 * can be unit-tested on the JVM). Given what exists on disk, choose how the
 * MLS identity should be opened:
 *
 *  - an existing SQLCipher database always wins (leftover legacy files are
 *    stale and get cleaned up after the database opens);
 *  - otherwise a legacy sealed blob (or a sealed state recovered from a pending
 *    0.4.0 journal) is migrated one-shot;
 *  - a half-finished first setup (setup marker present) is discarded and
 *    recreated rather than locking the user out;
 *  - missing state while the Keystore key or wrapped database key still exists
 *    fails closed instead of silently minting a new identity.
 */
internal data class MlsStateFiles(
    val hasDatabase: Boolean,
    val hasLegacyBlob: Boolean,
    val hasLegacyJournalState: Boolean,
    val hasKeyFile: Boolean,
    val hasSetupMarker: Boolean,
    val keystoreKeyExists: Boolean,
)

internal enum class MlsStateOpenAction {
    OPEN_DATABASE,
    MIGRATE_LEGACY,
    DISCARD_UNFINISHED_SETUP,
    FAIL_MISSING_STATE,
    CREATE_NEW,
}

internal fun chooseMlsStateOpenAction(files: MlsStateFiles): MlsStateOpenAction {
    if (files.hasDatabase) return MlsStateOpenAction.OPEN_DATABASE
    if (files.hasLegacyJournalState || files.hasLegacyBlob) return MlsStateOpenAction.MIGRATE_LEGACY
    if (files.hasSetupMarker) return MlsStateOpenAction.DISCARD_UNFINISHED_SETUP
    if (files.hasKeyFile || files.keystoreKeyExists) return MlsStateOpenAction.FAIL_MISSING_STATE
    return MlsStateOpenAction.CREATE_NEW
}

internal fun mlsDatabaseFileName(stateFileName: String): String =
    if (stateFileName.endsWith(".bin")) {
        stateFileName.removeSuffix(".bin") + ".db"
    } else {
        "$stateFileName.db"
    }

internal fun mlsKeyFileName(stateFileName: String): String =
    mlsDatabaseFileName(stateFileName) + ".key"
