package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.crypto.AEADBadTagException

class NearbyCryptoTest {
    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val expected = hex(
            "3cb25f25faacd57a90434f64d0362f2a" +
                "2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865"
        )
        assertArrayEquals(
            expected,
            NearbyCrypto.hkdfSha256(ikm, salt, info, 42)
        )
    }

    @Test
    fun ephemeralEcdhDerivesSameKeyAndAesGcmAuthenticates() {
        val alice = NearbyCrypto.newEphemeralKey()
        val bob = NearbyCrypto.newEphemeralKey()
        val salt = NearbyCrypto.contextSalt("to", "nonce", alice.publicKeyBase64)
        val aliceKey = NearbyCrypto.deriveKey(alice.privateKey, bob.publicKeyBase64, salt)
        val bobKey = NearbyCrypto.deriveKey(bob.privateKey, alice.publicKeyBase64, salt)
        assertEquals(NearbyCrypto.b64(aliceKey.encoded), NearbyCrypto.b64(bobKey.encoded))

        val iv = NearbyCrypto.randomBytes(NearbyCrypto.IV_BYTES)
        val aad = "aad".toByteArray()
        val plaintext = "secret identity payload".toByteArray()
        val ciphertext = NearbyCrypto.encrypt(aliceKey, plaintext, iv, aad)
        assertArrayEquals(plaintext, NearbyCrypto.decrypt(bobKey, ciphertext, iv, aad))

        val tampered = ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        try {
            NearbyCrypto.decrypt(bobKey, tampered, iv, aad)
            throw AssertionError("tampered GCM ciphertext should fail")
        } catch (_: AEADBadTagException) {
            // expected
        }
    }

    @Test
    fun fingerprintMatchesSha256OfSpkiAndSignatureVerifies() {
        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        val expected = MessageDigest.getInstance("SHA-256")
            .digest(pair.public.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals(expected, NearbyCrypto.fingerprintOfPublicKey(publicKey))
        assertNotNull(NearbyCrypto.decodePublicKey(publicKey))
        assertTrue(NearbyCrypto.isValidPublicKey(publicKey))
        assertFalse(NearbyCrypto.isValidPublicKey("not-a-key"))

        val message = "ss-nearby-reveal-v3\ntranscript".toByteArray()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(message)
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        assertTrue(NearbyCrypto.verifySignature(publicKey, message, signature))
        assertFalse(NearbyCrypto.verifySignature(publicKey, "tampered".toByteArray(), signature))
    }

    @Test
    fun transcriptAndSaltBindIdsAndNonce() {
        val ephA = NearbyCrypto.newEphemeralKey()
        val ephB = NearbyCrypto.newEphemeralKey()
        val salt1 = NearbyCrypto.contextSalt("id1", "nonce1", ephA.publicKeyBase64)
        val salt2 = NearbyCrypto.contextSalt("id1", "nonce2", ephA.publicKeyBase64)
        assertFalse(salt1.contentEquals(salt2))
        val t1 = NearbyCrypto.transcript(
            "id1", "nonce1", ephA.publicKeyBase64, ephB.publicKeyBase64, "iv", "ct"
        )
        val t2 = NearbyCrypto.transcript(
            "id2", "nonce1", ephA.publicKeyBase64, ephB.publicKeyBase64, "iv", "ct"
        )
        assertFalse(t1.contentEquals(t2))
    }
}
