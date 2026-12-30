package au.com.whiterabbit.secretsquirrels.calling

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.messaging.MessageBody
import au.com.whiterabbit.secretsquirrels.messaging.SecureBackgroundSync
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncConfigStore
import au.com.whiterabbit.secretsquirrels.transport.CallServers
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge
import java.security.SecureRandom
import java.util.concurrent.Executors

/** What our own side is doing. */
data class CallControls(
    val muted: Boolean = false,
    val camera: Boolean = false,
    val screen: Boolean = false
)

/**
 * The phone's one call. It lives outside any screen, so a call can ring while the app is
 * closed and carry on while the user looks at something else. It never opens the PIN-locked
 * vault: the background sync settings already hold what is needed to reach a contact.
 *
 * Everything runs on the main thread except the network, which has a thread of its own.
 */
object Calls {
    // A check is one small request, so this asks no more of the relay than 3 s used to.
    private const val POLL_MS = 1_500L
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private val polls = CallPollQueue(network)

    // A thread of its own, so finding the call relay never waits behind a message.
    private val lookups = Executors.newSingleThreadExecutor()
    private val relayDetails = CallRelayDetails(SystemClock::elapsedRealtime, SecureTextBridge::callServers)
    private var preparedFor: String? = null
    internal val actions = CallActions()
    private val random = SecureRandom()

    // Only ever the application context.
    @SuppressLint("StaticFieldLeak")
    private var app: Context? = null
    private var media: WaitingMedia? = null

    // Holds the application's audio service only. Belongs to the call, not to its screen.
    @SuppressLint("StaticFieldLeak")
    private var audio: CallAudio? = null

    // The ringback tone a caller hears while the other phone rings.
    private var dialTone: DialTone? = null
    private val names = HashMap<String, String>()
    private val results = LinkedHashMap<String, FinishedCall>()

    var controls = CallControls()
        private set

    /** Set by the call screen while it is showing. */
    var onScreenChange: (() -> Unit)? = null

    /** Set by the main screen while it is open, so finished calls reach the history. */
    var onFinished: (() -> Unit)? = null

    /** Why the last call could not go ahead, for the screen to say once. */
    var lastEnd: CallEnd? = null
        private set
    var problem: String = ""
        private set

    val available: Boolean
        get() = CallMediaBridge.factory != null && SecureTextBridge.available

    val current: CallInfo?
        get() = engine.call

