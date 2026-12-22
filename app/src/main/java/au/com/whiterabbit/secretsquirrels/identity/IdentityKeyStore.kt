package au.com.whiterabbit.secretsquirrels.identity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Local identity key pair held in Android Keystore. Only the public fingerprint is
 * stored in the vault; the private key never leaves the Keystore.
 */
object IdentityKeyStore {
    private const val IDENTITY_KEY_ALIAS = "ss_identity_key"

    fun createFresh(): String {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(IDENTITY_KEY_ALIAS)) ks.deleteEntry(IDENTITY_KEY_ALIAS)
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            IDENTITY_KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        generator.initialize(spec)
        val pair = generator.generateKeyPair()
        return sha256Hex(pair.public.encoded)
    }

    fun publicFingerprint(): String? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = ks.getCertificate(IDENTITY_KEY_ALIAS)?.publicKey ?: return null
            sha256Hex(key.encoded)
        } catch (e: Exception) {
            null
        }
    }

    /** Base64 DER SubjectPublicKeyInfo for directory registration (public key only). */
    fun publicKeyBase64(): String? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = ks.getCertificate(IDENTITY_KEY_ALIAS)?.publicKey ?: return null
            Base64.encodeToString(key.encoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    /** ECDSA SHA-256 signature over [data] using the Keystore-held identity key. */
    fun signSha256(data: ByteArray): String? {
        return try {
            val key = privateKey() ?: return null
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(key)
            signer.update(data)
            Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    fun hasKey(): Boolean = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.containsAlias(IDENTITY_KEY_ALIAS)
    } catch (e: Exception) {
        false
    }

    /** Deletes the identity key and verifies the alias is absent afterwards. */
    fun deleteKey(): Boolean {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(IDENTITY_KEY_ALIAS)) ks.deleteEntry(IDENTITY_KEY_ALIAS)
            val verify = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            !verify.containsAlias(IDENTITY_KEY_ALIAS)
        } catch (_: Exception) {
            false
        }
    }

    fun privateKey(): PrivateKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(IDENTITY_KEY_ALIAS, null) as? PrivateKey
    } catch (e: Exception) {
        null
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
