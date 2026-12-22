package au.com.whiterabbit.secretsquirrels.discovery

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import au.com.whiterabbit.secretsquirrels.security.NearbyCrypto
import au.com.whiterabbit.secretsquirrels.identity.IdentityKeyStore
import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Locale

/** A nearby Secret Squirrel user whose identity has been explicitly revealed. */
data class NearbyPeer(
    val handle: String,
    val displayName: String,
    val fingerprint: String,
    val avatar: String,
    /** Identity public key (base64 DER SPKI); empty only in legacy unit fixtures. */
    val publicKey: String = "",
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
        .put("public_key", publicKey)

    companion object {
        const val TYPE_PEER = "ss-nearby-peer"
        const val VERSION = 3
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
            val publicKey = json.optString("public_key").trim()
            if (publicKey.isNotEmpty()) {
                val derived = NearbyCrypto.fingerprintOfPublicKey(publicKey) ?: return null
                if (!derived.equals(fingerprint, ignoreCase = false)) return null
            }
            return NearbyPeer(
                handle = handle,
                displayName = json.optString("name").trim().take(40),
                fingerprint = fingerprint,
                avatar = avatar,
                publicKey = publicKey,
            )
        }
    }
}

/** A nearby responder that has not revealed any identity yet. */
data class NearbyAdvertiser(
    val id: String,
    val challenge: String,
    val address: InetAddress,
    val port: Int,
) {
    fun shortId(): String = id.take(8)
}

/** A pending reveal request shown to the discoverable user for explicit approval. */
data class NearbyRevealRequest(
    val requestId: String,
    val fromId: String,
    val fromNonce: String,
    val address: InetAddress,
    val port: Int,
)

sealed class NearbyRevealOutcome {
    data class Revealed(val peer: NearbyPeer) : NearbyRevealOutcome()
    object Declined : NearbyRevealOutcome()
    object TimedOut : NearbyRevealOutcome()
    object AuthenticationFailed : NearbyRevealOutcome()
}

/** Wire format for Nearby v3: ephemeral discovery + authenticated encrypted reveal. */
object NearbyWire {
    const val PORT = 47821
    const val VERSION = 3
    const val MAX_PACKET = 1500
    const val MAX_RESULTS = 20
    const val DISCOVERY_TIMEOUT_MS = 4000L
    const val CHALLENGE_TTL_MS = 60_000L
    const val PROMPT_TTL_MS = 45_000L
    const val REVEAL_TIMEOUT_MS = 60_000L

    const val TYPE_PROBE = "ss-nearby-probe"
    const val TYPE_HELLO = "ss-nearby-hello"
    const val TYPE_REQUEST = "ss-nearby-reveal-request"
    const val TYPE_REVEAL = "ss-nearby-reveal"
    const val TYPE_DECLINE = "ss-nearby-reveal-decline"

    private val ID_RE = Regex("^[0-9a-f]{32}$")
    private val random = SecureRandom()

    data class Hello(val id: String, val challenge: String)

    data class RevealRequest(
        val toId: String,
        val challenge: String,
        val fromId: String,
        val fromNonce: String,
        val ephemeralPublicKey: String,
    )

    data class RevealEnvelope(
        val responderEphemeralPublicKey: String,
        val ivBase64: String,
        val ciphertextBase64: String,
        val signatureBase64: String,
    )

