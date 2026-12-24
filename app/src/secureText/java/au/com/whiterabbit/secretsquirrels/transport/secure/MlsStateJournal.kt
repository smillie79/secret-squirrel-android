package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Raised when the encrypted journal is corrupt, truncated or unreadable. */
class MlsJournalCorruptException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/**
 * Development-only encrypted write-ahead journal for crash-consistent MLS state,
 * queues and the durable message ledger.
 *
 * A commit writes the complete post-operation state (sealed MLS state plus the
 * outbox, inbox and message snapshots) to this journal atomically before
 * replacing the individual files. Recovery replays the journal idempotently and
 * removes it. Corrupt or truncated journals fail closed and are left untouched
 * for inspection rather than silently discarded.
 */
internal class MlsStateJournal(
    context: Context,
    private val handle: String,
    fileName: String,
    private val keystore: MlsKeystore,
) {
    companion object {
        private const val SCHEMA = 2
    }

    data class Entry(
        val identityEpoch: Long,
        val stateSealed: ByteArray,
        val outbox: List<MlsEnvelope>,
        val inbox: List<MlsEnvelope>,
        val messages: List<MlsMessageRecord>
    )

    private val file = File(context.applicationContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val aad = "ss-secure-text-journal-v1:$handle".toByteArray(Charsets.UTF_8)

    fun exists(): Boolean = file.exists()

    @Synchronized
    fun load(expectedIdentityEpoch: Long): Entry? {
        if (!file.exists()) return null
        val sealed = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        if (sealed.isEmpty()) {
            throw MlsJournalCorruptException("MLS dev journal is empty")
        }
        val plain = try {
            keystore.open(sealed, aad)
        } catch (error: MlsKeystoreUnavailableException) {
            throw error
        } catch (error: Exception) {
            throw MlsJournalCorruptException("MLS dev journal cannot be decrypted", error)
        }
        try {
            val root = try {
                JSONObject(String(plain, Charsets.UTF_8))
            } catch (error: Exception) {
                throw MlsJournalCorruptException("MLS dev journal JSON is corrupt", error)
            }
            if (root.optInt("schema", -1) != SCHEMA) {
                throw MlsJournalCorruptException("unsupported MLS dev journal schema")
            }
            if (root.optString("handle", "") != handle) {
                throw MlsJournalCorruptException("journal handle mismatch")
            }
            val epoch = root.optLong("identity_epoch", Long.MIN_VALUE)
            if (epoch == Long.MIN_VALUE) {
                throw MlsJournalCorruptException("journal epoch missing")
            }
            if (epoch != expectedIdentityEpoch) {
                throw StaleIdentityEpochException(
                    "MLS dev journal epoch $epoch does not match identity epoch $expectedIdentityEpoch"
                )
            }
            val stateSealed = try {
                Base64.decode(root.getString("state_sealed_b64"), Base64.NO_WRAP)
            } catch (error: Exception) {
                throw MlsJournalCorruptException("journal MLS state is corrupt", error)
            }
            if (stateSealed.isEmpty()) {
                throw MlsJournalCorruptException("journal MLS state is empty")
            }
            return Entry(
                identityEpoch = epoch,
                stateSealed = stateSealed,
                outbox = readEnvelopes(root.getJSONArray("outbox")),
                inbox = readEnvelopes(root.getJSONArray("inbox")),
                messages = readMessages(root.getJSONArray("messages"))
            )
        } catch (error: MlsJournalCorruptException) {
            throw error
        } catch (error: StaleIdentityEpochException) {
            throw error
        } catch (error: Exception) {
            throw MlsJournalCorruptException("MLS dev journal payload is corrupt", error)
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
            put("messages", JSONArray().apply { entry.messages.forEach { put(it.toJson()) } })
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
        deleteFiles()
    }

    @Synchronized
    fun deleteFiles() {
        atomicFile.delete()
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).forEach {
            if (it.exists()) it.delete()
        }
    }

    private fun readEnvelopes(array: JSONArray): List<MlsEnvelope> {
        val result = ArrayList<MlsEnvelope>(array.length())
        for (index in 0 until array.length()) {
            result.add(MlsEnvelope.fromJson(array.getJSONObject(index)))
        }
        return result
    }

    private fun readMessages(array: JSONArray): List<MlsMessageRecord> {
        val result = ArrayList<MlsMessageRecord>(array.length())
        val seen = HashSet<String>()
        for (index in 0 until array.length()) {
            val record = MlsMessageRecord.fromJson(array.getJSONObject(index))
            require(seen.add(record.envelopeId)) { "duplicate journal message id" }
            result.add(record)
        }
        return result
    }
}
