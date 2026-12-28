package au.com.whiterabbit.secretsquirrels.transport

import android.content.Context

/**
 * Production seam for the Top Secret (embedded Tor) mode — 0.3.4.
 *
 * Default builds compile only this bridge and do not carry the Tor binary. The candidate build
 * (`-PssTorCandidate=true`) adds `transport.topsecret.TopSecretTor`, which binds the embedded
 * Guardian Project TorService; it is loaded once via reflection.
 */
interface TopSecretTransport {
    var onChanged: (() -> Unit)?
    fun isEnabled(context: Context): Boolean
    fun setEnabled(context: Context, enabled: Boolean)
    fun start(context: Context)
    fun stop(context: Context)
    fun status(context: Context): String
    fun phase(context: Context): String

    /** Local port of Tor's HTTPS tunnel, or 0 while Tor is not connected. */
    fun tunnelPort(): Int
}

object TopSecretBridge {
    private const val IMPLEMENTATION =
        "au.com.whiterabbit.secretsquirrels.transport.topsecret.TopSecretTor"

    private val implementation: TopSecretTransport? = try {
        val type = Class.forName(IMPLEMENTATION)
        val field = type.getDeclaredField("INSTANCE").apply { isAccessible = true }
        field.get(null) as? TopSecretTransport
    } catch (_: Throwable) {
        null
    }

    val available: Boolean
        get() = implementation != null

    var onChanged: (() -> Unit)?
        get() = implementation?.onChanged
        set(value) {
            implementation?.onChanged = value
        }

    fun isEnabled(context: Context): Boolean {
        // Builds without the Tor implementation simply do not have Top Secret (the switch
        // shows as unavailable). If the implementation exists but its saved preference
        // cannot be read, treat Top Secret as on: a preference error must never fall back
        // to a direct connection.
        val impl = implementation ?: return false
        return runCatching { impl.isEnabled(context) }.getOrDefault(true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching { implementation?.setEnabled(context, enabled) }
    }

    fun start(context: Context) {
        runCatching { implementation?.start(context) }
    }

    fun stop(context: Context) {
        runCatching { implementation?.stop(context) }
    }

    fun status(context: Context): String =
        runCatching { implementation?.status(context) }.getOrNull()
            ?: "Top Secret is not available in this build."

    fun tunnelPort(): Int = runCatching { implementation?.tunnelPort() }.getOrNull() ?: 0

    fun phase(context: Context): String =
        runCatching { implementation?.phase(context) }.getOrNull() ?: "UNAVAILABLE"
}

/** Pure phase mapping for the Top Secret / Tor status broadcasts (unit tested on the host). */
object TopSecretPhases {
    enum class Phase { OFF, STARTING, ON, CIRCUIT, ERROR }

    fun forStatus(raw: String?): Phase = when (raw) {
        "STARTING" -> Phase.STARTING
        "ON" -> Phase.ON
        "CIRCUIT_ESTABLISHED" -> Phase.CIRCUIT
        "STOPPING", "OFF" -> Phase.OFF
        else -> Phase.ERROR
    }

    fun label(phase: Phase): String = when (phase) {
        Phase.OFF -> "Top Secret is off."
        Phase.STARTING -> "Starting embedded Tor…"
        Phase.ON -> "Connected to Tor."
        Phase.CIRCUIT -> "Connected through Tor — circuit established."
        Phase.ERROR -> "Tor reported an error."
    }
}