    fun newId(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun isValidId(value: String?): Boolean = value != null && ID_RE.matches(value)

    fun buildProbe(nonce: String): String = JSONObject()
        .put("t", TYPE_PROBE)
        .put("v", VERSION)
        .put("nonce", nonce)
        .toString()

    fun parseProbe(json: JSONObject): String? {
        if (json.optString("t") != TYPE_PROBE || json.optInt("v") != VERSION) return null
        val nonce = json.optString("nonce")
        return if (isValidId(nonce)) nonce else null
    }

    fun buildHello(probeNonce: String, id: String, challenge: String): String = JSONObject()
        .put("t", TYPE_HELLO)
        .put("v", VERSION)
        .put("nonce", probeNonce)
        .put("id", id)
        .put("challenge", challenge)
        .toString()

    fun parseHello(json: JSONObject, expectedNonce: String): Hello? {
        if (json.optString("t") != TYPE_HELLO || json.optInt("v") != VERSION) return null
        if (json.optString("nonce") != expectedNonce) return null
        val id = json.optString("id")
        val challenge = json.optString("challenge")
        if (!isValidId(id) || !isValidId(challenge)) return null
        return Hello(id, challenge)
    }

    fun buildRevealRequest(
        toId: String,
        challenge: String,
        fromId: String,
        fromNonce: String,
        ephemeralPublicKey: String,
    ): String = JSONObject()
        .put("t", TYPE_REQUEST)
        .put("v", VERSION)
        .put("to", toId)
        .put("challenge", challenge)
        .put("from", fromId)
        .put("nonce", fromNonce)
        .put("eph", ephemeralPublicKey)
        .toString()

    fun parseRevealRequest(json: JSONObject): RevealRequest? {
        if (json.optString("t") != TYPE_REQUEST || json.optInt("v") != VERSION) return null
        val toId = json.optString("to")
        val challenge = json.optString("challenge")
        val fromId = json.optString("from")
        val fromNonce = json.optString("nonce")
        val ephemeralPublicKey = json.optString("eph").trim()
        if (!isValidId(toId) || !isValidId(challenge) || !isValidId(fromId) || !isValidId(fromNonce) ||
            !NearbyCrypto.isValidPublicKey(ephemeralPublicKey)
        ) {
            return null
        }
        return RevealRequest(toId, challenge, fromId, fromNonce, ephemeralPublicKey)
    }

    /**
     * Encrypt and sign the approved identity for one requester. Returns null if the
     * peer lacks an identity public key or the signer fails.
     */
    fun buildReveal(
        peer: NearbyPeer,
        toId: String,
        nonce: String,
        requesterEphemeralPublicKey: String,
        signer: (ByteArray) -> String?,
    ): String? {
        if (peer.publicKey.isBlank() || !NearbyCrypto.isValidPublicKey(peer.publicKey) ||
            !NearbyCrypto.isValidPublicKey(requesterEphemeralPublicKey)
        ) {
            return null
        }
        val responderEphemeral = NearbyCrypto.newEphemeralKey()
        val iv = NearbyCrypto.randomBytes(NearbyCrypto.IV_BYTES)
        val ivBase64 = NearbyCrypto.b64(iv)
        val salt = NearbyCrypto.contextSalt(toId, nonce, requesterEphemeralPublicKey)
        val key = NearbyCrypto.deriveKey(
            responderEphemeral.privateKey,
            requesterEphemeralPublicKey,
            salt,
        )
        val payload = peer.toJson()
            .put("to", toId)
            .put("nonce", nonce)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val aad = NearbyCrypto.aad(
            toId,
            nonce,
            requesterEphemeralPublicKey,
            responderEphemeral.publicKeyBase64,
            ivBase64,
        )
        val ciphertext = NearbyCrypto.encrypt(key, payload, iv, aad)
        val ciphertextBase64 = NearbyCrypto.b64(ciphertext)
        val transcript = NearbyCrypto.transcript(
            toId,
            nonce,
            requesterEphemeralPublicKey,
            responderEphemeral.publicKeyBase64,
            ivBase64,
            ciphertextBase64,
        )
        val signature = signer(transcript) ?: return null
        return JSONObject()
            .put("t", TYPE_REVEAL)
            .put("v", VERSION)
            .put("to", toId)
            .put("nonce", nonce)
            .put("eph", responderEphemeral.publicKeyBase64)
            .put("iv", ivBase64)
            .put("ct", ciphertextBase64)
            .put("sig", signature)
            .toString()
    }

    fun parseRevealEnvelope(
        json: JSONObject,
        expectedTo: String,
        expectedNonce: String,
    ): RevealEnvelope? {
        if (json.optString("t") != TYPE_REVEAL || json.optInt("v") != VERSION) return null
        if (json.optString("to") != expectedTo || json.optString("nonce") != expectedNonce) return null
        val eph = json.optString("eph").trim()
        val iv = json.optString("iv").trim()
        val ct = json.optString("ct").trim()
        val sig = json.optString("sig").trim()
        if (!NearbyCrypto.isValidPublicKey(eph) || iv.isEmpty() || ct.isEmpty() || sig.isEmpty()) {
            return null
        }
        return RevealEnvelope(eph, iv, ct, sig)
    }

    /**
     * Authenticate and decrypt an approved reveal response. The response must be bound to
     * the requester's one-time ephemeral key/nonce, decrypt under GCM, and carry a valid
     * ECDSA signature by the identity public key whose fingerprint is in the payload.
     */
    fun openReveal(
        json: JSONObject,
        expectedTo: String,
        expectedNonce: String,
        requesterEphemeral: NearbyCrypto.EphemeralKey,
    ): NearbyPeer? {
        val envelope = parseRevealEnvelope(json, expectedTo, expectedNonce) ?: return null
        return try {
            val salt = NearbyCrypto.contextSalt(
                expectedTo,
                expectedNonce,
                requesterEphemeral.publicKeyBase64,
            )
            val key = NearbyCrypto.deriveKey(
                requesterEphemeral.privateKey,
                envelope.responderEphemeralPublicKey,
                salt,
            )
            val iv = NearbyCrypto.b64d(envelope.ivBase64)
            if (iv.size != NearbyCrypto.IV_BYTES) return null
            val aad = NearbyCrypto.aad(
                expectedTo,
                expectedNonce,
                requesterEphemeral.publicKeyBase64,
                envelope.responderEphemeralPublicKey,
                envelope.ivBase64,
            )
            val plaintext = NearbyCrypto.decrypt(
                key,
                NearbyCrypto.b64d(envelope.ciphertextBase64),
                iv,
                aad,
            )
            val payload = JSONObject(String(plaintext, Charsets.UTF_8))
            if (payload.optString("to") != expectedTo || payload.optString("nonce") != expectedNonce) {
                return null
            }
            val peer = NearbyPeer.parse(payload) ?: return null
            if (peer.publicKey.isBlank() || !NearbyCrypto.isValidPublicKey(peer.publicKey)) return null
            val derivedFingerprint = NearbyCrypto.fingerprintOfPublicKey(peer.publicKey) ?: return null
            if (!derivedFingerprint.equals(peer.fingerprint, ignoreCase = false)) return null
            val transcript = NearbyCrypto.transcript(
                expectedTo,
                expectedNonce,
                requesterEphemeral.publicKeyBase64,
                envelope.responderEphemeralPublicKey,
                envelope.ivBase64,
                envelope.ciphertextBase64,
            )
            if (!NearbyCrypto.verifySignature(peer.publicKey, transcript, envelope.signatureBase64)) {
                return null
            }
            peer
        } catch (_: Exception) {
            null
        }
    }

    fun buildDecline(toId: String, nonce: String): String = JSONObject()
        .put("t", TYPE_DECLINE)
        .put("v", VERSION)
        .put("to", toId)
        .put("nonce", nonce)
        .toString()

    fun parseDecline(json: JSONObject, expectedTo: String, expectedNonce: String): Boolean =
        json.optString("t") == TYPE_DECLINE &&
            json.optInt("v") == VERSION &&
            json.optString("to") == expectedTo &&
            json.optString("nonce") == expectedNonce

    fun isLocalAddress(address: InetAddress?): Boolean {
        if (address == null || address.isLoopbackAddress) return true
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                for (info in iface.interfaceAddresses) {
                    if (info.address == address) return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Opt-in same-Wi-Fi discovery (v3).
 *
 * A probe receives only a one-time random discovery id and challenge - never a handle,
 * display name, fingerprint or avatar. The discoverable user must explicitly approve a
 * reveal request before their profile is sent. The approved response is encrypted and
 * authenticated with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM and signed by the
 * identity key over the transcript, binding the approval to the requester's one-time key
 * and nonce. Challenges and pending requests expire automatically, replies are rate
 * limited, and nothing is retained when the app is backgrounded or the switch is off.
 */
object NearbyDiscovery {
    const val PORT = NearbyWire.PORT
    const val VERSION = NearbyWire.VERSION
    private const val MAX_PENDING_CHALLENGES = 128
    private const val MAX_PENDING_PROMPTS = 1
    private const val PROBE_REPLIES_PER_MIN = 30
    private const val REVEAL_REQUESTS_PER_MIN = 6

    private data class Challenge(val challenge: String, val address: InetAddress, val expiresAt: Long)
    private data class PendingReveal(
        val requestId: String,
        val fromId: String,
        val fromNonce: String,
        val requesterEphemeralPublicKey: String,
        val address: InetAddress,
        val port: Int,
        val expiresAt: Long,
    )

    @Volatile
    var localProfile: NearbyPeer? = null

    /** Called on a responder thread when a nearby user asks to reveal this profile. */
    @Volatile
    var onRevealRequested: ((NearbyRevealRequest) -> Unit)? = null

    /**
     * Test-only switch allowing loopback probes in instrumentation tests. Production keeps
     * this false so the responder ignores probes originating from its own device.
     */
    @Volatile
    internal var allowLocalProbeForTest = false

    private val stateLock = Any()
    private var responderSocket: DatagramSocket? = null
    private var responderThread: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var responderRunning = false
    private val challenges = LinkedHashMap<String, Challenge>()
    private val pendingReveals = LinkedHashMap<String, PendingReveal>()
    private val rateHits = HashMap<String, ArrayDeque<Long>>()
    private var promptOutstanding = false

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
                soTimeout = 500
            }
            synchronized(stateLock) {
                challenges.clear()
                pendingReveals.clear()
                rateHits.clear()
                promptOutstanding = false
                responderRunning = true
            }
            responderSocket = socket
            multicastLock = lock
            val thread = object : Thread("ss-nearby-responder") {
                override fun run() = responderLoop(socket)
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
        synchronized(stateLock) {
            responderRunning = false
            challenges.clear()
            pendingReveals.clear()
            rateHits.clear()
            promptOutstanding = false
        }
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

    /** User approved a pending reveal prompt; send the current profile once. */
    fun approveReveal(requestId: String) {
        var pending: PendingReveal? = null
        var profile: NearbyPeer? = null
        var socket: DatagramSocket? = null
        var active = false
        synchronized(stateLock) {
            pending = pendingReveals.remove(requestId)
            promptOutstanding = false
            profile = localProfile
            socket = responderSocket
            active = responderRunning
        }
        val request = pending ?: return
        val peer = profile ?: return
        if (!active || request.expiresAt <= System.currentTimeMillis()) return
        val response = NearbyWire.buildReveal(
            peer,
            request.fromId,
            request.fromNonce,
            request.requesterEphemeralPublicKey,
        ) { data -> IdentityKeyStore.signSha256(data) }
        if (response == null) {
            sendTo(
                socket,
                NearbyWire.buildDecline(request.fromId, request.fromNonce),
                request.address,
                request.port,
            )
            return
        }
        sendTo(socket, response, request.address, request.port)
    }

    /** User declined a pending reveal prompt; notify the requester. */
    fun denyReveal(requestId: String) {
        var pending: PendingReveal? = null
        var socket: DatagramSocket? = null
        synchronized(stateLock) {
            pending = pendingReveals.remove(requestId)
            promptOutstanding = false
            socket = responderSocket
        }
        val request = pending ?: return
        sendTo(socket, NearbyWire.buildDecline(request.fromId, request.fromNonce), request.address, request.port)
    }

    private fun responderLoop(socket: DatagramSocket) {
        val buffer = ByteArray(NearbyWire.MAX_PACKET)
        while (true) {
            synchronized(stateLock) {
                if (!responderRunning) return
            }
            val now = System.currentTimeMillis()
            expireState(socket, now)
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val json = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    null
                } ?: continue
                when (json.optString("t")) {
                    NearbyWire.TYPE_PROBE -> handleProbe(socket, packet, json, now)
                    NearbyWire.TYPE_REQUEST -> handleRevealRequest(socket, packet, json, now)
                }
            } catch (_: SocketTimeoutException) {
                // Keep waiting, and prune expired state.
            } catch (_: Exception) {
                synchronized(stateLock) {
                    if (!responderRunning) return
                }
            }
        }
    }

    private fun expireState(socket: DatagramSocket, now: Long) {
        val expiredDeclines = ArrayList<PendingReveal>()
        synchronized(stateLock) {
            val it = challenges.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.expiresAt <= now) it.remove()
            }
            val pit = pendingReveals.entries.iterator()
            while (pit.hasNext()) {
                val entry = pit.next()
                if (entry.value.expiresAt <= now) {
                    expiredDeclines.add(entry.value)
                    pit.remove()
                }
            }
            if (expiredDeclines.isNotEmpty()) promptOutstanding = false
        }
        for (pending in expiredDeclines) {
            sendTo(socket, NearbyWire.buildDecline(pending.fromId, pending.fromNonce), pending.address, pending.port)
        }
    }

