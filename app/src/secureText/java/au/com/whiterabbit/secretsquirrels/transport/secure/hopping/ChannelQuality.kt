package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

/** Plain snapshot of one channel's quality state. */
data class ChannelStats(
    val channel: Int,
    val samples: Int,
    val successRate: Double,
    val snrEwmaDb: Double?,
    val consecutiveFailures: Int,
    val maskedUntilMs: Long
)

/**
 * Per-channel signal-quality tracking for the hopping engine.
 *
 * Every observed frame updates an EWMA success rate and, when available, an
 * EWMA SNR. A channel with repeated failures and a poor success rate is masked
 * for [maskDurationMs] and skipped by [HopSchedule] when both ends share the
 * mask. A masked channel returns automatically after the mask expires.
 */
class ChannelQualityTracker(
    val channelCount: Int,
    private val alpha: Double = 0.2,
    private val maskFailureThreshold: Int = 3,
    private val maskDurationMs: Long = DEFAULT_MASK_MS
) {
    private class MutableChannel {
        var samples: Int = 0
        var successRate: Double = 0.5
        var snrEwmaDb: Double? = null
        var consecutiveFailures: Int = 0
        var maskedUntilMs: Long = 0L
    }

    private val channels = Array(channelCount) { MutableChannel() }

    init {
        require(channelCount in 1..64) { "channel count must be 1..64" }
        require(alpha > 0.0 && alpha <= 1.0) { "alpha must be (0, 1]" }
        require(maskFailureThreshold >= 1) { "failure threshold must be >= 1" }
        require(maskDurationMs > 0) { "mask duration must be positive" }
    }

    fun record(channel: Int, success: Boolean, snrDb: Double? = null, nowMs: Long = 0L) {
        require(channel in 0 until channelCount) { "channel out of range" }
        val state = channels[channel]
        expireIfNeeded(state, nowMs)
        state.samples++
        val sample = if (success) 1.0 else 0.0
        state.successRate =
            if (state.samples == 1) sample else state.successRate + alpha * (sample - state.successRate)
        if (snrDb != null) {
            val previous = state.snrEwmaDb
            state.snrEwmaDb = if (previous == null) snrDb else previous + alpha * (snrDb - previous)
        }
        if (success) {
            state.consecutiveFailures = 0
        } else {
            state.consecutiveFailures++
            if (state.consecutiveFailures >= maskFailureThreshold && state.successRate <= MASK_SUCCESS_THRESHOLD) {
                state.maskedUntilMs = nowMs + maskDurationMs
            }
        }
    }

    fun score(channel: Int, nowMs: Long = 0L): Double {
        require(channel in 0 until channelCount) { "channel out of range" }
        val state = channels[channel]
        expireIfNeeded(state, nowMs)
        if (state.maskedUntilMs > nowMs) return 0.0
        if (state.samples == 0) return NEUTRAL_SCORE
        val snrScore = state.snrEwmaDb?.let { ((it + 20.0) / 35.0).coerceIn(0.0, 1.0) } ?: 0.5
        return (0.7 * state.successRate + 0.3 * snrScore).coerceIn(0.0, 1.0)
    }

    fun isMasked(channel: Int, nowMs: Long = 0L): Boolean {
        require(channel in 0 until channelCount) { "channel out of range" }
        val state = channels[channel]
        expireIfNeeded(state, nowMs)
        return state.maskedUntilMs > nowMs
    }

    fun mask(nowMs: Long = 0L): ChannelMask {
        var bits = 0L
        for (channel in 0 until channelCount) {
            expireIfNeeded(channels[channel], nowMs)
            if (channels[channel].maskedUntilMs > nowMs) bits = bits or (1L shl channel)
        }
        return ChannelMask(channelCount, bits)
    }

    fun stats(channel: Int): ChannelStats {
        require(channel in 0 until channelCount) { "channel out of range" }
        val state = channels[channel]
        return ChannelStats(
            channel = channel,
            samples = state.samples,
            successRate = state.successRate,
            snrEwmaDb = state.snrEwmaDb,
            consecutiveFailures = state.consecutiveFailures,
            maskedUntilMs = state.maskedUntilMs
        )
    }

    fun reset() {
        for (channel in 0 until channelCount) channels[channel] = MutableChannel()
    }

    private fun expireIfNeeded(state: MutableChannel, nowMs: Long) {
        if (state.maskedUntilMs > 0L && nowMs >= state.maskedUntilMs) {
            state.maskedUntilMs = 0L
            state.consecutiveFailures = 0
            state.samples = 0
            state.successRate = 0.5
            state.snrEwmaDb = null
        }
    }

    companion object {
        const val DEFAULT_MASK_MS = 10 * 60 * 1000L
        const val MASK_SUCCESS_THRESHOLD = 0.35
        const val NEUTRAL_SCORE = 0.5
    }
}
