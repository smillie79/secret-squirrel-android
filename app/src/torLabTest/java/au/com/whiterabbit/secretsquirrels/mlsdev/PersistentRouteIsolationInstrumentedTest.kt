package au.com.whiterabbit.secretsquirrels.mlsdev

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Manual live Direct/Tor persistent isolation probe (not in normal CI class lists).
 * Requires Orbot for TOR, the temporary direct test harness for DIRECT, and both token
 * files in the app's private files directory.
 */
@RunWith(AndroidJUnit4::class)
class PersistentRouteIsolationInstrumentedTest {
    private companion object {
        const val TAG = "SS_ISOLATION"
    }

    private fun event(name: String, payload: JSONObject) {
        Log.i(TAG, payload.put("event", name).toString())
    }

    private fun health(
        wire: PersistentWire,
        ticket: Route.Ticket,
        token: String,
        scope: String
    ): Pair<Boolean, Double> {
        val started = System.nanoTime()
        val ok = wire.call(ticket, token, "#lab-a", "health", JSONObject(), scope)
            .optBoolean("ok", false)
        return Pair(ok, (System.nanoTime() - started) / 1_000_000.0)
    }

    private fun expectFailure(label: String, block: () -> Unit) {
        val failed = try {
            block()
            false
        } catch (_: Exception) {
            true
        }
        event("cross_route", JSONObject().put("case", label).put("failed", failed))
        assertTrue("expected $label to fail", failed)
    }

    @Test
    fun persistentRouteIsolation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val torToken = File(context.filesDir, "persist-token-tor").readText().trim()
        val directToken = File(context.filesDir, "persist-token-direct").readText().trim()
        assertTrue(torToken.matches(Regex("[a-f0-9]{64}")))
        assertTrue(directToken.matches(Regex("[a-f0-9]{64}")))

        val routeTor = Route()
        val torTicket = routeTor.ticket()
        val routeDirect = Route().apply { confirmDirect() }
        val directTicket = routeDirect.ticket()
        val wire = PersistentWire()
        try {
            expectFailure("direct_token_on_tor") {
                wire.call(torTicket, directToken, "#lab-a", "health", JSONObject(), "isolation")
            }
            expectFailure("tor_token_on_direct") {
                wire.call(directTicket, torToken, "#lab-a", "health", JSONObject(), "isolation")
            }
            assertEquals(0, wire.pooledConnectionCount(Route.Mode.TOR))
            assertEquals(0, wire.pooledConnectionCount(Route.Mode.DIRECT))

            val (torOk, torFirstMs) = health(wire, torTicket, torToken, "isolation")
            assertTrue("tor health failed", torOk)
            assertEquals(1, wire.pooledConnectionCount(Route.Mode.TOR))
            assertEquals(0, wire.pooledConnectionCount(Route.Mode.DIRECT))

            val (directOk, directFirstMs) = health(wire, directTicket, directToken, "isolation")
            assertTrue("direct health failed", directOk)
            assertEquals(1, wire.pooledConnectionCount(Route.Mode.TOR))
            assertEquals(1, wire.pooledConnectionCount(Route.Mode.DIRECT))

            val (torAgainOk, torAgainMs) = health(wire, torTicket, torToken, "isolation")
            val (directAgainOk, directAgainMs) = health(wire, directTicket, directToken, "isolation")
            assertTrue("tor reuse failed", torAgainOk)
            assertTrue("direct reuse failed", directAgainOk)
            assertEquals(1, wire.pooledConnectionCount(Route.Mode.TOR))
            assertEquals(1, wire.pooledConnectionCount(Route.Mode.DIRECT))

            // Invalidate the Tor ticket as a route change would; PersistentWire must close
            // both route pools and fail closed.
            routeTor.selectTor()
            expectFailure("stale_route_ticket") {
                wire.call(torTicket, torToken, "#lab-a", "health", JSONObject(), "isolation")
            }
            assertEquals(0, wire.pooledConnectionCount(Route.Mode.TOR))
            assertEquals(0, wire.pooledConnectionCount(Route.Mode.DIRECT))

            val freshTicket = routeTor.ticket()
            val (freshOk, freshMs) = health(wire, freshTicket, torToken, "isolation")
            assertTrue("fresh tor health failed", freshOk)
            assertEquals(1, wire.pooledConnectionCount(Route.Mode.TOR))
            assertEquals(0, wire.pooledConnectionCount(Route.Mode.DIRECT))

            event(
                "summary",
                JSONObject()
                    .put("torMs", Math.round(torFirstMs * 1000.0) / 1000.0)
                    .put("directMs", Math.round(directFirstMs * 1000.0) / 1000.0)
                    .put("torReuseMs", Math.round(torAgainMs * 1000.0) / 1000.0)
                    .put("directReuseMs", Math.round(directAgainMs * 1000.0) / 1000.0)
                    .put("freshAfterRouteCloseMs", Math.round(freshMs * 1000.0) / 1000.0)
                    .put("separatePools", true)
                    .put("routeChangeClosedBothPools", true)
            )
        } finally {
            wire.cancel()
        }
        assertEquals(0, wire.pooledConnectionCount(Route.Mode.TOR))
        assertEquals(0, wire.pooledConnectionCount(Route.Mode.DIRECT))
    }
}
