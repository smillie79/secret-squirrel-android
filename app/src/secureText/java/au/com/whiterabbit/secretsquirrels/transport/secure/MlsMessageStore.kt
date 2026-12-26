package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.core.database.sqlite.transaction
import org.json.JSONObject
import java.io.File

/** Explicit local delivery/presentation states for secure text messages. */
enum class MlsDeliveryState {
    QUEUED,
    /** Handed to the connected LoRa radio; awaiting the recipient's delivery receipt. */
    LORA_SENT,
    RELAY_ACCEPTED,
    DELIVERED,
    READ
}

enum class MlsMessageDirection {
    OUTBOUND,
    INBOUND
}

/** Plaintext-free status view returned to callers/tests. */
data class MlsMessageStatus(
    val envelopeId: String,
    val direction: MlsMessageDirection,
    val peer: String,
    val route: String,
    val state: MlsDeliveryState,
    val relayId: String = ""
)

/**
 * Encrypted message record. The whole record (including plaintext when present)
 * is sealed per row with Android Keystore AES-256-GCM before it reaches SQLite.
 */
internal data class MlsMessageRecord(
    val envelopeId: String,
    val direction: MlsMessageDirection,
    val peer: String,
    val route: String,
    val state: MlsDeliveryState,
    val relayId: String = "",
    val plaintext: ByteArray? = null,
    /** MLS group id for multi-person/group chat messages; empty for legacy 1:1 rows. */
    val groupId: String = "",
    /** Last local LoRa hand-off attempt (ms); used to back off retries until a receipt arrives. */
    val lastAttemptMs: Long = 0L,
    /** True for multi-person group-chat traffic (never eligible for LoRa fallback). */
    val isGroupChat: Boolean = false,
    /** Plaintext byte length captured at send time so outbound plaintext need not be stored. */
    val payloadBytes: Int = 0
) {
    init {
        require(route in MlsEnvelope.ROUTES) { "unsupported secure-text route: $route" }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("envelope_id", envelopeId)
        put("direction", direction.name)
        put("peer", peer)
        put("route", route)
        put("state", state.name)
        put("relay_id", relayId)
        put("group_id", groupId)
        put("last_attempt_ms", lastAttemptMs)
        put("is_group_chat", isGroupChat)
        put("payload_bytes", payloadBytes)
        if (plaintext != null) {
            put("plaintext_b64", Base64.encodeToString(plaintext, Base64.NO_WRAP))
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): MlsMessageRecord {
            val route = obj.getString("route")
            require(route in MlsEnvelope.ROUTES) { "invalid message route" }
            val plain = if (obj.has("plaintext_b64")) {
                Base64.decode(obj.getString("plaintext_b64"), Base64.NO_WRAP)
            } else {
                null
            }
            val groupId = obj.optString("group_id", "")
            return MlsMessageRecord(
                envelopeId = obj.getString("envelope_id"),
                direction = MlsMessageDirection.valueOf(obj.getString("direction")),
                peer = obj.getString("peer"),
                route = route,
                state = MlsDeliveryState.valueOf(obj.getString("state")),
                relayId = obj.optString("relay_id", ""),
                plaintext = plain,
                groupId = groupId,
                lastAttemptMs = obj.optLong("last_attempt_ms", 0L),
                isGroupChat = obj.optBoolean("is_group_chat", false),
                payloadBytes = obj.optInt("payload_bytes", 0)
            )
        }
    }
}

/** Raised when the encrypted message database is corrupt or fails validation. */
class MlsMessageStoreCorruptException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/**
 * Encrypted durable message ledger backed by SQLite with one sealed record per
 * row. This replaces the lab-only monolithic whole-file ledger:
 *
 *  - only the opaque envelope id and the AES-256-GCM sealed record are stored
 *    in SQLite; handles, peers, state, relay ids and plaintext are inside the
 *    sealed record with AAD bound to handle + envelope id;
 *  - writes run in a transaction and replace rows deterministically to preserve
 *    ordering;
 *  - corrupt rows, wrong AAD/handle/epoch and duplicate envelope ids fail closed.
 *
 * The per-message database file and its journal/WAL sidecars are deleted during
 * identity wipe and verified absent.
 */
