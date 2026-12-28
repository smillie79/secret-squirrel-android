package au.com.whiterabbit.secretsquirrels.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread

/** Decides when a change of network is worth a sync. Kept apart from Android so it can be tested. */
internal class SyncTrigger(alreadyOnline: Boolean) {
    private var skipFirst = alreadyOnline
    private var network: Long? = null
    private var validated = false

    /** True when this is a new connection, or the first time this one is known to work. */
    fun changed(id: Long, works: Boolean): Boolean {
        val isNew = id != network
        val nowWorks = works && (isNew || !validated)
        network = id
        validated = works || (validated && !isNew)
        if (skipFirst) {
            // The connection that was already there when the app started.
            skipFirst = false
            return false
        }
        return isNew || nowWorks
    }

    fun lost(id: Long) {
        if (id == network) {
            network = null
            validated = false
        }
    }
}

/**
 * Sends waiting messages the moment a connection appears, instead of at the next 15-minute
 * job, and notices when that connection is a satellite one so the app can go easy on it.
 *
 * Android keeps apps off satellite data unless they declare themselves ready for it (see the
 * manifest) and leave NOT_BANDWIDTH_CONSTRAINED out of their network requests.
 */
object NetworkWatch {
    private const val SETTLE_MS = 1_500L
    private var started = false

    /** Satellite data arrived in Android 16; before that these requests are unchanged. */
    val satelliteAware: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    fun allowSatellite(request: NetworkRequest.Builder): NetworkRequest.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // Some phones may not know this capability; then there is nothing to remove.
            runCatching {
                request.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED)
            }
        }
        return request
    }

    private fun isSatellite(network: NetworkCapabilities): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && (
            network.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE) ||
                !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED)
            )

    @Synchronized
    fun start(context: Context, onConnected: () -> Unit) {
        if (started) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val handler = Handler(HandlerThread("network-watch").apply { start() }.looper)
        val trigger = SyncTrigger(runCatching { manager.activeNetwork != null }.getOrDefault(false))
        val sync = Runnable { onConnected() }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                InternetRoute.light = isSatellite(capabilities)
                val works = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (trigger.changed(network.networkHandle, works)) {
                    handler.removeCallbacks(sync)
                    handler.postDelayed(sync, SETTLE_MS)
                }
            }

            override fun onLost(network: Network) {
                trigger.lost(network.networkHandle)
                InternetRoute.light = false
            }
        }
        started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                val request = allowSatellite(
                    NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ).build()
                manager.registerBestMatchingNetworkCallback(request, callback, handler)
            } else {
                manager.registerDefaultNetworkCallback(callback, handler)
            }
        }.isSuccess
    }
}
