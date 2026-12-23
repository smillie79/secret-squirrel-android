package au.com.whiterabbit.secretsquirrels.mlsdev

import okhttp3.*
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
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
import javax.net.SocketFactory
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

/**
 * Direct sockets that check [allowed] immediately before dialling. OkHttp's cancel() misses
 * a socket that is about to be created, so without this a cancelled session can still
 * connect and expose the IP. (An EventListener cannot do it: OkHttp drops it for WebSockets.)
 */
private class GatedSockets(private val allowed: () -> Unit) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket(Proxy.NO_PROXY) {
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            allowed()
            super.connect(endpoint, timeout)
        }
    }

    private fun refused(): Socket = throw IOException("Unsupported socket path")
    override fun createSocket(host: String?, port: Int): Socket = refused()
    override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket = refused()
    override fun createSocket(host: InetAddress?, port: Int): Socket = refused()
    override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket = refused()
}

/**
 * Experimental persistent transport for the Tor text lab (Milestone 7E.1).
 *
 * One WebSocket is reused per (route, role, identity epoch, token) session and closed
 * when the session changes, the activity pauses/route changes ([cancel]), the connection
 * fails, or its idle/age bound expires. Tor and direct pools are separate, a new TLS
 * connection always rebuilds OkHttp's [CertificatePinner], and no cross-route fallback is
 * attempted. The connection carries multiple sequential request/response frames.
 */
