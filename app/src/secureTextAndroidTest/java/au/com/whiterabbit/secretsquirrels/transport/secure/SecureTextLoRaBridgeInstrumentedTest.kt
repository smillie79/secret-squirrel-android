package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import au.com.whiterabbit.secretsquirrels.lora.LoraRadio
import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy
import au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureTextLoRaBridgeInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        SecureTextLoRaBridge.clear()
        context.getSharedPreferences(SecureRouteStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        SecureTextLoRaBridge.clear()
        context.getSharedPreferences(SecureRouteStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun bridgeQueuesMlsEnvelopeAndPassesThroughPlainLoRaText() {
        SecureTextLoRaBridge.install()
        assertNotNull(LoraRadio.payloadConsumer)

        val envelope = MlsEnvelope.create(
            from = "#alpha",
            to = "#beta",
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = ByteArray(48) { (it * 3).toByte() },
            identityEpoch = 2L
        ).copy(route = MlsEnvelope.ROUTE_LORA)
        val wire = envelope.toJson().toString().toByteArray(Charsets.UTF_8)

        assertTrue(SecureTextLoRaBridge.accept(wire))
        assertTrue(SecureTextLoRaBridge.accept(wire)) // duplicate fragment is ignored
        assertEquals(1, SecureTextLoRaBridge.pendingCount())
        assertFalse(SecureTextLoRaBridge.accept("plain LoRa lab text".toByteArray(Charsets.UTF_8)))
        assertEquals(1, SecureTextLoRaBridge.pendingCount())

        val drained = SecureTextLoRaBridge.drain()
        assertEquals(1, drained.size)
        assertEquals(envelope.id, drained[0].id)
        assertEquals(MlsEnvelope.ROUTE_LORA, drained[0].route)
        assertTrue(drained[0].ciphertext.contentEquals(envelope.ciphertext))
        assertEquals(0, SecureTextLoRaBridge.pendingCount())

        val retried = drained[0]
        SecureTextLoRaBridge.requeue(listOf(retried))
        assertEquals(1, SecureTextLoRaBridge.pendingCount())
        assertEquals(retried.id, SecureTextLoRaBridge.drain().single().id)
    }

    @Test
    fun routePolicyDefaultMatchesCarryProfileAndPersists() {
        val carry = au.com.whiterabbit.secretsquirrels.transport.PhoneCarry.included(context)
        val expectedDefault = if (carry) SecureRoutePolicy.P2P_FIRST else SecureRoutePolicy.AUTO
        assertEquals(expectedDefault, SecureRouteStore.get(context))
        assertEquals(SecureRoutePolicy.PREFER_LORA, SecureRouteStore.next(context))
        SecureRouteStore.set(context, SecureRoutePolicy.PREFER_LORA)
        assertEquals(SecureRoutePolicy.PREFER_LORA, SecureRouteStore.get(context))
        assertEquals(SecureRoutePolicy.INTERNET_ONLY, SecureRouteStore.next(context))
        SecureRouteStore.set(context, SecureRoutePolicy.INTERNET_ONLY)
        assertEquals(SecureRoutePolicy.INTERNET_ONLY, SecureRouteStore.get(context))
        assertEquals(SecureRoutePolicy.AUTO, SecureRouteStore.next(context))
        SecureRouteStore.set(context, SecureRoutePolicy.AUTO)
        assertEquals(SecureRoutePolicy.AUTO, SecureRouteStore.get(context))
        if (carry) {
            assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRouteStore.next(context))
            SecureRouteStore.set(context, SecureRoutePolicy.P2P_FIRST)
            assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRouteStore.get(context))
        } else {
            assertEquals(SecureRoutePolicy.PREFER_LORA, SecureRouteStore.next(context))
        }
    }

    @Test
    fun loraRawSendFailsClosedWithoutRadio() {
        assertFalse(LoraRadio.sendRawPayload(byteArrayOf(1, 2, 3, 4)))
        assertFalse(LoraRadio.sendRawPayload(ByteArray(0)))
    }
}
