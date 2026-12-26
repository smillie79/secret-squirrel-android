package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

/**
 * Logical hop clock: divides time into slots counted from a shared anchor.
 *
 * The 1–106 Hz range is the scheduler bound. It does not mean every bearer
 * changes RF channel that fast: a frame-based radio holds one channel for at
 * least one frame airtime (see [RadioFrames.dwell]). HF hopping uses slow
 * channel agility (order 0.1–1 Hz) in the beta design.
 */
class HopClock(val anchorMs: Long, val rateHz: Int = DEFAULT_RATE_HZ) {
    init {
        require(rateHz in MIN_RATE_HZ..MAX_RATE_HZ) {
            "hop rate must be $MIN_RATE_HZ..$MAX_RATE_HZ Hz"
        }
    }

    fun slotIndex(nowMs: Long): Long = slotIndex(nowMs, anchorMs, rateHz)

    fun slotDurationMs(): Double = 1000.0 / rateHz.toDouble()

    /** Maximum symmetric clock error (ms) before two ends disagree on a slot. */
    fun clockToleranceMs(): Double = slotDurationMs() / 2.0

    companion object {
        const val MIN_RATE_HZ = 1
        const val MAX_RATE_HZ = 106
        const val DEFAULT_RATE_HZ = 1

        fun slotIndex(nowMs: Long, anchorMs: Long, rateHz: Int): Long {
            require(rateHz in MIN_RATE_HZ..MAX_RATE_HZ) {
                "hop rate must be $MIN_RATE_HZ..$MAX_RATE_HZ Hz"
            }
            return Math.floorDiv((nowMs - anchorMs) * rateHz.toLong(), 1000L)
        }
    }
}
