package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient
import au.com.whiterabbit.secretsquirrels.mls.ffiImportClientState
import java.io.File
import java.io.FileNotFoundException

/** Raised when sealed MLS state is missing while its Keystore key still exists. */
class MlsDevStateMissingException(message: String) : IllegalStateException(message)

/**
 * Development-only encrypted persistence wrapper around [MlsFfiClient].
 *
 * OpenMLS state export is plaintext by design in the spike crate, so it is never
 * written to disk here: [MlsDevStore] seals it with Android Keystore AES-256-GCM
 * (AAD bound to the handle) and stores only the sealed blob in the app's private
 * files directory.
 *
 * This class is compiled into the app only when Gradle is invoked with
 * `-PssMlsSpike=true`; default/production builds do not include it.
 */
class MlsDevStore(
    context: Context,
    val handle: String,
    fileName: String = DEFAULT_FILE_NAME,
    keyAlias: String = MlsDevKeystore.DEFAULT_ALIAS,
    private val faults: MlsDevFaults? = null
) {
    companion object {
        const val DEFAULT_FILE_NAME = "ss_mls_dev_state.bin"
        private const val SETUP_MARKER_SCHEMA = "ss-mls-dev-setup-v1"

        fun setupMarkerName(stateFileName: String): String = "$stateFileName.setup-pending"
    }

    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val setupMarker = File(appContext.filesDir, setupMarkerName(fileName))
    private val setupMarkerFile = AtomicFile(setupMarker)
    private val keystore = MlsDevKeystore(keyAlias)
    private val aad = "ss-mls-dev-v1:$handle".toByteArray(Charsets.UTF_8)

    fun exists(): Boolean = file.isFile && file.length() > 0

    /**
     * Loads and decrypts persisted state. A brand-new identity is created only
     * when neither state nor Keystore key exists; if the state file disappears
     * while its key remains, fail closed instead of silently creating a new
     * identity under the old key.
     *
     * The one exception is a first setup that never finished. A marker is written
     * before the key is created and removed once the state is on disk, so a key with
     * a marker but no state never belonged to a usable identity: discard it and start
     * again rather than locking the user out.
     */
    @Synchronized
    fun loadOrCreate(): MlsFfiClient {
        if (!exists()) {
            if (keystore.hasKey()) {
                if (!setupMarker.exists()) {
                    throw MlsDevStateMissingException(
                        "MLS state file missing while Keystore key exists; refusing to create a new identity"
                    )
                }
                check(keystore.deleteKey()) { "Unfinished setup key could not be removed" }
            }
            beginSetup()
            val client = MlsFfiClient(handle)
            try {
                save(client)
                finishSetup()
                return client
            } catch (error: Exception) {
                client.close()
                throw error
            }
        }
        val sealed = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            ByteArray(0)
        }
        require(sealed.isNotEmpty()) { "MLS state file is empty" }
        val plain = keystore.open(sealed, aad)
        try {
            val client = ffiImportClientState(plain)
            if (client.identity().handle != handle) {
                client.close()
                throw IllegalStateException("stored MLS state belongs to a different handle")
            }
            // Setup finished but stopped before its marker was removed.
            try {
                finishSetup()
            } catch (error: Exception) {
                client.close()
                throw error
            }
            return client
        } finally {
            plain.fill(0)
        }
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

    /** Exports the current client state sealed with this store's Keystore AAD. */
    @Synchronized
    fun exportSealed(client: MlsFfiClient): ByteArray {
        require(client.identity().handle == handle) { "client handle mismatch" }
        val plain = client.exportState()
        return try {
            keystore.seal(plain, aad)
        } finally {
            plain.fill(0)
        }
    }

    /** Atomically replaces the state file with an already-sealed state blob. */
    @Synchronized
    fun saveSealed(sealed: ByteArray) {
        require(sealed.isNotEmpty()) { "MLS state blob is empty" }
        val stream = atomicFile.startWrite()
        try {
            stream.write(sealed)
            faults?.hitStorage(MlsDevStoragePoint.COMMIT_STATE_WRITE)
            atomicFile.finishWrite(stream)
        } catch (error: Exception) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    /** Encrypts the current client state and atomically replaces the state file. */
    @Synchronized
    fun save(client: MlsFfiClient) {
        saveSealed(exportSealed(client))
    }

    @Synchronized
    fun deleteState() = deleteFiles()

    @Synchronized
    fun deleteFiles() {
        atomicFile.delete()
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).forEach {
            if (it.exists()) it.delete()
        }
        setupMarkerFile.delete()
    }

    fun hasKeystoreKey(): Boolean = keystore.hasKey()

    fun deleteKeystoreKey(): Boolean = keystore.deleteKey()
}
