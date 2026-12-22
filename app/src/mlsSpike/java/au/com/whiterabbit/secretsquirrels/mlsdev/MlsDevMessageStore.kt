package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Explicit local delivery/presentation states for lab messages. */
enum class MlsDevDeliveryState {
    QUEUED,
    RELAY_ACCEPTED,
    DELIVERED,
    READ
}

enum class MlsDevMessageDirection {
    OUTBOUND,
    INBOUND
}

/** Plaintext-free status view returned to callers/tests. */
data class MlsDevMessageStatus(
    val envelopeId: String,
    val direction: MlsDevMessageDirection,
    val peer: String,
    val route: String,
    val state: MlsDevDeliveryState,
    val relayId: String = ""
)

/**
 * Encrypted durable message ledger. The whole file is sealed with the dev
 * Keystore key so received-but-undisplayed plaintext is never stored in clear
 * on disk. Records are keyed by stable envelope id to prevent duplicate
 * conversation entries across replays/restarts.
 */
internal data class MlsDevMessageRecord(
    val envelopeId: String,
    val direction: MlsDevMessageDirection,
    val peer: String,
    val route: String,
    val state: MlsDevDeliveryState,
    val relayId: String = "",
    val plaintext: ByteArray? = null
) {
    init {
        require(route == "TOR" || route == "DIRECT")
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("envelope_id", envelopeId)
        put("direction", direction.name)
        put("peer", peer)
        put("route", route)
        put("state", state.name)
        put("relay_id", relayId)
        if (plaintext != null) {
            put("plaintext_b64", Base64.encodeToString(plaintext, Base64.NO_WRAP))
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): MlsDevMessageRecord {
            val route = obj.getString("route")
            require(route == "TOR" || route == "DIRECT") { "invalid message route" }
            val plain = if (obj.has("plaintext_b64")) {
                Base64.decode(obj.getString("plaintext_b64"), Base64.NO_WRAP)
            } else {
                null
            }
            return MlsDevMessageRecord(
                envelopeId = obj.getString("envelope_id"),
                direction = MlsDevMessageDirection.valueOf(obj.getString("direction")),
                peer = obj.getString("peer"),
                route = route,
                state = MlsDevDeliveryState.valueOf(obj.getString("state")),
                relayId = obj.optString("relay_id", ""),
                plaintext = plain
            )
        }
    }
}

internal class MlsDevMessageStore(
    context: Context,
    private val handle: String,
    fileName: String,
    private val keystore: MlsDevKeystore,
    private val faults: MlsDevFaults? = null
) {
    companion object {
        private const val SCHEMA = 1
    }

    private val file = File(context.applicationContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val aad = "ss-mls-dev-messages-v1:$handle".toByteArray(Charsets.UTF_8)

    fun exists(): Boolean = file.exists()

    @Synchronized
    fun load(expectedIdentityEpoch: Long): List<MlsDevMessageRecord> {
        if (!file.isFile) return emptyList()
        val sealed = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        if (sealed.isEmpty()) {
            throw MlsDevJournalCorruptException("message store file is empty")
        }
        val plain = keystore.open(sealed, aad)
        try {
            val root = JSONObject(String(plain, Charsets.UTF_8))
            require(root.getInt("schema") == SCHEMA) { "unsupported MLS dev message schema" }
            require(root.getString("handle") == handle) { "message store handle mismatch" }
            val storedEpoch = root.getLong("identity_epoch")
            if (storedEpoch != expectedIdentityEpoch) {
                throw StaleIdentityEpochException(
                    "MLS dev messages epoch $storedEpoch does not match identity epoch $expectedIdentityEpoch"
                )
            }
            val array = root.getJSONArray("messages")
            val result = ArrayList<MlsDevMessageRecord>(array.length())
            val seen = HashSet<String>()
            for (index in 0 until array.length()) {
                val record = MlsDevMessageRecord.fromJson(array.getJSONObject(index))
                require(seen.add(record.envelopeId)) { "duplicate message envelope id" }
                result.add(record)
            }
            return result
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(identityEpoch: Long, messages: List<MlsDevMessageRecord>) {
        val unique = HashSet<String>()
        messages.forEach { require(unique.add(it.envelopeId)) { "duplicate message record" } }
        val root = JSONObject().apply {
            put("schema", SCHEMA)
            put("handle", handle)
            put("identity_epoch", identityEpoch)
            put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })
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
            faults?.hitStorage(MlsDevStoragePoint.COMMIT_MESSAGES_WRITE)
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