    private fun handleProbe(socket: DatagramSocket, packet: DatagramPacket, json: JSONObject, now: Long) {
        val probeNonce = NearbyWire.parseProbe(json) ?: return
        if (localProfile == null) return
        if (!allowLocalProbeForTest && NearbyWire.isLocalAddress(packet.address)) return
        if (!allowRate("probe:${packet.address.hostAddress}", PROBE_REPLIES_PER_MIN, now)) return
        val id = NearbyWire.newId()
        val challenge = NearbyWire.newId()
        var hello: String? = null
        synchronized(stateLock) {
            if (!responderRunning) return
            if (challenges.size >= MAX_PENDING_CHALLENGES) {
                val oldestKey = challenges.keys.firstOrNull() ?: return
                challenges.remove(oldestKey)
            }
            challenges[id] = Challenge(challenge, packet.address, now + NearbyWire.CHALLENGE_TTL_MS)
            hello = NearbyWire.buildHello(probeNonce, id, challenge)
        }
        sendTo(socket, hello ?: return, packet.address, packet.port)
    }

    private fun handleRevealRequest(socket: DatagramSocket, packet: DatagramPacket, json: JSONObject, now: Long) {
        val request = NearbyWire.parseRevealRequest(json) ?: return
        val pending = PendingReveal(
            requestId = NearbyWire.newId(),
            fromId = request.fromId,
            fromNonce = request.fromNonce,
            requesterEphemeralPublicKey = request.ephemeralPublicKey,
            address = packet.address,
            port = packet.port,
            expiresAt = now + NearbyWire.PROMPT_TTL_MS,
        )
        var reject = false
        var notify: ((NearbyRevealRequest) -> Unit)? = null
        synchronized(stateLock) {
            val issued = challenges[request.toId]
            if (issued == null ||
                issued.challenge != request.challenge ||
                issued.address != packet.address ||
                issued.expiresAt <= now ||
                localProfile == null ||
                !responderRunning
            ) {
                reject = true
            } else {
                // Challenge is single-use.
                challenges.remove(request.toId)
                if (promptOutstanding || pendingReveals.size >= MAX_PENDING_PROMPTS ||
                    !allowRate("reveal:${packet.address.hostAddress}", REVEAL_REQUESTS_PER_MIN, now)
                ) {
                    reject = true
                } else {
                    promptOutstanding = true
                    pendingReveals[pending.requestId] = pending
                    notify = onRevealRequested
                    if (notify == null) {
                        pendingReveals.remove(pending.requestId)
                        promptOutstanding = false
                        reject = true
                    }
                }
            }
        }
        if (reject) {
            sendTo(socket, NearbyWire.buildDecline(request.fromId, request.fromNonce), packet.address, packet.port)
            return
        }
        try {
            notify?.invoke(
                NearbyRevealRequest(
                    requestId = pending.requestId,
                    fromId = pending.fromId,
                    fromNonce = pending.fromNonce,
                    address = pending.address,
                    port = pending.port,
                )
            )
        } catch (_: Exception) {
            denyReveal(pending.requestId)
        }
    }

