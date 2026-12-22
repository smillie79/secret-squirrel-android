package au.com.whiterabbit.secretsquirrels.mlsdev

import okhttp3.*
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Exactly one request per WSS connection. Never change networks on a failure.
 *
 * Metadata isolation: every call builds and tears down its own OkHttpClient,
 * connection pool, dispatcher and DNS/SOCKS stack; there are no shared cookies,
 * caches or persistent network identifiers between requests or routes. Tor and
 * direct use separate transport epochs, route headers and runtime credentials.
 */
internal class Wire {
    private val active = AtomicReference<WebSocket?>()
    @Synchronized fun cancel() { active.getAndSet(null)?.cancel() }

    fun call(ticket: Route.Ticket, token: String, who: String, op: String, body: JSONObject = JSONObject()): JSONObject {
        val callStart = LabTiming.now()
        val mode = ticket.mode.name
        ticket.check(mode)
        require(token.matches(Regex("[a-f0-9]{64}")))
        val transportEpoch = TransportIsolation.epochFor(
            ticket.mode,
            LabConfig.TOR_EPOCH,
            LabConfig.DIRECT_EPOCH
        )
        val host = LabConfig.HOST
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES).cache(null)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(30, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS).protocols(listOf(Protocol.HTTP_1_1))
            .certificatePinner(CertificatePinner.Builder().add(host, LabConfig.PIN, LabConfig.BACKUP).build())
        val onionConnectedAt = AtomicLong(0)
        if (ticket.mode == Route.Mode.TOR) {
            client.dns(object: Dns {
                override fun lookup(hostname: String) = listOf(OnionSockets.SENTINEL)
            }).socketFactory(OnionSockets(LabConfig.ONION, LabConfig.SOCKS, onionConnectedAt))
        }
        val http = client.build()
        val request = Request.Builder().url("wss://$host/text-v1")
            .header("Authorization", "Bearer " + token)
            .header("X-Lab-Role", who)
            .header(
                TransportIsolation.ROUTE_HEADER,
                TransportIsolation.routeHeader(ticket.mode)
            ).build()
        val answer = CompletableFuture<String>()
        val requestStart = AtomicLong(0)
        val sendStarted = AtomicLong(0)
        val requestBody = JSONObject().put("epoch",transportEpoch).put("op",op).put("body",body).toString()
        val listener = object: WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val openAt = LabTiming.now()
                try {
                    ticket.check(mode)
                    val connectedAt = onionConnectedAt.get()
                    val startAt = requestStart.get()
                    if (ticket.mode == Route.Mode.TOR && connectedAt > 0 && startAt > 0) {
                        LabTiming.record("WIRE", "tor_connect", (connectedAt - startAt) / 1_000_000.0, op, mode, who)
                        LabTiming.record("WIRE", "tls_websocket", (openAt - connectedAt) / 1_000_000.0, op, mode, who)
                    } else if (startAt > 0) {
                        LabTiming.record("WIRE", "tls_websocket", (openAt - startAt) / 1_000_000.0, op, mode, who)
                    }
                    if (startAt > 0) {
                        LabTiming.record("WIRE", "ws_open_total", (openAt - startAt) / 1_000_000.0, op, mode, who)
                    }
                    sendStarted.set(LabTiming.now())
                    if (!webSocket.send(requestBody)) throw IOException()
                } catch (_: Exception) { answer.completeExceptionally(IOException()); webSocket.cancel() }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val messageAt = LabTiming.now()
                if (sendStarted.get() > 0) {
                    LabTiming.record("WIRE", "gateway_roundtrip", (messageAt - sendStarted.get()) / 1_000_000.0, op, mode, who)
                    runCatching { JSONObject(text) }.getOrNull()?.let { payload ->
                        if (payload.has("processing_ms")) {
                            LabTiming.record("WIRE", "gateway_processing", payload.optDouble("processing_ms", 0.0), op, mode, who)
                        }
                    }
                }
                if (text.length > 4*1024*1024) answer.completeExceptionally(IOException())
                else answer.complete(text)
                webSocket.close(1000,null)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                answer.completeExceptionally(IOException("Connection unavailable"))
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                answer.completeExceptionally(IOException("Closed"))
            }
        }
        try {
            synchronized(this) {
                ticket.check(mode)
                requestStart.set(LabTiming.now())
                active.set(http.newWebSocket(request,listener))
            }
            ticket.check(mode)
            val result = JSONObject(answer.get(55,TimeUnit.SECONDS))
            ticket.check(mode)
            if (!result.getBoolean("ok") ||
                result.getString("role") != who ||
                result.optString("route", "") != mode ||
                result.getLong("epoch") != transportEpoch) throw IOException("Relay declined")
            LabTiming.record("WIRE", "wire_total", LabTiming.elapsedMs(callStart), op, mode, who)
            return result
        } finally {
            cancel()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }
}
