package au.com.whiterabbit.secretsquirrels.calling

import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import au.com.whiterabbit.secretsquirrels.transport.CallServers

/** The parts of a call that need a camera, a screen and something to draw on. */
interface DeviceCallMedia : CallMedia {
    fun setMuted(muted: Boolean)
    fun setCamera(on: Boolean): Boolean
    fun flipCamera()

    /** [permission] is what Android handed back when the user agreed to share the screen. */
    fun startScreen(permission: Intent, onStopped: () -> Unit): Boolean
    fun stopScreen()

    fun showIn(theirs: ViewGroup, ours: ViewGroup)
    fun stopShowing()
}

interface CallMediaFactory {
    fun open(
        context: Context,
        camera: Boolean,
        servers: CallServers,
        relayOnly: Boolean,
        events: CallMedia.Events
    ): DeviceCallMedia
}

/** Finds the calling engine in builds that include it, the way encrypted messaging is found. */
object CallMediaBridge {
    private const val IMPLEMENTATION =
        "au.com.whiterabbit.secretsquirrels.transport.secure.calls.WebRtcCalls"

    val factory: CallMediaFactory? = try {
        Class.forName(IMPLEMENTATION).getDeclaredField("INSTANCE").apply { isAccessible = true }
            .get(null) as? CallMediaFactory
    } catch (_: Throwable) {
        null
    }
}
