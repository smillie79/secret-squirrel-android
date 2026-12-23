package au.com.whiterabbit.secretsquirrels.mlsdev

import android.net.TrafficStats
import android.os.Process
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
 * Manual persistent-transport lifecycle probe (not in normal CI class lists).
 *
 * mode=idle: overrides the lab idle timeout, opens a connection, pauses, and verifies
 * whether the pool was retained or closed (uses bench-token).
 * mode=age: keeps the connection active for longer than the 5-minute maximum age and
 * verifies the bounded reconnect occurs (uses bench-token).
 */
@RunWith(AndroidJUnit4::class)
class PersistentLifecycleInstrumentedTest {
    private companion object {
        const val TAG = "SS_LIFECYCLE"
    }

    private fun event(name: String, payload: JSONObject) {
        Log.i(TAG, payload.put("event", name).toString())
    }

    private fun token(): String {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val value = File(context.filesDir, "bench-token").readText().trim()
        assertTrue(value.matches(Regex("[a-f0-9]{64}")))
        return value
    }

    private fun health(wire: PersistentWire, ticket: Route.Ticket, token: String): Pair<Boolean, Double> {
        val started = System.nanoTime()
        val ok = wire.call(ticket, token, "#lab-a", "health", JSONObject(), "lifecycle")
            .optBoolean("ok", false)
        return Pair(ok, (System.nanoTime() - started) / 1_000_000.0)
    }

    @Test
    fun lifecycleProbe() {
        val args = InstrumentationRegistry.getArguments()
        when (args.getString("mode") ?: "idle") {
            "idle" -> idleProbe(args)
            "age" -> ageProbe(args)
            else -> throw IllegalArgumentException("unknown lifecycle probe mode")
        }
    }

    private fun idleProbe(args: android.os.Bundle) {
        val label = args.getString("label") ?: "idle"
        val idleMs = args.getString("idleMs")?.toLongOrNull() ?: 30_000L
        val pauseMs = args.getString("pauseMs")?.toLongOrNull() ?: 35_000L
        val token = token()
        PersistentTransportPolicy.setIdleTimeoutForTest(idleMs)
        val wire = PersistentWire()
        val ticket = Route().ticket()
        try {
            val uid = Process.myUid()
            val rxBefore = TrafficStats.getUidRxBytes(uid)
            val txBefore = TrafficStats.getUidTxBytes(uid)
            val (firstOk, firstMs) = health(wire, ticket, token)
            assertTrue("first health failed", firstOk)
            event(
                "idle_start",
                JSONObject()
                    .put("label", label)
                    .put("idleMs", idleMs)
                    .put("pauseMs", pauseMs)
                    .put("firstMs", Math.round(firstMs * 1000.0) / 1000.0)
                    .put("open", wire.pooledConnectionCount(Route.Mode.TOR))
            )
            Thread.sleep(pauseMs)
            val openBeforeSecond = wire.pooledConnectionCount(Route.Mode.TOR)
            val (secondOk, secondMs) = health(wire, ticket, token)
            assertTrue("second health failed", secondOk)
            val expectedOpen = if (pauseMs < idleMs - 2_000L) 1 else if (pauseMs > idleMs + 2_000L) 0 else -1
            if (expectedOpen >= 0) {
                assertEquals("unexpected pool state after pause", expectedOpen, openBeforeSecond)
            }
            val rxAfter = TrafficStats.getUidRxBytes(uid)
            val txAfter = TrafficStats.getUidTxBytes(uid)
            event(
                "idle_summary",
                JSONObject()
                    .put("label", label)
                    .put("idleMs", idleMs)
                    .put("pauseMs", pauseMs)
                    .put("openBeforeSecond", openBeforeSecond)
                    .put("reused", openBeforeSecond == 1)
                    .put("firstMs", Math.round(firstMs * 1000.0) / 1000.0)
                    .put("secondMs", Math.round(secondMs * 1000.0) / 1000.0)
                    .put("appRxBytesDelta", if (rxBefore >= 0 && rxAfter >= 0) rxAfter - rxBefore else -1)
                    .put("appTxBytesDelta", if (txBefore >= 0 && txAfter >= 0) txAfter - txBefore else -1)
            )
        } finally {
            wire.cancel()
            PersistentTransportPolicy.resetIdleTimeoutForTest()
        }
    }

    private fun ageProbe(args: android.os.Bundle) {
        val durationMs = args.getString("durationMs")?.toLongOrNull() ?: 330_000L
        val intervalMs = args.getString("intervalMs")?.toLongOrNull() ?: 12_000L
        val token = token()
        val wire = PersistentWire()
        val ticket = Route().ticket()
        try {
            val startedAt = System.currentTimeMillis()
            var calls = 0
            var failures = 0
            var reopens = 0
            var maxCallMs = 0.0
            val (firstOk, firstMs) = health(wire, ticket, token)
            calls++
            if (!firstOk) failures++
            maxCallMs = maxOf(maxCallMs, firstMs)
            event(
                "age_start",
                JSONObject().put("durationMs", durationMs).put("intervalMs", intervalMs)
                    .put("open", wire.pooledConnectionCount(Route.Mode.TOR))
            )
            while (System.currentTimeMillis() - startedAt < durationMs) {
                Thread.sleep(intervalMs)
                if (wire.pooledConnectionCount(Route.Mode.TOR) == 0) reopens++
                val (ok, ms) = health(wire, ticket, token)
                calls++
                if (!ok) failures++
                maxCallMs = maxOf(maxCallMs, ms)
            }
            assertEquals("age probe failures", 0, failures)
            if (durationMs > 315_000L) {
                assertTrue("expected at least one max-age reopen, got $reopens", reopens >= 1)
            }
            event(
                "age_summary",
                JSONObject()
                    .put("durationMs", System.currentTimeMillis() - startedAt)
                    .put("calls", calls)
                    .put("failures", failures)
                    .put("reopensAfterAgeClose", reopens)
                    .put("maxCallMs", Math.round(maxCallMs * 1000.0) / 1000.0)
                    .put("open", wire.pooledConnectionCount(Route.Mode.TOR))
            )
        } finally {
            wire.cancel()
        }
    }
}
