package au.com.whiterabbit.secretsquirrels.transport

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLConnection

/** Raised instead of connecting directly when Top Secret is on and Tor is not ready. */
class TorNotReadyException : IOException("Top Secret is on and Tor is not connected yet")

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

    fun open(url: URL): URLConnection {
        val port = torPort() ?: return url.openConnection()
        if (port !in 1..65535) throw TorNotReadyException()
        return url.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
    }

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
