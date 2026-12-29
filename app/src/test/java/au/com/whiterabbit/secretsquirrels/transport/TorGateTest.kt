package au.com.whiterabbit.secretsquirrels.transport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class TorGateTest {
    @After
    fun reset() {
        InternetRoute.torPort = { null }
    }

    /** The same rule SquirrelApp puts in force at start-up. */
    private fun TorGate.inForce(choice: () -> Boolean, port: () -> Int = { 8118 }) {
        InternetRoute.torPort = { if (isOn(choice)) port(port) else null }
    }

    private fun assertNothingGoesOut() {
        assertThrows(TorNotReadyException::class.java) { InternetRoute.open(URL("https://secret.comsend.com.au/")) }
    }

    @Test
    fun aBuildThatLostTorSendsNothing() {
        val gate = TorGate(expected = true, present = false)
        assertTrue(gate.missing)
        gate.inForce({ false })
        assertNothingGoesOut()
        assertFalse(gate.save { true })
        assertNothingGoesOut()
    }

    @Test
    fun thePreviewWithoutTorStillConnects() {
        val gate = TorGate(expected = false, present = false)
        assertFalse(gate.missing)
        assertFalse(gate.isOn { true })
        gate.inForce({ true })
        InternetRoute.open(URL("https://secret.comsend.com.au/"))
    }

    @Test
    fun aChoiceThatCannotBeReadCountsAsOn() {
        val gate = TorGate(expected = true, present = true)
        assertTrue(gate.isOn { throw IllegalStateException("damaged") })
        gate.inForce({ throw IllegalStateException("damaged") }, { 0 })
        assertNothingGoesOut()
    }

    @Test
    fun aChoiceThatDidNotSaveStopsEverythingUntilOneDoes() {
        val gate = TorGate(expected = true, present = true)
        gate.inForce({ false })
        InternetRoute.open(URL("https://secret.comsend.com.au/"))
        for (failure in listOf({ false }, { throw IllegalStateException("disk full") })) {
            assertFalse(gate.save(failure))
            assertTrue(gate.saveFailed)
            assertNothingGoesOut()
        }
        assertTrue(gate.save { true })
        assertFalse(gate.saveFailed)
        assertFalse(gate.isOn { false })
        InternetRoute.open(URL("https://secret.comsend.com.au/"))
    }

    @Test
    fun nothingGoesOutWhileTheChoiceIsBeingSaved() {
        val gate = TorGate(expected = true, present = true)
        gate.inForce({ false })
        gate.save {
            assertNothingGoesOut()
            true
        }
    }

    @Test
    fun aPortThatCannotBeReadMeansWait() {
        val gate = TorGate(expected = true, present = true)
        assertEquals(8118, gate.port { 8118 })
        assertEquals(0, gate.port { throw IllegalStateException("gone") })
    }
}
