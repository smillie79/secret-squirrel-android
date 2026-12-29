package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.security.CertificatePinner
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** How a relay client gets its connections, and what to do when it is a stranger there. */
internal interface RelayLink {
    fun connect(url: URL): HttpsURLConnection
    fun timeout(ms: Int): Int
    fun done(connection: HttpsURLConnection)

    /** Put in front of whatever is signed, so it only counts at the place it was meant for. */
    val signedFor: String get() = ""

    /** Seconds, by the clock the relay goes by. */
    fun now(): Long = System.currentTimeMillis() / 1000L

    /** The relay turned this phone away. True if the reason is fixed and worth another try. */
    fun putRight(handle: String, refusal: RelayHttpException): Boolean = false
}

/** The main relay: over the internet, or through Tor, with the pinned certificates. */
internal object MainLink : RelayLink {
    override fun connect(url: URL): HttpsURLConnection = (InternetRoute.open(url) as HttpsURLConnection).apply {
        sslSocketFactory = CertificatePinner.pinnedSocketFactory(url.host)
    }

    override fun timeout(ms: Int): Int = InternetRoute.timeout(ms)
    override fun done(connection: HttpsURLConnection) = InternetRoute.finished(connection)
}
