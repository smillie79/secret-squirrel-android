package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy
import au.com.whiterabbit.secretsquirrels.transport.secure.hopping.Bearer

/**
 * Unified transport seam for the secure message layer.
 *
 * MlsMessaging only produces opaque [MlsEnvelope]s; the bearer adapters below decide
 * how an envelope travels (nearby phone-to-phone, internet relay, LoRa radio, or a
 * future HF/satellite bearer). An adapter never sees plaintext or MLS keys.
 */
internal data class EnvelopeContext(
    val context: Context,
    val session: MlsMessaging,
    val handle: String,
    val envelope: MlsEnvelope,
    val isControlReceipt: Boolean,
    val policy: SecureRoutePolicy,
    val nowMs: Long
)

/** What happened when an adapter was offered one envelope. */
internal enum class TransportOutcome {
    /** Relayed or handed to a radio (the adapter updated the outbox/ledger). */
    ACCEPTED,

    /** Placed in the nearby carry bag; delivery is not confirmed yet. */
    HANDED_OFF,

    /** Waiting for a nearby opportunity or retry window. */
    WAITING,

    /** Not usable for this envelope right now. */
    UNAVAILABLE
}

internal data class TransportCapabilities(
    val bearer: Bearer,
    val label: String,
    val maxCiphertextBytes: Int,
    val supportsGroups: Boolean,
    val supportsControl: Boolean,
    val supportsStoreAndForward: Boolean,
    val usesInternet: Boolean,
    val available: Boolean
)

internal interface EnvelopeTransport {
    val capabilities: TransportCapabilities
    fun send(context: EnvelopeContext): TransportOutcome
}

/** Small adapter wrapper used by SecureTextTransportImpl's concrete send paths. */
internal class LambdaEnvelopeTransport(
    override val capabilities: TransportCapabilities,
    private val block: (EnvelopeContext) -> TransportOutcome
) : EnvelopeTransport {
    override fun send(context: EnvelopeContext): TransportOutcome = block(context)
}
