package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy

/** A transport bearer the router can choose. HF is a beta placeholder in 0.4.2. */
enum class Bearer { P2P, INTERNET, LORA, HF }

data class RouteChoice(val bearer: Bearer, val score: Double, val reason: String)

/** How an outbox envelope should be attempted at flush time under the current policy. */
enum class OutboxDispatch {
    P2P_THEN_RELAY,
    RELAY_ONLY,
    LORA_THEN_RELAY,
    RELAY_THEN_LORA
}

/**
 * Pure bearer-selection policy.
 *
 * - P2P is nearby phone-to-phone carrying over Bluetooth. It is the first choice under
 *   P2P_FIRST for short one-to-one application messages that fit a carry parcel; the
 *   internet relay is the failsafe when no nearby delivery happens in time.
 * - INTERNET covers both Wi-Fi and mobile data; Android's network layer picks
 *   between them and the relay client sees one path. Top Secret keeps this path
 *   Tor-only and suppresses every nearby or LoRa fallback.
 * - LORA is eligible only for short one-to-one application text between
 *   already-paired devices over the connected LoRa radio.
 * - HF is a beta placeholder: never selected by live code until an HF radio
 *   stack exists; the API is here for tests and the beta design.
 */
object BearerRouter {
    const val MAX_LORA_TEXT_BYTES = 2048
    const val MAX_CARRY_CIPHERTEXT_BYTES = 1024
    const val KIND_APPLICATION = "application"

    fun loraEligible(kind: String, isGroup: Boolean, plaintextBytes: Int): Boolean {
        if (kind != KIND_APPLICATION) return false
        if (isGroup) return false
        return plaintextBytes in 1..MAX_LORA_TEXT_BYTES
    }

    fun p2pEligible(kind: String, isGroup: Boolean, ciphertextBytes: Int): Boolean {
        if (kind != KIND_APPLICATION) return false
        if (isGroup) return false
        return ciphertextBytes in 1..MAX_CARRY_CIPHERTEXT_BYTES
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
        hfEligible: Boolean = false,
        p2pAvailable: Boolean = false,
        p2pEligible: Boolean = false,
        torOnly: Boolean = false
    ): Bearer {
        if (torOnly) return Bearer.INTERNET
        return when (policy) {
            SecureRoutePolicy.INTERNET_ONLY -> Bearer.INTERNET
            SecureRoutePolicy.P2P_FIRST -> when {
                p2pAvailable && p2pEligible -> Bearer.P2P
                internetAvailable -> Bearer.INTERNET
                loraConnected && loraEligible -> Bearer.LORA
                else -> Bearer.INTERNET
            }
            SecureRoutePolicy.PREFER_LORA ->
                if (loraConnected && loraEligible) Bearer.LORA else Bearer.INTERNET
            SecureRoutePolicy.AUTO -> when {
                internetAvailable -> Bearer.INTERNET
                loraConnected && loraEligible -> Bearer.LORA
                hfAvailable && hfEligible -> Bearer.HF
                else -> Bearer.INTERNET
            }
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
        hfQuality: Double = 0.5,
        p2pAvailable: Boolean = false,
        p2pEligible: Boolean = false,
        p2pQuality: Double = 0.5,
        torOnly: Boolean = false
    ): List<RouteChoice> {
        val internetScore =
            (0.80 + 0.20 * internetQuality.coerceIn(0.0, 1.0) - if (internetMetered) 0.10 else 0.0)
                .coerceIn(0.0, 1.0)
        val loraScore = (0.55 + 0.35 * loraQuality.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        val hfScore = (0.40 + 0.35 * hfQuality.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        val p2pScore = (0.70 + 0.30 * p2pQuality.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        val internet = RouteChoice(Bearer.INTERNET, internetScore, "internet bearer")
        val lora = RouteChoice(Bearer.LORA, loraScore, "LoRa radio connected")
        val hf = RouteChoice(Bearer.HF, hfScore, "HF beta placeholder")
        val p2p = RouteChoice(Bearer.P2P, p2pScore, "nearby phone carrying")

        if (torOnly) return listOf(internet)

        val choices = ArrayList<RouteChoice>(4)
        when (policy) {
            SecureRoutePolicy.INTERNET_ONLY -> choices.add(internet)
            SecureRoutePolicy.P2P_FIRST -> {
                if (p2pAvailable && p2pEligible) choices.add(p2p)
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
     * by [loraEligible]. Top Secret (torOnly) never falls back.
     */
    fun canFallbackToLoRa(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        loraEligible: Boolean,
        torOnly: Boolean = false
    ): Boolean = !torOnly && loraEligible && loraConnected && policy != SecureRoutePolicy.INTERNET_ONLY

    /**
     * Flush-time route decision using the *current* preference rather than only
     * the route stored when the envelope was queued.
     *
     * - INTERNET_ONLY and Top Secret always return [OutboxDispatch.RELAY_ONLY];
     *   the radio and nearby bag are never used.
     * - P2P_FIRST offers eligible one-to-one texts to nearby carrying first;
     *   the transport waits a short grace period, then uses the relay failsafe
     *   and finally LoRa if the relay cannot be reached.
     * - A disconnected radio or an ineligible envelope (group chat, oversize,
     *   non-application) stays on the relay.
     * - Control receipts follow a queued LoRa route only while the current policy
     *   permits LoRa; receipts queued for the internet stay on the relay.
     * - PREFER_LORA tries LoRa first for eligible texts; AUTO tries the relay
     *   first and falls back to LoRa only for eligible texts.
     */
    fun outboxDispatch(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        loraEligible: Boolean,
        isControlReceipt: Boolean,
        queuedOnLoRa: Boolean,
        p2pAvailable: Boolean = false,
        p2pEligible: Boolean = false,
        torOnly: Boolean = false
    ): OutboxDispatch {
        if (torOnly) return OutboxDispatch.RELAY_ONLY
        if (policy == SecureRoutePolicy.INTERNET_ONLY) return OutboxDispatch.RELAY_ONLY
        if (policy == SecureRoutePolicy.P2P_FIRST) {
            if (p2pAvailable && p2pEligible) return OutboxDispatch.P2P_THEN_RELAY
            return if (loraConnected && loraEligible) {
                OutboxDispatch.RELAY_THEN_LORA
            } else {
                OutboxDispatch.RELAY_ONLY
            }
        }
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
            SecureRoutePolicy.P2P_FIRST -> OutboxDispatch.RELAY_THEN_LORA
            SecureRoutePolicy.INTERNET_ONLY -> OutboxDispatch.RELAY_ONLY
        }
    }

    /** Queue-time route choice for a secure text; the transport rechecks current policy before radio use. */
    fun routeForText(
        policy: SecureRoutePolicy,
        loraConnected: Boolean,
        plaintextBytes: Int,
        kind: String = KIND_APPLICATION,
        isGroup: Boolean = false,
        p2pAvailable: Boolean = false,
        p2pEligible: Boolean = false,
        torOnly: Boolean = false
    ): Bearer = primary(
        policy = policy,
        loraConnected = loraConnected,
        loraEligible = loraEligible(kind, isGroup, plaintextBytes),
        internetAvailable = true,
        p2pAvailable = p2pAvailable,
        p2pEligible = p2pEligible,
        torOnly = torOnly
    )
}
