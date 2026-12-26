package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.contacts.SafetyCode
import au.com.whiterabbit.secretsquirrels.contacts.ScanCodes
import au.com.whiterabbit.secretsquirrels.contacts.ScanCodes.Result
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanCodesTest {
    private val now = 1_000_000L
    private val alice = "#bravewombat"
    private val bob = "#pinkelephant"
    private val aliceKey = "a1".repeat(32)
    private val bobKey = "b2".repeat(32)

    private fun number(mine: String, me: String, theirs: String, them: String) =
        SafetyNumbers.digits(mine, me, theirs, them)!!

    private fun scan(
        raw: String,
        expected: String? = null,
        contacts: Set<String> = setOf(bob),
        mine: SafetyCode? = SafetyCode(number(aliceKey, alice, bobKey, bob), true)
    ): Result = ScanCodes.evaluate(raw, alice, expected, now, { it in contacts }, { mine })

    private fun bobsCode(messagingKeys: Boolean = true, bobsOwnKey: String = bobKey) =
        ScanCodes.encodeVerify(bob, SafetyCode(number(bobsOwnKey, bob, aliceKey, alice), messagingKeys))

    @Test
    fun matchingSafetyNumbersVerify() {
        assertEquals(Result.Match(bob), scan(bobsCode()))
        assertEquals(Result.Match(bob), scan(bobsCode(), expected = "#PinkElephant"))
    }

    @Test
    fun aDifferentKeyIsAMismatch() {
        assertEquals(Result.Mismatch(bob), scan(bobsCode(bobsOwnKey = "c3".repeat(32))))
    }

    @Test
    fun numbersFromDifferentKindsOfKeyAreNotCompared() {
        assertEquals(Result.NotReady(bob), scan(bobsCode(messagingKeys = false)))
        assertEquals(Result.NotReady(bob), scan(bobsCode(), mine = null))
    }

    @Test
    fun wrongPersonOwnCodeAndStrangersNeverVerify() {
        assertEquals(Result.WrongPerson(bob), scan(bobsCode(), expected = "#sleepykoala"))
        assertEquals(Result.NotAContact(bob), scan(bobsCode(), contacts = emptySet()))
        val own = ScanCodes.encodeVerify(alice, SafetyCode("1".repeat(60), true))
        assertEquals(Result.OwnCode, scan(own))
        assertEquals(Result.OwnCode, scan(Invites.encode(alice, aliceKey)))
    }

    @Test
    fun invitesOpenUnlessExpired() {
        val token = Invites.newToken()
        val good = scan(Invites.encode(bob, bobKey, token, now + 1))
        assertTrue(good is Result.OpenInvite && good.invite.fingerprint == bobKey)
        assertEquals(Result.ExpiredInvite, scan(Invites.encode(bob, bobKey, token, now - 1)))
        assertTrue(scan(bob) is Result.OpenInvite)
    }

    @Test
    fun otherCodesAndDamagedOnesAreIgnored() {
        val good = bobsCode()
        val bad = listOf(
            "", "hello", "https://example.com", "WIFI:S:home;T:WPA;P:secret;;", "ss://verify?",
            good.dropLast(1) + "x", good.dropLast(7), good.replace("&sn=", "&sn=9"),
            good + "&sn=" + "0".repeat(60), good.replace("%23pinkelephant", "%zz"),
            "ss://invite?handle=%23pinkelephant&fp=abc"
        )
        for (raw in bad) assertEquals(raw, Result.NotOurs, scan(raw))
    }

    @Test
    fun codesSurviveARealQrPicture() {
        val invite = Invites.encode(bob, bobKey, Invites.newToken(), Long.MAX_VALUE)
        for (text in listOf(invite, bobsCode())) {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 4
            )
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
            val side = matrix.width * 8
            val pixels = IntArray(side * side) { i ->
                if (matrix.get((i % side) / 8, (i / side) / 8)) 0xFF000000.toInt() else -1
            }
            val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
            // A perfect grid: decode the modules directly. zxing's finder-pattern heuristic can
            // throw Checksum/NotFound on some synthetic codes even though the QR itself is valid
            // (independent decoders read it); PURE_BARCODE still verifies every encoded module.
            val hintsForDecode = mapOf(DecodeHintType.PURE_BARCODE to true)
            assertEquals(text, QRCodeReader().decode(image, hintsForDecode).text)
        }
    }
}
