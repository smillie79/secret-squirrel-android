package au.com.whiterabbit.secretsquirrels.calling

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Only periodic polls are coalesced. Signalling sends always use the executor directly. */
internal class CallPollQueue(private val worker: Executor) {
    private val pending = AtomicBoolean(false)
    private class Window(val id: String)
    @Volatile private var window: Window? = null
    private var phase: Pair<String, CallPhase>? = null
    private var waitingFor: CallSignal.Step? = null

    // Called on the main thread. Polls share a serial worker with call setup.
    // While media prepares the initial SDP, a slow poll could otherwise run
    // ahead of our offer or answer. Keep the existing engine deadlines.
    fun phaseChanged(info: CallInfo?) {
        val next = info?.let { it.id to it.phase }
        if (phase == next) return
        phase = next
        waitingFor = when {
            info == null -> null
            info.phase == CallPhase.CALLING -> CallSignal.Step.OFFER
            info.phase == CallPhase.CONNECTING && !info.outgoing -> CallSignal.Step.ANSWER
            else -> null
        }
        follow(if (waitingFor == null && info?.phase != CallPhase.CONNECTED) info?.id else null)
    }

    fun enqueued(id: String, step: CallSignal.Step) {
        if (phase?.first != id || waitingFor != step) return
        waitingFor = null
        follow(id)
    }

    fun follow(callId: String?) {
        window = callId?.let { Window(it) }
    }

    fun request(sync: () -> Unit) {
        val ticket = window ?: return
        if (!pending.compareAndSet(false, true)) return
        worker.execute {
            try {
                if (window === ticket) sync()
            } finally {
                pending.set(false)
            }
        }
    }
}
