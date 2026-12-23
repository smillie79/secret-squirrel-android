package au.com.whiterabbit.secretsquirrels.mlsdev

import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Manual A/B transport benchmark (Milestone 7E.1). Not included in normal CI class lists:
 * it requires a connected Orbot/Tor transport and benchmark token files.
 *
 * `role=A|B` selects the credential; `iterations=50` sends one synthetic application
 * message and one encoded delivery-receipt frame per iteration, for both fresh-per-request
 * (`Wire`) and persistent (`PersistentWire`) configurations. Two devices each running 50
 * iterations produce 100 messages and 100 receipts per configuration.
 */
@RunWith(AndroidJUnit4::class)
class PersistentTransportBenchmarkInstrumentedTest {
    private companion object {
        const val TAG = "SS_BENCHMARK"
        const val MESSAGE_BYTES = 256
    }

    private fun log(
        config: String,
        kind: String,
        role: String,
        ms: Double,
        ok: Boolean,
        retries: Int = 0
    ) {
        val record = JSONObject()
            .put("config", config)
            .put("kind", kind)
            .put("role", role)
            .put("ms", Math.round(ms * 1000.0) / 1000.0)
            .put("ok", ok)
            .put("retries", retries)
        Log.i(TAG, record.toString())
    }

    private fun elapsedMs(startNanos: Long): Double =
        (System.nanoTime() - startNanos).coerceAtLeast(0L) / 1_000_000.0

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun messageBody(iteration: Int, seed: Int): JSONObject {
        val bytes = ByteArray(MESSAGE_BYTES) { index ->
            ((iteration * 37 + index * 13 + seed) and 0xff).toByte()
        }
        return JSONObject().put("kind", "application").put("ciphertext_b64", b64(bytes))
    }

    private fun receiptBody(iteration: Int, seed: Int): JSONObject {
        val id = (0 until 64).joinToString("") { index ->
            "0123456789abcdef"[(iteration * 7 + index * 3 + seed) and 0xf].toString()
        }
        val frame = MlsDevReceipts.encode(MlsDevReceiptType.DELIVERY, id)
        return JSONObject().put("kind", "application").put("ciphertext_b64", b64(frame))
    }

    private fun runLoop(
        config: String,
        role: String,
        iterations: Int,
        seed: Int,
        call: (JSONObject) -> JSONObject
    ): Int {
        var failures = 0
        for (iteration in 0 until iterations) {
            for ((kind, body) in listOf(
                "message" to messageBody(iteration, seed),
                "receipt" to receiptBody(iteration, seed + 17)
            )) {
                val started = System.nanoTime()
                var attempts = 0
                var ok = false
                while (attempts < 2 && !ok) {
                    attempts++
                    ok = try {
                        val result = call(body)
                        result.optBoolean("ok", false) && result.optString("id", "").isNotEmpty()
                    } catch (_: Exception) {
                        false
                    }
                }
                val ms = elapsedMs(started)
                if (!ok) failures++
                log(config, kind, role, ms, ok, retries = attempts - 1)
            }
        }
        return failures
    }

    @Test
    fun benchmarkFreshVsPersistent() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val roleArg = args.getString("role") ?: "A"
        val role = if (roleArg == "B") "#lab-b" else "#lab-a"
        val iterations = args.getString("iterations")?.toIntOrNull() ?: 50
        val token = File(context.filesDir, "bench-token").readText().trim()
        assertTrue(token.matches(Regex("[a-f0-9]{64}")))

        val route = Route()
        val ticket = route.ticket()
        val scope = "benchmark:$roleArg"
        val fresh = Wire()
        val persistent = PersistentWire()
        var failures = 0
        try {
            // Cold persistent connection establishment + warm-up (not part of message stats).
            val coldStart = System.nanoTime()
            val coldOk = try {
                persistent.call(ticket, token, role, "health", JSONObject(), scope)
                true
            } catch (_: Exception) {
                false
            }
            log("persistent", "cold_open", role, elapsedMs(coldStart), coldOk)
            if (!coldOk) failures++

            failures += runLoop("persistent", role, iterations, seed = 1) { body ->
                persistent.call(ticket, token, role, "send", body, scope)
            }
            persistent.cancel()

            failures += runLoop("fresh", role, iterations, seed = 101) { body ->
                fresh.call(ticket, token, role, "send", body)
            }
        } finally {
            persistent.cancel()
            fresh.cancel()
        }
        assertTrue("transport benchmark failures: $failures", failures == 0)
    }
}
