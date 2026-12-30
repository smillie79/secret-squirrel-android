package au.com.whiterabbit.secretsquirrels.calling

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialToneTest {
    @Test fun ringbackCadenceMatchesTheAustralianTone() {
        val cycle = DialTone.samples()
        val on = DialTone.SAMPLE_RATE * DialTone.ON_MS / 1000
        val off = DialTone.SAMPLE_RATE * DialTone.OFF_MS / 1000
        assertEquals(on + off, cycle.size)

        // 0.4 s of 400 Hz: 160 full cycles, so about 320 crossings through zero.
        var crossings = 0
        for (i in 1 until on) {
            if (cycle[i - 1] < 0 && cycle[i] >= 0) crossings++
            if (cycle[i - 1] >= 0 && cycle[i] < 0) crossings++
        }
        assertTrue("crossings were $crossings", abs(crossings - 320) <= 4)

        // A clear tone, not silence, with the last 0.2 s quiet.
        val peak = (0 until on).maxOf { abs(cycle[it].toInt()) }
        assertTrue("peak was $peak", peak in 9000..10000)
        for (i in on until cycle.size) assertEquals(0, cycle[i].toInt())
    }

    @Test fun tonePlaysOnlyWhileWaitingForAnAnswer() {
        assertTrue(DialTone.playsFor(CallPhase.CALLING))
        assertFalse(DialTone.playsFor(CallPhase.CONNECTING))
        assertFalse(DialTone.playsFor(CallPhase.CONNECTED))
        assertFalse(DialTone.playsFor(CallPhase.RECONNECTING))
        assertFalse(DialTone.playsFor(CallPhase.RINGING))
        assertFalse(DialTone.playsFor(null))
    }
}
