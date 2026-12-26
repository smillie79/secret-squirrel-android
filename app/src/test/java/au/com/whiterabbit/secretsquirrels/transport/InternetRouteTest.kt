package au.com.whiterabbit.secretsquirrels.transport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class InternetRouteTest {
    @After
    fun reset() { InternetRoute.torPort = { null } }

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
    fun torGetsMoreTime() {
        assertEquals(1000, InternetRoute.timeout(1000))
        InternetRoute.torPort = { 8118 }
        assertTrue(InternetRoute.timeout(1000) > 1000)
    }
}
