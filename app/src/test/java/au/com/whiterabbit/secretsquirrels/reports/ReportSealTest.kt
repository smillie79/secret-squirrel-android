package au.com.whiterabbit.secretsquirrels.reports

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ReportSealTest {
    private fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    private fun raw(pair: KeyPair): ByteArray {
        val w = (pair.public as ECPublicKey).w
        fun fixed(n: BigInteger) = n.toString(16).padStart(64, '0').chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)
    }

    private fun text(pair: KeyPair) = Base64.getEncoder().encodeToString(raw(pair))

    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

    /** What report_tool.py does. */
    private fun open(pair: KeyPair, sealed: ByteArray): JSONObject {
        val theirs = sealed.copyOfRange(1, 66)
        val point = ECPoint(BigInteger(1, theirs.copyOfRange(1, 33)), BigInteger(1, theirs.copyOfRange(33, 65)))
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(pair.private)
            doPhase(KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, (pair.public as ECPublicKey).params)), true)
            generateSecret()
        }
        val secret = hmac(hmac("ss-report-v1".toByteArray(), shared), theirs + raw(pair) + 1)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, sealed.copyOfRange(66, 78)))
        cipher.updateAAD(sealed.copyOfRange(0, 66))
        return JSONObject(String(cipher.doFinal(sealed.copyOfRange(78, sealed.size)), Charsets.UTF_8))
    }

    private val report = JSONObject().put("about", "#badone").put("reason", "Harassment or threats").put("conversation", "hello")

    @Test
    fun onlyTheReportKeyOpensIt() {
        // Enough keys that some have coordinates starting with a zero byte.
        repeat(600) {
            val key = newKey()
            assertEquals("#badone", open(key, ReportSeal.seal(text(key), report)!!).optString("about"))
        }
        val sealed = ReportSeal.seal(text(newKey()), report)!!
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("badone"))
        try {
            open(newKey(), sealed)
            throw AssertionError("another key opened it")
        } catch (_: AEADBadTagException) {
        }
    }

    @Test
    fun aLongConversationKeepsItsNewestEnd() {
        val key = newKey()
        val long = "old ".repeat(60_000) + "the last thing said \uD83D\uDC3F"
        val sealed = ReportSeal.seal(text(key), JSONObject(report.toString()).put("conversation", long))!!
        assertTrue(sealed.size <= ReportSeal.MAX_BYTES)
        val kept = open(key, sealed).optString("conversation")
        assertTrue(kept.endsWith("the last thing said \uD83D\uDC3F"))
        assertTrue(kept.length > 30_000)
        val wordy = JSONObject(report.toString()).put("description", "x".repeat(200_000))
        assertTrue(ReportSeal.seal(text(key), wordy)!!.size <= ReportSeal.MAX_BYTES)
    }

    @Test
    fun withoutAGoodKeyNothingIsMade() {
        val offCurve = raw(newKey()).also { it[40] = (it[40] + 1).toByte() }
        for (bad in listOf("", "nonsense", Base64.getEncoder().encodeToString(ByteArray(65)))) {
            assertFalse(ReportSeal.usable(bad))
            assertNull(ReportSeal.seal(bad, report))
        }
        assertNull(runCatching { ReportSeal.seal(Base64.getEncoder().encodeToString(offCurve), report) }.getOrNull())
    }
}
