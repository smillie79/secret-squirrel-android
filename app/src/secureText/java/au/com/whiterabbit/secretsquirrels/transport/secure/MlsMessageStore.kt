package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.core.database.sqlite.transaction
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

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
 * is sealed per row with AES-256-GCM before it reaches SQLite.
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
 * Encrypted durable message ledger backed by SQLite with one sealed record per row.
 *
 *  - only the opaque envelope id and the AES-256-GCM sealed record are stored
 *    in SQLite; handles, peers, state, relay ids and plaintext are inside the
 *    sealed record with AAD bound to handle + envelope id;
 *  - records are sealed with a key of their own, which is stored sealed by the Android
 *    Keystore. The Keystore is asked once each time the ledger is opened. Versions before
 *    0.5.7 asked it for every row, which took seconds on phones with a long history;
 *  - a save writes only the rows that changed, in one transaction, and keeps the order;
 *  - corrupt rows, wrong AAD/handle/epoch and duplicate envelope ids fail closed.
 *
 * One instance belongs to one open session and must be the only writer while it is open.
 * The database file and its journal/WAL sidecars are deleted during identity wipe and
 * verified absent.
 */
internal class MlsMessageStore(
    context: Context,
    private val handle: String,
    fileName: String,
    private val keystore: MlsKeystore
) {
    companion object {
        private const val SCHEMA = 2

        /** Rows sealed one by one with the Keystore key, from before 0.5.7. */
        private const val OLD_TABLE = "messages"
        private const val TABLE = "ledger"
        private const val KEY_TABLE = "ledger_key"
        private const val SEAL_VERSION: Byte = 2
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private val SIDECARS = listOf("-journal", "-wal", "-shm")
    }

    private val file = File(context.applicationContext.filesDir, fileName)
    private val aadPrefix = "ss-secure-text-message-v1:$handle:"
    private val keyAad = "ss-secure-text-message-key-v1:$handle".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    private var recordKey: SecretKey? = null

    /** What is on disk, in order, once this session has read or written it. */
    private var onDisk: LinkedHashMap<String, MlsMessageRecord>? = null
    private var onDiskEpoch = Long.MIN_VALUE

    fun exists(): Boolean = file.exists()

    private fun forget() {
        recordKey = null
        onDisk?.values?.forEach { it.plaintext?.fill(0) }
        onDisk = null
    }

    private fun aad(envelopeId: String): ByteArray =
        (aadPrefix + envelopeId).toByteArray(Charsets.UTF_8)

    private fun <T> withDb(action: (SQLiteDatabase) -> T): T {
        val db = try {
            SQLiteDatabase.openOrCreateDatabase(file, null)
        } catch (error: Exception) {
            throw MlsMessageStoreCorruptException("message database cannot be opened", error)
        }
        try {
            try {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS $TABLE (" +
                        "seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
                        "envelope_id TEXT NOT NULL UNIQUE, " +
                        "sealed BLOB NOT NULL)"
                )
                db.execSQL("CREATE TABLE IF NOT EXISTS $KEY_TABLE (id INTEGER PRIMARY KEY, sealed BLOB NOT NULL)")
            } catch (error: Exception) {
                throw MlsMessageStoreCorruptException("message database cannot be opened", error)
            }
            bringOverOldRows(db)
            return action(db)
        } finally {
            runCatching { db.close() }
        }
    }

    private fun rowsOf(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery("SELECT envelope_id FROM $table LIMIT 1", null).use { it.moveToNext() }

    private fun keyFor(db: SQLiteDatabase): SecretKey {
        recordKey?.let { return it }
        val sealed = db.rawQuery("SELECT sealed FROM $KEY_TABLE WHERE id=1", null)
            .use { if (it.moveToNext()) it.getBlob(0) else null }
        val raw = if (sealed != null) {
            try {
                keystore.open(sealed, keyAad)
            } catch (error: Exception) {
                throw MlsMessageStoreCorruptException("message key cannot be opened", error)
            }
        } else {
            if (rowsOf(db, TABLE)) throw MlsMessageStoreCorruptException("message key is missing")
            ByteArray(32).also { fresh ->
                random.nextBytes(fresh)
                db.insertOrThrow(KEY_TABLE, null, ContentValues().apply {
                    put("id", 1)
                    put("sealed", keystore.seal(fresh, keyAad))
                })
            }
        }
        if (raw.size != 32) throw MlsMessageStoreCorruptException("message key has the wrong size")
        return SecretKeySpec(raw, "AES").also {
            raw.fill(0)
            recordKey = it
        }
    }

    private fun seal(key: SecretKey, plain: ByteArray, envelopeId: String): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(envelopeId))
        return byteArrayOf(SEAL_VERSION) + iv + cipher.doFinal(plain)
    }

    private fun open(key: SecretKey, sealed: ByteArray, envelopeId: String): ByteArray {
        require(sealed.size > 1 + IV_BYTES + TAG_BITS / 8 && sealed[0] == SEAL_VERSION) { "not a sealed message row" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 1, IV_BYTES))
        cipher.updateAAD(aad(envelopeId))
        return cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
    }

    /** Once, the first time this version opens a ledger. All of it moves, or none of it. */
    private fun bringOverOldRows(db: SQLiteDatabase) {
        try {
            val old = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='$OLD_TABLE'", null
            ).use { it.moveToNext() }
            if (!old) return
            db.transaction {
                if (rowsOf(this, OLD_TABLE)) {
                    val key = keyFor(this)
                    val here = HashSet<String>()
                    rawQuery("SELECT envelope_id FROM $TABLE", null).use { while (it.moveToNext()) here.add(it.getString(0)) }
                    rawQuery("SELECT envelope_id, sealed FROM $OLD_TABLE ORDER BY seq ASC", null).use { rows ->
                        while (rows.moveToNext()) {
                            val id = rows.getString(0)
                            if (!here.add(id)) continue
                            val plain = keystore.open(rows.getBlob(1), aad(id))
                            try {
                                insertOrThrow(TABLE, null, row(id, seal(key, plain, id)))
                            } finally {
                                plain.fill(0)
                            }
                        }
                    }
                }
                execSQL("DROP TABLE $OLD_TABLE")
            }
        } catch (error: Exception) {
            // The key may have been made inside the move that has just been undone.
            recordKey = null
            if (error is MlsMessageStoreCorruptException) throw error
            throw MlsMessageStoreCorruptException("older message rows cannot be read", error)
        }
    }

    private fun row(id: String, sealed: ByteArray) = ContentValues().apply {
        put("envelope_id", id)
        put("sealed", sealed)
    }

    /** The caller may blank what it is given, so it never gets our own copy. */
    private fun MlsMessageRecord.own(): MlsMessageRecord = copy(plaintext = plaintext?.copyOf())

    private fun MlsMessageRecord.sameAs(other: MlsMessageRecord): Boolean =
        copy(plaintext = null) == other.copy(plaintext = null) && plaintext.contentEquals(other.plaintext)

    @Synchronized
    fun load(expectedIdentityEpoch: Long): List<MlsMessageRecord> {
        if (!file.isFile || file.length() == 0L) {
            forget()
            return emptyList()
        }
        val held = onDisk
        if (held != null && onDiskEpoch == expectedIdentityEpoch) return held.values.map { it.own() }
        try {
            val read = withDb { readAll(it, expectedIdentityEpoch) }
            onDisk = read
            onDiskEpoch = expectedIdentityEpoch
            return read.values.map { it.own() }
        } catch (error: MlsMessageStoreCorruptException) {
            throw error
        } catch (error: StaleIdentityEpochException) {
            throw error
        } catch (error: Exception) {
            throw MlsMessageStoreCorruptException("message database read failed", error)
        }
    }

    private fun readAll(db: SQLiteDatabase, expectedIdentityEpoch: Long): LinkedHashMap<String, MlsMessageRecord> {
        val result = LinkedHashMap<String, MlsMessageRecord>()
        if (!rowsOf(db, TABLE)) return result
        val key = keyFor(db)
        db.rawQuery("SELECT envelope_id, sealed FROM $TABLE ORDER BY seq ASC", null).use { cursor ->
            while (cursor.moveToNext()) {
                val envelopeId = cursor.getString(0)
                val plain = try {
                    open(key, cursor.getBlob(1), envelopeId)
                } catch (error: Exception) {
                    throw MlsMessageStoreCorruptException("message row cannot be decrypted", error)
                }
                try {
                    val root = JSONObject(String(plain, Charsets.UTF_8))
                    if (root.optInt("schema", -1) != SCHEMA) {
                        throw MlsMessageStoreCorruptException("unsupported secure message schema")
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
                    if (result.put(record.envelopeId, record) != null) {
                        throw MlsMessageStoreCorruptException("duplicate message envelope id")
                    }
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
        }
        return result
    }

    private fun sealed(key: SecretKey, identityEpoch: Long, record: MlsMessageRecord): ByteArray {
        val root = JSONObject().apply {
            put("schema", SCHEMA)
            put("handle", handle)
            put("identity_epoch", identityEpoch)
            put("record", record.toJson())
        }
        val plain = root.toString().toByteArray(Charsets.UTF_8)
        return try {
            seal(key, plain, record.envelopeId)
        } finally {
            plain.fill(0)
        }
    }

    /** True when nothing moved: what stayed is in its old order and anything new is at the end. */
    private fun onlyAddsAtTheEnd(held: Map<String, MlsMessageRecord>, wanted: Map<String, MlsMessageRecord>): Boolean {
        val stayed = held.keys.filter { it in wanted }
        return wanted.keys.take(stayed.size) == stayed
    }

    @Synchronized
    fun save(identityEpoch: Long, messages: List<MlsMessageRecord>) {
        val wanted = LinkedHashMap<String, MlsMessageRecord>()
        messages.forEach { require(wanted.put(it.envelopeId, it) == null) { "duplicate message record" } }
        val held = onDisk?.takeIf { onDiskEpoch == identityEpoch && file.isFile && onlyAddsAtTheEnd(it, wanted) }
        if (held == null && !file.isFile) forget()
        val gone = held?.keys?.filter { it !in wanted }.orEmpty()
        val changed = if (held == null) wanted.values.toList() else wanted.values.filter { record ->
            held[record.envelopeId]?.sameAs(record) != true
        }
        if (held != null && gone.isEmpty() && changed.isEmpty()) return
        // Until the write is known to be on disk, the next read has to look there.
        onDisk = null
        try {
            withDb { db ->
                db.transaction {
                    if (held == null) delete(TABLE, null, null)
                    val key = keyFor(this)
                    gone.forEach { delete(TABLE, "envelope_id=?", arrayOf(it)) }
                    for (record in changed) {
                        val values = row(record.envelopeId, sealed(key, identityEpoch, record))
                        if (held != null && record.envelopeId in held) {
                            check(update(TABLE, values, "envelope_id=?", arrayOf(record.envelopeId)) == 1) {
                                "message row update failed"
                            }
                        } else {
                            check(insertOrThrow(TABLE, null, values) != -1L) { "message row insert failed" }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            // The key may have been made inside the write that has just been undone.
            recordKey = null
            throw error
        }
        onDisk = wanted.mapValuesTo(LinkedHashMap()) { (id, record) ->
            held?.get(id)?.takeIf { it.sameAs(record) } ?: record.own()
        }
        onDiskEpoch = identityEpoch
    }

    @Synchronized
    fun deleteFiles() {
        forget()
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
