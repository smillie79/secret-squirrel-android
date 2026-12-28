package au.com.whiterabbit.secretsquirrels.attachments

import au.com.whiterabbit.secretsquirrels.messaging.MsgKind
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * What the other phone needs to fetch and open one photo, voice note or file. It only ever
 * travels inside an end-to-end encrypted message. The servers hold the locked file and never
 * see this.
 */
data class FileTicket(
    val id: String,
    val key: String,
    /** Lets the person who received the file have the servers forget it straight away. */
    val dropKey: String,
    val parts: Int,
    val size: Int,
    val kind: String,
    val name: String,
    val mime: String,
    val seconds: Int = 0
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("key", key).put("drop", dropKey).put("parts", parts).put("size", size)
        .put("kind", kind).put("name", name).put("mime", mime).put("seconds", seconds)

    companion object {
        private val HEX32 = Regex("[0-9a-f]{32}")
        private val MIME = Regex("[a-z0-9.+-]{1,60}/[a-z0-9.+-]{1,100}")
        private val KINDS = setOf(MsgKind.PHOTO, MsgKind.FILE, MsgKind.VOICE)

        /** Null for anything out of bounds: the sender may be running a changed app. */
        fun fromJson(o: JSONObject): FileTicket? {
            val ticket = FileTicket(
                id = o.optString("id"),
                key = o.optString("key"),
                dropKey = o.optString("drop"),
                parts = o.optInt("parts"),
                size = o.optInt("size"),
                kind = o.optString("kind"),
                name = safeName(o.optString("name")),
                mime = o.optString("mime").lowercase(Locale.US).takeIf { MIME.matches(it) }
                    ?: "application/octet-stream",
                seconds = o.optInt("seconds").coerceIn(0, 300)
            )
            val keyBytes = runCatching { Base64.getDecoder().decode(ticket.key).size }.getOrDefault(0)
            val sound = HEX32.matches(ticket.id) && HEX32.matches(ticket.dropKey) && keyBytes == 32 &&
                ticket.kind in KINDS && ticket.size in 1..SharedFile.MAX_BYTES &&
                ticket.parts == SharedFile.partsFor(ticket.size + SharedFile.OVERHEAD)
            return if (sound) ticket else null
        }

        /** The name is somebody else's text: no folders, no control characters, not endless. */
        fun safeName(raw: String): String = raw
            .filter { !it.isISOControl() && it !in "/\\:*?\"<>|" && it.category != CharCategory.FORMAT }
            .trim().trimStart('.').takeLast(100)
    }
}

/** Locks a file with a key of its own before it leaves the phone. */
object SharedFile {
    const val MAX_BYTES = 20 * 1024 * 1024
    const val PART_BYTES = 192 * 1024
    private const val IV_BYTES = 12
    const val OVERHEAD = IV_BYTES + 16

    private val random = SecureRandom()

    class Locked(val ticket: FileTicket, val bytes: ByteArray)

    fun partsFor(lockedSize: Int): Int = (lockedSize + PART_BYTES - 1) / PART_BYTES

    fun part(locked: ByteArray, index: Int): ByteArray =
        locked.copyOfRange(index * PART_BYTES, minOf(locked.size, (index + 1) * PART_BYTES))

    fun lock(plain: ByteArray, kind: String, name: String, mime: String, seconds: Int): Locked {
        require(plain.size in 1..MAX_BYTES) { "File size out of range" }
        val key = ByteArray(32).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val id = hex(16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(id.toByteArray())
        val out = ByteArray(plain.size + OVERHEAD)
        iv.copyInto(out)
        cipher.doFinal(plain, 0, plain.size, out, IV_BYTES)
        val ticket = FileTicket(
            id = id,
            key = Base64.getEncoder().encodeToString(key),
            dropKey = hex(16),
            parts = partsFor(out.size),
            size = plain.size,
            kind = kind,
            name = FileTicket.safeName(name),
            mime = mime,
            seconds = seconds
        )
        key.fill(0)
        return Locked(ticket, out)
    }

    /** Null if a single bit is not what the sender locked. */
    fun unlock(ticket: FileTicket, locked: ByteArray): ByteArray? = try {
        if (locked.size != ticket.size + OVERHEAD) {
            null
        } else {
            val key = SecretKeySpec(Base64.getDecoder().decode(ticket.key), "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, locked, 0, IV_BYTES))
            cipher.updateAAD(ticket.id.toByteArray())
            cipher.doFinal(locked, IV_BYTES, locked.size - IV_BYTES)
        }
    } catch (_: Exception) {
        null
    }

    private fun hex(bytes: Int): String = ByteArray(bytes).also(random::nextBytes)
        .joinToString("") { "%02x".format(it) }
}
