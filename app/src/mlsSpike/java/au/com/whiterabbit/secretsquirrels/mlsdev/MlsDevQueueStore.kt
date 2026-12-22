package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Raised when an outbox/inbox was written under a different identity epoch. */
class StaleIdentityEpochException(message: String) : IllegalStateException(message)

/**
 * Encrypted development-only outbox/inbox persistence.
 *
 * Only wire envelopes live here; MLS group keys and ratchets stay in [MlsDevStore].
 * Every queue is sealed with Android Keystore AES-256-GCM and AAD bound to the
 * box name and handle.
 */
internal class MlsDevQueueStore(
    context: Context,
    private val handle: String,
    private val box: String,
    fileName: String,
    private val keystore: MlsDevKeystore,
    private val faults: MlsDevFaults? = null
) {
    companion object {
        private const val SCHEMA = 1
    }

    private val file = File(context.applicationContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val aad = "ss-mls-dev-queue-v1:$box:$handle".toByteArray(Charsets.UTF_8)

    fun exists(): Boolean = file.isFile && file.length() > 0

    @Synchronized
    fun load(expectedIdentityEpoch: Long): List<MlsDevEnvelope> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        val sealed = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        if (sealed.isEmpty()) return emptyList()
        val plain = keystore.open(sealed, aad)
        try {
            val root = JSONObject(String(plain, Charsets.UTF_8))
            require(root.getInt("schema") == SCHEMA) { "unsupported MLS dev queue schema" }
            require(root.getString("handle") == handle) { "queue handle mismatch" }
            require(root.getString("box") == box) { "queue box mismatch" }
            val storedEpoch = root.getLong("identity_epoch")
            if (storedEpoch != expectedIdentityEpoch) {
                throw StaleIdentityEpochException(
                    "MLS dev $box epoch $storedEpoch does not match identity epoch $expectedIdentityEpoch"
                )
            }
            val array = root.getJSONArray("envelopes")
            val result = ArrayList<MlsDevEnvelope>(array.length())
            for (index in 0 until array.length()) {
                result.add(MlsDevEnvelope.fromJson(array.getJSONObject(index)))
            }
            return result
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(identityEpoch: Long, envelopes: List<MlsDevEnvelope>) {
        val root = JSONObject().apply {
            put("schema", SCHEMA)
            put("handle", handle)
            put("box", box)
            put("identity_epoch", identityEpoch)
            put(
                "envelopes",
                JSONArray().apply {
                    envelopes.forEach { put(it.toJson()) }
                }
            )
        }
        val plain = root.toString().toByteArray(Charsets.UTF_8)
        val sealed = try {
            keystore.seal(plain, aad)
        } finally {
            plain.fill(0)
        }
        val stream = atomicFile.startWrite()
        try {
            stream.write(sealed)
            faults?.hitStorage(
                if (box == "outbox") MlsDevStoragePoint.COMMIT_OUTBOX_WRITE
                else MlsDevStoragePoint.COMMIT_INBOX_WRITE
            )
            atomicFile.finishWrite(stream)
        } catch (error: Exception) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    fun deleteFiles() {
        atomicFile.delete()
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).forEach {
            if (it.exists()) it.delete()
        }
    }
}
