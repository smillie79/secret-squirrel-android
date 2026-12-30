package au.com.whiterabbit.secretsquirrels.calling

/** Where a call is up to. */
enum class CallPhase { CALLING, RINGING, CONNECTING, CONNECTED, RECONNECTING }

/** How a call finished, for the call history and the last thing the screen says. */
enum class CallEnd { HUNG_UP, DECLINED, BUSY, NO_ANSWER, MISSED, FAILED }

data class CallInfo(
    val id: String,
    val peer: String,
    val outgoing: Boolean,
    val video: Boolean,
    val phase: CallPhase,
    val connectedAt: Long = 0L,
    /** For a call we placed: the other phone has told us it is ringing. */
    val ringing: Boolean = false,
    /** What the other person is sending us. */
    val theirVideo: Boolean = false,
    val theirScreen: Boolean = false,
    val theyAreMuted: Boolean = false
)

data class FinishedCall(val info: CallInfo, val end: CallEnd, val seconds: Int)

/** Sound and pictures. The real one is WebRTC; tests use a stand-in. */
interface CallMedia {
    interface Events {
        /** Our half of the call details is ready to send. */
        fun onReady(step: CallSignal.Step, sdp: String)
        fun onConnected()
        fun onInterrupted()
        fun onPeer(video: Boolean, screen: Boolean, muted: Boolean)
        fun onPeerHungUp()
        fun onFailed()
    }

    fun offer()
    fun answer(sdp: String)
    fun acceptAnswer(sdp: String)

    /** Find a new path after the network changed, keeping the call up. */
    fun restart()
    fun acceptRestart(sdp: String)
    fun acceptRestarted(sdp: String)
    fun close(sayGoodbye: Boolean)
}

/**
 * The rules of a call: who may ring, what happens when both ring at once, when to give up.
 * One call at a time. Everything here runs on one thread, and no Android is involved, so
 * all of it can be tested.
 */
