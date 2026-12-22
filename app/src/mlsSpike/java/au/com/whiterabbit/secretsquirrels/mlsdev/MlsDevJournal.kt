package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * Development-only encrypted write-ahead journal for crash-consistent MLS state
 * and queue updates.
 *
 * A commit writes the complete post-operation state (sealed MLS state plus the
 * outbox and inbox snapshots) to this journal atomically before replacing the
 * state/queue files. Recovery replays the journal idempotently and removes it.
 * The journal is sealed with the same dev Keystore key using a separate AAD.
 */
internal class MlsDevStateJournal(
    context: Context,
    private val handle: String,
    fileName: String,
    private val keystore: MlsDevKeystore
) {
    companion object {
        private const val SCHEMA = 1
    }

    data class Entry(
        val identityEpoch: Long,
        val stateSealed: ByteArray,
        val outbox: List<MlsDevEnvelope>,
        val inbox: List<MlsDevEnvelope>
    )

    private val file = File(context.applicationContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val aad = "ss-mls-dev-journal-v1:$handle".toByteArray(Charsets.UTF_8)

    fun exists(): Boolean = file.isFile && file.length() > 0

    @Synchronized
    fun load(expectedIdentityEpoch: Long): Entry? {
        if (!file.isFile || file.length() == 0L) return null
        val sealed = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        if (sealed.isEmpty()) return null
        val plain = keystore.open(sealed, aad)
        try {
            val root = JSONObject(String(plain, Charsets.UTF_8))
            require(root.getInt("schema") == SCHEMA) { "unsupported MLS dev journal schema" }
            require(root.getString("handle") == handle) { "journal handle mismatch" }
            val epoch = root.getLong("identity_epoch")
            if (epoch != expectedIdentityEpoch) {
                throw StaleIdentityEpochException(
                    "MLS dev journal epoch $epoch does not match identity epoch $expectedIdentityEpoch"
                )
            }
            val stateSealed = Base64.decode(root.getString("state_sealed_b64"), Base64.NO_WRAP)
            require(stateSealed.isNotEmpty()) { "journal MLS state is empty" }
            return Entry(
                identityEpoch = epoch,
                stateSealed = stateSealed,
                outbox = readEnvelopes(root.getJSONArray("outbox")),
                inbox = readEnvelopes(root.getJSONArray("inbox"))
            )
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(entry: Entry) {
        val root = JSONObject().apply {
            put("schema", SCHEMA)
            put("handle", handle)
            put("identity_epoch", entry.identityEpoch)
            put("state_sealed_b64", Base64.encodeToString(entry.stateSealed, Base64.NO_WRAP))
            put("outbox", JSONArray().apply { entry.outbox.forEach { put(it.toJson()) } })
            put("inbox", JSONArray().apply { entry.inbox.forEach { put(it.toJson()) } })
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
            atomicFile.finishWrite(stream)
        } catch (error: Exception) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    fun clear() {
        atomicFile.delete()
    }

    private fun readEnvelopes(array: JSONArray): List<MlsDevEnvelope> {
        val result = ArrayList<MlsDevEnvelope>(array.length())
        for (index in 0 until array.length()) {
            result.add(MlsDevEnvelope.fromJson(array.getJSONObject(index)))
        }
        return result
    }
}
