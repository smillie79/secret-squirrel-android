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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class VaultCryptoTest {
    // The minimum keeps the tests fast; production uses VaultCrypto.PIN_ITERATIONS.
    private val iterations = VaultCrypto.MIN_PIN_ITERATIONS

    @Test
    fun sealAndOpenRoundTripAndBindAad() {
        val key = VaultCrypto.newDataKey()
        val plain = "hello squirrel".toByteArray()
        val sealed = VaultCrypto.seal(key, plain, VaultCrypto.aadMedia("a"))
        assertArrayEquals(plain, VaultCrypto.open(key, sealed, VaultCrypto.aadMedia("a")))
        assertThrowsBadTag { VaultCrypto.open(key, sealed, VaultCrypto.aadMedia("b")) }
        assertThrowsBadTag { VaultCrypto.open(VaultCrypto.newDataKey(), sealed, VaultCrypto.aadMedia("a")) }
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertThrowsBadTag { VaultCrypto.open(key, tampered, VaultCrypto.aadMedia("a")) }
    }

    @Test
    fun sealUsesFreshIvEachTime() {
        val key = VaultCrypto.newDataKey()
        val a = VaultCrypto.seal(key, ByteArray(10), VaultCrypto.AAD_VAULT)
        val b = VaultCrypto.seal(key, ByteArray(10), VaultCrypto.AAD_VAULT)
        assertFalse(a.contentEquals(b))
    }

    @Test
    fun pinWrappedDataKeyOpensOnlyWithCorrectPin() {
        val dataKey = VaultCrypto.newDataKey()
        val salt = VaultCrypto.newSalt()
        val pinKey = VaultCrypto.derivePinKey("123456", salt, iterations)
        val wrapped = VaultCrypto.wrapDataKey(dataKey, pinKey)
        assertArrayEquals(dataKey, VaultCrypto.unwrapDataKey(wrapped, VaultCrypto.derivePinKey("123456", salt, iterations)))
        assertNull(VaultCrypto.unwrapDataKey(wrapped, VaultCrypto.derivePinKey("123457", salt, iterations)))
        assertNull(VaultCrypto.unwrapDataKey(wrapped, VaultCrypto.derivePinKey("123456", VaultCrypto.newSalt(), iterations)))
    }

    @Test
    fun lockedEnvelopeRoundTripsAndDoesNotContainPlainKeyOrJson() {
        val dataKey = VaultCrypto.newDataKey()
        val salt = VaultCrypto.newSalt()
        val pinKey = VaultCrypto.derivePinKey("246810", salt, iterations)
        val json = """{"identity":{"handle":"#pinkelephant"}}""".toByteArray()
        val env = VaultCrypto.Envelope(
            plainDataKey = null,
            pinWrap = VaultCrypto.PinWrap(salt, iterations, VaultCrypto.wrapDataKey(dataKey, pinKey)),
            payload = VaultCrypto.seal(dataKey, json, VaultCrypto.AAD_VAULT)
        )
        val bytes = VaultCrypto.encodeEnvelope(env)
        assertFalse(containsSubarray(bytes, dataKey))
        assertFalse(containsSubarray(bytes, "pinkelephant".toByteArray()))

        val decoded = VaultCrypto.decodeEnvelope(bytes)
        assertNull(decoded.plainDataKey)
        val wrap = decoded.pinWrap!!
        assertEquals(iterations, wrap.iterations)
        val recovered = VaultCrypto.unwrapDataKey(wrap.wrappedKey, VaultCrypto.derivePinKey("246810", wrap.salt, wrap.iterations))
        assertNotNull(recovered)
        assertArrayEquals(json, VaultCrypto.open(recovered!!, decoded.payload, VaultCrypto.AAD_VAULT))
    }

    @Test
    fun unlockedEnvelopeRoundTrips() {
        val dataKey = VaultCrypto.newDataKey()
        val payload = VaultCrypto.seal(dataKey, "{}".toByteArray(), VaultCrypto.AAD_VAULT)
        val decoded = VaultCrypto.decodeEnvelope(
            VaultCrypto.encodeEnvelope(VaultCrypto.Envelope(dataKey, null, payload))
        )
        assertArrayEquals(dataKey, decoded.plainDataKey)
        assertNull(decoded.pinWrap)
        assertArrayEquals(payload, decoded.payload)
    }

    @Test
    fun decodeRejectsTruncatedOrPaddedEnvelopes() {
        val dataKey = VaultCrypto.newDataKey()
        val bytes = VaultCrypto.encodeEnvelope(
            VaultCrypto.Envelope(dataKey, null, VaultCrypto.seal(dataKey, "{}".toByteArray(), VaultCrypto.AAD_VAULT))
        )
        assertTrue(runCatching { VaultCrypto.decodeEnvelope(bytes.copyOf(bytes.size - 1)) }.isFailure)
        assertTrue(runCatching { VaultCrypto.decodeEnvelope(bytes + byteArrayOf(0)) }.isFailure)
        assertTrue(runCatching { VaultCrypto.derivePinKey("123456", VaultCrypto.newSalt(), 1000) }.isFailure)
    }

    @Test
    fun pinAttemptDelaysGrowAndCap() {
        for (n in 0..PinAttempts.FREE_ATTEMPTS) assertEquals(0L, PinAttempts.delayAfter(n))
        assertEquals(30_000L, PinAttempts.delayAfter(PinAttempts.FREE_ATTEMPTS + 1))
        assertEquals(60_000L, PinAttempts.delayAfter(PinAttempts.FREE_ATTEMPTS + 2))
        assertEquals(3_600_000L, PinAttempts.delayAfter(50))
        assertEquals(3_600_000L, PinAttempts.delayAfter(Int.MAX_VALUE))
        assertEquals(0L, PinAttempts.remaining(0L, 1_000L))
        assertEquals(500L, PinAttempts.remaining(1_500L, 1_000L))
        assertEquals(0L, PinAttempts.remaining(1_000L, 2_000L))
        assertEquals("30 seconds", PinAttempts.describe(30_000L))
        assertEquals("1 second", PinAttempts.describe(1L))
        assertEquals("2 minutes", PinAttempts.describe(61_000L))
    }

    private fun assertThrowsBadTag(block: () -> Unit) {
        try {
            block()
        } catch (e: AEADBadTagException) {
            return
        }
        throw AssertionError("expected AEADBadTagException")
    }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}
