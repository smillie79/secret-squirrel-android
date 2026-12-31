package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One rotating queue credential for the anonymous relay queue API. */
internal data class RelayQueueCredential(
    val id: String,
    val readToken: String,
    val expiresAt: Long
)

/**
 * A queue identifier this phone has registered, kept locally so mail sent in an
 * earlier MLS epoch or rotation window can still be collected. Only ids and
 * random-looking read tokens live here; no message content or MLS keys.
 */
internal data class StoredRelayQueue(
    val id: String,
    val readToken: String,
    val peerHandle: String,
    val peerFingerprint: String,
    val groupId: String,
    val window: Long,
    val expiresAt: Long,
    val registered: Boolean
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("token", readToken)
        .put("peer", peerHandle)
        .put("fp", peerFingerprint)
        .put("group", groupId)
        .put("window", window)
        .put("expires", expiresAt)
        .put("registered", registered)

    companion object {
        private val ID = Regex("^[0-9a-f]{32}$")
        private val TOKEN = Regex("^[0-9a-f]{64}$")
        private val FINGERPRINT = Regex("^[0-9a-f]{64}$")

        fun fromJson(obj: JSONObject): StoredRelayQueue? {
            val id = obj.optString("id")
            val token = obj.optString("token")
            val peer = obj.optString("peer").trim().lowercase()
            val fp = obj.optString("fp").trim().lowercase()
            val group = obj.optString("group")
            val window = obj.optLong("window", Long.MIN_VALUE)
            val expires = obj.optLong("expires", 0L)
            if (!ID.matches(id) || !TOKEN.matches(token) || !FINGERPRINT.matches(fp)) return null
            if (peer.isBlank() || group.isBlank() || window == Long.MIN_VALUE || expires <= 0L) return null
            return StoredRelayQueue(
                id = id,
                readToken = token,
                peerHandle = peer,
                peerFingerprint = fp,
                groupId = group,
                window = window,
                expiresAt = expires,
                registered = obj.optBoolean("registered", false)
            )
        }
    }
}

/**
 * Deterministic, domain-separated queue identifiers derived from the MLS group
 * exporter. Both members of a two-person group derive the same directional values
 * without sending anything; the relay only ever sees the derived queue id and a
 * keyed hash of the read token.
 */
internal object RelayQueueKeys {
    const val WINDOW_MS = 24L * 60 * 60 * 1000L
    const val PAST_WINDOWS = 7L
    const val FUTURE_WINDOWS = 7L
    const val QUEUE_TTL_MS = 8L * 24 * 60 * 60 * 1000L
    const val MAX_QUEUES_PER_REQUEST = 64

    fun windowOf(nowMs: Long): Long = Math.floorDiv(nowMs, WINDOW_MS)

    fun directionSecret(
        epochKey: ByteArray,
        senderFingerprint: String,
        recipientFingerprint: String,
        groupId: String
    ): ByteArray {
        require(epochKey.size >= 16) { "queue epoch key is too short" }
        require(groupId.isNotBlank()) { "queue group id is blank" }
        val sender = senderFingerprint.trim().lowercase()
        val recipient = recipientFingerprint.trim().lowercase()
        val text = "ss-queue-dir-v1\n$sender\n$recipient\n$groupId"
        return hmac(epochKey, text.toByteArray(Charsets.UTF_8))
    }

    fun queueId(directionSecret: ByteArray, window: Long): String =
        hmac(directionSecret, "ss-queue-id-v1\n$window".toByteArray(Charsets.UTF_8))
            .copyOf(16)
            .joinToString("") { "%02x".format(it) }

    fun readToken(directionSecret: ByteArray, window: Long): String =
        hmac(directionSecret, "ss-queue-read-v1\n$window".toByteArray(Charsets.UTF_8))
            .copyOf(32)
            .joinToString("") { "%02x".format(it) }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}

/** Encrypted local store for the queue ids this phone has registered. */
internal class RelayQueueStore(
    context: Context,
    handle: String,
    keyAlias: String = MlsKeystore.DEFAULT_ALIAS
) {
    private val file = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))
    private val keystore = MlsKeystore(keyAlias)
    private val aad = "ss-relay-queues-v1".toByteArray(Charsets.UTF_8)

    fun load(): List<StoredRelayQueue> {
        if (!file.baseFile.isFile) return emptyList()
        return runCatching {
            val raw = String(keystore.open(file.readFully(), aad), Charsets.UTF_8)
            val arr = JSONArray(raw)
            val list = ArrayList<StoredRelayQueue>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                StoredRelayQueue.fromJson(obj)?.let { list.add(it) }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun save(entries: List<StoredRelayQueue>) {
        if (entries.isEmpty()) {
            clear()
            return
        }
        val arr = JSONArray()
        for (entry in entries) arr.put(entry.toJson())
        val sealed = keystore.seal(arr.toString().toByteArray(Charsets.UTF_8), aad)
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun clear() {
        runCatching { file.delete() }
    }

    companion object {
        const val FILE_NAME = "ss_secure_text_relay_queues.bin"
    }
}
