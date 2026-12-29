package au.com.whiterabbit.secretsquirrels.town

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** The town boxes this phone has joined, and the way to reach them. */
object Towns {
    private const val PREFS = "ss_towns"
    private const val JOINED = "joined"
    private const val RING = "ring"
    const val MOST = 4

    // Only ever the application context.
    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    private fun prefs() = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun joined(): List<Town> = prefs()?.getString(JOINED, null).orEmpty().lines().mapNotNull(Town::parse)

    /**
     * The boxes to use now. None while Top Secret is on: a box in the same street would learn
     * exactly what Tor is there to hide.
     */
    fun usable(): List<Town> = if (InternetRoute.torPort() == null) joined() else emptyList()

    /** Joining a box again replaces it, for when the box was moved or set up afresh. */
    @Synchronized
    fun join(town: Town): Boolean {
        val others = joined().filter { it.key != town.key && it.address != town.address }
        if (others.size >= MOST) return false
        keep(others + town)
        return true
    }

    @Synchronized
    fun leave(town: Town) = keep(joined().filter { it.key != town.key })

    private fun keep(towns: List<Town>) {
        prefs()?.edit(commit = true) { putString(JOINED, towns.joinToString("\n") { it.link() }) }
    }

    /** Whether to stay connected to the box so calls and messages arrive without Google. */
    var staysConnected: Boolean
        get() = prefs()?.getBoolean(RING, true) ?: false
        set(value) {
            prefs()?.edit { putBoolean(RING, value) }
        }

    fun forgetAll(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit(commit = true) { clear() }
        return prefs.all.isEmpty()
    }

    // ------------------------------------------------------------------ connecting

    /**
     * Opens a connection to a box over the local network. A Wi-Fi network with no internet is
     * not what Android normally uses when mobile data is on, so it is chosen here by hand.
     */
    fun open(town: Town, url: URL): HttpsURLConnection {
        if (InternetRoute.torPort() != null) throw IOException("Town boxes are off while Top Secret is on")
        val network = localNetwork() ?: throw IOException("Not on a local network")
        return (network.openConnection(url) as HttpsURLConnection).apply {
            sslSocketFactory = trusting(town.key)
            // The box is known by its key. Its address can change and proves nothing.
            hostnameVerifier = HostnameVerifier { _, session ->
                runCatching { matches(session.peerCertificates.first() as X509Certificate, town.key) }.getOrDefault(false)
            }
            instanceFollowRedirects = false
            useCaches = false
        }
    }

    private fun localNetwork(): Network? {
        val manager = app?.getSystemService(ConnectivityManager::class.java) ?: return null
        fun isLocal(network: Network): Boolean = manager.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } == true
        manager.activeNetwork?.let { if (isLocal(it)) return it }
        @Suppress("DEPRECATION")
        return manager.allNetworks.firstOrNull(::isLocal)
    }

    internal fun matches(certificate: X509Certificate, key: String): Boolean {
        val print = MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
        val wanted = runCatching { Base64.getUrlDecoder().decode(key) }.getOrNull() ?: return false
        return MessageDigest.isEqual(print, wanted)
    }

    /** Accepts exactly one key: the one in the QR code. Stricter than trusting any company. */
    internal fun trusting(key: String): SSLSocketFactory {
        val onlyThisBox = @SuppressLint("CustomX509TrustManager") object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val box = chain?.firstOrNull() ?: throw CertificateException("No certificate")
                if (!matches(box, key)) throw CertificateException("This is not the box you joined")
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                throw CertificateException("Not a server")

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(onlyThisBox), null) }.socketFactory
    }

    // ------------------------------------------------------------------ people search

    /** Looks somebody up on the joined boxes. Null if none could be reached. */
    fun search(encodedQuery: String): String? {
        val found = org.json.JSONArray()
        val seen = HashSet<String>()
        var reached = false
        for (town in usable()) {
            try {
                val connection = open(town, URL("https://${town.address}/v1/search?q=$encodedQuery"))
                connection.connectTimeout = 2_000
                connection.readTimeout = 5_000
                try {
                    if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        val results = runCatching { org.json.JSONObject(body).optJSONArray("results") }.getOrNull()
                        if (results != null) {
                            reached = true
                            for (index in 0 until results.length()) {
                                val row = results.optJSONObject(index) ?: continue
                                val key = row.optString("handle").lowercase() + "|" +
                                    row.optString("fingerprint").lowercase()
                                if (seen.add(key)) found.put(row)
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) {
                // Not in this town just now.
            }
        }
        return if (reached) org.json.JSONObject().put("results", found).toString() else null
    }

    /** Best effort when an identity is deleted. A box also forgets people by itself after 90 days. */
    fun unregister(body: ByteArray) {
        val towns = usable()
        if (towns.isEmpty()) return
        Thread { towns.forEach { runCatching { post(it, "/v1/unregister", body) } } }.start()
    }

    internal fun post(town: Town, path: String, body: ByteArray): Int {
        val connection = open(town, URL("https://${town.address}$path"))
        connection.connectTimeout = 2_000
        connection.readTimeout = 8_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setFixedLengthStreamingMode(body.size)
        try {
            connection.outputStream.use { it.write(body) }
            return connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}
