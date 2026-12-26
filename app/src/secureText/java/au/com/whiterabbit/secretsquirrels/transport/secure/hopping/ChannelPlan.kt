package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

/**
 * Logical channel set for the HF beta hopping engine.
 *
 * This is deliberately frequency-agnostic: the actual HF channels must be
 * chosen inside a licensed band plan (ACMA apparatus/amateur allocation as
 * applicable). The evenly spaced helper exists for host simulation and tests
 * only and must not be treated as a transmit plan.
 */
data class ChannelPlan(
    val name: String,
    val channelCount: Int,
    val bandLowHz: Long = HF_LOW_HZ,
    val bandHighHz: Long = HF_HIGH_HZ
) {
    init {
        require(channelCount in 1..64) { "channel count must be 1..64" }
        require(bandLowHz in HF_LOW_HZ..HF_HIGH_HZ) { "band low edge must be inside HF" }
        require(bandHighHz in HF_LOW_HZ..HF_HIGH_HZ) { "band high edge must be inside HF" }
        require(bandLowHz < bandHighHz) { "band must have positive width" }
    }

    /** Evenly spaced test frequency; use licensed frequencies in production. */
    fun centerFrequencyHz(channel: Int): Long {
        require(channel in 0 until channelCount) { "channel out of range" }
        if (channelCount == 1) return (bandLowHz + bandHighHz) / 2L
        val span = bandHighHz - bandLowHz
        return bandLowHz + span * channel.toLong() / (channelCount - 1).toLong()
    }

    companion object {
        const val HF_LOW_HZ = 3_000_000L
        const val HF_HIGH_HZ = 30_000_000L

        /** Beta placeholder plan; live HF hopping waits on the HF radio stack. */
        fun hfBeta(channelCount: Int = 8): ChannelPlan =
            ChannelPlan(name = "HF beta", channelCount = channelCount)
    }
}

/** HF-first hopping constants for the 0.4.2 beta groundwork. */
object HfHoppingBeta {
    const val BETA = true
    const val DEFAULT_HOP_RATE_HZ = 1
    const val DEFAULT_CHANNEL_COUNT = 8
    val DEFAULT_PLAN: ChannelPlan = ChannelPlan.hfBeta(DEFAULT_CHANNEL_COUNT)
}
