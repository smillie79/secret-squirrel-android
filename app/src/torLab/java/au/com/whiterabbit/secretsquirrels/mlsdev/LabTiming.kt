package au.com.whiterabbit.secretsquirrels.mlsdev

import android.util.Log
import org.json.JSONObject

/**
 * Development-only stage timing for the Tor text lab.
 *
 * Logs one structured line per measured stage to logcat under the SS_LATENCY tag.
 * Never include credentials, message plaintext, ciphertext or envelope ids here.
 */
internal object LabTiming {
    const val TAG = "SS_LATENCY"

    fun now(): Long = System.nanoTime()

    fun elapsedMs(startNanos: Long): Double =
        (System.nanoTime() - startNanos).coerceAtLeast(0L) / 1_000_000.0

    @JvmStatic
    fun record(
        phase: String,
        stage: String,
        ms: Double,
        op: String = "",
        route: String = "",
        role: String = "",
        extra: JSONObject? = null
    ) {
        val payload = JSONObject()
            .put("phase", phase)
            .put("stage", stage)
            .put("ms", round3(ms))
            .put("op", op)
            .put("route", route)
            .put("role", role)
        if (extra != null) payload.put("extra", extra)
        Log.i(TAG, payload.toString())
    }

    private fun round3(value: Double): Double = Math.round(value * 1000.0) / 1000.0
}
