package au.com.whiterabbit.secretsquirrels.security

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encrypted exchange for approved Nearby identity reveals.
 *
 * Construction: ephemeral ECDH on NIST P-256 -> HKDF-SHA256 -> AES-256-GCM, with an
 * ECDSA P-256/SHA-256 signature by the responder's long-term Keystore identity key over
 * the transcript (recipient id, request nonce, both ephemeral public keys, IV and
 * ciphertext). The signature binds the approved identity to the requesting device's
 * one-time key and nonce; a LAN observer cannot read or usefully replay the response.
 */
object NearbyCrypto {
    const val PROTOCOL = "ss-nearby-reveal-v3"
    private const val CURVE = "secp256r1"
    private const val INFO = PROTOCOL
    private const val GCM_TAG_BITS = 128
    const val IV_BYTES = 12
    const val KEY_BYTES = 32

    private val random = SecureRandom()

    data class EphemeralKey(
        val publicKeyBase64: String,
        val privateKey: PrivateKey,
    )

    fun newEphemeralKey(): EphemeralKey {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec(CURVE))
        val pair = generator.generateKeyPair()
        return EphemeralKey(
            publicKeyBase64 = b64(pair.public.encoded),
            privateKey = pair.private,
        )
    }

    fun decodePublicKey(publicKeyBase64: String): ECPublicKey? = try {
        val der = b64d(publicKeyBase64)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as? ECPublicKey
        if (key == null || key.params.curve.field.fieldSize != 256) null else key
    } catch (_: Exception) {
        null
    }

    fun isValidPublicKey(publicKeyBase64: String): Boolean =
        publicKeyBase64.isNotBlank() && decodePublicKey(publicKeyBase64) != null

    /** Lower-case SHA-256 hex of the DER SubjectPublicKeyInfo bytes. */
    fun fingerprintOfPublicKey(publicKeyBase64: String): String? {
        return try {
            val der = b64d(publicKeyBase64)
            if (decodePublicKey(publicKeyBase64) == null) return null
            sha256(der).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        } catch (_: Exception) {
            null
        }
    }

    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { random.nextBytes(it) }

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun b64d(value: String): ByteArray = Base64.getDecoder().decode(value)

    fun sha256(value: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(value)

    /** RFC 5869 HKDF-SHA256. */
    fun hkdfSha256(
        inputKeyMaterial: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int,
    ): ByteArray {
        require(length in 1..(255 * 32))
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, inputKeyMaterial)
        val output = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (output.size() < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            output.write(previous)
            counter++
        }
        return output.toByteArray().copyOf(length)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun deriveKey(
        ownPrivateKey: PrivateKey,
        peerPublicKeyBase64: String,
        salt: ByteArray,
    ): SecretKey {
        val peer = decodePublicKey(peerPublicKeyBase64)
            ?: throw IllegalArgumentException("Invalid peer public key")
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(ownPrivateKey)
        agreement.doPhase(peer, true)
        val sharedSecret = agreement.generateSecret()
        val keyBytes = hkdfSha256(sharedSecret, salt, INFO.toByteArray(Charsets.UTF_8), KEY_BYTES)
        return SecretKeySpec(keyBytes, "AES")
    }

    fun contextSalt(toId: String, nonce: String, requesterEphemeralPublicKey: String): ByteArray =
        sha256("$PROTOCOL\n$toId\n$nonce\n$requesterEphemeralPublicKey".toByteArray(Charsets.UTF_8))

    fun aad(
        toId: String,
        nonce: String,
        requesterEphemeralPublicKey: String,
        responderEphemeralPublicKey: String,
        ivBase64: String,
    ): ByteArray = listOf(
        PROTOCOL,
        toId,
        nonce,
        requesterEphemeralPublicKey,
        responderEphemeralPublicKey,
        ivBase64,
    ).joinToString("\n").toByteArray(Charsets.UTF_8)

    fun transcript(
        toId: String,
        nonce: String,
        requesterEphemeralPublicKey: String,
        responderEphemeralPublicKey: String,
        ivBase64: String,
        ciphertextBase64: String,
    ): ByteArray = (String(
        aad(
            toId,
            nonce,
            requesterEphemeralPublicKey,
            responderEphemeralPublicKey,
            ivBase64,
        ),
        Charsets.UTF_8
    ) + "\n" + ciphertextBase64).toByteArray(Charsets.UTF_8)

    fun encrypt(
        key: SecretKey,
        plaintext: ByteArray,
        iv: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun decrypt(
        key: SecretKey,
        ciphertext: ByteArray,
        iv: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun verifySignature(
        publicKeyBase64: String,
        message: ByteArray,
        signatureBase64: String,
    ): Boolean = try {
        val key: PublicKey = decodePublicKey(publicKeyBase64) ?: return false
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(key)
        verifier.update(message)
        verifier.verify(b64d(signatureBase64))
    } catch (_: Exception) {
        false
    }
}
