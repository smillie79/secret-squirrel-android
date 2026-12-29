package au.com.whiterabbit.secretsquirrels.transport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class InternetRouteTest {
    @After
    fun reset() {
        InternetRoute.torPort = { null }
        InternetRoute.light = false
        InternetRoute.forgetAnswers()
    }

    @Test
    fun nothingIsSentWhileTorIsNotReady() {
        InternetRoute.torPort = { 0 }
        assertThrows(TorNotReadyException::class.java) {
            InternetRoute.open(URL("https://secret.comsend.com.au/"))
        }
    }

    @Test
    fun theHostNameGoesToTheTunnelUnresolved() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { tunnel ->
                InternetRoute.torPort = { tunnel.localPort }
                val firstLine = pool.submit(Callable {
                    tunnel.accept().use { it.getInputStream().bufferedReader().readLine() }
                })
                val conn = InternetRoute.open(URL("https://no-such-host.invalid/x"))
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                assertThrows(IOException::class.java) { conn.getInputStream() }
                assertEquals("CONNECT no-such-host.invalid:443 HTTP/1.1", firstLine.get(5, TimeUnit.SECONDS))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun satelliteGetsMoreTimeAndKeepsItsConnectionOpen() {
        var closed = 0
        val connection = object : HttpURLConnection(URL("https://example.invalid/")) {
            override fun disconnect() { closed++ }
            override fun usingProxy() = false
            override fun connect() = Unit
        }
        InternetRoute.finished(connection)
        assertEquals(1, closed)
        InternetRoute.light = true
        InternetRoute.finished(connection)
        assertEquals(1, closed)
        assertTrue(InternetRoute.timeout(1000) > 1000)
    }

    @Test
    fun syncsOncePerNewConnectionAndOnceWhenItIsKnownToWork() {
        val started = SyncTrigger(alreadyOnline = true)
        assertFalse("already there at start", started.changed(1, works = true))
        assertFalse(started.changed(1, works = true))
        assertTrue("moved to another network", started.changed(2, works = true))

        val offline = SyncTrigger(alreadyOnline = false)
        assertTrue("satellite appears", offline.changed(7, works = false))
        assertFalse(offline.changed(7, works = false))
        assertTrue("and now works", offline.changed(7, works = true))
        assertFalse(offline.changed(7, works = false))
        assertFalse(offline.changed(7, works = true))
        offline.lost(7)
        assertTrue("back again", offline.changed(7, works = true))
    }

    @Test
    fun theChatSaysHowARelayLastAnswered() {
        assertEquals("not connected yet", InternetRoute.inWords())
        InternetRoute.answered(RelayRoute.DIRECT, at = 0)
        assertEquals("over the internet", InternetRoute.inWords())
        InternetRoute.answered(RelayRoute.TOWN, at = 5_000)
        assertEquals("over the internet and your town box", InternetRoute.inWords())
        InternetRoute.answered(RelayRoute.TOWN, at = 600_000)
        assertEquals("through your town box", InternetRoute.inWords())
        InternetRoute.torPort = { 0 }
        assertEquals("waiting for Tor", InternetRoute.inWords())
        InternetRoute.torPort = { 8118 }
        assertEquals("through Tor", InternetRoute.inWords())
        InternetRoute.answered(RelayRoute.TOR, at = 700_000)
        InternetRoute.torPort = { null }
        assertEquals("Tor was turned off since", "through your town box", InternetRoute.inWords())
    }

    @Test
    fun aConnectionKeepsTheNameOfTheWayItWasOpened() {
        InternetRoute.torPort = { 8118 }
        val way = InternetRoute.openWay(URL("https://example.invalid/"))
        InternetRoute.torPort = { null }
        assertEquals(RelayRoute.TOR, way.route)
        assertEquals(RelayRoute.DIRECT, InternetRoute.openWay(URL("https://example.invalid/")).route)
    }

    @Test
    fun torGetsMoreTime() {
        assertEquals(1000, InternetRoute.timeout(1000))
        InternetRoute.torPort = { 8118 }
        assertTrue(InternetRoute.timeout(1000) > 1000)
    }
}
