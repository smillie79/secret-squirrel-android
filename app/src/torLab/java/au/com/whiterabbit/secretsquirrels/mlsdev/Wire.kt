package au.com.whiterabbit.secretsquirrels.mlsdev

import okhttp3.*
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.*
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
        if (ticket.mode == Route.Mode.TOR) {
            client.dns(object: Dns {
                override fun lookup(hostname: String) = listOf(OnionSockets.SENTINEL)
            }).socketFactory(OnionSockets(LabConfig.ONION, LabConfig.SOCKS))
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
        val listener = object: WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                try {
                    ticket.check(mode)
                    if (!webSocket.send(JSONObject().put("epoch",transportEpoch).put("op",op).put("body",body).toString()))
                        throw IOException()
                } catch (_: Exception) { answer.completeExceptionally(IOException()); webSocket.cancel() }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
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
                active.set(http.newWebSocket(request,listener))
            }
            ticket.check(mode)
            val result = JSONObject(answer.get(55,TimeUnit.SECONDS))
            ticket.check(mode)
            if (!result.getBoolean("ok") ||
                result.getString("role") != who ||
                result.optString("route", "") != mode ||
                result.getLong("epoch") != transportEpoch) throw IOException("Relay declined")
            return result
        } finally {
            cancel()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }
}
