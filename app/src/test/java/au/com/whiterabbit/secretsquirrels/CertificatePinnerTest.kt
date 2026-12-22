package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Base64

class CertificatePinnerTest {
    @Test
    fun relayPinSetHasTwoValidPinsAndExpiry() {
        val set = CertificatePinner.RELAY_PIN_SET
        assertEquals(2, set.pins.size)
        assertTrue(set.includeSubdomains)
        assertTrue(set.domains.contains("white-rabbit.com.au"))
        assertTrue(set.domains.contains("comsend.com.au"))
        assertTrue(set.pins.all { it.algorithm == "SHA-256" && it.digestBase64.length == 44 })
        assertTrue(set.pins.any { it.digestBase64 == CertificatePinner.ISRG_ROOT_X2_SPKI_SHA256 })
        assertTrue(set.pins.any { it.digestBase64 == CertificatePinner.ISRG_ROOT_X1_SPKI_SHA256 })
        assertEquals(1830211200000L, set.expiresAtMillis)
        assertFalse(set.isExpired(1830211199999L))
        assertTrue(set.isExpired(1830211200000L))
    }

    @Test
    fun hostMatchingIsExactOrSubdomainOnly() {
        assertTrue(CertificatePinner.hostMatches("white-rabbit.com.au"))
        assertTrue(CertificatePinner.hostMatches("relay.white-rabbit.com.au"))
        assertTrue(CertificatePinner.hostMatches("RELAY.WHITE-RABBIT.COM.AU."))
        assertTrue(CertificatePinner.hostMatches("comsend.com.au"))
        assertTrue(CertificatePinner.hostMatches("api.comsend.com.au"))
        assertFalse(CertificatePinner.hostMatches("notwhite-rabbit.com.au"))
        assertFalse(CertificatePinner.hostMatches("white-rabbit.com.au.evil.example"))
        assertFalse(CertificatePinner.hostMatches("webauth.com.au"))
        assertFalse(CertificatePinner.hostMatches(""))
    }

    @Test
    fun spkiPinIsBase64Sha256OfPublicKey() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val expected = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(pair.public.encoded)
        )
        val actual = CertificatePinner.spkiSha256(pair.public)
        assertEquals(expected, actual)
        assertEquals(44, actual.length)
    }

    @Test
    fun checkSpkiPinsOutcomes() {
        val now = 1798761600000L // 2027-01-01T00:00:00Z, before expiry
        val pinned = listOf("unrelated-pin", CertificatePinner.ISRG_ROOT_X2_SPKI_SHA256)
        assertEquals(
            CertificatePinner.Result.MATCH,
            CertificatePinner.checkSpkiPins("relay.white-rabbit.com.au", pinned, now)
        )
        assertEquals(
            CertificatePinner.Result.MATCH,
            CertificatePinner.checkSpkiPins("comsend.com.au", listOf(CertificatePinner.ISRG_ROOT_X1_SPKI_SHA256), now)
        )
        assertEquals(
            CertificatePinner.Result.NO_MATCH,
            CertificatePinner.checkSpkiPins("relay.white-rabbit.com.au", listOf("not-a-pin"), now)
        )
        assertEquals(
            CertificatePinner.Result.NOT_APPLICABLE,
            CertificatePinner.checkSpkiPins("webauth.com.au", pinned, now)
        )
        assertEquals(
            CertificatePinner.Result.PIN_SET_EXPIRED,
            CertificatePinner.checkSpkiPins("relay.white-rabbit.com.au", pinned, 1830211200000L)
        )
    }

    @Test
    fun pinEnforcementFailsClosedOnMismatchAndExpiry() {
        val now = 1798761600000L
        assertTrue(CertificatePinner.Result.MATCH.isAllowed())
        assertTrue(CertificatePinner.Result.NOT_APPLICABLE.isAllowed())
        assertFalse(CertificatePinner.Result.NO_MATCH.isAllowed())
        assertFalse(CertificatePinner.Result.PIN_SET_EXPIRED.isAllowed())
        assertFalse(
            CertificatePinner.checkSpkiPins(
                "comsend.com.au",
                listOf("not-a-pin"),
                now
            ).isAllowed()
        )
        assertFalse(
            CertificatePinner.checkSpkiPins(
                "comsend.com.au",
                listOf(CertificatePinner.ISRG_ROOT_X2_SPKI_SHA256),
                CertificatePinner.RELAY_PIN_SET_EXPIRY_MILLIS
            ).isAllowed()
        )
    }
}
