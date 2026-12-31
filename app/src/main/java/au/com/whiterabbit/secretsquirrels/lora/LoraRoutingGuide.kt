package au.com.whiterabbit.secretsquirrels.lora

/** Plain-English explanation of the LoRa firmware's routing behaviour. */
data class LoraRoutingInfo(val title: String, val body: String)

/**
 * Secret Squirrel talks to Meshtastic and MeshCore radios over Bluetooth; the routing
 * rules belong to that firmware. This guide states which one is in use and what it
 * means for battery, range and reliability, so a connected radio is never mistaken for
 * a guarantee.
 */
object LoraRoutingGuide {
    fun forKind(kind: String): LoraRoutingInfo = when (kind) {
        LoraRadio.KIND_MESHCORE -> LoraRoutingInfo(
            "MeshCore companion",
            "Your phone is a companion, not a repeater, so it does not forward other " +
                "people's messages. Repeaters extend the network; the first message to " +
                "someone finds a path and later messages follow it. Delivery depends on " +
                "repeaters being in range."
        )
        LoraRadio.KIND_MESHTASTIC -> LoraRoutingInfo(
            "Meshtastic mesh",
            "Meshtastic nodes relay for each other. That helps messages travel further, " +
                "but busy areas can slow things down and forwarding uses extra battery. " +
                "Hop limits are small by default and a weak node can block a better one."
        )
        else -> LoraRoutingInfo(
            "LoRa routing",
            "Meshtastic lets every node relay for others. MeshCore separates companion " +
                "phones from repeaters and learns a path after the first message. Connect " +
                "a radio to see which mode is active."
        )
    }
}
