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
    }

    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val keystore = MlsDevKeystore(keyAlias)
    private val aad = "ss-mls-dev-v1:$handle".toByteArray(Charsets.UTF_8)

    fun exists(): Boolean = file.isFile && file.length() > 0

    /**
     * Loads and decrypts persisted state. A brand-new identity is created only
     * when neither state nor Keystore key exists; if the state file disappears
     * while its key remains, fail closed instead of silently creating a new
     * identity under the old key.
     */
    @Synchronized
    fun loadOrCreate(): MlsFfiClient {
        if (!exists()) {
            if (keystore.hasKey()) {
                throw MlsDevStateMissingException(
                    "MLS state file missing while Keystore key exists; refusing to create a new identity"
                )
            }
            val client = MlsFfiClient(handle)
            try {
                save(client)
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
            return client
        } finally {
            plain.fill(0)
        }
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
    }

    fun hasKeystoreKey(): Boolean = keystore.hasKey()

    fun deleteKeystoreKey(): Boolean = keystore.deleteKey()
}
