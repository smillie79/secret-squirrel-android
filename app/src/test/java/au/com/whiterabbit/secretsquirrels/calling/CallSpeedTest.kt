package au.com.whiterabbit.secretsquirrels.calling

import au.com.whiterabbit.secretsquirrels.transport.CallServers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallSpeedTest {
    private val relay = "candidate:1 1 udp 41885439 203.0.113.9 50000 typ relay raddr 198.51.100.4 rport 4000"
    private val direct = "candidate:2 1 udp 2122260223 192.168.1.4 40000 typ host generation 0"

    @Test fun oneRelayPathIsEnough() {
        val wait = PathWait(relayExpected = true).apply { begin() }
        assertNull(wait.found(direct, mending = false))
        assertEquals(PathWait.SETTLE_MS, wait.found(relay, mending = false))
        // A slower server must not keep pushing the moment back.
        assertNull(wait.found(relay, mending = false))
        wait.begin()
        assertEquals(PathWait.MENDING_MS, wait.found(relay, mending = true))
    }

    @Test fun withoutARelayTheFullWaitStands() {
        val wait = PathWait(relayExpected = false).apply { begin() }
        assertNull(wait.found(direct, mending = false))
        assertNull(wait.found(relay, mending = false))
    }

    @Test fun relayDetailsAreAskedForOnceThenAgainWhenOld() {
        var now = 0L
        var asked = 0
        val details = CallRelayDetails({ now }) { asked++; CallServers(listOf("turn:$it")) }
        details.get("#a")
        now = CallRelayDetails.KEEP_MS - 1
        assertEquals(listOf("turn:#a"), details.get("#a")?.urls)
        assertEquals(1, asked)
        now++
        details.get("#a")
        assertEquals(2, asked)
        // Never another identity's.
        assertEquals(listOf("turn:#b"), details.get("#b")?.urls)
        assertEquals(3, asked)
    }

    @Test fun aFailureIsNotRemembered() {
        val answers = ArrayDeque(listOf(null, CallServers(), CallServers(listOf("turn:x"))))
        val details = CallRelayDetails({ 0L }) { answers.removeFirst() }
        assertNull(details.get("#a"))
        assertEquals(emptyList<String>(), details.get("#a")?.urls)
        assertEquals(listOf("turn:x"), details.get("#a")?.urls)
    }
}
