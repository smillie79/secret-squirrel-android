package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient
import au.com.whiterabbit.secretsquirrels.mls.ffiCreateEngine
import au.com.whiterabbit.secretsquirrels.mls.ffiMigrateLegacyState
import au.com.whiterabbit.secretsquirrels.mls.ffiOpenEngine
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom

/** Raised when sealed MLS state is missing while its Keystore key still exists. */
class MlsStateMissingException(message: String) : IllegalStateException(message)

/**
 * SQLCipher-backed persistence wrapper around [MlsFfiClient].
 *
 * 0.4.1 (Stage B) moves MLS state out of the sealed state blob and into a
 * Rust-owned SQLCipher database (`*.db`) in the app's private files directory.
 * Every mutating FFI entry point commits one SQLite transaction, so Kotlin no
 * longer exports or re-seals MLS state after operations.
 *
 * The database's random 32-byte master key is generated once and wrapped with
 * the existing Android Keystore AES-256-GCM key (AAD bound to the handle) in a
 * small `*.db.key` file; it is never written in plaintext.
 *
 * The 0.4.0 sealed blob (`ss_secure_text_internet_state.bin`) is migrated once:
 * decrypt with the legacy Keystore AAD, import every group into SQLCipher, then
 * delete the blob and the retired journal. A missing database while the
 * Keystore key still exists still fails closed rather than silently creating a
 * new identity.
 */