internal class MlsMessageStore(
    context: Context,
    private val handle: String,
    fileName: String,
    private val keystore: MlsKeystore
) {
    companion object {
        private const val SCHEMA = 2
        private const val TABLE = "messages"
        private val SIDECARS = listOf("-journal", "-wal", "-shm")
    }

    private val file = File(context.applicationContext.filesDir, fileName)
    private val aadPrefix = "ss-secure-text-message-v1:$handle:"

    fun exists(): Boolean = file.exists()

    private fun openDb(): SQLiteDatabase {
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE (" +
                "seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "envelope_id TEXT NOT NULL UNIQUE, " +
                "sealed BLOB NOT NULL)"
        )
        return db
    }

    private fun aad(envelopeId: String): ByteArray =
        (aadPrefix + envelopeId).toByteArray(Charsets.UTF_8)

    @Synchronized
    fun load(expectedIdentityEpoch: Long): List<MlsMessageRecord> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        val db = try {
            openDb()
        } catch (error: Exception) {
            throw MlsMessageStoreCorruptException("message database cannot be opened", error)
        }
        try {
            val result = ArrayList<MlsMessageRecord>()
            val seen = HashSet<String>()
            val cursor = db.rawQuery(
                "SELECT envelope_id, sealed FROM $TABLE ORDER BY seq ASC", null
            )
            try {
                while (cursor.moveToNext()) {
                    val envelopeId = cursor.getString(0)
                    val sealed = cursor.getBlob(1)
                    val plain = try {
                        keystore.open(sealed, aad(envelopeId))
                    } catch (error: Exception) {
                        throw MlsMessageStoreCorruptException(
                            "message row cannot be decrypted", error
                        )
                    }
                    try {
                        val root = JSONObject(String(plain, Charsets.UTF_8))
                        if (root.optInt("schema", -1) != SCHEMA) {
                            throw MlsMessageStoreCorruptException(
                                "unsupported secure message schema"
                            )
                        }
                        if (root.optString("handle", "") != handle) {
                            throw MlsMessageStoreCorruptException("message store handle mismatch")
                        }
                        val epoch = root.optLong("identity_epoch", Long.MIN_VALUE)
                        if (epoch != expectedIdentityEpoch) {
                            throw StaleIdentityEpochException(
                                "secure text messages epoch $epoch does not match identity epoch $expectedIdentityEpoch"
                            )
                        }
                        val record = MlsMessageRecord.fromJson(root.getJSONObject("record"))
                        if (record.envelopeId != envelopeId) {
                            throw MlsMessageStoreCorruptException("message row id mismatch")
                        }
                        if (!seen.add(record.envelopeId)) {
                            throw MlsMessageStoreCorruptException("duplicate message envelope id")
                        }
                        result.add(record)
                    } catch (error: StaleIdentityEpochException) {
                        throw error
                    } catch (error: MlsMessageStoreCorruptException) {
                        throw error
                    } catch (error: Exception) {
                        throw MlsMessageStoreCorruptException("message row payload is corrupt", error)
                    } finally {
                        plain.fill(0)
                    }
                }
            } finally {
                cursor.close()
            }
            return result
        } catch (error: MlsMessageStoreCorruptException) {
            throw error
        } catch (error: StaleIdentityEpochException) {
            throw error
        } catch (error: Exception) {
            throw MlsMessageStoreCorruptException("message database read failed", error)
        } finally {
            runCatching { db.close() }
        }
    }

    @Synchronized
    fun save(identityEpoch: Long, messages: List<MlsMessageRecord>) {
        val unique = HashSet<String>()
        messages.forEach { require(unique.add(it.envelopeId)) { "duplicate message record" } }
        val db = try {
            openDb()
        } catch (error: Exception) {
            throw MlsMessageStoreCorruptException("message database cannot be opened", error)
        }
        try {
            db.transaction {
                delete(TABLE, null, null)
                for (record in messages) {
                    val root = JSONObject().apply {
                        put("schema", SCHEMA)
                        put("handle", handle)
                        put("identity_epoch", identityEpoch)
                        put("record", record.toJson())
                    }
                    val plain = root.toString().toByteArray(Charsets.UTF_8)
                    val sealed = try {
                        keystore.seal(plain, aad(record.envelopeId))
                    } finally {
                        plain.fill(0)
                    }
                    val values = ContentValues().apply {
                        put("envelope_id", record.envelopeId)
                        put("sealed", sealed)
                    }
                    check(insertOrThrow(TABLE, null, values) != -1L) {
                        "message row insert failed"
                    }
                }
            }
        } finally {
            runCatching { db.close() }
        }
    }

    @Synchronized
    fun deleteFiles() {
        file.delete()
        SIDECARS.forEach { suffix ->
            val sidecar = File(file.path + suffix)
            if (sidecar.exists()) sidecar.delete()
        }
    }

    @Synchronized
    fun remainingFiles(): List<File> {
        val leftovers = ArrayList<File>()
        if (file.exists()) leftovers.add(file)
        SIDECARS.forEach { suffix ->
            val sidecar = File(file.path + suffix)
            if (sidecar.exists()) leftovers.add(sidecar)
        }
        return leftovers
    }
}
