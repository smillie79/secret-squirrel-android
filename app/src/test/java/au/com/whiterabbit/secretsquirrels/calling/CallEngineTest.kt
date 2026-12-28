package au.com.whiterabbit.secretsquirrels.calling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two phones, a pretend network between them, and a clock the test moves by hand. */
class CallEngineTest {
    private var now = 1_000_000_000L
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private val post = ArrayDeque<() -> Unit>()

    private inner class Phone(val handle: String, val ids: Iterator<String>) {
        lateinit var other: Phone
        val ended = ArrayList<FinishedCall>()
        val sent = ArrayList<CallSignal>()
        val medias = ArrayList<PretendMedia>()
        var mayRing = true
        var online = true
        val engine: CallEngine = CallEngine(
            clock = { now },
            newId = { ids.next() },
            send = { peer, signal ->
                assertEquals(other.handle, peer)
                sent.add(signal)
                // Every message arrives twice, as it can on a real phone.
                if (online) repeat(2) { post.addLast { other.engine.arrived(handle, signal, other.mayRing) } }
            },
            openMedia = { _, events -> PretendMedia(this, events).also(medias::add) },
            later = { delay, action -> timers.add(now + delay to action) },
            changed = {},
            finished = ended::add
        )
        val phase: CallPhase? get() = engine.call?.phase
    }

    private inner class PretendMedia(val phone: Phone, val events: CallMedia.Events) : CallMedia {
        var closed = false
        val heard = ArrayList<String>()
        private fun ready(step: CallSignal.Step) = post.addLast { if (!closed) events.onReady(step, "v=0 $step from ${phone.handle}") }
        override fun offer() = ready(CallSignal.Step.OFFER)
        override fun answer(sdp: String) { heard.add(sdp); ready(CallSignal.Step.ANSWER) }
        override fun acceptAnswer(sdp: String) { heard.add(sdp); connect() }
        override fun restart() = ready(CallSignal.Step.RESTART)
        override fun acceptRestart(sdp: String) { heard.add(sdp); ready(CallSignal.Step.RESTARTED) }
        override fun acceptRestarted(sdp: String) { heard.add(sdp); connect() }
        override fun close(sayGoodbye: Boolean) { closed = true }
        fun connect() {
            post.addLast { events.onConnected() }
            post.addLast { phone.other.medias.last().events.onConnected() }
        }
    }

    private fun phones(son: List<String> = listOf(ID_B), mum: List<String> = listOf(ID_A)): Pair<Phone, Phone> {
        val a = Phone("#son1", son.iterator())
        val b = Phone("#mum1", mum.iterator())
        a.other = b
        b.other = a
        return a to b
    }

    private fun deliver() {
        while (post.isNotEmpty()) post.removeFirst()()
    }

    private fun pass(ms: Long) {
        val until = now + ms
        while (true) {
            deliver()
            val next = timers.filter { it.first <= until }.minByOrNull { it.first } ?: break
            timers.remove(next)
            now = maxOf(now, next.first)
            next.second()
        }
        now = until
        deliver()
    }

    private fun connected(): Pair<Phone, Phone> {
        val (son, mum) = phones()
        assertTrue(son.engine.start("#mum1", video = false))
        deliver()
        assertEquals(CallPhase.RINGING, mum.phase)
        mum.engine.answer()
        deliver()
        assertEquals(CallPhase.CONNECTED, son.phase)
        assertEquals(CallPhase.CONNECTED, mum.phase)
        return son to mum
    }

    @Test
    fun ringsAnswersTalksAndHangsUp() {
        val (son, mum) = connected()
        pass(192_000)
        mum.engine.hangUp()
        deliver()
        for (phone in listOf(son, mum)) {
            assertNull(phone.engine.call)
            assertTrue(phone.medias.all { it.closed })
            assertEquals(listOf(CallEnd.HUNG_UP to 192), phone.ended.map { it.end to it.seconds })
        }
        // Old timers left lying around must not touch the next call.
        pass(300_000)
        assertEquals(1, son.ended.size)
    }

    @Test
    fun declinedMissedAndUnanswered() {
        val (son, mum) = phones(son = listOf(ID_B, ID_C, ID_D))
        son.engine.start("#mum1", true)
        deliver()
        mum.engine.hangUp()
        deliver()
        assertEquals(CallEnd.DECLINED, son.ended.last().end)
        assertEquals(CallEnd.DECLINED, mum.ended.last().end)

        son.engine.start("#mum1", true)
        deliver()
        pass(CallEngine.RING_MS)
        assertEquals(CallEnd.NO_ANSWER, son.ended.last().end)
        assertEquals(CallEnd.MISSED, mum.ended.last().end)

        son.engine.start("#mum1", true)
        deliver()
        son.engine.hangUp()
        deliver()
        assertEquals(CallEnd.MISSED, mum.ended.last().end)
        assertEquals(3, mum.ended.size)
    }

