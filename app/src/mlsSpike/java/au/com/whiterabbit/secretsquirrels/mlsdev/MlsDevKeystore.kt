package au.com.whiterabbit.secretsquirrels.mlsdev

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Raised when the Keystore key is missing or has been invalidated. */
class MlsDevKeystoreUnavailableException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/**
 * Development-only Android Keystore AES-256-GCM wrapper for MLS state blobs.
 *
 * This is not production vault code: it exists to prove the OpenMLS spike can
 * keep its exported MLS state encrypted at rest in a development-only build.
 * Production integration should wrap MLS state in the existing VaultStore
 * envelope/Keystore sealing path.
 */
internal class MlsDevKeystore(
    private val alias: String = DEFAULT_ALIAS
) {
    companion object {
        const val DEFAULT_ALIAS = "ss_mls_dev_state_key_v1"
        private const val VERSION: Byte = 1
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        // Dev-only cap raised to allow the whole-file ledger scalability benchmark
        // up to 100k records. Production vault storage must chunk/DB-backed state
        // rather than use monolithic sealed blobs of this size.
        private const val MAX_PLAINTEXT_BYTES = 64 * 1024 * 1024
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun getOrCreateKey(): SecretKey {
        val ks = keyStore()
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    /**
     * Opens with an existing key only. If the key was deleted or permanently
     * invalidated, fail closed and do not silently create a replacement key.
     */
    private fun getExistingKey(): SecretKey {
        val existing = try {
            keyStore().getKey(alias, null) as? SecretKey
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw MlsDevKeystoreUnavailableException("Keystore key invalidated", error)
        } catch (error: UnrecoverableKeyException) {
            throw MlsDevKeystoreUnavailableException("Keystore key unrecoverable", error)
        } catch (error: GeneralSecurityException) {
            throw MlsDevKeystoreUnavailableException("Keystore key unavailable", error)
        }
        return existing ?: throw MlsDevKeystoreUnavailableException(
            "Keystore key missing or invalidated; identity data remains sealed and unusable"
        )
    }

    /** Returns [version][ivLen][iv][ciphertext+tag]. */
    fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        require(plain.isNotEmpty() && plain.size <= MAX_PLAINTEXT_BYTES) {
            "invalid MLS state size"
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plain)
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "unexpected GCM IV length" }
        return ByteArray(2 + iv.size + ciphertext.size).also { out ->
            out[0] = VERSION
            out[1] = iv.size.toByte()
            System.arraycopy(iv, 0, out, 2, iv.size)
            System.arraycopy(ciphertext, 0, out, 2 + iv.size, ciphertext.size)
        }
    }

    /** Throws AEADBadTagException on tampering/wrong AAD; fails closed if key is missing/invalidated. */
    fun open(blob: ByteArray, aad: ByteArray): ByteArray {
        require(blob.size >= 2 + IV_BYTES + TAG_BITS / 8) { "sealed MLS state too short" }
        require(blob[0] == VERSION) { "unsupported MLS state version" }
        val ivLength = blob[1].toInt() and 0xFF
        require(ivLength == IV_BYTES) { "bad MLS state IV length" }
        val key = getExistingKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, blob, 2, ivLength)
            )
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw MlsDevKeystoreUnavailableException("Keystore key invalidated", error)
        } catch (error: GeneralSecurityException) {
            throw MlsDevKeystoreUnavailableException("Keystore key unusable", error)
        }
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(blob, 2 + ivLength, blob.size - 2 - ivLength)
        require(plain.isNotEmpty() && plain.size <= MAX_PLAINTEXT_BYTES) {
            "invalid MLS state size"
        }
        return plain
    }

    fun hasKey(): Boolean = try {
        keyStore().containsAlias(alias)
    } catch (_: Exception) {
        false
    }

    fun deleteKey(): Boolean {
        return try {
            val ks = keyStore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
            !keyStore().containsAlias(alias)
        } catch (_: Exception) {
            false
        }
    }
}
