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
    fun immediateFlagDefaultsFalseAndCanBeSetWithoutChangingId() {
        val ordinary = MlsEnvelope.create(
            from = "#alpha",
            to = "#beta",
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = byteArrayOf(4, 5, 6),
            identityEpoch = 2L
        )
        assertEquals(false, ordinary.immediate)
        val urgent = ordinary.copy(immediate = true)
        assertEquals(true, urgent.immediate)
        assertEquals(ordinary.id, urgent.id)
    }
}
