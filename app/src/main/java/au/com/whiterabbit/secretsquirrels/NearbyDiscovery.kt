package au.com.whiterabbit.secretsquirrels

import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Locale

/** A nearby Secret Squirrel user discovered on the same local network. */
data class NearbyPeer(
    val handle: String,
    val displayName: String,
    val fingerprint: String,
    val avatar: String,
) {
    fun label(): String = displayName.ifBlank { handle }
    fun safeAvatar(): String = if (AVATAR_RE.matches(avatar)) avatar else "ss_pip"

    fun toJson(): JSONObject = JSONObject()
        .put("t", TYPE_PEER)
        .put("v", VERSION)
        .put("handle", handle)
        .put("name", displayName)
        .put("fp", fingerprint)
        .put("avatar", avatar)

    companion object {
        const val TYPE_PEER = "ss-nearby-peer"
        const val VERSION = 1
        val AVATAR_RE = Regex("^ss_[a-z]{2,12}$")
        private val FINGERPRINT_RE = Regex("^[0-9a-f]{64}$")

        fun parse(json: JSONObject): NearbyPeer? {
            if (json.optString("t") != TYPE_PEER || json.optInt("v") != VERSION) return null
            val handle = Handles.canonical(json.optString("handle")) ?: return null
            val fingerprint = json.optString("fp").trim().lowercase(Locale.US)
            if (!FINGERPRINT_RE.matches(fingerprint)) return null
            val avatar = json.optString("avatar").trim().let {
                if (AVATAR_RE.matches(it)) it else "ss_pip"
            }
            return NearbyPeer(
                handle = handle,
                displayName = json.optString("name").trim().take(40),
                fingerprint = fingerprint,
                avatar = avatar,
            )
        }
    }
}

/**
 * Opt-in same-Wi-Fi discovery. A user who turns on "Discoverable nearby" answers UDP
 * probes from other Secret Squirrel apps on the same local network with their handle,
 * display name, public key fingerprint and mascot avatar key. No server is involved and
 * nothing leaves the local network. The responder only runs while the app is open.
 */
object NearbyDiscovery {
    const val PORT = 47821
    private const val PROBE = "{\"t\":\"ss-nearby-probe\",\"v\":1}"
    private const val MAX_PACKET = 1500
    private const val MAX_RESULTS = 20

    @Volatile
    var localProfile: NearbyPeer? = null

    private var responderSocket: DatagramSocket? = null
    private var responderThread: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var responderRunning = false

    @Synchronized
    fun startResponder(context: Context) {
        if (responderRunning) return
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifi?.createMulticastLock("ss-nearby")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            val socket = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(PORT))
                soTimeout = 1000
            }
            responderRunning = true
            responderSocket = socket
            multicastLock = lock
            val thread = object : Thread("ss-nearby-responder") {
                override fun run() {
                    val buffer = ByteArray(MAX_PACKET)
                    while (responderRunning) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            socket.receive(packet)
                            val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                            val json = try {
                                JSONObject(text)
                            } catch (_: Exception) {
                                null
                            } ?: continue
                            if (json.optString("t") != "ss-nearby-probe" || json.optInt("v") != 1) continue
                            val profile = localProfile ?: continue
                            val reply = profile.toJson().toString().toByteArray(Charsets.UTF_8)
                            socket.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                        } catch (_: SocketTimeoutException) {
                            // Keep waiting for probes.
                        } catch (_: Exception) {
                            if (!responderRunning) break
                        }
                    }
                }
            }
            thread.isDaemon = true
            responderThread = thread
            thread.start()
        } catch (_: Exception) {
            stopResponder()
        }
    }

    @Synchronized
    fun stopResponder() {
        responderRunning = false
        try {
            responderSocket?.close()
        } catch (_: Exception) {
        }
        responderSocket = null
        try {
            multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
        responderThread = null
    }

    /** Probe the local network and collect replies for up to [timeoutMs]. Never throws. */
    fun search(selfFingerprint: String, timeoutMs: Long = 4000L): List<NearbyPeer> {
        val found = LinkedHashMap<String, NearbyPeer>()
        val self = selfFingerprint.trim().lowercase(Locale.US)
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 400
            }
            val probe = PROBE.toByteArray(Charsets.UTF_8)
            val targets = LinkedHashSet<InetAddress>()
            try {
                targets.add(InetAddress.getByName("255.255.255.255"))
            } catch (_: Exception) {
            }
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (address in iface.interfaceAddresses) {
                        address.broadcast?.let { targets.add(it) }
                    }
                }
            } catch (_: Exception) {
            }
            for (address in targets) {
                try {
                    socket.send(DatagramPacket(probe, probe.size, address, PORT))
                } catch (_: Exception) {
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(MAX_PACKET)
            while (System.currentTimeMillis() < deadline && found.size < MAX_RESULTS) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val json = try {
                        JSONObject(text)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    val peer = NearbyPeer.parse(json) ?: continue
                    if (peer.fingerprint == self) continue
                    found["${peer.handle}|${peer.fingerprint}"] = peer
                } catch (_: SocketTimeoutException) {
                    // keep listening until the deadline
                } catch (_: Exception) {
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
        return found.values.toList()
    }
}
