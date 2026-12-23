package au.com.whiterabbit.secretsquirrels.mlsdev

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Manual persistent-transport certificate pin probe (not in normal CI class lists).
 * Requires a connected Orbot/token file and, for reconnect mode, host-side certificate
 * rotation during the pause. Records fixed events under SS_PINPROBE and SS_LATENCY only.
 */
@RunWith(AndroidJUnit4::class)
class PersistentPinProbeInstrumentedTest {
    private companion object {
        const val TAG = "SS_PINPROBE"
    }

    private fun event(name: String, payload: JSONObject) {
        Log.i(TAG, payload.put("event", name).toString())
    }

    @Test
    fun persistentPinProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("mode") ?: "open"
        val pauseMs = args.getString("pauseMs")?.toLongOrNull() ?: 35_000L
        val expectSecondOk = args.getString("expectSecondOk")?.toBooleanStrictOrNull() ?: true
        val token = File(context.filesDir, "bench-token").readText().trim()
        assertTrue(token.matches(Regex("[a-f0-9]{64}")))

        val route = Route()
        val ticket = route.ticket()
        val wire = PersistentWire()
        var firstOk = false
        var secondOk = false
        var secondMs = 0.0
        try {
            firstOk = try {
                wire.call(ticket, token, "#lab-a", "health", JSONObject(), "pinprobe")
                    .optBoolean("ok", false)
            } catch (_: Exception) {
                false
            }
            event("first", JSONObject().put("ok", firstOk).put("open", wire.pooledConnectionCount(Route.Mode.TOR)))
            assertTrue("first health failed", firstOk)

            if (mode == "open") {
                val started = System.nanoTime()
                val second = wire.call(ticket, token, "#lab-a", "health", JSONObject(), "pinprobe")
                secondMs = (System.nanoTime() - started) / 1_000_000.0
                secondOk = second.optBoolean("ok", false)
                event("second", JSONObject().put("ok", secondOk).put("open", wire.pooledConnectionCount(Route.Mode.TOR)))
                assertTrue("second health failed", secondOk)
                assertEquals(1, wire.pooledConnectionCount(Route.Mode.TOR))
            } else {
                Thread.sleep(pauseMs)
                val openBefore = wire.pooledConnectionCount(Route.Mode.TOR)
                event("after_pause", JSONObject().put("open", openBefore).put("pauseMs", pauseMs))
                val started = System.nanoTime()
                secondOk = try {
                    wire.call(ticket, token, "#lab-a", "health", JSONObject(), "pinprobe")
                        .optBoolean("ok", false)
                } catch (_: Exception) {
                    false
                }
                secondMs = (System.nanoTime() - started) / 1_000_000.0
                event("second", JSONObject().put("ok", secondOk).put("open", wire.pooledConnectionCount(Route.Mode.TOR)))
                if (expectSecondOk) {
                    assertTrue("expected reconnect health success", secondOk)
                } else {
                    assertFalse("expected reconnect pin rejection", secondOk)
                }
            }
            event(
                "summary",
                JSONObject()
                    .put("mode", mode)
                    .put("firstOk", firstOk)
                    .put("secondOk", secondOk)
                    .put("secondMs", Math.round(secondMs * 1000.0) / 1000.0)
                    .put("expectSecondOk", expectSecondOk)
            )
        } finally {
            wire.cancel()
        }
    }
}
