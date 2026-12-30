package au.com.whiterabbit.secretsquirrels.calling

import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialToneTest {
    private val id = "ab".repeat(16)

    @Test fun ringbackIsRingRingThenATwoSecondPause() {
        val cycle = DialTone.samples()
        val ms = DialTone.SAMPLE_RATE / 1000
        assertEquals(3_000 * ms, cycle.size)
        fun loudest(from: Int, to: Int) = (from * ms until to * ms).maxOf { abs(cycle[it].toInt()) }
        assertTrue("first ring", loudest(0, 400) in 8_500..10_000)
        assertEquals("gap", 0, loudest(400, 600))
        assertTrue("second ring", loudest(600, 1_000) in 8_500..10_000)
        assertEquals("pause", 0, loudest(1_000, 3_000))
        // Two notes 50 Hz apart fade out and back 50 times a second.
        assertTrue("warble", loudest(195, 205) > 8_500 && loudest(210, 211) < 3_000)
    }

    @Test fun tonePlaysOnlyOnceTheOtherPhoneIsRinging() {
        val calling = CallInfo(id, "#bob", outgoing = true, video = false, phase = CallPhase.CALLING)
        assertFalse("still trying", DialTone.playsFor(calling))
        assertTrue(DialTone.playsFor(calling.copy(ringing = true)))
        for (phase in CallPhase.entries - CallPhase.CALLING) {
            assertFalse(DialTone.playsFor(calling.copy(phase = phase, ringing = true)))
        }
        assertFalse(DialTone.playsFor(null))
    }

    @Test fun ringingTravelsAsSomethingOlderVersionsIgnore() {
        val sent = CallSignal(CallSignal.Step.RINGING, id, 5L).toJson()
        assertEquals("restarted", sent.getString("k"))
        // An older version needs real looking details, or it shows the message in the chat.
        assertEquals("v=0", SdpPack.unpack(sent.getString("s"))?.trim())
        assertEquals(CallSignal.Step.RINGING, CallSignal.fromJson(JSONObject(sent.toString()))?.step)
        val mended = CallSignal(CallSignal.Step.RESTARTED, id, 5L, sdp = "v=0\r\n").toJson()
        assertEquals(CallSignal.Step.RESTARTED, CallSignal.fromJson(mended)?.step)
    }

    @Test fun callerHearsRingingOnlyAboutTheirOwnCall() {
        var now = 1_000L
        val sent = ArrayList<Pair<String, CallSignal>>()
        val later = ArrayList<() -> Unit>()
        val media = object : CallMedia {
            override fun offer() = Unit
            override fun answer(sdp: String) = Unit
            override fun acceptAnswer(sdp: String) = Unit
            override fun restart() = Unit
            override fun acceptRestart(sdp: String) = Unit
            override fun acceptRestarted(sdp: String) = Unit
            override fun close(sayGoodbye: Boolean) = Unit
        }
        fun phone() = CallEngine(
            { now }, { id }, { to, signal -> sent.add(to to signal) }, { _, _ -> media },
            { _, action -> later.add(action) }, {}, {}
        )
        val caller = phone()
        val callee = phone()
        caller.start("#bob", video = false)
        assertFalse(caller.call!!.ringing)
        callee.arrived("#ann", CallSignal(CallSignal.Step.OFFER, id, now, sdp = "v=0"), mayRing = true)
        val (to, ringing) = sent.single()
        assertEquals("#ann", to)
        assertEquals(CallSignal.Step.RINGING, ringing.step)
        caller.arrived("#eve", ringing, mayRing = true)
        caller.arrived("#bob", ringing.copy(callId = "cd".repeat(16)), mayRing = true)
        assertFalse("not theirs to say", caller.call!!.ringing)
        caller.arrived("#bob", ringing, mayRing = true)
        assertTrue(caller.call!!.ringing)
        assertEquals(CallPhase.CALLING, caller.call!!.phase)

        // Someone who may not ring us is told nothing.
        sent.clear()
        phone().arrived("#ann", CallSignal(CallSignal.Step.OFFER, id, now, sdp = "v=0"), mayRing = false)
        assertTrue(sent.isEmpty())
        // A late one, long after the call, changes nothing.
        now += CallEngine.FRESH_MS + 1
        val other = phone()
        other.start("#bob", video = false)
        other.arrived("#bob", ringing, mayRing = true)
        assertFalse(other.call!!.ringing)
    }
}
