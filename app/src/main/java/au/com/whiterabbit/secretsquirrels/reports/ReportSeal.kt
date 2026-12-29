package au.com.whiterabbit.secretsquirrels.reports

import org.json.JSONObject
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Seals an abuse report so that only the person holding the report key can open it. The
 * servers pass it on and cannot. A fresh key is made for every report and thrown away, so
 * this phone cannot open it again either. report_tool.py is the other half.
 */
object ReportSeal {
    /** What the servers accept. */
    const val MAX_BYTES = 64 * 1024
    private const val VERSION: Byte = 1
    private const val POINT_BYTES = 65
    private const val NONCE_BYTES = 12

    fun usable(publicKey: String): Boolean = readKey(publicKey) != null

    /** Null without a good key. A long conversation loses its oldest end, never its newest. */
    fun seal(publicKey: String, report: JSONObject): ByteArray? {
        val theirs = readKey(publicKey) ?: return null
        val pair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }
        val ours = point(pair.public as ECPublicKey)
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(pair.private)
            doPhase(theirs, true)
            generateSecret()
        }
        val secret = derive(shared, ours + point(theirs))
        shared.fill(0)
        val header = byteArrayOf(VERSION) + ours
        val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(header)
        return header + nonce + cipher.doFinal(fit(report)).also { secret.fill(0) }
    }

    private fun fit(report: JSONObject): ByteArray {
        val room = MAX_BYTES - 1 - POINT_BYTES - NONCE_BYTES - 16
        val copy = JSONObject(report.toString())
        while (true) {
            val bytes = copy.toString().toByteArray(Charsets.UTF_8)
            if (bytes.size <= room) return bytes
            val talk = copy.optString("conversation")
            if (talk.isEmpty()) copy.put("description", copy.optString("description").take(5_000))
            copy.put("conversation", if (talk.length < 200) "" else "[Older messages left out]\n" + talk.takeLast(talk.length * 3 / 4 - 30))
        }
    }

    /** HKDF-SHA256, one block. */
    private fun derive(shared: ByteArray, info: ByteArray): ByteArray {
        fun hmac(key: ByteArray, data: ByteArray) =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }
        return hmac(hmac("ss-report-v1".toByteArray(), shared), info + 1)
    }

    private fun point(key: ECPublicKey): ByteArray {
        fun BigInteger.fixed() = toByteArray().let { raw -> ByteArray(32 - minOf(32, raw.size)) + raw.takeLast(32).toByteArray() }
        return byteArrayOf(4) + key.w.affineX.fixed() + key.w.affineY.fixed()
    }

    private fun readKey(publicKey: String): ECPublicKey? = try {
        val raw = Base64.getDecoder().decode(publicKey.trim())
        require(raw.size == POINT_BYTES && raw[0].toInt() == 4)
        val curve = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
        val place = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(place, curve)) as ECPublicKey
    } catch (_: Exception) {
        null
    }
}
