package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy

/** A transport bearer the router can choose. HF is a beta placeholder in 0.4.2. */
enum class Bearer { INTERNET, LORA, HF }

data class RouteChoice(val bearer: Bearer, val score: Double, val reason: String)

/** How an outbox envelope should be attempted at flush time under the current policy. */
enum class OutboxDispatch {
    RELAY_ONLY,
    LORA_THEN_RELAY,
    RELAY_THEN_LORA
}

/**
 * Pure bearer-selection policy.
 *
 * - INTERNET covers both Wi-Fi and mobile data; Android's network layer picks
 *   between them and the relay client sees one path.
 * - LORA is eligible only for short one-to-one application text between
 *   already-paired devices over the connected LoRa radio.
 * - HF is a beta placeholder: never selected by live code until an HF radio
 *   stack exists; the API is here for tests and the beta design.
 *
 * In AUTO mode the queue-time choice is INTERNET; if the relay send fails and a
 * LoRa radio is connected, the outbox flushes the application envelope over
 * LoRa with the same ciphertext (see the transport).
 */
object BearerRouter {
    const val MAX_LORA_TEXT_BYTES = 2048
    const val KIND_APPLICATION = "application"

    fun loraEligible(kind: String, isGroup: Boolean, plaintextBytes: Int): Boolean {
        if (kind != KIND_APPLICATION) return false
        if (isGroup) return false
        return plaintextBytes in 1..MAX_LORA_TEXT_BYTES
    }

    fun hfEligible(kind: String, isGroup: Boolean, plaintextBytes: Int): Boolean {
        // Beta placeholder: no live HF stack yet, no payload limit established.
        return false
    }

    fun primary(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        loraEligible: Boolean,
        internetAvailable: Boolean = true,
        hfAvailable: Boolean = false,
        hfEligible: Boolean = false
    ): Bearer = when (policy) {
        SecureRoutePolicy.INTERNET_ONLY -> Bearer.INTERNET
        SecureRoutePolicy.PREFER_LORA ->
            if (loraConnected && loraEligible) Bearer.LORA else Bearer.INTERNET
        SecureRoutePolicy.AUTO -> when {
            internetAvailable -> Bearer.INTERNET
            loraConnected && loraEligible -> Bearer.LORA
            hfAvailable && hfEligible -> Bearer.HF
            else -> Bearer.INTERNET
        }
    }

    /**
     * Ordered choices for one envelope, best first. The transport sends on the
     * first and fails over down the list.
     */
    fun orderedChoices(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        loraEligible: Boolean,
        internetAvailable: Boolean = true,
        internetMetered: Boolean = false,
        internetQuality: Double = 0.5,
        loraQuality: Double = 0.5,
        hfAvailable: Boolean = false,
        hfEligible: Boolean = false,
        hfQuality: Double = 0.5
    ): List<RouteChoice> {
        val internetScore =
            (0.80 + 0.20 * internetQuality.coerceIn(0.0, 1.0) - if (internetMetered) 0.10 else 0.0)
                .coerceIn(0.0, 1.0)
        val loraScore = (0.55 + 0.35 * loraQuality.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        val hfScore = (0.40 + 0.35 * hfQuality.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        val internet = RouteChoice(Bearer.INTERNET, internetScore, "internet bearer")
        val lora = RouteChoice(Bearer.LORA, loraScore, "LoRa radio connected")
        val hf = RouteChoice(Bearer.HF, hfScore, "HF beta placeholder")

        val choices = ArrayList<RouteChoice>(3)
        when (policy) {
            SecureRoutePolicy.INTERNET_ONLY -> choices.add(internet)
            SecureRoutePolicy.PREFER_LORA -> {
                if (loraConnected && loraEligible) choices.add(lora)
                choices.add(internet)
            }
            SecureRoutePolicy.AUTO -> {
                if (internetAvailable) {
                    choices.add(internet)
                    if (loraConnected && loraEligible) choices.add(lora)
                    if (hfAvailable && hfEligible) choices.add(hf)
                } else {
                    if (loraConnected && loraEligible) choices.add(lora)
                    if (hfAvailable && hfEligible) choices.add(hf)
                    choices.add(internet)
                }
            }
        }
        return choices
    }

    /**
     * True when an internet-queued one-to-one text may fall back to LoRa on relay failure.
     * INTERNET_ONLY never falls back to LoRa; group chats and ineligible texts are excluded
     * by [loraEligible].
     */
    fun canFallbackToLoRa(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        loraEligible: Boolean
    ): Boolean = loraEligible && loraConnected && policy != SecureRoutePolicy.INTERNET_ONLY

    /**
     * Flush-time route decision using the *current* preference rather than only
     * the route stored when the envelope was queued.
     *
     * - INTERNET_ONLY always returns [OutboxDispatch.RELAY_ONLY]; the radio is
     *   never used, including for messages queued earlier under Prefer LoRa.
     * - A disconnected radio or an ineligible envelope (group chat, oversize,
     *   non-application) stays on the relay.
     * - Control receipts (no ledger row) follow a queued LoRa route only while
     *   the current policy permits LoRa; receipts queued for the internet stay
     *   on the relay.
     * - PREFER_LORA tries LoRa first for eligible texts; AUTO tries the relay
     *   first and falls back to LoRa only for eligible texts.
     */
    fun outboxDispatch(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        loraEligible: Boolean,
        isControlReceipt: Boolean,
        queuedOnLoRa: Boolean
    ): OutboxDispatch {
        if (policy == SecureRoutePolicy.INTERNET_ONLY) return OutboxDispatch.RELAY_ONLY
        if (!loraConnected) return OutboxDispatch.RELAY_ONLY
        if (isControlReceipt) {
            return if (queuedOnLoRa) {
                OutboxDispatch.LORA_THEN_RELAY
            } else {
                OutboxDispatch.RELAY_ONLY
            }
        }
        if (!loraEligible) return OutboxDispatch.RELAY_ONLY
        return when (policy) {
            SecureRoutePolicy.PREFER_LORA -> OutboxDispatch.LORA_THEN_RELAY
            SecureRoutePolicy.AUTO -> OutboxDispatch.RELAY_THEN_LORA
            SecureRoutePolicy.INTERNET_ONLY -> OutboxDispatch.RELAY_ONLY
        }
    }

    /** Queue-time route choice for a secure text; the transport rechecks current policy before radio use. */
    fun routeForText(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        plaintextBytes: Int,
        kind: String = KIND_APPLICATION,
        isGroup: Boolean = false
    ): Bearer = primary(
        policy = policy,
        loraConnected = loraConnected,
        loraEligible = loraEligible(kind, isGroup, plaintextBytes),
        internetAvailable = true
    )
}
