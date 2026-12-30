package au.com.whiterabbit.secretsquirrels.calling

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSetupTest {
    private val ringing = CallInfo("id", "#peer", false, false, CallPhase.RINGING)
    private val tasks = ArrayDeque<Runnable>()
    private val worker = Executor { tasks.addLast(it) }
    private val polls = CallPollQueue(worker)
    private val actions = CallActions()

    @Test fun preparationCannotQueuePollsAheadOfOffer() {
        val outgoing = ringing.copy(outgoing = true, phase = CallPhase.CALLING)
        polls.phaseChanged(outgoing)
        repeat(5) { polls.request { error("not offered") } }
        polls.enqueued("another", CallSignal.Step.OFFER)
        polls.enqueued("id", CallSignal.Step.ANSWER)
        polls.request { error("wrong signal") }
        assertTrue(tasks.isEmpty())
        val order = mutableListOf<String>()
        worker.execute { order.add("offer") }
        polls.enqueued("id", CallSignal.Step.OFFER)
        polls.phaseChanged(outgoing.copy(theyAreMuted = true))
        polls.request { order.add("poll") }
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        assertEquals(listOf("offer", "poll"), order)
    }

    @Test fun queuedRingPollExpiresOnAnswerEvenWithTheSameId() {
        polls.phaseChanged(ringing)
        polls.request { error("obsolete ringing poll") }
        polls.phaseChanged(ringing.copy(phase = CallPhase.CONNECTING))
        polls.request { error("answer not enqueued") }
        polls.enqueued("id", CallSignal.Step.ANSWER)
        tasks.removeFirst().run()
        polls.request { }
        assertEquals(1, tasks.size)
    }

    @Test fun connectedIsQuietAndReconnectResumes() {
        val outgoing = ringing.copy(phase = CallPhase.CONNECTING, outgoing = true)
        polls.phaseChanged(outgoing)
        polls.request { error("already connected") }
        assertEquals(1, tasks.size)
        polls.phaseChanged(outgoing.copy(phase = CallPhase.CONNECTED))
        tasks.removeFirst().run()
        polls.request { error("connected") }
        assertTrue(tasks.isEmpty())
        polls.phaseChanged(outgoing.copy(phase = CallPhase.RECONNECTING))
        polls.request { }
        assertEquals(1, tasks.size)
    }

    @Test fun declineAndAnswerActionsExpireOnAnswer() {
        assertFalse(actions.accepts(null))
        actions.follow(ringing)
        val old = actions.token
        actions.follow(ringing.copy(video = true))
        assertTrue(actions.accepts(old))
        actions.follow(ringing.copy(phase = CallPhase.CONNECTING))
        assertFalse(actions.accepts(old))
        val current = actions.token
        actions.follow(ringing.copy(phase = CallPhase.CONNECTED))
        assertTrue(actions.accepts(current))
        actions.follow(null)
        assertFalse(actions.accepts(current))
    }

    @Test fun actionsCannotTransferToAnotherCallOrPeer() {
        actions.follow(ringing)
        val first = actions.token
        actions.follow(ringing.copy(peer = "#different"))
        assertFalse(actions.accepts(first))
        val second = actions.token
        actions.follow(ringing.copy(peer = "#different", id = "next"))
        assertFalse(actions.accepts(second))
        actions.follow(null)
        actions.follow(ringing)
        assertFalse(actions.accepts(first))
    }
}