internal class PersistentWire {
    companion object {
        private val idleScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "ss-lab-persistent-idle").apply { isDaemon = true }
        }
    }

    private val torPool = ConcurrentHashMap<PersistentSessionKey, Connection>()
    private val directPool = ConcurrentHashMap<PersistentSessionKey, Connection>()

    @Synchronized
    fun cancel() {
        closePool(torPool)
        closePool(directPool)
    }

    private fun closePool(pool: ConcurrentHashMap<PersistentSessionKey, Connection>) {
        // Not toList(): it can throw if the only connection closes at the same moment.
        ArrayList(pool.values).forEach { it.failConnection("cancelled") }
        pool.clear()
    }

    private fun pool(mode: Route.Mode): ConcurrentHashMap<PersistentSessionKey, Connection> =
        if (mode == Route.Mode.TOR) torPool else directPool

    internal fun pooledConnectionCount(mode: Route.Mode): Int = pool(mode).size

    fun call(
        ticket: Route.Ticket,
        token: String,
        who: String,
        op: String,
        body: JSONObject = JSONObject(),
        identityScope: String = "default"
    ): JSONObject {
        val callStart = LabTiming.now()
        val mode = ticket.mode.name
        try {
            ticket.check(mode)
        } catch (error: IllegalStateException) {
            cancel()
            throw error
        }
        val transportEpoch = TransportIsolation.epochFor(
            ticket.mode,
            LabConfig.TOR_EPOCH,
            LabConfig.DIRECT_EPOCH
        )
        val key = PersistentTransportPolicy.sessionKey(ticket.mode, who, identityScope, token)
        val activePool = pool(ticket.mode)

        // Never keep another identity's connection alive in this route pool.
        ArrayList(activePool.entries).forEach { (otherKey, other) ->
            if (otherKey != key) {
                activePool.remove(otherKey, other)
                other.failConnection("identity_changed")
            }
        }

        var reused = false
        var connection = activePool[key]
        val now = System.nanoTime()
        if (connection != null && (
                !connection.isOpen() ||
                    !PersistentTransportPolicy.canReuse(
                        now,
                        connection.openedAtNanos(),
                        connection.lastUsedAtNanos(),
                        PersistentTransportPolicy.idleTimeoutMs()
                    )
                )
        ) {
            activePool.remove(key, connection)
            connection.failConnection("stale")
            connection = null
        }
        if (connection == null) {
            val created = Connection(key, token, who)
            val previous = activePool.putIfAbsent(key, created)
            if (previous != null) {
                created.failConnection("race")
                connection = previous
                reused = true
            } else {
                try {
                    created.open(op, ticket)
                    connection = created
                } catch (error: IOException) {
                    activePool.remove(key, created)
                    created.failConnection("open_failed")
                    throw error
                }
            }
        } else {
            reused = true
        }
        val selected = connection!!
        try {
            ticket.check(mode)
            val result = selected.request(ticket, op, body, transportEpoch)
            ticket.check(mode)
            LabTiming.record(
                "WIRE", "wire_total", LabTiming.elapsedMs(callStart), op, mode, who,
                JSONObject().put("reused", reused)
            )
            return result
        } catch (error: IllegalStateException) {
            cancel()
            throw error
        } catch (error: IOException) {
            activePool.remove(key, selected)
            selected.failConnection("call_failed")
            throw error
        } catch (error: Exception) {
            activePool.remove(key, selected)
            selected.failConnection("call_failed")
            throw IOException("Connection unavailable")
        }
    }

    private inner class Connection(
        private val key: PersistentSessionKey,
        private val token: String,
        private val who: String
    ) {
        private val openedAt = AtomicLong(0)
        private val lastUsedAt = AtomicLong(0)
        private val socket = AtomicReference<WebSocket?>()
        private val pending = AtomicReference<CompletableFuture<String>?>()
        private val opening = AtomicReference<CompletableFuture<Unit>?>()
        private val idleTask = AtomicReference<ScheduledFuture<*>?>()
        private val closed = AtomicBoolean(false)
        private val requestLock = Any()
        /** Makes "still allowed? then start the socket" atomic with [failConnection]. */
        private val lifecycle = Any()
        @Volatile
        private var client: OkHttpClient? = null
        @Volatile
        private var failure: IOException? = null

        fun openedAtNanos(): Long = openedAt.get()
        fun lastUsedAtNanos(): Long = lastUsedAt.get()
        fun isOpen(): Boolean = !closed.get() && socket.get() != null

        fun open(op: String, ticket: Route.Ticket) {
            val openedFuture = CompletableFuture<Unit>()
            opening.set(openedFuture)
            val onionConnectedAt = AtomicLong(0)
            val requestStart = AtomicLong(0)
            val builder = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .cookieJar(CookieJar.NO_COOKIES).cache(null)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(30, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(20, TimeUnit.SECONDS).protocols(listOf(Protocol.HTTP_1_1))
                .certificatePinner(
                    CertificatePinner.Builder()
                        .add(LabConfig.HOST, LabConfig.PIN, LabConfig.BACKUP).build()
                )
            if (key.route == Route.Mode.TOR) {
                builder.dns(object : Dns {
                    override fun lookup(hostname: String) = listOf(OnionSockets.SENTINEL)
                }).socketFactory(OnionSockets(LabConfig.ONION, LabConfig.SOCKS, onionConnectedAt))
            } else {
                builder.socketFactory(GatedSockets {
                    synchronized(lifecycle) {
                        if (closed.get()) throw IOException("Connection unavailable")
                    }
                })
            }
            val http = builder.build()
            val request = Request.Builder().url("wss://${LabConfig.HOST}/text-v1")
                .header("Authorization", "Bearer $token")
                .header("X-Lab-Role", who)
                .header(TransportIsolation.ROUTE_HEADER, TransportIsolation.routeHeader(key.route))
                .build()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    synchronized(lifecycle) {
                        if (closed.get()) {
                            webSocket.cancel()
                            return
                        }
                    }
                    val openAt = LabTiming.now()
                    val startAt = requestStart.get()
                    val connectedAt = onionConnectedAt.get()
                    if (key.route == Route.Mode.TOR && connectedAt > 0 && startAt > 0) {
                        LabTiming.record(
                            "WIRE", "tor_connect", (connectedAt - startAt) / 1_000_000.0,
                            op, key.route.name, who
                        )
                        LabTiming.record(
                            "WIRE", "tls_websocket", (openAt - connectedAt) / 1_000_000.0,
                            op, key.route.name, who
                        )
                    } else if (startAt > 0) {
                        LabTiming.record(
                            "WIRE", "tls_websocket", (openAt - startAt) / 1_000_000.0,
                            op, key.route.name, who
                        )
                    }
                    if (startAt > 0) {
                        LabTiming.record(
                            "WIRE", "ws_open_total", (openAt - startAt) / 1_000_000.0,
                            op, key.route.name, who
                        )
                    }
                    openedAt.set(openAt)
                    lastUsedAt.set(openAt)
                    socket.set(webSocket)
                    openedFuture.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val answer = pending.getAndSet(null)
                    if (answer == null) {
                        failConnection("unexpected_frame")
                        return
                    }
                    answer.complete(text)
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
                    // Route changes invalidate the ticket first, then cancel(). Either this
                    // check sees the change, or cancel() waits here and then closes the socket.
                    if (closed.get()) throw IOException("Connection unavailable")
                    ticket.check(key.route.name)
                    client = http
                    requestStart.set(LabTiming.now())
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

        fun request(
            ticket: Route.Ticket,
            op: String,
            body: JSONObject,
            transportEpoch: Long
        ): JSONObject {
            synchronized(requestLock) {
                if (closed.get()) throw IOException("Connection unavailable")
                val ws = socket.get() ?: throw IOException("Connection unavailable")
                ticket.check(key.route.name)
                if (!PersistentTransportPolicy.canReuse(
                        System.nanoTime(),
                        openedAt.get(),
                        lastUsedAt.get(),
                        PersistentTransportPolicy.idleTimeoutMs()
                    )
                ) {
                    failConnection("stale")
                    throw IOException("Connection unavailable")
                }
                val answer = CompletableFuture<String>()
                if (!pending.compareAndSet(null, answer)) {
                    throw IOException("Concurrent request")
                }
                val payload = JSONObject()
                    .put("epoch", transportEpoch)
                    .put("op", op)
                    .put("body", body)
                    .toString()
                val sendAt = LabTiming.now()
                lastUsedAt.set(sendAt)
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
                val messageAt = LabTiming.now()
                val result = try {
                    JSONObject(text)
                } catch (error: Exception) {
                    failConnection("malformed")
                    throw IOException("Connection unavailable")
                }
                LabTiming.record(
                    "WIRE", "gateway_roundtrip", (messageAt - sendAt) / 1_000_000.0,
                    op, key.route.name, who, JSONObject().put("reused", true)
                )
                if (result.has("processing_ms")) {
                    LabTiming.record(
                        "WIRE", "gateway_processing", result.optDouble("processing_ms", 0.0),
                        op, key.route.name, who
                    )
                }
                if (!result.optBoolean("ok", false) ||
                    result.optString("role", "") != who ||
                    result.optString("route", "") != key.route.name ||
                    result.optLong("epoch", -1L) != transportEpoch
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
            if (opened <= 0L) return
            val idleRemaining =
                PersistentTransportPolicy.idleTimeoutMs() * 1_000_000L - (now - last)
            val ageRemaining = PersistentTransportPolicy.MAX_CONNECTION_AGE_MS * 1_000_000L - (now - opened)
            val delayMs = maxOf(0L, minOf(idleRemaining, ageRemaining)) / 1_000_000L + 1
            scheduleIdleCheck(delayMs)
        }

        private fun scheduleIdleCheck(delayMs: Long) {
            val task = idleScheduler.schedule({
                if (!closed.get()) {
                    val idleTimeout = PersistentTransportPolicy.idleTimeoutMs()
                    if (PersistentTransportPolicy.canReuse(
                            System.nanoTime(), openedAt.get(), lastUsedAt.get(), idleTimeout
                        )
                    ) {
                        scheduleIdle()
                    } else if (pending.get() != null) {
                        scheduleIdleCheck(1_000L)
                    } else {
                        val now = System.nanoTime()
                        val ageExpired = now - openedAt.get() >
                            PersistentTransportPolicy.MAX_CONNECTION_AGE_MS * 1_000_000L
                        failConnection(if (ageExpired) "max_age" else "idle_timeout")
                    }
                }
            }, delayMs, TimeUnit.MILLISECONDS)
            idleTask.getAndSet(task)?.cancel(false)
        }

        fun failConnection(reason: String) {
            val activeSocket: WebSocket?
            val activeClient: OkHttpClient?
            synchronized(lifecycle) {
                if (!closed.compareAndSet(false, true)) return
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
            activeSocket?.cancel()
            activeClient?.let {
                it.connectionPool.evictAll()
                it.dispatcher.executorService.shutdown()
            }
            pool(key.route).remove(key, this)
            LabTiming.record(
                "WIRE", "connection_closed", 0.0, "", key.route.name, who,
                JSONObject().put("reason", reason)
            )
        }
    }
}