    private fun allowRate(key: String, limit: Int, now: Long): Boolean {
        // Called while holding stateLock.
        val cutoff = now - 60_000L
        val bucket = rateHits.getOrPut(key) { ArrayDeque() }
        while (bucket.isNotEmpty() && bucket.first() < cutoff) bucket.removeFirst()
        if (bucket.size >= limit) return false
        bucket.addLast(now)
        if (rateHits.size > 512) {
            val iterator = rateHits.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                while (entry.value.isNotEmpty() && entry.value.first() < cutoff) entry.value.removeFirst()
                if (entry.value.isEmpty()) iterator.remove()
            }
        }
        return true
    }

    private fun sendTo(socket: DatagramSocket?, text: String, address: InetAddress, port: Int) {
        if (socket == null) return
        try {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > NearbyWire.MAX_PACKET) return
            socket.send(DatagramPacket(bytes, bytes.size, address, port))
        } catch (_: Exception) {
        }
    }

    /**
     * Broadcast a v3 probe and return ephemeral advertisers. No identity is returned
     * until requestReveal() succeeds in authenticating and decrypting the approved reply.
     */
    fun discover(
        timeoutMs: Long = NearbyWire.DISCOVERY_TIMEOUT_MS,
        maxResults: Int = NearbyWire.MAX_RESULTS,
    ): List<NearbyAdvertiser> {
        val found = LinkedHashMap<String, NearbyAdvertiser>()
        val nonce = NearbyWire.newId()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 250
            }
            val probe = NearbyWire.buildProbe(nonce).toByteArray(Charsets.UTF_8)
            for (target in broadcastTargets()) {
                try {
                    socket.send(DatagramPacket(probe, probe.size, target, PORT))
                } catch (_: Exception) {
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(NearbyWire.MAX_PACKET)
            while (System.currentTimeMillis() < deadline && found.size < maxResults) {
                if (Thread.currentThread().isInterrupted) break
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    if (NearbyWire.isLocalAddress(packet.address)) continue
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val json = try {
                        JSONObject(text)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    val hello = NearbyWire.parseHello(json, nonce) ?: continue
                    found.putIfAbsent(
                        hello.id,
                        NearbyAdvertiser(hello.id, hello.challenge, packet.address, packet.port)
                    )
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

    /**
     * Ask a specific ephemeral advertiser to reveal their identity. The discoverable
     * user must explicitly confirm on their phone; the request expires automatically.
     */
    fun requestReveal(
        advertiser: NearbyAdvertiser,
        timeoutMs: Long = NearbyWire.REVEAL_TIMEOUT_MS,
    ): NearbyRevealOutcome {
        val fromId = NearbyWire.newId()
        val fromNonce = NearbyWire.newId()
        val requesterEphemeral = NearbyCrypto.newEphemeralKey()
        val request = NearbyWire.buildRevealRequest(
            advertiser.id,
            advertiser.challenge,
            fromId,
            fromNonce,
            requesterEphemeral.publicKeyBase64,
        ).toByteArray(Charsets.UTF_8)
        var socket: DatagramSocket? = null
        var sawAuthenticationFailure = false
        try {
            socket = DatagramSocket().apply { soTimeout = 250 }
            socket.send(DatagramPacket(request, request.size, advertiser.address, advertiser.port))
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(NearbyWire.MAX_PACKET)
            while (System.currentTimeMillis() < deadline) {
                if (Thread.currentThread().isInterrupted) return NearbyRevealOutcome.TimedOut
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    if (packet.address != advertiser.address) continue
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val json = try {
                        JSONObject(text)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    if (NearbyWire.parseDecline(json, fromId, fromNonce)) {
                        return NearbyRevealOutcome.Declined
                    }
                    if (NearbyWire.parseRevealEnvelope(json, fromId, fromNonce) != null) {
                        val peer = NearbyWire.openReveal(
                            json,
                            fromId,
                            fromNonce,
                            requesterEphemeral,
                        )
                        if (peer != null) {
                            return NearbyRevealOutcome.Revealed(peer)
                        }
                        sawAuthenticationFailure = true
                    }
                } catch (_: SocketTimeoutException) {
                    // keep waiting until the deadline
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
        return if (sawAuthenticationFailure) {
            NearbyRevealOutcome.AuthenticationFailed
        } else {
            NearbyRevealOutcome.TimedOut
        }
    }

    private fun broadcastTargets(): Set<InetAddress> {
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
        return targets
    }
}
