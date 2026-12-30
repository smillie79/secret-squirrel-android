package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.transport.CallServers
import au.com.whiterabbit.secretsquirrels.identity.IdentityKeyStore
import au.com.whiterabbit.secretsquirrels.security.CertificatePinner
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute

internal data class RelayKeyPackage(
    val handle: String,
    val fingerprint: String,
    val keyPackageB64: String
)

internal data class RelayEnvelopeRow(
    val id: String,
    val sender: String,
    val kind: String,
    val ciphertextB64: String,
    val senderFingerprint: String = ""
)

/** What the relay did with one parcel handed in for somebody else. */
internal enum class HandIn {
    /** The relay has it, or it was already delivered. No need to hand it in again. */
    DONE,

    /** No room just now. Keep it and try again later. */
    LATER
}

/** Narrow relay API so transport logic can be exercised with a local fake in tests. */
internal interface RelayApi {
    fun health(handle: String)
    fun publish(handle: String, fingerprint: String, keyPackageB64: String)
    fun take(handle: String, peerHandle: String): RelayKeyPackage
    fun send(handle: String, toHandle: String, kind: String, ciphertextB64: String): String
    fun inbox(handle: String): List<RelayEnvelopeRow>
    fun ack(handle: String, id: String)

    /**
     * Every place that keeps single-use keys for us, with a name for each. The main relay's
     * is blank. A key is only ever left in one place, because it only works once.
     */
    fun eachDoor(): List<Pair<String, RelayApi>> = listOf("" to this)

    /** How many single-use keys the relay still holds for us, as of the last [inbox]. */
    fun keysWaiting(): Int? = null
    fun registerPush(handle: String, pushToken: String)
    fun syncBlocks(handle: String, blockedHandles: List<String>)

    /** Hands in sealed parcels this phone carried for other people. One answer each, in order. */
    fun handIn(handle: String, parcels: List<ByteArray>): List<HandIn> =
        parcels.map { HandIn.LATER }

    /** Parcels from these people that somebody else handed in for this phone. */
    fun collect(handle: String, fromFingerprints: List<String>): List<ByteArray> = emptyList()

    /** Confirms that collected parcels are safely stored here, so the relay can let them go. */
    fun collected(handle: String, fromFingerprints: List<String>, parcelIds: List<String>) = Unit

    /** One part of a locked file. */
    fun putPart(handle: String, id: String, part: Int, dropHash: String, bytes: ByteArray): Unit =
        throw IOException("Not available")

    fun getPart(handle: String, id: String, part: Int): ByteArray = throw IOException("Not available")
    fun dropFile(handle: String, id: String, dropKey: String) = Unit
    fun callServers(handle: String): CallServers = CallServers()

    /** An abuse report, already sealed. */
    fun report(handle: String, sealed: ByteArray) {
        throw IOException("This relay does not take reports")
    }

    fun cancel()

    companion object {
        /** Limits set by the relay. */
        const val MAX_HAND_IN = 10
        const val MAX_COLLECT_FROM = 40
        const val MAX_COLLECTED = 100
    }
}

class RelayHttpException(val status: Int, val error: String) : IOException(error)

/**
 * HTTPS client for the opaque secure-text relay on secret.comsend.com.au (three-node
 * edge with DNS health checks).
 *
 * Authentication uses the existing Android Keystore identity key: every request
 * carries a short-lived timestamp, a random nonce and an ECDSA SHA-256 signature
 * over the exact op, handle, timestamp, nonce and JSON body. The relay validates
 * that signature against the public profile stored in the directory database.
 *
 * TLS uses the same fail-closed certificate pin set as the directory client
 * (root pins plus expiry; no cleartext or unpinned fallback).
 */
