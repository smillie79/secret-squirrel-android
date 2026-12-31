package au.com.whiterabbit.secretsquirrels.transport.secure

import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest

/** Wire envelope used by the secure-text outbox/inbox queues. */
data class MlsEnvelope(
    val id: String,
    val from: String,
    val to: String,
    val kind: String,
    val ciphertext: ByteArray,
    val identityEpoch: Long,
    val senderFingerprint: String = "",
    val route: String = ROUTE_INTERNET,
    /** Calls and file tickets bypass the nearby-first delay and use the relay immediately. */
    val immediate: Boolean = false
) {
    init { require(route in ROUTES) { "unsupported secure-text route: $route" } }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("route", route)
        put("from", from)
        put("to", to)
        put("kind", kind)
        put("ciphertext_b64", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        put("identity_epoch", identityEpoch)
        put("sender_fingerprint", senderFingerprint)
        if (immediate) put("immediate", true)
    }

    companion object {
        const val ROUTE_INTERNET = "INTERNET"
        const val ROUTE_LORA = "LORA"
        /** Reserved beta placeholder for the future HF stack; never selected live in 0.4.2. */
        const val ROUTE_HF = "HF"
        val ROUTES = setOf(ROUTE_INTERNET, ROUTE_LORA, ROUTE_HF)

        const val KIND_WELCOME = "welcome"
        const val KIND_APPLICATION = "application"
        const val KIND_COMMIT = "commit"
        const val KIND_PROPOSAL = "proposal"

        fun create(
            from: String,
            to: String,
            kind: String,
            ciphertext: ByteArray,
            identityEpoch: Long,
            senderFingerprint: String = ""
        ): MlsEnvelope {
            return MlsEnvelope(
                id = stableId(from, to, kind, ciphertext, identityEpoch, senderFingerprint),
                from = from,
                to = to,
                kind = kind,
                ciphertext = ciphertext.copyOf(),
                identityEpoch = identityEpoch,
                senderFingerprint = senderFingerprint
            )
        }

        fun fromJson(obj: JSONObject): MlsEnvelope {
            val ciphertext = Base64.decode(
                obj.getString("ciphertext_b64"),
                Base64.NO_WRAP
            )
            val envelope = MlsEnvelope(
                id = obj.getString("id"),
                from = obj.getString("from"),
                to = obj.getString("to"),
                kind = obj.getString("kind"),
                ciphertext = ciphertext,
                identityEpoch = obj.getLong("identity_epoch"),
                senderFingerprint = obj.optString("sender_fingerprint", ""),
                route = if (obj.has("route")) obj.getString("route") else "INTERNET",
                immediate = obj.optBoolean("immediate", false)
            )
            val expected = stableId(
                envelope.from,
                envelope.to,
                envelope.kind,
                envelope.ciphertext,
                envelope.identityEpoch,
                envelope.senderFingerprint
            )
            require(envelope.id == expected) { "envelope id does not match contents" }
            return envelope
        }

        fun stableId(
            from: String,
            to: String,
            kind: String,
            ciphertext: ByteArray,
            identityEpoch: Long,
            senderFingerprint: String = ""
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(from.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(to.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(kind.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(identityEpoch.toString().toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(senderFingerprint.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(ciphertext)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