class CallEngine(
    private val clock: () -> Long,
    private val newId: () -> String,
    private val send: (peer: String, signal: CallSignal) -> Unit,
    private val openMedia: (video: Boolean, events: CallMedia.Events) -> CallMedia,
    private val later: (delayMs: Long, action: () -> Unit) -> Unit,
    private val changed: (CallInfo?) -> Unit,
    private val finished: (FinishedCall) -> Unit
) {
    var call: CallInfo? = null
        private set
    private var media: CallMedia? = null
    private var offer = ""

    /** Calls already dealt with. The same message can arrive by more than one path. */
    private val done = LinkedHashSet<String>()

    fun start(peer: String, video: Boolean): Boolean {
        if (call != null) return false
        val info = CallInfo(newId(), peer.lowercase(), outgoing = true, video = video, phase = CallPhase.CALLING)
        update(info)
        media = openMedia(video, EventsFor(info.id)).also { it.offer() }
        giveUpAfter(info.id, RING_MS, CallPhase.CALLING) { finish(CallEnd.NO_ANSWER, tellThem = true) }
        return true
    }

    fun answer() {
        val info = call?.takeIf { it.phase == CallPhase.RINGING } ?: return
        update(info.copy(phase = CallPhase.CONNECTING))
        media = openMedia(info.video, EventsFor(info.id)).also { it.answer(offer) }
        giveUpAfter(info.id, CONNECT_MS, CallPhase.CONNECTING) { finish(CallEnd.FAILED, tellThem = true) }
    }

    fun hangUp() {
        val info = call ?: return
        finish(if (info.phase == CallPhase.RINGING) CallEnd.DECLINED else CallEnd.HUNG_UP, tellThem = true)
    }

    /**
     * A call message from [from], whose identity the encryption has already proved.
     * [mayRing] is false for people who are blocked, muted, not friends, or whose security
     * key has changed and not been checked.
     */
    fun arrived(from: String, signal: CallSignal, mayRing: Boolean) {
        val peer = from.lowercase()
        val info = call
        val mending = signal.step == CallSignal.Step.RESTART || signal.step == CallSignal.Step.RESTARTED
        if (mending && !remember("${key(peer, signal.callId)} ${signal.step} ${signal.at}")) return
        val aboutThisCall = info != null && info.id == signal.callId && info.peer == peer
        when (signal.step) {
            CallSignal.Step.OFFER -> if (!aboutThisCall) offered(peer, signal, mayRing)
            CallSignal.Step.ANSWER -> if (aboutThisCall && info!!.phase == CallPhase.CALLING) {
                update(info.copy(phase = CallPhase.CONNECTING))
                media?.acceptAnswer(signal.sdp)
                giveUpAfter(info.id, CONNECT_MS, CallPhase.CONNECTING) { finish(CallEnd.FAILED, tellThem = true) }
            }
            CallSignal.Step.RINGING -> if (aboutThisCall && info!!.phase == CallPhase.CALLING && !info.ringing && fresh(signal)) {
                update(info.copy(ringing = true))
            }
            CallSignal.Step.RESTART -> if (aboutThisCall && !info!!.outgoing && wasConnected(info) && fresh(signal)) {
                media?.acceptRestart(signal.sdp)
            }
            CallSignal.Step.RESTARTED -> if (aboutThisCall && info!!.outgoing && wasConnected(info) && fresh(signal)) {
                media?.acceptRestarted(signal.sdp)
            }
            CallSignal.Step.END -> if (aboutThisCall) {
                finish(endFor(info!!, signal.reason), tellThem = false)
            } else {
                // It can overtake the offer it cancels.
                remember(key(peer, signal.callId))
            }
        }
    }

    private fun offered(peer: String, signal: CallSignal, mayRing: Boolean) {
        if (!remember(key(peer, signal.callId))) return
        val incoming = CallInfo(signal.callId, peer, outgoing = false, video = signal.video, phase = CallPhase.RINGING)
        if (!fresh(signal) || !mayRing) {
            finished(FinishedCall(incoming, CallEnd.MISSED, 0))
            return
        }
        val current = call
        if (current != null) {
            val bothRang = current.phase == CallPhase.CALLING && current.peer == peer
            when {
                // Both phones pick the same one of the two calls, so nobody hears "busy".
                bothRang && signal.callId < current.id -> {
                    dropQuietly()
                    offer = signal.sdp
                    update(incoming)
                    answer()
                }
                bothRang -> Unit
                else -> {
                    send(peer, CallSignal(CallSignal.Step.END, signal.callId, clock(), reason = BUSY))
                    finished(FinishedCall(incoming, CallEnd.MISSED, 0))
                }
            }
            return
        }
        offer = signal.sdp
        update(incoming)
        send(peer, CallSignal(CallSignal.Step.RINGING, signal.callId, clock()))
        giveUpAfter(incoming.id, RING_MS, CallPhase.RINGING) { finish(CallEnd.MISSED, tellThem = false) }
    }

    private inner class EventsFor(private val callId: String) : CallMedia.Events {
        private fun current(): CallInfo? = call?.takeIf { it.id == callId }

        override fun onReady(step: CallSignal.Step, sdp: String) {
            val info = current() ?: return
            send(info.peer, CallSignal(step, info.id, clock(), info.video, sdp))
        }

        override fun onConnected() {
            val info = current() ?: return
            val since = if (info.connectedAt > 0) info.connectedAt else clock()
            update(info.copy(phase = CallPhase.CONNECTED, connectedAt = since))
        }

        override fun onInterrupted() {
            val info = current()?.takeIf { it.phase == CallPhase.CONNECTED } ?: return
            update(info.copy(phase = CallPhase.RECONNECTING))
            giveUpAfter(callId, RECONNECT_MS, CallPhase.RECONNECTING) { finish(CallEnd.FAILED, tellThem = true) }
            // One side mends it, or the two attempts would trip over each other.
            if (info.outgoing) later(MEND_AFTER_MS) { mend(callId) }
        }

        override fun onPeer(video: Boolean, screen: Boolean, muted: Boolean) {
            val info = current() ?: return
            update(info.copy(theirVideo = video, theirScreen = screen, theyAreMuted = muted))
        }

        override fun onPeerHungUp() {
            if (current() != null) finish(CallEnd.HUNG_UP, tellThem = false)
        }

        override fun onFailed() {
            val info = current() ?: return
            if (wasConnected(info)) onInterrupted() else finish(CallEnd.FAILED, tellThem = true)
        }
    }

    private fun mend(callId: String) {
        if (call?.id != callId || call?.phase != CallPhase.RECONNECTING) return
        media?.restart()
        later(MEND_AGAIN_MS) { mend(callId) }
    }

    private fun finish(end: CallEnd, tellThem: Boolean) {
        val info = call ?: return
        if (tellThem) {
            val reason = if (end == CallEnd.DECLINED) DECLINED else ""
            send(info.peer, CallSignal(CallSignal.Step.END, info.id, clock(), reason = reason))
        }
        val seconds = if (info.connectedAt > 0) ((clock() - info.connectedAt) / 1000L).toInt().coerceAtLeast(0) else 0
        media?.close(sayGoodbye = tellThem)
        clear()
        finished(FinishedCall(info, end, seconds))
    }

    private fun dropQuietly() {
        media?.close(sayGoodbye = false)
        clear()
    }

    private fun clear() {
        call?.let { remember(key(it.peer, it.id)) }
        media = null
        offer = ""
        update(null)
    }

    private fun update(info: CallInfo?) {
        call = info
        changed(info)
    }

    private fun giveUpAfter(callId: String, delayMs: Long, phase: CallPhase, action: () -> Unit) = later(delayMs) {
        if (call?.id == callId && call?.phase == phase) action()
    }

    private fun remember(key: String): Boolean {
        if (done.size >= 200) done.remove(done.first())
        return done.add(key)
    }

    private fun key(peer: String, callId: String) = "$peer $callId"

    private fun wasConnected(info: CallInfo) = info.connectedAt > 0L

    private fun fresh(signal: CallSignal): Boolean = kotlin.math.abs(clock() - signal.at) <= FRESH_MS

    private fun endFor(info: CallInfo, reason: String): CallEnd = when {
        reason == BUSY && info.phase == CallPhase.CALLING -> CallEnd.BUSY
        reason == DECLINED && info.phase == CallPhase.CALLING -> CallEnd.DECLINED
        info.phase == CallPhase.RINGING -> CallEnd.MISSED
        else -> CallEnd.HUNG_UP
    }

    companion object {
        const val RING_MS = 60_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 40_000L
        const val MEND_AFTER_MS = 2_000L
        const val MEND_AGAIN_MS = 12_000L

        /** Older than this and the caller has given up. */
        const val FRESH_MS = 75_000L
        private const val BUSY = "busy"
        private const val DECLINED = "declined"
    }
}
