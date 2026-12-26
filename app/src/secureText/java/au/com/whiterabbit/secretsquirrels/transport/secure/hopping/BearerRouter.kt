package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy

/** A transport bearer the router can choose. HF is a beta placeholder in 0.4.2. */
enum class Bearer { INTERNET, LORA, HF }

data class RouteChoice(val bearer: Bearer, val score: Double, val reason: String)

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

    /** Queue-time route choice for a secure text; AUTO queues INTERNET and fails over later. */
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
