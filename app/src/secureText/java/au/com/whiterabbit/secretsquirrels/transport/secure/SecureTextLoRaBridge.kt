package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.lora.LoraRadio
import org.json.JSONObject
import java.util.ArrayDeque

/**
 * Receives Secret Squirrel MLS envelopes carried over LoRa by [LoraRadio].
 *
 * The bridge is installed as the LoRa manager's payload consumer. A payload
 * that parses as an MLS envelope is consumed (so it never appears in the LoRa
 * test-message log) and queued for [SecureTextTransportImpl.sync], which
 * decrypts it with the normal MLS inbox path. Any other payload is left alone
 * and handled as a normal LoRa test message.
 */
internal object SecureTextLoRaBridge {
    private const val MAX_PENDING = 64
    private val lock = Any()
    private val pending = ArrayDeque<MlsEnvelope>()
    private val seen = LinkedHashSet<String>()
    private var installed = false

    fun install() {
        if (installed && LoraRadio.payloadConsumer != null) return
        LoraRadio.payloadConsumer = { bytes -> accept(bytes) }
        installed = true
    }

    /** Returns true when this payload is a Secret Squirrel envelope. */
    fun accept(payload: ByteArray): Boolean {
        val envelope = try {
            MlsEnvelope.fromJson(JSONObject(String(payload, Charsets.UTF_8)))
        } catch (_: Exception) {
            return false
        }
        if (envelope.kind != MlsEnvelope.KIND_APPLICATION) return true
        synchronized(lock) {
            if (seen.contains(envelope.id)) return true
            if (seen.size >= MAX_PENDING) {
                val oldest = seen.firstOrNull()
                if (oldest != null) {
                    seen.remove(oldest)
                    pending.removeAll { it.id == oldest }
                }
            }
            seen.add(envelope.id)
            pending.addLast(envelope)
        }
        return true
    }

    /** Returns queued envelopes (oldest first) and empties the queue. */
    fun drain(): List<MlsEnvelope> = synchronized(lock) {
        if (pending.isEmpty()) return@synchronized emptyList()
        val out = pending.toList()
        pending.clear()
        out
    }

    /** Puts envelopes back at the front of the queue after a failed decrypt pass. */
    fun requeue(envelopes: List<MlsEnvelope>) {
        if (envelopes.isEmpty()) return
        synchronized(lock) {
            for (envelope in envelopes.asReversed()) {
                if (pending.none { it.id == envelope.id }) pending.addFirst(envelope)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            pending.clear()
            seen.clear()
        }
    }

    internal fun pendingCount(): Int = synchronized(lock) { pending.size }
}
