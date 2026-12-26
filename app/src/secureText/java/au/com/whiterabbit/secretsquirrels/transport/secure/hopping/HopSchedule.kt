package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** A shared bitmap of channels currently skipped. Supports up to 64 channels. */
data class ChannelMask(val channelCount: Int, val bits: Long = 0L) {
    init {
        require(channelCount in 1..64) { "channel count must be 1..64" }
    }

    fun isMasked(channel: Int): Boolean {
        require(channel in 0 until channelCount) { "channel out of range" }
        return ((bits ushr channel) and 1L) == 1L
    }

    fun withChannel(channel: Int, masked: Boolean = true): ChannelMask {
        require(channel in 0 until channelCount) { "channel out of range" }
        val bit = 1L shl channel
        return copy(bits = if (masked) bits or bit else bits and bit.inv())
    }

    val maskedCount: Int get() = java.lang.Long.bitCount(bits)
    val allMasked: Boolean get() = maskedCount >= channelCount
}

/**
 * Keyed channel schedule for the hopping engine.
 *
 * Both ends derive the same channel from the MLS epoch hop key (see
 * `MlsClient::group_hop_key`) and a shared hop index; no schedule is sent over
 * the air. Output is 63-bit HMAC-SHA256 with rejection sampling to remove
 * modulo bias, and an optional shared [ChannelMask] skips known-bad channels.
 */
object HopSchedule {
    private const val CHANNEL_LABEL = "ss-hop-v1"
    private const val OFFSET_LABEL = "ss-hop-offset-v1"

    fun channelFor(
        hopIndex: Long,
        channelCount: Int,
        key: ByteArray,
        mask: ChannelMask? = null
    ): Int {
        require(channelCount in 1..64) { "channel count must be 1..64" }
        require(key.size >= 16) { "hop key must be at least 16 bytes" }
        require(mask == null || mask.channelCount == channelCount) {
            "channel mask does not match channel count"
        }
        val activeMask = mask?.takeIf { !it.allMasked }
        val maxAttempts = if (activeMask == null) 1 else channelCount * 4
        for (ordinal in 0 until maxAttempts) {
            val candidate = candidateFor(hopIndex, channelCount, key, ordinal.toLong())
            if (activeMask == null || !activeMask.isMasked(candidate)) return candidate
        }
        return candidateFor(hopIndex, channelCount, key, 0L)
    }

    /** Deterministic per-window transmit offset in milliseconds, or 0 when there is no slack. */
    fun txOffsetMs(
        hopIndex: Long,
        offsetKey: ByteArray,
        windowMs: Long,
        airtimeMs: Long
    ): Long {
        require(offsetKey.size >= 16) { "offset key must be at least 16 bytes" }
        val slack = windowMs - airtimeMs
        if (slack <= 0) return 0L
        val raw = prf63(offsetKey, OFFSET_LABEL, hopIndex, 0L)
        return raw % (slack + 1L)
    }

    private fun candidateFor(
        hopIndex: Long,
        channelCount: Int,
        key: ByteArray,
        ordinal: Long
    ): Int {
        var rejection = 0L
        val limit = (Long.MAX_VALUE / channelCount.toLong()) * channelCount.toLong()
        while (true) {
            val nonce = (ordinal shl 32) or (rejection and 0xFFFFFFFFL)
            val raw = prf63(key, CHANNEL_LABEL, hopIndex, nonce)
            if (raw < limit) return (raw % channelCount.toLong()).toInt()
            rejection++
        }
    }

    /** 63-bit non-negative HMAC-SHA256 output over label || hopIndex || nonce. */
    private fun prf63(key: ByteArray, label: String, hopIndex: Long, nonce: Long): Long {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(label.toByteArray(Charsets.UTF_8))
        mac.update(ByteBuffer.allocate(16).putLong(hopIndex).putLong(nonce).array())
        val digest = mac.doFinal()
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (digest[index].toLong() and 0xFFL)
        }
        return value ushr 1
    }
}
