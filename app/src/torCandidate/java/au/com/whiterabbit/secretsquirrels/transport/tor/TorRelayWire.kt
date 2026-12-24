package au.com.whiterabbit.secretsquirrels.transport.tor

import okhttp3.CertificatePinner
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLPeerUnverifiedException

/** Preserve only the failure type needed for display; never carry error text or credentials. */
private fun sanitizedFailure(error: Throwable?): IOException {
    var cause: Throwable? = error
    var certificate: CertificateException? = null
    var connect = false
    var noRoute = false
    var timeout = false
    var depth = 0
    while (cause != null && depth < 12) {
        if (cause is SSLPeerUnverifiedException) {
            return IOException(
                "TLS peer verification failed",
                SSLPeerUnverifiedException("TLS peer verification failed")
            )
        }
        when (cause) {
            is CertificateException -> certificate = cause
            is ConnectException -> connect = true
            is NoRouteToHostException -> noRoute = true
            is SocketTimeoutException -> timeout = true
        }
        cause = cause.cause
        depth++
    }
    if (certificate != null) {
        return IOException(
            "TLS certificate verification failed",
            CertificateException("TLS certificate verification failed")
        )
    }
    if (connect) return IOException("Connection unavailable", ConnectException("Connection failed"))
    if (noRoute) return IOException("Connection unavailable", NoRouteToHostException("No route to host"))
    if (timeout) return IOException("Connection timed out", SocketTimeoutException("Connection timed out"))
    return IOException("Connection unavailable")
}

private data class SessionKey(val handle: String, val token: String)

/**
 * Tor-only WebSocket connection to the secure-text relay.
 *
 * - Always dials the configured v3 onion through Orbot's loopback SOCKS port;
 *   the TLS hostname is only used for SNI/certificate pinning and never for DNS.
 * - Enforces the configured certificate pin pair with OkHttp's CertificatePinner.
 * - Connections are pooled per handle/token/epoch, bounded by idle and max age,
 *   and closed on cancellation, failure or credential change.
 * - No cleartext, no direct fallback and no cross-route behaviour exist here.
 */