class MlsStateStore(
    context: Context,
    val handle: String,
    fileName: String = DEFAULT_FILE_NAME,
    keyAlias: String = MlsKeystore.DEFAULT_ALIAS,
) {
    companion object {
        const val DEFAULT_FILE_NAME = "ss_secure_text_internet_state.bin"
        private const val SETUP_MARKER_SCHEMA = "ss-secure-text-setup-v1"
        const val DB_KEY_BYTES = 32

        fun setupMarkerName(stateFileName: String): String = "$stateFileName.setup-pending"

        fun databaseFileName(stateFileName: String): String = mlsDatabaseFileName(stateFileName)

        fun keyFileName(stateFileName: String): String = mlsKeyFileName(stateFileName)
    }

    private val appContext = context.applicationContext
    private val legacyFile = File(appContext.filesDir, fileName)
    private val legacyAtomicFile = AtomicFile(legacyFile)
    private val dbFile = File(appContext.filesDir, databaseFileName(fileName))
    private val keyFile = File(appContext.filesDir, keyFileName(fileName))
    private val keyAtomicFile = AtomicFile(keyFile)
    private val setupMarker = File(appContext.filesDir, setupMarkerName(fileName))
    private val setupMarkerFile = AtomicFile(setupMarker)
    private val keystore = MlsKeystore(keyAlias)
    private val legacyAad = "ss-secure-text-state-v1:$handle".toByteArray(Charsets.UTF_8)
    private val keyAad = "ss-secure-text-state-key-v1:$handle".toByteArray(Charsets.UTF_8)

    /** True once a migrated or freshly created SQLCipher database exists. */
    fun hasDatabase(): Boolean = dbFile.isFile && dbFile.length() > 0

    /** True when a pre-0.4.1 sealed state blob still needs migration. */
    fun legacyExists(): Boolean = legacyFile.isFile && legacyFile.length() > 0

    fun exists(): Boolean = hasDatabase() || legacyExists()

    /**
     * Opens the existing SQLCipher engine, migrates the legacy sealed blob once,
     * or creates a brand-new identity. The optional [legacySealedOverride] is the
     * sealed state carried by a pending 0.4.0 journal (recovered before opening).
     */
    @Synchronized
    fun loadOrCreate(legacySealedOverride: ByteArray? = null): MlsFfiClient {
        val action = chooseMlsStateOpenAction(
            MlsStateFiles(
                hasDatabase = hasDatabase(),
                hasLegacyBlob = legacyExists(),
                hasLegacyJournalState = legacySealedOverride != null,
                hasKeyFile = keyFile.isFile && keyFile.length() > 0,
                hasSetupMarker = setupMarker.exists(),
                keystoreKeyExists = keystore.hasKey()
            )
        )
        return when (action) {
            MlsStateOpenAction.OPEN_DATABASE -> {
                val client = openExisting()
                // A crashed migration can leave the old blob behind after the
                // database already committed; the database is authoritative.
                deleteLegacyFiles()
                finishSetup()
                client
            }
            MlsStateOpenAction.MIGRATE_LEGACY -> migrateLegacy(legacySealedOverride)
            MlsStateOpenAction.DISCARD_UNFINISHED_SETUP -> {
                if (keystore.hasKey()) {
                    check(keystore.deleteKey()) { "Unfinished setup key could not be removed" }
                }
                deleteDatabaseFiles()
                deleteKeyFile()
                beginSetup()
                val client = try {
                    createNewIdentity()
                } catch (error: Exception) {
                    deleteDatabaseFiles()
                    deleteKeyFile()
                    throw error
                }
                finishSetup()
                client
            }
            MlsStateOpenAction.FAIL_MISSING_STATE -> throw MlsStateMissingException(
                "MLS state missing while its key still exists; refusing to create a new identity"
            )
            MlsStateOpenAction.CREATE_NEW -> {
                beginSetup()
                val client = try {
                    createNewIdentity()
                } catch (error: Exception) {
                    deleteDatabaseFiles()
                    deleteKeyFile()
                    throw error
                }
                finishSetup()
                client
            }
        }
    }

    private fun openExisting(): MlsFfiClient {
        if (!keyFile.isFile || keyFile.length() == 0L) {
            throw MlsStateMissingException(
                "MLS database key file missing while database exists; refusing to create a new identity"
            )
        }
        val sealedKey = readFile(keyAtomicFile, "MLS database key file")
        val key = keystore.open(sealedKey, keyAad)
        try {
            val client = ffiOpenEngine(dbFile.path, key)
            if (client.identity().handle != handle) {
                client.close()
                throw IllegalStateException("stored MLS state belongs to a different handle")
            }
            return client
        } finally {
            key.fill(0)
        }
    }

    private fun migrateLegacy(legacySealedOverride: ByteArray?): MlsFfiClient {
        beginSetup()
        val sealed = legacySealedOverride ?: readFile(legacyAtomicFile, "MLS state file")
        val plain = keystore.open(sealed, legacyAad)
        try {
            val key = loadOrCreateDatabaseKey()
            try {
                // A previous interrupted migration may have left a partial database.
                deleteDatabaseFiles()
                val client = try {
                    ffiMigrateLegacyState(dbFile.path, key, plain)
                } catch (error: Exception) {
                    deleteDatabaseFiles()
                    throw error
                }
                if (client.identity().handle != handle) {
                    client.close()
                    deleteDatabaseFiles()
                    throw IllegalStateException("stored MLS state belongs to a different handle")
                }
                deleteLegacyFiles()
                finishSetup()
                return client
            } finally {
                key.fill(0)
            }
        } finally {
            plain.fill(0)
        }
    }

    private fun createNewIdentity(): MlsFfiClient {
        deleteDatabaseFiles()
        val key = loadOrCreateDatabaseKey()
        try {
            val client = ffiCreateEngine(dbFile.path, key, handle)
            if (client.identity().handle != handle) {
                client.close()
                deleteDatabaseFiles()
                throw IllegalStateException("new MLS database identity mismatch")
            }
            return client
        } catch (error: Exception) {
            deleteDatabaseFiles()
            throw error
        } finally {
            key.fill(0)
        }
    }

    /** Returns the wrapped database key, generating and sealing one on first use. */
    private fun loadOrCreateDatabaseKey(): ByteArray {
        if (keyFile.isFile && keyFile.length() > 0) {
            val sealedKey = readFile(keyAtomicFile, "MLS database key file")
            return keystore.open(sealedKey, keyAad)
        }
        val key = ByteArray(DB_KEY_BYTES)
        SecureRandom().nextBytes(key)
        val sealedKey = keystore.seal(key, keyAad)
        val stream = keyAtomicFile.startWrite()
        try {
            stream.write(sealedKey)
            keyAtomicFile.finishWrite(stream)
            // A silently failed write here would strand the database under an
            // unknown key, so require the wrapped key to be on disk.
            check(keyFile.isFile && keyFile.length() > 0) {
                "MLS database key could not be written"
            }
        } catch (error: Exception) {
            keyAtomicFile.failWrite(stream)
            key.fill(0)
            throw error
        }
        return key
    }

    private fun readFile(atomicFile: AtomicFile, label: String): ByteArray {
        val bytes = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            ByteArray(0)
        }
        require(bytes.isNotEmpty()) { "$label is empty" }
        return bytes
    }

    private fun beginSetup() {
        val stream = setupMarkerFile.startWrite()
        try {
            stream.write((SETUP_MARKER_SCHEMA + "\n").toByteArray(Charsets.UTF_8))
            setupMarkerFile.finishWrite(stream)
        } catch (error: Exception) {
            setupMarkerFile.failWrite(stream)
            throw error
        }
        // A silently failed write here would bring the lockout back.
        check(setupMarker.exists()) { "Setup marker could not be written" }
    }

    /** Must really be gone: a leftover marker would weaken the missing-state check later. */
    private fun finishSetup() {
        if (!setupMarker.exists()) return
        setupMarkerFile.delete()
        check(!setupMarker.exists()) { "Setup marker could not be removed" }
    }

    @Synchronized
    fun deleteState() = deleteFiles()

    @Synchronized
    fun deleteFiles() {
        deleteDatabaseFiles()
        deleteKeyFile()
        deleteLegacyFiles()
        setupMarkerFile.delete()
    }

    private fun deleteDatabaseFiles() {
        listOf(
            dbFile,
            File(dbFile.path + "-journal"),
            File(dbFile.path + "-wal"),
            File(dbFile.path + "-shm"),
            File(dbFile.path + ".bak"),
            File(dbFile.path + ".new")
        ).forEach { if (it.exists()) it.delete() }
    }

    private fun deleteKeyFile() {
        keyAtomicFile.delete()
        listOf(keyFile, File(keyFile.path + ".bak"), File(keyFile.path + ".new")).forEach {
            if (it.exists()) it.delete()
        }
    }

    private fun deleteLegacyFiles() {
        legacyAtomicFile.delete()
        listOf(
            legacyFile,
            File(legacyFile.path + ".bak"),
            File(legacyFile.path + ".new")
        ).forEach { if (it.exists()) it.delete() }
    }

    /** Every file this store owns that still exists; used by the wipe verifier. */
    @Synchronized
    fun remainingFiles(): List<File> {
        val candidates = listOf(
            dbFile,
            File(dbFile.path + "-journal"),
            File(dbFile.path + "-wal"),
            File(dbFile.path + "-shm"),
            File(dbFile.path + ".bak"),
            File(dbFile.path + ".new"),
            keyFile,
            File(keyFile.path + ".bak"),
            File(keyFile.path + ".new"),
            legacyFile,
            File(legacyFile.path + ".bak"),
            File(legacyFile.path + ".new"),
            setupMarker
        )
        return candidates.filter { it.exists() }
    }

    fun hasKeystoreKey(): Boolean = keystore.hasKey()

    fun deleteKeystoreKey(): Boolean = keystore.deleteKey()
}