internal class InternetRelayClient(
    private val baseUrls: List<String> = DEFAULT_BASE_URLS,
    private val connectTimeoutMs: Int = 8000,
    private val readTimeoutMs: Int = 12000,
    private val link: RelayLink = MainLink,
) : RelayApi {
    companion object {
        const val DEFAULT_BASE_URL = "https://secret.comsend.com.au/secret-squirrel/api/v1"
        val DEFAULT_BASE_URLS = listOf(DEFAULT_BASE_URL)
        private val RELAY_ID = Regex("[0-9a-f]{32}")
        private val FINGERPRINT = Regex("[0-9a-f]{64}")
        private val HANDLE = Regex("^#[a-z0-9]{4,32}$")
        private val CALL_SERVER = Regex("^(turn|turns|stun):")
        private val PUSH_TOKEN = Regex("^[A-Za-z0-9_:.-]{20,4096}$")
        private val ALLOWED_KINDS = setOf(
            MlsEnvelope.KIND_WELCOME,
            MlsEnvelope.KIND_APPLICATION,
            MlsEnvelope.KIND_COMMIT,
            MlsEnvelope.KIND_PROPOSAL
        )
        private const val USER_AGENT = "SecretSquirrel/0.6.7 (Android)"

        /** A box answers a waiting phone within 50 seconds even if nothing happened. */
        private const val WAIT_READ_MS = 65_000

        /** A box may need to tell us its time and then meet us. */
        private const val MOST_FIXES = 2
    }

    private val random = SecureRandom()

    override fun health(handle: String) {
        var lastFailure: Exception? = null
        for (baseUrl in baseUrls) {
            try {
                healthOnce(baseUrl)
                return
            } catch (error: RelayHttpException) {
                if (error.status in 400..499 && error.status != 429) throw error
                lastFailure = error
            } catch (error: IOException) {
                lastFailure = error
            }
        }
        throw lastFailure ?: IOException("Could not reach the secure-text relay")
    }

    /**
     * One factory per host, because connections are only reused between requests that share
     * one. The pins are still checked every time a new connection is made.
     */
    private fun pinnedFactory(host: String): SSLSocketFactory =
        factories.getOrPut(host) { CertificatePinner.pinnedSocketFactory(host) }

    private val factories = ConcurrentHashMap<String, SSLSocketFactory>()

    private fun healthOnce(baseUrl: String) {
        val url = URL("$baseUrl/relay/health")
        val conn = (InternetRoute.open(url) as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = InternetRoute.timeout(connectTimeoutMs)
            readTimeout = InternetRoute.timeout(readTimeoutMs)
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            sslSocketFactory = pinnedFactory(url.host)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RelayHttpException(code, parseError(text))
        } catch (error: RelayHttpException) {
            throw error
        } catch (_: Exception) {
            throw IOException("Could not reach the secure-text relay")
        } finally {
            InternetRoute.finished(conn)
        }
    }

    override fun publish(handle: String, fingerprint: String, keyPackageB64: String) {
        require(FINGERPRINT.matches(fingerprint)) { "Invalid identity fingerprint" }
        require(keyPackageB64.isNotBlank()) { "Missing key package" }
        call(
            handle,
            "keypackage_put",
            JSONObject()
                .put("mls_fingerprint", fingerprint)
                .put("key_package_b64", keyPackageB64)
        )
    }

    override fun take(handle: String, peerHandle: String): RelayKeyPackage {
        require(peerHandle.isNotBlank()) { "Missing peer handle" }
        val response = call(
            handle,
            "keypackage_get",
            JSONObject().put("handle", peerHandle.trim().lowercase())
        )
        val returnedHandle = response.optString("handle", "")
        val fingerprint = response.optString("mls_fingerprint", "")
        val keyPackage = response.optString("key_package_b64", "")
        if (!HANDLE.matches(returnedHandle) || !FINGERPRINT.matches(fingerprint) || keyPackage.isBlank()) {
            throw IOException("Relay returned an invalid key package")
        }
        return RelayKeyPackage(returnedHandle, fingerprint, keyPackage)
    }

    override fun send(
        handle: String,
        toHandle: String,
        kind: String,
        ciphertextB64: String,
    ): String {
        require(kind in ALLOWED_KINDS) { "Invalid envelope kind" }
        require(ciphertextB64.isNotBlank()) { "Missing ciphertext" }
        val response = call(
            handle,
            "send",
            JSONObject()
                .put("to", toHandle.trim().lowercase())
                .put("kind", kind)
                .put("ciphertext_b64", ciphertextB64)
        )
        val id = response.optString("id", "")
        if (!RELAY_ID.matches(id)) throw IOException("Relay returned an invalid envelope id")
        return id
    }

    @Volatile
    private var lastKeysWaiting: Int? = null

    override fun keysWaiting(): Int? = lastKeysWaiting

    override fun inbox(handle: String): List<RelayEnvelopeRow> {
        val response = call(handle, "inbox", JSONObject())
        lastKeysWaiting = response.optInt("keys_waiting", -1).takeIf { it >= 0 }
        val rows = response.optJSONArray("envelopes") ?: return emptyList()
        val result = ArrayList<RelayEnvelopeRow>(rows.length())
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val id = row.optString("id", "")
            val sender = row.optString("sender", "").trim().lowercase()
            val senderFingerprint = row.optString("sender_mls_fingerprint", "").trim().lowercase()
            val kind = row.optString("kind", "")
            val ciphertext = row.optString("ciphertext_b64", "")
            if (!RELAY_ID.matches(id) || !HANDLE.matches(sender) ||
                !FINGERPRINT.matches(senderFingerprint) ||
                kind !in ALLOWED_KINDS || ciphertext.isBlank()
            ) {
                throw IOException("Relay returned an invalid inbox row")
            }
            result.add(RelayEnvelopeRow(id, sender, kind, ciphertext, senderFingerprint))
        }
        return result
    }

    override fun ack(handle: String, id: String) {
        require(RELAY_ID.matches(id)) { "Invalid envelope id" }
        call(handle, "ack", JSONObject().put("id", id))
    }

    override fun registerPush(handle: String, pushToken: String) {
        require(PUSH_TOKEN.matches(pushToken)) { "Invalid push token" }
        val response = call(
            handle,
            "push_register",
            JSONObject().put("push_token", pushToken)
        )
        if (!response.optBoolean("ok", false)) {
            throw IOException("Relay rejected push registration")
        }
    }

    override fun syncBlocks(handle: String, blockedHandles: List<String>) {
        val array = JSONArray()
        blockedHandles.map { it.trim().lowercase() }.distinct().take(500).forEach { array.put(it) }
        val response = call(handle, "block_sync", JSONObject().put("blocked", array))
        if (!response.optBoolean("ok", false)) {
            throw IOException("Relay rejected block sync")
        }
    }

    override fun handIn(handle: String, parcels: List<ByteArray>): List<HandIn> {
        require(parcels.size in 1..RelayApi.MAX_HAND_IN) { "Invalid parcel count" }
        val array = JSONArray()
        parcels.forEach { array.put(Base64.encodeToString(it, Base64.NO_WRAP)) }
        val results = call(handle, "carry_put", JSONObject().put("parcels", array))
            .optJSONArray("results")
        if (results == null || results.length() != parcels.size) {
            throw IOException("Relay returned an invalid hand-in answer")
        }
        return parcels.indices.map { index ->
            // "bad" is final too: the relay will never accept it, so stop offering it.
            if (results.optString(index) in setOf("taken", "known", "bad")) HandIn.DONE else HandIn.LATER
        }
    }

    override fun collect(handle: String, fromFingerprints: List<String>): List<ByteArray> {
        val rows = call(handle, "carry_get", JSONObject().put("from", fingerprints(fromFingerprints)))
            .optJSONArray("parcels") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            runCatching { Base64.decode(rows.optString(index), Base64.NO_WRAP) }.getOrNull()
        }
    }

    override fun collected(handle: String, fromFingerprints: List<String>, parcelIds: List<String>) {
        require(parcelIds.size in 1..RelayApi.MAX_COLLECTED && parcelIds.all { RELAY_ID.matches(it) }) {
            "Invalid parcel ids"
        }
        val ids = JSONArray()
        parcelIds.forEach { ids.put(it) }
        call(
            handle,
            "carry_ack",
            JSONObject().put("from", fingerprints(fromFingerprints)).put("ids", ids)
        )
    }

    private fun fingerprints(values: List<String>): JSONArray {
        require(values.size in 1..RelayApi.MAX_COLLECT_FROM && values.all { FINGERPRINT.matches(it) }) {
            "Invalid fingerprints"
        }
        return JSONArray().also { array -> values.forEach { array.put(it) } }
    }

    override fun cancel() {
        // Each request is bounded and closes its own connection; nothing persists.
    }

    override fun putPart(handle: String, id: String, part: Int, dropHash: String, bytes: ByteArray) {
        call(
            handle,
            "file_put",
            JSONObject().put("id", id).put("part", part).put("drop_hash", dropHash)
                .put("data_b64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        )
    }

    override fun getPart(handle: String, id: String, part: Int): ByteArray = Base64.decode(
        call(handle, "file_get", JSONObject().put("id", id).put("part", part)).getString("data_b64"),
        Base64.NO_WRAP
    )

    override fun dropFile(handle: String, id: String, dropKey: String) {
        call(handle, "file_drop", JSONObject().put("id", id).put("drop_key", dropKey))
    }

    override fun report(handle: String, sealed: ByteArray) {
        call(handle, "report", JSONObject().put("sealed_b64", Base64.encodeToString(sealed, Base64.NO_WRAP)))
    }

    override fun callServers(handle: String): CallServers {
        val answer = call(handle, "turn", JSONObject())
        val urls = answer.optJSONArray("urls") ?: JSONArray()
        return CallServers(
            (0 until urls.length()).map { urls.optString(it) }.filter { CALL_SERVER.containsMatchIn(it) },
            answer.optString("username"),
            answer.optString("credential")
        )
    }

    private fun call(handle: String, op: String, payload: JSONObject): JSONObject {
        val normalized = handle.trim().lowercase()
        if (!HANDLE.matches(normalized)) throw IOException("Invalid Secret Squirrel handle")
        val rawBody = payload.toString()
        var lastFailure: Exception? = null
        for (baseUrl in baseUrls) {
            try {
                return callOnce(baseUrl, normalized, op, rawBody)
            } catch (error: RelayHttpException) {
                if (error.status in 400..499 && error.status != 429) throw error
                lastFailure = error
            } catch (error: IOException) {
                lastFailure = error
            }
        }
        throw lastFailure ?: IOException("Could not reach the secure-text relay")
    }

    /** Town boxes only: answers when something new arrives, or after about a minute. */
    fun wait(handle: String, mark: Long): Long {
        val normalized = handle.trim().lowercase()
        if (!HANDLE.matches(normalized)) throw IOException("Invalid Secret Squirrel handle")
        val body = JSONObject().put("mark", mark).toString()
        return callOnce(baseUrls.first(), normalized, "wait", body, WAIT_READ_MS).getLong("mark")
    }

    private fun callOnce(
        baseUrl: String,
        normalized: String,
        op: String,
        rawBody: String,
        readMs: Int = readTimeoutMs,
    ): JSONObject {
        repeat(MOST_FIXES) {
            try {
                return exchange(baseUrl, normalized, op, rawBody, readMs)
            } catch (error: RelayHttpException) {
                if (!link.putRight(normalized, error)) throw error
            }
        }
        return exchange(baseUrl, normalized, op, rawBody, readMs)
    }

    private fun exchange(
        baseUrl: String,
        normalized: String,
        op: String,
        rawBody: String,
        readMs: Int,
    ): JSONObject {
        val timestamp = link.now().toString()
        val nonceBytes = ByteArray(16).also { random.nextBytes(it) }
        val nonce = nonceBytes.joinToString("") { "%02x".format(it) }
        val canonical = link.signedFor + "ss-relay-v1\n$op\n$normalized\n$timestamp\n$nonce\n$rawBody"
        val signature = IdentityKeyStore.signSha256(canonical.toByteArray(Charsets.UTF_8))
            ?: throw IOException("Identity key is unavailable")
        val url = URL("$baseUrl/relay/$op")
        val body = rawBody.toByteArray(Charsets.UTF_8)
        val way = link.connect(url)
        val conn = (way.connection as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = link.timeout(connectTimeoutMs)
            readTimeout = link.timeout(readMs)
            instanceFollowRedirects = false
            useCaches = false
            doOutput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-SS-Handle", normalized)
            setRequestProperty("X-SS-Timestamp", timestamp)
            setRequestProperty("X-SS-Nonce", nonce)
            setRequestProperty("X-SS-Signature", signature)
            setFixedLengthStreamingMode(body.size)
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code in 200..299) InternetRoute.answered(way.route)
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RelayHttpException(code, parseError(text))
            try {
                JSONObject(text)
            } catch (_: Exception) {
                throw IOException("Relay returned invalid JSON")
            }
        } catch (error: RelayHttpException) {
            throw error
        } catch (error: IOException) {
            throw error
        } catch (_: Exception) {
            throw IOException("Could not reach the secure-text relay")
        } finally {
            link.done(conn)
        }
    }

    private fun parseError(body: String): String {
        return try {
            JSONObject(body).optString("error", "relay_error").take(64)
        } catch (_: Exception) {
            "relay_error"
        }
    }
}