internal class TorRelayWire {
    companion object {
        private const val IDLE_TIMEOUT_MS = 60_000L
        private const val MAX_CONNECTION_AGE_MS = 5 * 60_000L
        private val TOKEN = Regex("[0-9a-f]{64}")
        private val idleScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "ss-secure-text-idle").apply { isDaemon = true }
        }
    }

    private val pool = ConcurrentHashMap<SessionKey, Connection>()

    @Synchronized
    fun cancel() {
        ArrayList(pool.values).forEach { it.failConnection("cancelled") }
        pool.clear()
    }

    internal fun pooledConnectionCount(): Int = pool.size

    @Synchronized
    fun call(
        handle: String,
        token: String,
        op: String,
        body: JSONObject = JSONObject()
    ): JSONObject {
        require(handle.isNotBlank()) { "Missing handle" }
        require(TOKEN.matches(token)) { "Invalid relay token" }
        val key = SessionKey(handle, token)
        // Never keep another identity's or token's connection alive.
        ArrayList(pool.entries).forEach { (otherKey, other) ->
            if (otherKey != key) {
                pool.remove(otherKey, other)
                other.failConnection("identity_changed")
            }
        }
        var connection = pool[key]
        val now = System.nanoTime()
        if (connection != null && (!connection.isOpen() || !connection.canReuse(now))) {
            pool.remove(key, connection)
            connection.failConnection("stale")
            connection = null
        }
        if (connection == null) {
            val created = Connection(key)
            val previous = pool.putIfAbsent(key, created)
            if (previous != null) {
                created.failConnection("race")
                connection = previous
            } else {
                try {
                    created.open()
                    connection = created
                } catch (error: IOException) {
                    pool.remove(key, created)
                    created.failConnection("open_failed")
                    throw error
                }
            }
        }
        try {
            return connection!!.request(op, body)
        } catch (error: IOException) {
            pool.remove(key, connection)
            connection?.failConnection("call_failed")
            throw error
        } catch (error: Exception) {
            pool.remove(key, connection)
            connection?.failConnection("call_failed")
            throw IOException("Connection unavailable")
        }
    }

    private inner class Connection(private val key: SessionKey) {
        private val openedAt = AtomicLong(0)
        private val lastUsedAt = AtomicLong(0)
        private val socket = AtomicReference<WebSocket?>(null)
        private val pending = AtomicReference<CompletableFuture<String>?>(null)
        private val opening = AtomicReference<CompletableFuture<Unit>?>(null)
        private val idleTask = AtomicReference<ScheduledFuture<*>?>(null)
        private val closed = AtomicBoolean(false)
        private val requestLock = Any()
        private val lifecycle = Any()
        @Volatile
        private var client: OkHttpClient? = null
        @Volatile
        private var failure: IOException? = null

        fun isOpen(): Boolean = !closed.get() && socket.get() != null

        fun canReuse(now: Long): Boolean {
            val open = openedAt.get()
            val last = lastUsedAt.get()
            if (open <= 0L || last <= 0L) return false
            return now - last < IDLE_TIMEOUT_MS * 1_000_000L &&
                now - open < MAX_CONNECTION_AGE_MS * 1_000_000L
        }

        fun open() {
            val openedFuture = CompletableFuture<Unit>()
            opening.set(openedFuture)
            val onionConnectedAt = AtomicLong(0)
            val builder = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .cookieJar(CookieJar.NO_COOKIES).cache(null)
                .followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .protocols(listOf(Protocol.HTTP_1_1))
                .certificatePinner(
                    CertificatePinner.Builder()
                        .add(TorRelayConfig.HOST, TorRelayConfig.PIN, TorRelayConfig.BACKUP)
                        .build()
                )
                .dns(object : Dns {
                    override fun lookup(hostname: String) = listOf(OnionSockets.SENTINEL)
                })
                .socketFactory(
                    OnionSockets(TorRelayConfig.ONION, TorRelayConfig.SOCKS, onionConnectedAt)
                )
            val http = builder.build()
            val request = Request.Builder().url("wss://${TorRelayConfig.HOST}/secure-text/v1")
                .header("Authorization", "Bearer ${key.token}")
                .header("X-Relay-Handle", key.handle)
                .header("X-Relay-Route", "TOR")
                .build()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    synchronized(lifecycle) {
                        if (closed.get()) {
                            webSocket.cancel()
                            return
                        }
                    }
                    val now = System.nanoTime()
                    openedAt.set(now)
                    lastUsedAt.set(now)
                    socket.set(webSocket)
                    openedFuture.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val answer = pending.getAndSet(null)
                    if (answer == null) {
                        failConnection("unexpected_frame")
                        return
                    }
                    if (text.length > 4 * 1024 * 1024) {
                        answer.completeExceptionally(IOException("Relay response too large"))
                    } else {
                        answer.complete(text)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    failure = sanitizedFailure(t)
                    failConnection("failure")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    failConnection("peer_closing")
                }
            }
            try {
                synchronized(lifecycle) {
                    if (closed.get()) throw IOException("Connection unavailable")
                    client = http
                    socket.set(http.newWebSocket(request, listener))
                }
                openedFuture.get(55, TimeUnit.SECONDS)
                opening.set(null)
                scheduleIdle()
            } catch (error: Exception) {
                opening.set(null)
                failConnection("open_failed")
                throw failure ?: IOException("Connection unavailable")
            }
        }

        fun request(op: String, body: JSONObject): JSONObject {
            synchronized(requestLock) {
                if (closed.get()) throw IOException("Connection unavailable")
                val ws = socket.get() ?: throw IOException("Connection unavailable")
                if (!canReuse(System.nanoTime())) {
                    failConnection("stale")
                    throw IOException("Connection unavailable")
                }
                val answer = CompletableFuture<String>()
                if (!pending.compareAndSet(null, answer)) {
                    throw IOException("Concurrent request")
                }
                val payload = JSONObject()
                    .put("epoch", TorRelayConfig.EPOCH)
                    .put("op", op)
                    .put("body", body)
                    .toString()
                lastUsedAt.set(System.nanoTime())
                scheduleIdle()
                if (!ws.send(payload)) {
                    pending.compareAndSet(answer, null)
                    failConnection("send_failed")
                    throw IOException("Connection unavailable")
                }
                val text = try {
                    answer.get(55, TimeUnit.SECONDS)
                } catch (error: Exception) {
                    pending.compareAndSet(answer, null)
                    val typed = sanitizedFailure(error)
                    if (typed.cause != null) failure = typed
                    failConnection("request_timeout")
                    throw failure ?: typed
                }
                val result = try {
                    JSONObject(text)
                } catch (error: Exception) {
                    failConnection("malformed")
                    throw IOException("Connection unavailable")
                }
                if (!result.optBoolean("ok", false) ||
                    result.optString("handle", "") != key.handle ||
                    result.optString("route", "") != "TOR" ||
                    result.optLong("epoch", -1L) != TorRelayConfig.EPOCH
                ) {
                    failConnection("declined")
                    throw IOException("Relay declined")
                }
                lastUsedAt.set(System.nanoTime())
                scheduleIdle()
                return result
            }
        }

        private fun scheduleIdle() {
            if (closed.get()) return
            val now = System.nanoTime()
            val opened = openedAt.get()
            val last = lastUsedAt.get()
            if (opened <= 0L || last <= 0L) return
            val idleRemaining = IDLE_TIMEOUT_MS * 1_000_000L - (now - last)
            val ageRemaining = MAX_CONNECTION_AGE_MS * 1_000_000L - (now - opened)
            val delayMs = maxOf(0L, minOf(idleRemaining, ageRemaining)) / 1_000_000L + 1
            scheduleIdleCheck(delayMs)
        }

        private fun scheduleIdleCheck(delayMs: Long) {
            val task = idleScheduler.schedule({
                if (!closed.get()) {
                    if (canReuse(System.nanoTime())) {
                        scheduleIdle()
                    } else if (pending.get() != null) {
                        scheduleIdleCheck(1_000L)
                    } else {
                        val now = System.nanoTime()
                        val ageExpired =
                            now - openedAt.get() > MAX_CONNECTION_AGE_MS * 1_000_000L
                        failConnection(if (ageExpired) "max_age" else "idle_timeout")
                    }
                }
            }, delayMs, TimeUnit.MILLISECONDS)
            idleTask.getAndSet(task)?.cancel(false)
        }

        fun failConnection(reason: String) {
            if (!closed.compareAndSet(false, true)) return
            val activeSocket: WebSocket?
            val activeClient: OkHttpClient?
            synchronized(lifecycle) {
                activeSocket = socket.getAndSet(null)
                activeClient = client
                client = null
            }
            val connectionFailure = failure ?: IOException("Connection unavailable")
            idleTask.getAndSet(null)?.cancel(false)
            opening.getAndSet(null)?.let {
                if (!it.isDone) it.completeExceptionally(connectionFailure)
            }
            pending.getAndSet(null)?.completeExceptionally(connectionFailure)
            activeSocket?.close(1000, reason.take(100))
            activeSocket?.cancel()
            activeClient?.let {
                it.connectionPool.evictAll()
                it.dispatcher.executorService.shutdown()
            }
            pool.remove(key, this)
        }
    }
}
