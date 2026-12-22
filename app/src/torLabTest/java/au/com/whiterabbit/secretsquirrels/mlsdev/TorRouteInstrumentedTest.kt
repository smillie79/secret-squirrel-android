package au.com.whiterabbit.secretsquirrels.mlsdev

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class TorRouteInstrumentedTest {
    @Test fun queueKeepsRouteAcrossReopen() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "route_test_" + java.util.UUID.randomUUID().toString()
        val names = listOf(key+"state", key+"out", key+"in")
        fun open() = MlsDevMessaging(ctx, "#lab-a", 101L, key, names[0], names[1], names[2])
        val data = byteArrayOf(1,2,3)
        try {
            val first = open()
            try {
                first.queueOutgoing("#lab-b", "application", data)
                first.queueOutgoing("#lab-b", "application", byteArrayOf(4), route="DIRECT")
            } finally { first.close() }
            val next = open()
            try {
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
