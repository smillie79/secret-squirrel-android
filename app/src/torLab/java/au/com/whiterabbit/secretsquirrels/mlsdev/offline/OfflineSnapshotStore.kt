package au.com.whiterabbit.secretsquirrels.mlsdev.offline

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevKeystore
import java.io.File
import java.io.IOException

/**
 * Lab-only authenticated, encrypted, atomic snapshot storage for OfflineConnectivity.
 *
 * AES-256-GCM (Android Keystore) authenticates and encrypts the whole snapshot; AAD binds
 * the store envelope, snapshot format version and file name. AtomicFile writes via a
 * temporary file with rollback so a failed save leaves the previous committed snapshot
 * intact. No transport/UI/controller is wired here; Offline Connectivity stays OFF by default.
 */
internal class OfflineSnapshotStore(
    context: Context,
    val fileName: String = DEFAULT_FILE_NAME,
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) {
    companion object {
        const val DEFAULT_FILE_NAME = "ss_offline_snapshot.bin"
        const val DEFAULT_KEY_ALIAS = "ss_offline_snapshot_key_v1"
        private const val ENVELOPE_VERSION: Byte = 1
        private const val MAX_SNAPSHOT_BYTES =
            2 * OfflineConnectivity.MAX_PACKETS * (OfflineConnectivity.MAX_BYTES + 128) + 64
        private val SAFE_FILE_NAME = Regex("[A-Za-z0-9._-]{1,80}")
    }

    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val keystore = MlsDevKeystore(keyAlias)
    private val aad = "ss-offline-snapshot-v${OfflineConnectivity.SNAPSHOT_VERSION}:$fileName"
        .toByteArray(Charsets.UTF_8)

    init {
        require(SAFE_FILE_NAME.matches(fileName)) { "invalid offline snapshot file name" }
    }

    /** Seals and atomically replaces the committed snapshot; on failure the old snapshot remains. */
    @Synchronized
    fun save(snapshot: ByteArray) {
        require(snapshot.isNotEmpty() && snapshot.size <= MAX_SNAPSHOT_BYTES) {
            "invalid offline snapshot size"
        }
        val sealed = keystore.seal(snapshot, aad)
        val blob = ByteArray(1 + sealed.size)
        blob[0] = ENVELOPE_VERSION
        System.arraycopy(sealed, 0, blob, 1, sealed.size)
        val out = atomicFile.startWrite()
        try {
            out.write(blob)
            atomicFile.finishWrite(out)
        } catch (error: Exception) {
            atomicFile.failWrite(out)
            throw error
        }
        check(file.exists()) { "offline snapshot was not persisted" }
    }

    @Synchronized
    fun save(queue: OfflineConnectivity, now: Long) = save(queue.snapshot(now))

    /**
     * Loads and authenticates the snapshot, returning null only when no snapshot exists.
     * Tampering, wrong AAD/file, invalid envelope or a missing/invalidated Keystore key
     * fail closed by throwing.
     */
    @Synchronized
    fun load(): ByteArray? {
        if (!file.exists()) return null
        val blob = atomicFile.readFully()
        if (blob.size < 2 || blob[0] != ENVELOPE_VERSION) {
            throw IOException("invalid offline snapshot envelope")
        }
        val plain = keystore.open(blob.copyOfRange(1, blob.size), aad)
        if (plain.isEmpty() || plain.size > MAX_SNAPSHOT_BYTES) {
            throw IOException("invalid offline snapshot payload size")
        }
        return plain
    }

    /** Restores through the versioned core, which preserves per-packet consent. */
    @Synchronized
    fun restore(currentMode: OfflineConnectivity.Mode, now: Long): OfflineConnectivity? {
        val snapshot = load() ?: return null
        return OfflineConnectivity.restore(snapshot, currentMode, now)
    }

    @Synchronized
    fun delete(): Boolean {
        atomicFile.delete()
        File(file.path + ".bak").delete()
        File(file.path + ".new").delete()
        return !file.exists() && !File(file.path + ".bak").exists() && !File(file.path + ".new").exists()
    }

    /** Revocation purge: delete persisted snapshot and its Keystore key. */
    @Synchronized
    fun destroy(): Boolean {
        val deleted = delete()
        val keyDeleted = keystore.deleteKey()
        return deleted && keyDeleted
    }

    fun hasSnapshot(): Boolean = file.exists()
    fun hasKey(): Boolean = keystore.hasKey()
}
