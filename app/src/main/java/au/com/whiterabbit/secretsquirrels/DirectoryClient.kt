package au.com.whiterabbit.secretsquirrels

import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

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
 * The directory is served at comsend.com.au, which is covered by the certificate pin set
 * in res/xml/network_security_config.xml and enforced fail-closed by CertificatePinner
 * (including after the pin-set expiry).
 *
 * Registration and public cards are signed with the ECDSA P-256 Android Keystore
 * identity key; the directory never receives the private key.
 */
object DirectoryClient {
    const val BASE_URL = "https://comsend.com.au/secret-squirrel/api/v1"
    private const val USER_AGENT = "SecretSquirrel/0.2.8 (Android)"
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

    /** Register or update this identity in the directory. Returns true on success. */
    fun register(identity: Identity, settings: SettingsState): Boolean {
        if (identity.handle.isBlank() || identity.fingerprint.isBlank()) return false
        val publicKey = IdentityKeyStore.publicKeyBase64() ?: return false
        val base = buildProfileRequest(identity, settings)
        val request = base.copy(publicKey = publicKey)
        val signature = IdentityKeyStore.signSha256(request.canonical().toByteArray(Charsets.UTF_8)) ?: return false
        val publicSignature = IdentityKeyStore.signSha256(
            request.publicCardCanonical().toByteArray(Charsets.UTF_8)
        ) ?: return false
        val body = request.toJson(signature, publicSignature).toString().toByteArray(Charsets.UTF_8)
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

    private fun open(method: String, path: String): HttpsURLConnection {
        val url = URL(BASE_URL + path)
        return (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            // Fail closed on pin mismatch/expiry (the platform config alone ignores an
            // expired pin-set and falls back to ordinary CA validation).
            sslSocketFactory = CertificatePinner.pinnedSocketFactory(url.host)
        }
    }

    private val FINGERPRINT_RE = Regex("^[0-9a-f]{64}$")
}
