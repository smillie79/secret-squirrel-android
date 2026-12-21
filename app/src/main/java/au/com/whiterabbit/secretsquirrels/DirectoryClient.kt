package au.com.whiterabbit.secretsquirrels

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** A single person returned by the Secret Squirrel directory search. */
data class DirectoryResult(
    val handle: String,
    val displayName: String,
    val fingerprint: String,
    val avatar: String,
    val match: String,
) {
    fun label(): String = displayName.ifBlank { handle }
    fun safeAvatar(): String = if (AVATAR_RE.matches(avatar)) avatar else "ss_pip"

    companion object {
        val AVATAR_RE = Regex("^ss_[a-z]{2,12}$")
    }
}

/**
 * HTTPS client for the Secret Squirrel directory (search only; no message relay).
 *
 * The directory is served at comsend.com.au, which is covered by the certificate pin set
 * in res/xml/network_security_config.xml (Android enforces it for this connection).
 * Registration is authenticated with an ECDSA P-256 signature from the Android Keystore
 * identity key; the directory never receives the private key.
 */
object DirectoryClient {
    const val BASE_URL = "https://comsend.com.au/secret-squirrel/api/v1"
    private const val USER_AGENT = "SecretSquirrel/0.2.7 (Android)"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 8000

    class DirectoryUnavailable(message: String) : Exception(message)

    data class ProfileRequest(
        val handle: String,
        val displayName: String,
        val fingerprint: String,
        val publicKey: String,
        val discoverName: Boolean,
        val discoverPhone: Boolean,
        val discoverEmail: Boolean,
        val phone: String,
        val email: String,
        val avatar: String,
    ) {
        /** Must match the server's canonical profile string byte for byte. */
        fun canonical(): String = listOf(
            "ss-profile-v1",
            handle,
            displayName,
            fingerprint,
            publicKey,
            if (discoverName) "1" else "0",
            if (discoverPhone) "1" else "0",
            if (discoverEmail) "1" else "0",
            phone,
            email,
            avatar,
        ).joinToString("\n")

        fun toJson(signatureBase64: String): JSONObject = JSONObject()
            .put("handle", handle)
            .put("display_name", displayName)
            .put("fingerprint", fingerprint)
            .put("public_key", publicKey)
            .put("discover_name", discoverName)
            .put("discover_phone", discoverPhone)
            .put("discover_email", discoverEmail)
            .put("phone", phone)
            .put("email", email)
            .put("avatar", avatar)
            .put("signature", signatureBase64)
    }

    /**
     * Build the profile sent to the directory. Only fields whose discovery switch is on
     * are included; an uploaded photo avatar is never uploaded (only the mascot key).
     */
    fun buildProfileRequest(identity: Identity, settings: SettingsState): ProfileRequest {
        val discoverName = settings.discoverName && identity.displayName.isNotBlank()
        val discoverPhone = settings.discoverPhone && identity.phone.isNotBlank()
        val discoverEmail = settings.discoverEmail && identity.email.isNotBlank()
        return ProfileRequest(
            handle = identity.handle.trim().lowercase(Locale.US),
            displayName = if (discoverName) identity.displayName.trim() else "",
            fingerprint = identity.fingerprint.trim().lowercase(Locale.US),
            publicKey = "",
            discoverName = discoverName,
            discoverPhone = discoverPhone,
            discoverEmail = discoverEmail,
            phone = if (discoverPhone) identity.phone.trim() else "",
            email = if (discoverEmail) identity.email.trim() else "",
            avatar = if (identity.avatarMediaId.isBlank()) identity.avatar else "",
        )
    }

    /** Register or update this identity in the directory. Returns true on success. */
    fun register(identity: Identity, settings: SettingsState): Boolean {
        if (identity.handle.isBlank() || identity.fingerprint.isBlank()) return false
        val publicKey = IdentityKeyStore.publicKeyBase64() ?: return false
        val base = buildProfileRequest(identity, settings)
        val request = base.copy(publicKey = publicKey)
        val signature = IdentityKeyStore.signSha256(request.canonical().toByteArray(Charsets.UTF_8)) ?: return false
        val body = request.toJson(signature).toString().toByteArray(Charsets.UTF_8)
        post("/profile", body)
        return true
    }

    /** Remove this identity from the directory (called when the identity is deleted). */
    fun unregister(identity: Identity): Boolean {
        if (identity.handle.isBlank() || identity.fingerprint.isBlank()) return false
        val publicKey = IdentityKeyStore.publicKeyBase64() ?: return false
        val handle = identity.handle.trim().lowercase(Locale.US)
        val fingerprint = identity.fingerprint.trim().lowercase(Locale.US)
        val message = listOf("ss-unregister-v1", handle, fingerprint, publicKey).joinToString("\n")
        val signature = IdentityKeyStore.signSha256(message.toByteArray(Charsets.UTF_8)) ?: return false
        val body = JSONObject()
            .put("handle", handle)
            .put("fingerprint", fingerprint)
            .put("public_key", publicKey)
            .put("signature", signature)
            .toString()
            .toByteArray(Charsets.UTF_8)
        post("/unregister", body)
        return true
    }

    /** Search the directory by exact #handle, display name, phone or email. */
    @Throws(DirectoryUnavailable::class)
    fun search(query: String): List<DirectoryResult> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return parseSearchResults(get("/search?q=$encoded"))
    }

    fun parseSearchResults(body: String): List<DirectoryResult> {
        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw DirectoryUnavailable("Bad directory response")
        }
        val array = root.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<DirectoryResult>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val handle = Handles.canonical(o.optString("handle")) ?: continue
            val fingerprint = o.optString("fingerprint").trim().lowercase(Locale.US)
            if (!FINGERPRINT_RE.matches(fingerprint)) continue
            val avatar = o.optString("avatar").trim().let {
                if (DirectoryResult.AVATAR_RE.matches(it)) it else "ss_pip"
            }
            out.add(
                DirectoryResult(
                    handle = handle,
                    displayName = o.optString("display_name").trim().take(40),
                    fingerprint = fingerprint,
                    avatar = avatar,
                    match = o.optString("match").trim().take(16),
                )
            )
        }
        return out
    }

    private fun get(path: String): String {
        val conn = open("GET", path)
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw DirectoryUnavailable("Directory HTTP $code")
            text
        } catch (e: DirectoryUnavailable) {
            throw e
        } catch (e: Exception) {
            throw DirectoryUnavailable("Could not reach the directory")
        } finally {
            conn.disconnect()
        }
    }

    private fun post(path: String, body: ByteArray) {
        val conn = open("POST", path)
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) throw DirectoryUnavailable("Directory HTTP $code")
        } catch (e: DirectoryUnavailable) {
            throw e
        } catch (e: Exception) {
            throw DirectoryUnavailable("Could not reach the directory")
        } finally {
            conn.disconnect()
        }
    }

    private fun open(method: String, path: String): HttpURLConnection =
        (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
        }

    private val FINGERPRINT_RE = Regex("^[0-9a-f]{64}$")
}
