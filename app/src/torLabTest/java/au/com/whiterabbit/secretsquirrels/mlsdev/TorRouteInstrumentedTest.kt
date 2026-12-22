package au.com.whiterabbit.secretsquirrels.mlsdev

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class TorRouteInstrumentedTest {
    @Test fun queueKeepsRouteAcrossReopen() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "route_test_" + java.util.UUID.randomUUID().toString()
        val names = listOf(
            key+"state", key+"out", key+"in",
            key+"state.journal", key+"state.messages",
            MlsDevMessaging.wipeMarkerName(key+"state")
        )
        fun open() = MlsDevMessaging(ctx, "#lab-a", 101L, key, names[0], names[1], names[2])
        val data = byteArrayOf(1,2,3)
        assertTrue(LabConfig.TOR_EPOCH != LabConfig.DIRECT_EPOCH)
        assertEquals(LabConfig.TOR_EPOCH, TransportIsolation.epochFor(Route.Mode.TOR, LabConfig.TOR_EPOCH, LabConfig.DIRECT_EPOCH))
        assertEquals(LabConfig.DIRECT_EPOCH, TransportIsolation.epochFor(Route.Mode.DIRECT, LabConfig.TOR_EPOCH, LabConfig.DIRECT_EPOCH))
        assertEquals("TOR", TransportIsolation.routeHeader(Route.Mode.TOR))
        assertEquals("DIRECT", TransportIsolation.routeHeader(Route.Mode.DIRECT))
        var fingerprint = ""
        try {
            val first = open()
            try {
                fingerprint = first.identity().fingerprint
                first.queueOutgoing("#lab-b", "application", data)
                first.queueOutgoing("#lab-b", "application", byteArrayOf(4), route="DIRECT")
            } finally { first.close() }
            val next = open()
            try {
                assertEquals(fingerprint, next.identity().fingerprint)
                val q = next.outboxEnvelopes()
                assertEquals(listOf("TOR","DIRECT"), q.map { it.route })
                val route = Route()
                assertTrue(runCatching { route.ticket().check(q[1].route) }.isFailure)
                route.confirmDirect()
                assertTrue(runCatching { route.ticket().check(q[0].route) }.isFailure)
                assertTrue(runCatching {
                    next.queueOutgoing("#lab-b","application",data,route="DIRECT")
                }.exceptionOrNull() is IllegalArgumentException)
                val old = q[0].toJson()
                old.remove("route")
                assertEquals("TOR", MlsDevEnvelope.fromJson(old).route)
                assertEquals(2, next.outboxEnvelopes().size)
            } finally { next.close() }
        } finally {
            names.forEach { android.util.AtomicFile(ctx.getFileStreamPath(it)).delete() }
            MlsDevKeystore(key).deleteKey()
        }
    }
}
