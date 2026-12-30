package au.com.whiterabbit.secretsquirrels.transport

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import au.com.whiterabbit.secretsquirrels.identity.IdentityKeyStore
import au.com.whiterabbit.secretsquirrels.security.CertificatePinner
import org.json.JSONObject
import au.com.whiterabbit.secretsquirrels.town.Towns
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/** Outcome of a directory profile registration attempt. */
enum class DirectoryRegisterResult {
    REGISTERED,
    HANDLE_TAKEN,
    FAILED,
}

/** Outcome of a directory profile removal attempt. */
enum class DirectoryUnregisterResult {
    REMOVED,
    ALREADY_ABSENT,
    UNCONFIRMED,
    UNAVAILABLE,
}

/** A single person returned by the Secret Squirrel directory search. */
data class DirectoryResult(
    val handle: String,
    val displayName: String,
    val fingerprint: String,
    val avatar: String,
    val match: String,
    val publicKey: String = "",
    val publicSignature: String = "",
    /**
     * True when the directory returned a valid self-signed public card from the
     * identity key. Legacy 0.2.7 entries have no card and are shown as unverified.
     */
    val cardVerified: Boolean = false,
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
 * The directory is served by the three-node edge at secret.comsend.com.au (Bunny DNS
 * health-checked weighted records). The host is covered by the certificate pin set in
 * res/xml/network_security_config.xml and enforced fail-closed by CertificatePinner
 * (including after the pin-set expiry).
 *
 * Registration and public cards are signed with the ECDSA P-256 Android Keystore
 * identity key; the directory never receives the private key.
 */
object DirectoryClient {
    const val BASE_URL = "https://secret.comsend.com.au/secret-squirrel/api/v1"
    private val BASE_URLS = listOf(BASE_URL)
    private const val USER_AGENT = "SecretSquirrel/0.6.7 (Android)"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 8000
    private const val UNREGISTER_CONNECT_TIMEOUT_MS = 2500
    private const val UNREGISTER_READ_TIMEOUT_MS = 2500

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

        /** Signed public card returned with search results; no phone/email included. */
        fun publicCardCanonical(): String = publicCardCanonical(
            handle,
            displayName,
            fingerprint,
            publicKey,
            avatar,
        )

        fun toJson(signatureBase64: String, publicSignatureBase64: String = ""): JSONObject {
            val json = JSONObject()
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
            if (publicSignatureBase64.isNotBlank()) {
                json.put("public_signature", publicSignatureBase64)
            }
            return json
        }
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

    /** Register or update this identity in the directory. */
    fun register(identity: Identity, settings: SettingsState): DirectoryRegisterResult {
        if (identity.handle.isBlank() || identity.fingerprint.isBlank()) return DirectoryRegisterResult.FAILED
        val publicKey = IdentityKeyStore.publicKeyBase64() ?: return DirectoryRegisterResult.FAILED
        val base = buildProfileRequest(identity, settings)
        val profileRequest = base.copy(publicKey = publicKey)
        val signature = IdentityKeyStore.signSha256(profileRequest.canonical().toByteArray(Charsets.UTF_8))
            ?: return DirectoryRegisterResult.FAILED
        val publicSignature = IdentityKeyStore.signSha256(
            profileRequest.publicCardCanonical().toByteArray(Charsets.UTF_8)
        ) ?: return DirectoryRegisterResult.FAILED
        val body = profileRequest.toJson(signature, publicSignature).toString().toByteArray(Charsets.UTF_8)
        val response = try {
            request("POST", "/profile", body)
        } catch (_: Exception) {
            return DirectoryRegisterResult.FAILED
        }
        return parseRegisterResponse(response.code, response.body)
    }

    fun parseRegisterResponse(code: Int, body: String): DirectoryRegisterResult {
        if (code in 200..299) return DirectoryRegisterResult.REGISTERED
        if (code == 409) {
            val error = try {
                JSONObject(body).optString("error")
            } catch (_: Exception) {
                ""
            }
            if (error == "handle_taken") return DirectoryRegisterResult.HANDLE_TAKEN
        }
        return DirectoryRegisterResult.FAILED
    }

    fun unregisterCanonical(handle: String, fingerprint: String, publicKey: String): String {
        val cleanHandle = handle.trim().lowercase(Locale.US)
        return if (cleanHandle.isNotBlank()) {
            listOf("ss-unregister-v1", cleanHandle, fingerprint, publicKey).joinToString("\n")
        } else {
            listOf("ss-unregister-v2", fingerprint, publicKey).joinToString("\n")
        }
    }

    /**
     * Remove this identity from the directory. When the vault is locked the handle is
     * unavailable; the key-only v2 form authenticates removal using the Keystore
     * fingerprint and public key. The caller must destroy the local identity only after
     * this attempt completes or times out.
     */
    fun unregister(
        handle: String,
        fingerprint: String = "",
        connectTimeoutMs: Int = UNREGISTER_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = UNREGISTER_READ_TIMEOUT_MS,
    ): DirectoryUnregisterResult {
        val publicKey = IdentityKeyStore.publicKeyBase64() ?: return DirectoryUnregisterResult.UNCONFIRMED
        val cleanFingerprint = fingerprint.trim().lowercase(Locale.US)
            .ifBlank { IdentityKeyStore.publicFingerprint()?.trim()?.lowercase(Locale.US).orEmpty() }
        if (cleanFingerprint.isBlank()) return DirectoryUnregisterResult.UNCONFIRMED
        val cleanHandle = handle.trim().lowercase(Locale.US)
        val message = unregisterCanonical(cleanHandle, cleanFingerprint, publicKey)
        val signature = IdentityKeyStore.signSha256(message.toByteArray(Charsets.UTF_8))
            ?: return DirectoryUnregisterResult.UNCONFIRMED
        val json = JSONObject()
            .put("fingerprint", cleanFingerprint)
            .put("public_key", publicKey)
            .put("signature", signature)
        if (cleanHandle.isNotBlank()) json.put("handle", cleanHandle)
        Towns.unregister(json.toString().toByteArray(Charsets.UTF_8))
        val response = try {
            request(
                "POST",
                "/unregister",
                json.toString().toByteArray(Charsets.UTF_8),
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
            )
        } catch (_: Exception) {
            return DirectoryUnregisterResult.UNAVAILABLE
        }
        return parseUnregisterResponse(response.code, response.body)
    }

    fun parseUnregisterResponse(code: Int, body: String): DirectoryUnregisterResult {
        if (code in 200..299) {
            return try {
                val json = JSONObject(body)
                val deleted = json.opt("deleted")
                if (deleted !is Number) return DirectoryUnregisterResult.UNCONFIRMED
                when {
                    deleted.toInt() > 0 -> DirectoryUnregisterResult.REMOVED
                    deleted.toInt() == 0 -> DirectoryUnregisterResult.ALREADY_ABSENT
                    else -> DirectoryUnregisterResult.UNCONFIRMED
                }
            } catch (_: Exception) {
                DirectoryUnregisterResult.UNCONFIRMED
            }
        }
        return if (code >= 500 || code == 429) {
            DirectoryUnregisterResult.UNAVAILABLE
        } else {
            DirectoryUnregisterResult.UNCONFIRMED
        }
    }

    /** Search the directory by exact #handle, display name, phone or email. */
    @Throws(DirectoryUnavailable::class)
    fun search(query: String): List<DirectoryResult> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        // Town boxes only know # names. A name, phone number or email address is never sent to one.
        val askTowns = query.trim().startsWith("#")
        val found = try {
            parseSearchResults(get("/search?q=$encoded"))
        } catch (error: Exception) {
            val nearby = (if (askTowns) Towns.search(encoded) else null) ?: throw error
            return parseSearchResults(nearby)
        }
        if (found.isNotEmpty() || !askTowns) return found
        return Towns.search(encoded)?.let(::parseSearchResults) ?: found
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
            // Verify the exact raw avatar value covered by the signed card. A blank
            // value represents an uploaded photo (never uploaded) and must not be
            // replaced with ss_pip before signature verification; safeAvatar() handles
            // display fallback separately.
            val avatar = o.optString("avatar").trim()
            val displayName = o.optString("display_name").trim().take(40)
            val publicKey = o.optString("public_key").trim()
            val publicSignature = o.optString("public_signature").trim()
            val hasSignature = publicSignature.isNotBlank()
            val verified = if (hasSignature) {
                verifyPublicCard(handle, displayName, fingerprint, publicKey, avatar, publicSignature)
            } else {
                // 0.2.7 and earlier did not publish a signed public card.
                false
            }
            if (hasSignature && !verified) continue
            out.add(
                DirectoryResult(
                    handle = handle,
                    displayName = displayName,
                    fingerprint = fingerprint,
                    avatar = avatar,
                    match = o.optString("match").trim().take(16),
                    publicKey = publicKey,
                    publicSignature = publicSignature,
                    cardVerified = verified,
                )
            )
        }
        return out
    }

    /** Canonical public card string, mirrored by the directory server. */
    fun publicCardCanonical(
        handle: String,
        displayName: String,
        fingerprint: String,
        publicKey: String,
        avatar: String,
    ): String = listOf(
        "ss-card-v1",
        handle,
        displayName,
        fingerprint,
        publicKey,
        avatar,
    ).joinToString("\n")

    /**
     * Verify the target identity's self-signed public card. The fingerprint must match
     * the submitted public key and the ECDSA signature must cover the exact public fields.
     */
    fun verifyPublicCard(
        handle: String,
        displayName: String,
        fingerprint: String,
        publicKey: String,
        avatar: String,
        publicSignature: String,
    ): Boolean {
        if (publicKey.isBlank() || publicSignature.isBlank()) return false
        return try {
            val der = Base64.getDecoder().decode(publicKey)
            val actualFingerprint = MessageDigest.getInstance("SHA-256")
                .digest(der)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (!actualFingerprint.equals(fingerprint.lowercase(Locale.US), ignoreCase = false)) {
                return false
            }
            val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(pub)
            verifier.update(
                publicCardCanonical(handle, displayName, fingerprint, publicKey, avatar)
                    .toByteArray(Charsets.UTF_8)
            )
            verifier.verify(Base64.getDecoder().decode(publicSignature))
        } catch (_: Exception) {
            false
        }
    }

    private data class HttpResult(val code: Int, val body: String)

    private fun get(path: String): String {
        val response = request("GET", path)
        if (response.code !in 200..299) throw DirectoryUnavailable("Directory HTTP ${response.code}")
        return response.body
    }

    private fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): HttpResult {
        var lastFailure: Exception? = null
        for (baseUrl in BASE_URLS) {
            try {
                val response = requestOnce(
                    baseUrl, method, path, body, connectTimeoutMs, readTimeoutMs
                )
                if (response.code >= 500 || response.code == 429) {
                    lastFailure = DirectoryUnavailable("Directory HTTP ${response.code}")
                    continue
                }
                return response
            } catch (error: Exception) {
                lastFailure = error
            }
        }
        throw lastFailure ?: DirectoryUnavailable("Could not reach the directory")
    }

    private fun requestOnce(
        baseUrl: String,
        method: String,
        path: String,
        body: ByteArray?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpResult {
        val url = URL(baseUrl + path)
        val conn = (InternetRoute.open(url) as HttpsURLConnection).apply {
            requestMethod = method
            connectTimeout = InternetRoute.timeout(connectTimeoutMs)
            readTimeout = InternetRoute.timeout(readTimeoutMs)
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            // Fail closed on pin mismatch/expiry (the platform config alone ignores an
            // expired pin-set and falls back to ordinary CA validation).
            sslSocketFactory = CertificatePinner.pinnedSocketFactory(url.host)
        }
        return try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            HttpResult(code, text)
        } catch (e: Exception) {
            throw DirectoryUnavailable("Could not reach the directory")
        } finally {
            conn.disconnect()
        }
    }

    private val FINGERPRINT_RE = Regex("^[0-9a-f]{64}$")
}
