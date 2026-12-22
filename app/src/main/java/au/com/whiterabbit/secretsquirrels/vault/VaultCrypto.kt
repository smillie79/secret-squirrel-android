package au.com.whiterabbit.secretsquirrels.vault

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JVM envelope crypto for the local vault (no Android dependencies, so it is
 * unit-testable).
 *
 * Layout:
 *  - A random 256-bit data key (DEK) encrypts the vault JSON and every media file.
 *  - Without app lock, the DEK is stored as-is inside the envelope.
 *  - With app lock, the DEK is wrapped with a key derived from the PIN
 *    (PBKDF2-HMAC-SHA256), so the vault cannot be opened without the PIN.
 *  - VaultStore then seals the whole envelope again with the Android Keystore key,
 *    so the file is bound to this device as well.
 *
 * Changing or removing the PIN only re-wraps the DEK; media does not need re-encrypting.
 */
object VaultCrypto {
    /** Stored per vault, so it can be raised later without breaking existing vaults. */
    const val PIN_ITERATIONS = 310_000
    const val MIN_PIN_ITERATIONS = 100_000
    private const val MAX_PIN_ITERATIONS = 10_000_000

    const val DATA_KEY_BYTES = 32
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val ENVELOPE_FORMAT = 1
    private const val MODE_PLAIN_KEY = 0
    private const val MODE_PIN_WRAPPED = 1

    val AAD_VAULT = "ss-vault-v2".toByteArray(Charsets.UTF_8)
    val AAD_DATA_KEY = "ss-dek-v2".toByteArray(Charsets.UTF_8)
    fun aadMedia(id: String): ByteArray = "ss-media-v2:$id".toByteArray(Charsets.UTF_8)

    private val random = SecureRandom()

    fun newDataKey(): ByteArray = ByteArray(DATA_KEY_BYTES).also { random.nextBytes(it) }
    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { random.nextBytes(it) }

    fun derivePinKey(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        require(iterations in MIN_PIN_ITERATIONS..MAX_PIN_ITERATIONS) { "bad iteration count" }
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, DATA_KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    /** AES-256-GCM. Output: [ivLen][iv][ciphertext+tag]. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plain)
        val out = ByteArray(1 + IV_BYTES + ct.size)
        out[0] = IV_BYTES.toByte()
        System.arraycopy(iv, 0, out, 1, IV_BYTES)
        System.arraycopy(ct, 0, out, 1 + IV_BYTES, ct.size)
        return out
    }

    /** Throws AEADBadTagException on a wrong key, wrong AAD or tampered data. */
    fun open(key: ByteArray, blob: ByteArray, aad: ByteArray): ByteArray {
        require(blob.size >= 1 + IV_BYTES + TAG_BITS / 8) { "sealed blob too short" }
        require((blob[0].toInt() and 0xFF) == IV_BYTES) { "bad iv length" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, blob, 1, IV_BYTES)
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(blob, 1 + IV_BYTES, blob.size - 1 - IV_BYTES)
    }

    /** PIN wrapping parameters plus the wrapped data key. */
    class PinWrap(val salt: ByteArray, val iterations: Int, val wrappedKey: ByteArray)

    class Envelope(
        /** Set when app lock is off. */
        val plainDataKey: ByteArray?,
        /** Set when app lock is on. */
        val pinWrap: PinWrap?,
        /** Vault JSON sealed with the data key. */
        val payload: ByteArray
    ) {
        init {
            require((plainDataKey == null) != (pinWrap == null)) { "exactly one key form is required" }
        }
    }

    fun wrapDataKey(dataKey: ByteArray, pinKey: ByteArray): ByteArray = seal(pinKey, dataKey, AAD_DATA_KEY)

    /** Returns null when the PIN-derived key is wrong. */
    fun unwrapDataKey(wrapped: ByteArray, pinKey: ByteArray): ByteArray? = try {
        open(pinKey, wrapped, AAD_DATA_KEY).also { require(it.size == DATA_KEY_BYTES) }
    } catch (e: AEADBadTagException) {
        null
    }

    fun encodeEnvelope(env: Envelope): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(ENVELOPE_FORMAT)
            val wrap = env.pinWrap
            if (wrap == null) {
                out.writeByte(MODE_PLAIN_KEY)
                out.writeShort(env.plainDataKey!!.size)
                out.write(env.plainDataKey)
            } else {
                out.writeByte(MODE_PIN_WRAPPED)
                out.writeByte(wrap.salt.size)
                out.write(wrap.salt)
                out.writeInt(wrap.iterations)
                out.writeShort(wrap.wrappedKey.size)
                out.write(wrap.wrappedKey)
            }
            out.writeInt(env.payload.size)
            out.write(env.payload)
        }
        return bytes.toByteArray()
    }

    fun decodeEnvelope(bytes: ByteArray): Envelope {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readUnsignedByte() == ENVELOPE_FORMAT) { "unsupported envelope" }
            val mode = input.readUnsignedByte()
            var plainKey: ByteArray? = null
            var wrap: PinWrap? = null
            when (mode) {
                MODE_PLAIN_KEY -> {
                    val len = input.readUnsignedShort()
                    require(len == DATA_KEY_BYTES) { "bad data key" }
                    plainKey = ByteArray(len).also { input.readFully(it) }
                }
                MODE_PIN_WRAPPED -> {
                    val saltLen = input.readUnsignedByte()
                    require(saltLen in 16..64) { "bad salt" }
                    val salt = ByteArray(saltLen).also { input.readFully(it) }
                    val iterations = input.readInt()
                    require(iterations in MIN_PIN_ITERATIONS..MAX_PIN_ITERATIONS) { "bad iterations" }
                    val wrappedLen = input.readUnsignedShort()
                    require(wrappedLen in 1..512) { "bad wrapped key" }
                    val wrapped = ByteArray(wrappedLen).also { input.readFully(it) }
                    wrap = PinWrap(salt, iterations, wrapped)
                }
                else -> throw IllegalArgumentException("unknown key mode")
            }
            val payloadLen = input.readInt()
            require(payloadLen in 1..bytes.size) { "bad payload length" }
            val payload = ByteArray(payloadLen).also { input.readFully(it) }
            require(input.read() == -1) { "trailing data" }
            return Envelope(plainKey, wrap, payload)
        }
    }
}
