package au.com.whiterabbit.secretsquirrels.transport.secure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MlsEnvelopeRouteTest {

    private fun envelope(route: String) = MlsEnvelope(
        id = "id",
        from = "#alpha",
        to = "#beta",
        kind = MlsEnvelope.KIND_APPLICATION,
        ciphertext = byteArrayOf(1, 2, 3),
        identityEpoch = 2L,
        senderFingerprint = "",
        route = route
    )

    @Test
    fun acceptsKnownRoutes() {
        for (route in MlsEnvelope.ROUTES) {
            assertEquals(route, envelope(route).route)
        }
        val created = MlsEnvelope.create(
            from = "#alpha",
            to = "#beta",
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = byteArrayOf(9, 8, 7),
            identityEpoch = 2L
        ).copy(route = MlsEnvelope.ROUTE_LORA)
        assertEquals("LORA", created.route)
    }

    @Test
    fun rejectsUnknownRoutes() {
        assertTrue(runCatching { envelope("lora") }.isFailure)
        assertTrue(runCatching { envelope("BLE") }.isFailure)
        assertTrue(runCatching { envelope("internet") }.isFailure)
        assertTrue(runCatching { envelope("") }.isFailure)
    }
}
