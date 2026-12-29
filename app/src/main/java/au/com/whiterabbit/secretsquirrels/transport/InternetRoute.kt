package au.com.whiterabbit.secretsquirrels.transport

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.ConcurrentHashMap

/** Raised instead of connecting directly when Top Secret is on and Tor is not ready. */
class TorNotReadyException : IOException("Top Secret is on and Tor is not connected yet")

/** How a relay was reached. */
enum class RelayRoute { DIRECT, TOR, TOWN }

/** An open connection and the way it goes. */
class Way(val connection: URLConnection, val route: RelayRoute)

/**
 * The one place the app opens internet connections for the relay and directory.
 *
 * With Top Secret off this is a normal connection. With it on, everything goes through the
 * tunnel of the built-in Tor client, and if Tor is not connected nothing is sent: there is
 * no fallback to a direct connection. The host name is handed to Tor unresolved, so the
 * phone makes no DNS lookup for it. TLS and certificate pinning run end to end inside the
 * tunnel, so a Tor exit cannot read or change the traffic.
 */
object InternetRoute {
    private const val TOR_TIMEOUT_FACTOR = 4
    private const val SATELLITE_TIMEOUT_FACTOR = 3

    /**
     * True on a satellite connection. The app then only sends and fetches messages: spare
     * keys, early pairing and block-list updates wait for a normal connection.
     */
    @Volatile
    var light: Boolean = false

    /** Null for a direct connection, otherwise the Tor tunnel port (0 when not ready). */
    @Volatile
    var torPort: () -> Int? = { null }

    fun open(url: URL): URLConnection = openWay(url).connection

    /**
     * The same, and which way it goes. The choice is read once, so turning Tor on or off a
     * moment later cannot put the wrong name on a connection.
     */
    fun openWay(url: URL): Way {
        val port = torPort() ?: return Way(url.openConnection(), RelayRoute.DIRECT)
        if (port !in 1..65535) throw TorNotReadyException()
        return Way(url.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))), RelayRoute.TOR)
    }

    /** When each way last worked. In memory only: no names, addresses or messages. */
    private val worked = ConcurrentHashMap<RelayRoute, Long>()

    /** Called when a relay has answered. */
    fun answered(route: RelayRoute, at: Long = System.nanoTime() / 1_000_000) {
        worked[route] = at
    }

    internal fun forgetAnswers() = worked.clear()

    /** For the line at the top of a chat. About the app as a whole, never one message. */
    fun inWords(): String {
        val port = torPort()
        if (port != null) return if (port in 1..65535) "through Tor" else "waiting for Tor"
        val latest = worked.filterKeys { it != RelayRoute.TOR }
        val newest = latest.values.maxOrNull() ?: return "not connected yet"
        val using = latest.filterValues { newest - it < TOGETHER_MS }.keys
        return when {
            using.size > 1 -> "over the internet and your town box"
            RelayRoute.TOWN in using -> "through your town box"
            else -> "over the internet"
        }
    }

    private const val TOGETHER_MS = 120_000L

    /** Tor circuits and satellites are slower, so allow more time. */
    fun timeout(ms: Int): Int = when {
        torPort() != null -> ms * TOR_TIMEOUT_FACTOR
        light -> ms * SATELLITE_TIMEOUT_FACTOR
        else -> ms
    }

    /**
     * Setting up a secure connection costs far more data than a message does. On satellite,
     * leave it open so the next request in the same sync can use it again.
     */
    fun finished(connection: HttpURLConnection) {
        if (!light) connection.disconnect()
    }
}
