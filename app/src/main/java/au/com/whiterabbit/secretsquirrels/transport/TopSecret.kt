package au.com.whiterabbit.secretsquirrels.transport

import android.content.Context
import au.com.whiterabbit.secretsquirrels.BuildConfig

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
    fun setEnabled(context: Context, enabled: Boolean): Boolean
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

    private val gate = TorGate(expected = BuildConfig.EXPECT_TOR, present = implementation != null)

    /** Tor should be in this build and is not, so relay and directory connections stay blocked. */
    val missingRequiredClient: Boolean
        get() = gate.missing

    val saveFailed: Boolean
        get() = gate.saveFailed

    var onChanged: (() -> Unit)?
        get() = implementation?.onChanged
        set(value) {
            implementation?.onChanged = value
        }

    fun isEnabled(context: Context): Boolean = gate.isOn { requireNotNull(implementation).isEnabled(context) }

    /** False if the choice could not be saved. Nothing new connects until one is. */
    fun setEnabled(context: Context, enabled: Boolean): Boolean =
        gate.save { requireNotNull(implementation).setEnabled(context, enabled) }

    fun start(context: Context) {
        runCatching { implementation?.start(context) }
    }

    fun stop(context: Context) {
        runCatching { implementation?.stop(context) }
    }

    fun status(context: Context): String =
        runCatching { implementation?.status(context) }.getOrNull()
            ?: "Top Secret is not available in this build."

    fun tunnelPort(): Int = gate.port { requireNotNull(implementation).tunnelPort() }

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
