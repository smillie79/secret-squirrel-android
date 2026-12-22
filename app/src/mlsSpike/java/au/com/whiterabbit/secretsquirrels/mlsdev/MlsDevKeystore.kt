package au.com.whiterabbit.secretsquirrels.mlsdev

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
        private const val MAX_PLAINTEXT_BYTES = 8 * 1024 * 1024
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

    /** Throws AEADBadTagException on tampering, wrong AAD or a different Keystore key. */
    fun open(blob: ByteArray, aad: ByteArray): ByteArray {
        require(blob.size >= 2 + IV_BYTES + TAG_BITS / 8) { "sealed MLS state too short" }
        require(blob[0] == VERSION) { "unsupported MLS state version" }
        val ivLength = blob[1].toInt() and 0xFF
        require(ivLength == IV_BYTES) { "bad MLS state IV length" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(TAG_BITS, blob, 2, ivLength)
        )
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