    private val engine = CallEngine(
        clock = System::currentTimeMillis,
        newId = { ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) } },
        send = ::send,
        openMedia = { video, events -> WaitingMedia(video, events).also { media = it } },
        later = { delay, action -> main.postDelayed({ action() }, delay) },
        changed = ::changed,
        finished = ::finished
    )

    /** Why a call cannot be made right now, or null if it can. */
    fun blockedReason(context: Context): String? = when {
        !available -> "Calls are not in this build."
        TopSecretBridge.isEnabled(context) ->
            "Calls are off while Top Secret is on. Tor cannot carry them, and calling around it would show your address."
        InternetRoute.light -> "Calls need a normal internet connection. Messages still work over satellite."
        engine.call != null -> "You are already on a call."
        else -> null
    }

    fun start(context: Context, peer: String, name: String, video: Boolean): Boolean {
        app = context.applicationContext
        names[peer.lowercase()] = name
        problem = ""
        controls = CallControls(camera = video && allowed(Manifest.permission.CAMERA))
        return setupTrace("SS.dial") { engine.start(peer, video) }
    }

    /** Safe to call from any thread, and more than once with the same message. */
    fun arrived(context: Context, from: String, signal: CallSignal, mayRing: Boolean) {
        val appContext = context.applicationContext
        main.post {
            app = appContext
            if (!available) return@post
            val reachable = !TopSecretBridge.isEnabled(appContext) && !InternetRoute.light
            engine.arrived(from, signal, mayRing && reachable)
        }
    }

    fun answer() {
        if (engine.call?.phase != CallPhase.RINGING) return
        problem = ""
        controls = CallControls(camera = engine.call?.video == true && allowed(Manifest.permission.CAMERA))
        setupTrace("SS.answer") { engine.answer() }
    }

    fun hangUp() = engine.hangUp()

    fun nameFor(peer: String): String = names[peer.lowercase()] ?: peer

    fun remember(peer: String, name: String) {
        names[peer.lowercase()] = name
    }

    /** Hands over calls that finished since last time, for the history in the vault. */
    fun takeResults(): List<FinishedCall> = results.values.toList().also { results.clear() }

    // --------------------------------------------------------------- the buttons

    fun toggleMute() {
        controls = controls.copy(muted = !controls.muted)
        media?.withReal { it.setMuted(controls.muted) }
        onScreenChange?.invoke()
    }

    fun toggleCamera() {
        val on = !controls.camera
        if (on && !allowed(Manifest.permission.CAMERA)) return
        controls = controls.copy(camera = on)
        // Android wants to know the camera is in use before it is opened.
        CallService.refresh()
        media?.withReal {
            if (!it.setCamera(on)) {
                controls = controls.copy(camera = false)
                CallService.refresh()
            }
            onScreenChange?.invoke()
        }
        onScreenChange?.invoke()
    }

    val speaker: Boolean
        get() = audio?.speaker == true

    fun toggleSpeaker() {
        audio?.let { it.useSpeaker(!it.speaker) }
        onScreenChange?.invoke()
    }

    fun flipCamera() {
        media?.withReal { it.flipCamera() }
    }

    fun startScreen(permission: Intent) {
        controls = controls.copy(screen = true)
        // From Android 14 the service must say it shares the screen before sharing starts.
        CallService.refresh()
        media?.withReal { real ->
            val started = real.startScreen(permission) { main.post { stopScreen() } }
            if (!started) stopScreen()
        }
        onScreenChange?.invoke()
    }

    fun stopScreen() {
        if (!controls.screen) return
        controls = controls.copy(screen = false)
        media?.withReal { it.stopScreen() }
        CallService.refresh()
        onScreenChange?.invoke()
    }

    fun showIn(theirs: ViewGroup, ours: ViewGroup) {
        media?.withReal { it.showIn(theirs, ours) }
    }

    fun stopShowing() {
        media?.withReal { it.stopShowing() }
    }

    // --------------------------------------------------------------- the engine's needs

    private fun allowed(permission: String): Boolean = app?.let {
        ContextCompat.checkSelfPermission(it, permission) == PackageManager.PERMISSION_GRANTED
    } == true

    private fun send(peer: String, signal: CallSignal) {
        val context = app ?: return
        network.execute {
            val config = SecureSyncConfigStore.load(context) ?: return@execute
            val fingerprint = config.peers.firstOrNull { it.first.equals(peer, ignoreCase = true) }?.second.orEmpty()
            val queued = setupTrace("SS.queueSignal") {
                SecureTextBridge.queueText(context, config.handle, peer, fingerprint, MessageBody.call(signal))
            }
            if (queued.ok) {
                setupTrace("SS.flushSignal") { SecureBackgroundSync.sendForCall(context, config.handle) }
            } else if (signal.step == CallSignal.Step.OFFER) {
                main.post {
                    if (engine.call?.id == signal.callId) {
                        problem = queued.message
                        engine.hangUp()
                    }
                }
            }
        }
        // FIFO: release periodic polls only after the signal has its place.
        polls.enqueued(signal.callId, signal.step)
    }

    /** Push wakes are quick but not certain, so also look while something is about to happen. */
    private val poll = object : Runnable {
        override fun run() {
            val phase = engine.call?.phase ?: return
            val context = app ?: return
            if (phase == CallPhase.CONNECTED) return
            polls.request { setupTrace("SS.poll") { SecureBackgroundSync.syncForCall(context) } }
            main.postDelayed(this, POLL_MS)
        }
    }

    private fun changed(info: CallInfo?) {
        val context = app ?: return
        actions.follow(info)
        polls.phaseChanged(info)
        main.removeCallbacks(poll)
        if (info == null) {
            media = null
            controls = CallControls()
            dialTone?.stop()
            dialTone = null
            audio?.end()
            audio = null
            CallService.stop(context)
        } else {
            if (info.phase == CallPhase.RINGING) prepare(context, info.id)
            if (info.phase != CallPhase.RINGING && audio == null) {
                audio = CallAudio(context).also { it.begin(info.video) }
            }
            if (DialTone.playsFor(info.phase)) {
                if (dialTone == null) dialTone = DialTone().also { it.start() }
            } else {
                dialTone?.stop()
                dialTone = null
            }
            if (info.phase != CallPhase.CONNECTED) main.postDelayed(poll, POLL_MS)
            when (info.phase) {
                CallPhase.RINGING -> setupTrace("SS.ringRequested") { CallService.show(context, info) }
                CallPhase.CONNECTED -> setupTrace("SS.connected") { CallService.show(context, info) }
                else -> CallService.show(context, info)
            }
        }
        onScreenChange?.invoke()
    }

    /**
     * Asks our own relay how to reach the call relay while the phone is still ringing. The
     * caller learns nothing from it, and nothing is opened until the call is answered.
     */
    private fun prepare(context: Context, callId: String) {
        if (preparedFor == callId) return
        preparedFor = callId
        lookups.execute { SecureSyncConfigStore.load(context)?.let { relayDetails.get(it.handle) } }
    }

    private fun finished(result: FinishedCall) {
        val context = app ?: return
        if (results.size >= 50) results.remove(results.keys.first())
        results[result.info.id] = result
        if (engine.call == null) lastEnd = result.end
        val listener = onFinished
        if (listener != null) {
            listener()
        } else if (result.end == CallEnd.MISSED) {
            SecureBackgroundSync.notifyMissedCall(context)
        }
    }

    /**
     * Stands in while the call relay's details are fetched, then passes everything on in
     * the order it was asked for.
     */
    private class WaitingMedia(video: Boolean, private val events: CallMedia.Events) : CallMedia {
        private var real: DeviceCallMedia? = null
        private var closed = false
        private val waiting = ArrayList<(DeviceCallMedia) -> Unit>()

        init {
            val context = requireNotNull(app)
            lookups.execute {
                // The saved settings say whether calls must stay on the relay ("Hide my
                // address in calls"). If they cannot be read, do not guess: a call must
                // never go direct because a settings read failed.
                val config = SecureSyncConfigStore.load(context)
                if (config == null) {
                    main.post {
                        if (!closed) {
                            problem = "Could not read your call privacy settings, so the call was not started."
                            events.onFailed()
                        }
                    }
                    return@execute
                }
                val servers = setupTrace("SS.callServers") { relayDetails.get(config.handle) } ?: CallServers()
                val relayOnly = config.hideCallAddress
                main.post { open(context, video, servers, relayOnly) }
            }
        }

        private fun open(context: Context, video: Boolean, servers: CallServers, relayOnly: Boolean) {
            if (closed) return
            val noRelay = servers.urls.none { it.startsWith("turn") }
            // In town with no internet there may be no call relay. Local addresses are enough
            // there, and keep the promise: they say nothing about where this phone is.
            val localOnly = relayOnly && noRelay && servers.fromTown
            if (relayOnly && noRelay && !localOnly) {
                problem = "The call relay cannot be reached. Hide my address in calls needs it, and can be turned off in Settings."
                events.onFailed()
                return
            }
            val opened = try {
                val camera = video && allowed(Manifest.permission.CAMERA)
                requireNotNull(CallMediaBridge.factory).open(
                    context, camera, servers.copy(localOnly = localOnly), relayOnly && !localOnly, events
                )
            } catch (_: Throwable) {
                problem = "This phone could not start the call."
                events.onFailed()
                return
            }
            real = opened
            waiting.forEach { it(opened) }
            waiting.clear()
        }

        fun withReal(action: (DeviceCallMedia) -> Unit) {
            val ready = real
            if (ready != null) action(ready) else if (!closed) waiting.add(action)
        }

        override fun offer() = withReal { it.offer() }
        override fun answer(sdp: String) = withReal { it.answer(sdp) }
        override fun acceptAnswer(sdp: String) = withReal { it.acceptAnswer(sdp) }
        override fun restart() = withReal { it.restart() }
        override fun acceptRestart(sdp: String) = withReal { it.acceptRestart(sdp) }
        override fun acceptRestarted(sdp: String) = withReal { it.acceptRestarted(sdp) }

        override fun close(sayGoodbye: Boolean) {
            closed = true
            waiting.clear()
            real?.close(sayGoodbye)
            real = null
        }
    }

    /** For the timer on the call screen. */
    fun secondsConnected(): Long = engine.call?.connectedAt?.takeIf { it > 0 }
        ?.let { ((System.currentTimeMillis() - it) / 1000L).coerceAtLeast(0L) } ?: 0L

}
