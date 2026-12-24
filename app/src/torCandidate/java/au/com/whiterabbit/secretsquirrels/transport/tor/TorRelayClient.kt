package au.com.whiterabbit.secretsquirrels.transport.tor

import org.json.JSONObject
import java.io.IOException

internal data class RelayKeyPackage(
    val handle: String,
    val fingerprint: String,
    val keyPackageB64: String
)

internal data class RelayEnvelopeRow(
    val id: String,
    val sender: String,
    val kind: String,
    val ciphertextB64: String
)

/** Narrow relay API so transport logic can be exercised with a local fake in tests. */
internal interface RelayApi {
    fun health(handle: String, token: String)
    fun publish(handle: String, token: String, fingerprint: String, keyPackageB64: String)
    fun take(handle: String, token: String, peerHandle: String): RelayKeyPackage
    fun send(handle: String, token: String, toHandle: String, kind: String, ciphertextB64: String): String
    fun inbox(handle: String, token: String): List<RelayEnvelopeRow>
    fun ack(handle: String, token: String, id: String)
    fun cancel()
}

/**
 * Client for the secure-text relay's Tor WebSocket protocol. The relay only sees
 * authenticated opaque envelopes, key packages and routing handles; it never
 * receives message plaintext.
 */
internal class TorRelayClient(
    private val wire: TorRelayWire = TorRelayWire()
) : RelayApi {
    companion object {
        private val RELAY_ID = Regex("[0-9a-f]{32}")
        private val FINGERPRINT = Regex("[0-9a-f]{64}")
    }

    override fun health(handle: String, token: String) {
        wire.call(handle, token, "health", JSONObject())
    }

    override fun publish(
        handle: String,
        token: String,
        fingerprint: String,
        keyPackageB64: String
    ) {
        require(FINGERPRINT.matches(fingerprint)) { "Invalid identity fingerprint" }
        require(keyPackageB64.isNotBlank()) { "Missing key package" }
        wire.call(
            handle,
            token,
            "publish",
            JSONObject()
                .put("identity_fingerprint", fingerprint)
                .put("key_package_b64", keyPackageB64)
        )
    }

    override fun take(handle: String, token: String, peerHandle: String): RelayKeyPackage {
        require(peerHandle.isNotBlank()) { "Missing peer handle" }
        val response = wire.call(
            handle,
            token,
            "take",
            JSONObject().put("handle", peerHandle)
        )
        val packageObject = response.optJSONObject("key_package")
            ?: response.optJSONObject("result")
            ?: response
        val returnedHandle = packageObject.optString("handle", "")
        val fingerprint = packageObject.optString("identity_fingerprint", "")
        val keyPackage = packageObject.optString("key_package_b64", "")
        if (returnedHandle.isBlank() || !FINGERPRINT.matches(fingerprint) || keyPackage.isBlank()) {
            throw IOException("Relay returned an invalid key package")
        }
        return RelayKeyPackage(returnedHandle, fingerprint, keyPackage)
    }

    override fun send(
        handle: String,
        token: String,
        toHandle: String,
        kind: String,
        ciphertextB64: String
    ): String {
        require(kind == "welcome" || kind == "application") { "Invalid envelope kind" }
        require(ciphertextB64.isNotBlank()) { "Missing ciphertext" }
        val response = wire.call(
            handle,
            token,
            "send",
            JSONObject()
                .put("to", toHandle)
                .put("kind", kind)
                .put("ciphertext_b64", ciphertextB64)
        )
        val id = response.optString("id", "")
        if (!RELAY_ID.matches(id)) throw IOException("Relay returned an invalid envelope id")
        return id
    }

    override fun inbox(handle: String, token: String): List<RelayEnvelopeRow> {
        val response = wire.call(handle, token, "inbox", JSONObject())
        val rows = response.optJSONArray("envelopes") ?: return emptyList()
        val result = ArrayList<RelayEnvelopeRow>(rows.length())
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val id = row.optString("id", "")
            val sender = row.optString("sender", "")
            val kind = row.optString("kind", "")
            val ciphertext = row.optString("ciphertext_b64", "")
            if (!RELAY_ID.matches(id) || sender.isBlank() ||
                (kind != "welcome" && kind != "application") || ciphertext.isBlank()
            ) {
                throw IOException("Relay returned an invalid inbox row")
            }
            result.add(RelayEnvelopeRow(id, sender, kind, ciphertext))
        }
        return result
    }

    override fun ack(handle: String, token: String, id: String) {
        require(RELAY_ID.matches(id)) { "Invalid envelope id" }
        wire.call(handle, token, "ack", JSONObject().put("id", id))
    }

    override fun cancel() {
        wire.cancel()
    }
}
