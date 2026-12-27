package au.com.whiterabbit.secretsquirrels.transport.secure.carry

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One encrypted message in a form strangers' phones can carry.
 *
 * It holds no names. The [tag] lets the two people in the chat recognise it; it changes
 * daily. Anyone who already knows both people's key fingerprints (each other's contacts, or
 * the relay) could also work it out, so it hides a message from passers-by, not from them.
 * The text itself is MLS ciphertext and is checked by MLS when it is opened.
 */
class CarryParcel private constructor(
    val day: Int,
    val tag: ByteArray,
    val ciphertext: ByteArray
) {
    val bytes: ByteArray = ByteBuffer.allocate(HEADER + ciphertext.size)
        .put(VERSION).putInt(day).put(tag).putShort(ciphertext.size.toShort()).put(ciphertext)
        .array()

    val id: String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .take(16).joinToString("") { "%02x".format(it) }

    fun isFor(senderFingerprint: String, recipientFingerprint: String): Boolean =
        MessageDigest.isEqual(tag, tagFor(senderFingerprint, recipientFingerprint, day))

    fun expired(today: Int): Boolean = day.toLong() !in (today.toLong() - KEEP_DAYS)..(today.toLong() + 1)

    companion object {
        private const val VERSION: Byte = 1
        private const val TAG_BYTES = 16
        private const val HEADER = 1 + 4 + TAG_BYTES + 2
        const val MAX_CIPHERTEXT = 1024
        const val MAX_BYTES = HEADER + MAX_CIPHERTEXT
        const val KEEP_DAYS = 7
        private const val DAY_MS = 24 * 60 * 60_000L

        fun dayOf(timeMs: Long): Int = Math.floorDiv(timeMs, DAY_MS).toInt()

        fun create(
            senderFingerprint: String,
            recipientFingerprint: String,
            ciphertext: ByteArray,
            day: Int
        ): CarryParcel? {
            if (ciphertext.size !in 1..MAX_CIPHERTEXT) return null
            return CarryParcel(
                day, tagFor(senderFingerprint, recipientFingerprint, day), ciphertext.copyOf()
            )
        }

        /** Null for anything that is not exactly one well-formed parcel. */
        fun parse(bytes: ByteArray): CarryParcel? {
            if (bytes.size !in HEADER + 1..HEADER + MAX_CIPHERTEXT) return null
            val buffer = ByteBuffer.wrap(bytes)
            if (buffer.get() != VERSION) return null
            val day = buffer.getInt()
            val tag = ByteArray(TAG_BYTES).also { buffer.get(it) }
            val size = buffer.getShort().toInt()
            if (size != buffer.remaining()) return null
            return CarryParcel(day, tag, ByteArray(size).also { buffer.get(it) })
        }

        private fun tagFor(sender: String, recipient: String, day: Int): ByteArray {
            val key = MessageDigest.getInstance("SHA-256").digest(
                "ss-carry-v1|${sender.lowercase()}|${recipient.lowercase()}".toByteArray(Charsets.UTF_8)
            )
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(ByteBuffer.allocate(4).putInt(day).array()).copyOf(TAG_BYTES)
        }
    }
}
