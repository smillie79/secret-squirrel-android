package au.com.whiterabbit.secretsquirrels.lora

import java.io.ByteArrayOutputStream

/**
 * Secret Squirrel LoRa link layer (0.3.3 first slice).
 *
 * A LoRa packet carries at most ~230 usable bytes, so any Secret Squirrel payload is split
 * into small fragments and reassembled at the other end. Fragments are carried as opaque
 * bytes in a Meshtastic PRIVATE_APP payload (see [MeshtasticProto]).
 *
 * Frame layout (big-endian):
 *   0      'S' (0x53)
 *   1      'S' (0x53)
 *   2      version (1)
 *   3      type (1 = data)
 *   4..7   message id (uint32)
 *   8      fragment index (0-based)
 *   9      fragment count (1..MAX_FRAGMENTS)
 *   10..11 total payload length (uint16)
 *   12..   fragment bytes (<= MAX_CHUNK)
 *
 * Nothing in this file touches Android: it is unit tested on the host.
 */
object LoraProtocol {
    const val MAGIC0: Byte = 0x53
    const val MAGIC1: Byte = 0x53
    const val VERSION: Int = 1
    const val TYPE_DATA: Int = 1
    const val HEADER_LEN: Int = 12

    /** Maximum fragment payload. The Meshtastic Data.payload ceiling is 237 bytes. */
    const val MAX_CHUNK: Int = 160
    const val MAX_FRAGMENTS: Int = 32
    const val MAX_PAYLOAD: Int = 4096

    /** Unfinished messages are dropped after this long (24 hours). */
    const val DEFAULT_EXPIRY_MS: Long = 24L * 60 * 60 * 1000

    data class Frame(
        val msgId: Int,
        val index: Int,
        val count: Int,
        val totalLen: Int,
        val chunk: ByteArray
    )

    /** Splits [payload] into frames for one message id. */
    fun fragment(msgId: Int, payload: ByteArray, maxChunk: Int = MAX_CHUNK): List<ByteArray> {
        require(payload.isNotEmpty()) { "payload must not be empty" }
        require(payload.size <= MAX_PAYLOAD) { "payload too large" }
        require(maxChunk in 1..MAX_CHUNK) { "invalid chunk size" }
        val count = (payload.size + maxChunk - 1) / maxChunk
        require(count <= MAX_FRAGMENTS && count <= 255) { "payload needs too many fragments" }
        val out = ArrayList<ByteArray>(count)
        for (index in 0 until count) {
            val start = index * maxChunk
            val end = minOf(payload.size, start + maxChunk)
            val chunk = payload.copyOfRange(start, end)
            val frame = ByteArray(HEADER_LEN + chunk.size)
            frame[0] = MAGIC0
            frame[1] = MAGIC1
            frame[2] = VERSION.toByte()
            frame[3] = TYPE_DATA.toByte()
            frame[4] = (msgId ushr 24).toByte()
            frame[5] = (msgId ushr 16).toByte()
            frame[6] = (msgId ushr 8).toByte()
            frame[7] = msgId.toByte()
            frame[8] = index.toByte()
            frame[9] = count.toByte()
            frame[10] = (payload.size ushr 8).toByte()
            frame[11] = payload.size.toByte()
            System.arraycopy(chunk, 0, frame, HEADER_LEN, chunk.size)
            out.add(frame)
        }
        return out
    }

    /** Parses one frame; returns null for anything that is not a valid Secret Squirrel frame. */
    fun parse(frame: ByteArray): Frame? {
        if (frame.size < HEADER_LEN) return null
        if (frame[0] != MAGIC0 || frame[1] != MAGIC1) return null
        if (frame[2].toInt() and 0xFF != VERSION) return null
        if (frame[3].toInt() and 0xFF != TYPE_DATA) return null
        val msgId = ((frame[4].toInt() and 0xFF) shl 24) or
            ((frame[5].toInt() and 0xFF) shl 16) or
            ((frame[6].toInt() and 0xFF) shl 8) or
            (frame[7].toInt() and 0xFF)
        val index = frame[8].toInt() and 0xFF
        val count = frame[9].toInt() and 0xFF
        val totalLen = ((frame[10].toInt() and 0xFF) shl 8) or (frame[11].toInt() and 0xFF)
        if (count < 1 || count > MAX_FRAGMENTS) return null
        if (index >= count) return null
        if (totalLen < 1 || totalLen > MAX_PAYLOAD) return null
        val chunkLen = frame.size - HEADER_LEN
        if (chunkLen < 1 || chunkLen > MAX_CHUNK) return null
        return Frame(
            msgId = msgId,
            index = index,
            count = count,
            totalLen = totalLen,
            chunk = frame.copyOfRange(HEADER_LEN, frame.size)
        )
    }

    /**
     * Reassembles fragmented messages. Out-of-order and duplicate fragments are tolerated;
     * a message that does not complete within [expiryMs] is dropped.
     */
    class Reassembler(
        private val expiryMs: Long = DEFAULT_EXPIRY_MS,
        private val maxPending: Int = 64
    ) {
        private data class Partial(
            val count: Int,
            val totalLen: Int,
            val chunks: Array<ByteArray?>,
            var updatedAt: Long
        )

        private val partials = LinkedHashMap<Int, Partial>()

        @Synchronized
        fun accept(frame: ByteArray, nowMs: Long): ByteArray? {
            prune(nowMs)
            val parsed = parse(frame) ?: return null
            var partial = partials[parsed.msgId]
            if (partial == null || partial.count != parsed.count || partial.totalLen != parsed.totalLen) {
                if (partial == null && partials.size >= maxPending) {
                    val oldest = partials.entries.minByOrNull { it.value.updatedAt }?.key ?: return null
                    partials.remove(oldest)
                }
                partial = Partial(parsed.count, parsed.totalLen, arrayOfNulls(parsed.count), nowMs)
                partials[parsed.msgId] = partial
            }
            partial.updatedAt = nowMs
            if (partial.chunks[parsed.index] != null) return null // duplicate fragment
            partial.chunks[parsed.index] = parsed.chunk
            if (partial.chunks.any { it == null }) return null
            val buffer = ByteArrayOutputStream(parsed.totalLen)
            for (chunk in partial.chunks) buffer.write(chunk!!)
            partials.remove(parsed.msgId)
            val payload = buffer.toByteArray()
            if (payload.size != parsed.totalLen) return null
            return payload
        }

        @Synchronized
        fun prune(nowMs: Long) {
            val iterator = partials.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowMs - entry.value.updatedAt > expiryMs) iterator.remove()
            }
        }

        @Synchronized
        fun pendingCount(): Int = partials.size
    }
}