    @Test
    fun aPhoneThatWasOffDoesNotRingForAnOldCall() {
        val (son, mum) = phones()
        son.online = false
        son.engine.start("#mum1", false)
        pass(CallEngine.FRESH_MS + 1_000)
        son.sent.forEach { mum.engine.arrived("#son1", it, true) }
        assertNull(mum.engine.call)
        assertEquals(listOf(CallEnd.MISSED), mum.ended.map { it.end })
        assertTrue(mum.medias.isEmpty())
    }

    @Test
    fun aCallCancelledBeforeItArrivedDoesNotRing() {
        val (son, mum) = phones()
        son.online = false
        son.engine.start("#mum1", false)
        deliver()
        son.engine.hangUp()
        son.sent.reversed().forEach { mum.engine.arrived("#son1", it, true) }
        assertNull(mum.engine.call)
    }

    @Test
    fun blockedMutedOrUncheckedPeopleCannotRing() {
        val (son, mum) = phones()
        mum.mayRing = false
        son.engine.start("#mum1", false)
        deliver()
        assertNull(mum.engine.call)
        assertEquals(CallPhase.CALLING, son.phase)
        assertTrue("they must not be told", mum.sent.isEmpty())
    }

    @Test
    fun bothRingAtOnceBecomesOneCall() {
        for ((sonId, mumId) in listOf(ID_A to ID_B, ID_B to ID_A)) {
            val (son, mum) = phones(listOf(sonId), listOf(mumId))
            son.engine.start("#mum1", false)
            mum.engine.start("#son1", false)
            deliver()
            assertEquals(CallPhase.CONNECTED, son.phase)
            assertEquals(CallPhase.CONNECTED, mum.phase)
            assertEquals(ID_A, son.engine.call?.id)
            assertEquals(ID_A, mum.engine.call?.id)
            assertEquals(1, (son.medias + mum.medias).count { it.closed })
        }
    }

    @Test
    fun aThirdPersonHearsBusyAndCannotDisturbTheCall() {
        val (son, mum) = connected()
        val replies = mum.sent.size
        mum.other = Phone("#cousin", emptyList<String>().iterator())
        mum.engine.arrived("#cousin", CallSignal(CallSignal.Step.OFFER, ID_C, now, false, "v=0"), true)
        assertEquals(CallPhase.CONNECTED, mum.phase)
        assertEquals("busy", mum.sent[replies].reason)
        post.clear()
        // Knowing the number of somebody else's call is not enough to end it.
        val callId = mum.engine.call!!.id
        mum.engine.arrived("#cousin", CallSignal(CallSignal.Step.END, callId, now), true)
        mum.engine.arrived("#cousin", CallSignal(CallSignal.Step.RESTART, callId, now, false, "v=0"), true)
        assertEquals(CallPhase.CONNECTED, mum.phase)
        assertEquals(1, mum.medias.single().heard.size)
        assertEquals(CallPhase.CONNECTED, son.phase)
    }

    @Test
    fun aCallerHearsBusy() {
        val (son, mum) = phones()
        son.engine.start("#mum1", false)
        deliver()
        son.engine.arrived("#mum1", CallSignal(CallSignal.Step.END, ID_B, now, reason = "busy"), true)
        assertEquals(CallEnd.BUSY, son.ended.single().end)
        assertEquals(CallPhase.RINGING, mum.phase)
    }

    @Test
    fun aDroppedNetworkIsMendedByTheCallerOnly() {
        val (son, mum) = connected()
        pass(10_000)
        son.medias.last().events.onInterrupted()
        mum.medias.last().events.onFailed()
        assertEquals(CallPhase.RECONNECTING, son.phase)
        assertEquals(CallPhase.RECONNECTING, mum.phase)
        pass(CallEngine.MEND_AFTER_MS + 1)
        assertEquals(CallPhase.CONNECTED, son.phase)
        assertEquals(CallPhase.CONNECTED, mum.phase)
        assertEquals(1, son.sent.count { it.step == CallSignal.Step.RESTART })
        assertEquals("a repeated message must not restart twice", 1, mum.sent.count { it.step == CallSignal.Step.RESTARTED })
        // The clock keeps counting from when they first connected.
        pass(10_000)
        son.engine.hangUp()
        assertTrue(son.ended.single().seconds in 21..23)
    }

    @Test
    fun givesUpWhenTheNetworkNeverComesBack() {
        val (son, mum) = connected()
        son.online = false
        mum.online = false
        son.medias.last().events.onInterrupted()
        mum.medias.last().events.onInterrupted()
        pass(CallEngine.RECONNECT_MS + 1)
        assertEquals(CallEnd.FAILED, son.ended.single().end)
        assertEquals(CallEnd.FAILED, mum.ended.single().end)
        assertFalse(son.sent.count { it.step == CallSignal.Step.RESTART } < 2)
    }

    private companion object {
        val ID_A = "0a".repeat(16)
        val ID_B = "0b".repeat(16)
        val ID_C = "0c".repeat(16)
        val ID_D = "0d".repeat(16)
    }
}
