package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

/** Result of clamping a logical hop slot to a whole number of slots for one frame. */
data class DwellClamp(
    val hopPeriodMs: Long,
    val slotsPerHop: Long,
    val maxHopRateHz: Double
)

/**
 * Frame airtime and dwell arithmetic shared by the channel-agility engine.
 *
 * LoRa airtime uses the Semtech AN1200.13 formula (the same formula used by the
 * SX127x/SX126x datasheets): the frame occupies one channel for its whole time
 * on air plus a guard for retuning and transmit/receive turnaround.
 */
object RadioFrames {
    const val DEFAULT_GUARD_MS = 75L

    /** Symbol duration in milliseconds: 2^SF / BW(kHz). */
    fun loraSymbolMs(spreadFactor: Int, bandwidthKhz: Int): Double {
        require(spreadFactor in 5..12) { "spread factor must be 5..12" }
        require(bandwidthKhz in listOf(125, 250, 500)) {
            "bandwidth must be 125, 250 or 500 kHz"
        }
        return (1 shl spreadFactor).toDouble() / bandwidthKhz.toDouble()
    }

    /**
     * Semtech AN1200.13 time on air in milliseconds.
     *
     * n_payload = 8 + max(ceil((8*PL - 4*SF + 28 + 16*CRC - 20*IH) /
     *                          (4*(SF - 2*DE))) * (CR + 4), 0)
     * T_air = (n_preamble + 4.25 + n_payload) * T_sym
     *
     * Low-data-rate optimization is applied automatically when the symbol time
     * is over 16 ms (SF11/SF12 at 125 kHz, SF12 at 250 kHz) unless overridden.
     */
    fun loraTimeOnAirMs(
        payloadBytes: Int,
        spreadFactor: Int,
        bandwidthKhz: Int,
        codingRateDenominator: Int = 5,
        preambleSymbols: Int = 8,
        explicitHeader: Boolean = true,
        crc: Boolean = true,
        lowDataRateOptimize: Boolean? = null
    ): Double {
        require(payloadBytes in 1..255) { "LoRa payload must be 1..255 bytes" }
        require(codingRateDenominator in 5..8) { "coding rate must be 4/5..4/8" }
        require(preambleSymbols in 1..65535) { "preamble symbols out of range" }
        val symbolMs = loraSymbolMs(spreadFactor, bandwidthKhz)
        val de = lowDataRateOptimize ?: (symbolMs > 16.0)
        val cr = codingRateDenominator - 4
        val crcBits = if (crc) 16.0 else 0.0
        val implicitHeader = if (explicitHeader) 0.0 else 1.0
        val numerator =
            8.0 * payloadBytes - 4.0 * spreadFactor + 28.0 + crcBits - 20.0 * implicitHeader
        val denominator = 4.0 * (spreadFactor - if (de) 2 else 0)
        val blocks = maxOf(0.0, kotlin.math.ceil(numerator / denominator))
        val payloadSymbols = 8.0 + blocks * (cr + 4).toDouble()
        val preambleSymbolsWithSync = preambleSymbols + 4.25
        return (preambleSymbolsWithSync + payloadSymbols) * symbolMs
    }

    /** Clamp a logical slot clock to whole slots that hold a frame plus guard. */
    fun dwell(
        slotMs: Long,
        frameAirtimeMs: Double,
        guardMs: Long = DEFAULT_GUARD_MS
    ): DwellClamp {
        require(slotMs > 0) { "slot must be positive" }
        require(guardMs >= 0) { "guard must not be negative" }
        val neededMs = frameAirtimeMs + guardMs
        val slots = kotlin.math.ceil(neededMs / slotMs.toDouble()).toLong().coerceAtLeast(1L)
        val hopPeriodMs = slots * slotMs
        return DwellClamp(
            hopPeriodMs = hopPeriodMs,
            slotsPerHop = slots,
            maxHopRateHz = 1000.0 / hopPeriodMs.toDouble()
        )
    }
}
