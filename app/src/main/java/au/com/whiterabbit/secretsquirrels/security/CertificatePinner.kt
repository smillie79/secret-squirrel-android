package au.com.whiterabbit.secretsquirrels.security

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import android.annotation.SuppressLint
import android.net.http.X509TrustManagerExtensions
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Certificate and public-key pinning policy for Secret Squirrel relay and directory
 * connections.
 *
 * The directory connection is covered by `res/xml/network_security_config.xml` and
 * additionally enforced by [pinnedSocketFactory], which validates the full chain and
 * fails closed on a pin mismatch or an expired pin-set. Android's platform pin-set
 * alone stops enforcing after its expiration date; the app refuses those connections
 * instead until the pin set is rotated.
 *
 * Pins are SHA-256 hashes of the SubjectPublicKeyInfo (SPKI) of the Let's Encrypt roots
 * used by white-rabbit.com.au and comsend.com.au (including secret.comsend.com.au):
 *
 *  - ISRG Root X2 (ECDSA hierarchy, primary; valid to 2040-09-17)
 *  - ISRG Root X1 (RSA/cross-signed hierarchy, backup; valid to 2035-06-04)
 *
 * This is CA-set root pinning until a service-specific relay endpoint exists. It limits
 * trust to the Let's Encrypt hierarchies but is broader than a leaf/intermediate pin.
 * Rotation plan: review before [RELAY_PIN_SET_EXPIRY_MILLIS] (2027-12-31T00:00:00Z).
 * When the relay is deployed on a dedicated domain, add its leaf or intermediate SPKI as
 * an additional primary pin alongside at least one backup pin. Never ship a single-pin
 * set.
 */
object CertificatePinner {
    const val ALGORITHM_SHA256 = "SHA-256"

    /** 2027-12-31T00:00:00Z, matching the network-security-config pin-set expiration. */
    const val RELAY_PIN_SET_EXPIRY_MILLIS = 1830211200000L

    /** SPKI SHA-256 of ISRG Root X1 (backup). */
    const val ISRG_ROOT_X1_SPKI_SHA256 = "C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M="

    /** SPKI SHA-256 of ISRG Root X2 (primary). */
    const val ISRG_ROOT_X2_SPKI_SHA256 = "diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI="

    data class Pin(val algorithm: String, val digestBase64: String, val label: String)

    data class PinSet(
        val domains: List<String>,
        val includeSubdomains: Boolean,
        val expiresAtMillis: Long,
        val pins: List<Pin>,
    ) {
        fun isExpired(nowMillis: Long): Boolean = nowMillis >= expiresAtMillis
    }

    enum class Result {
        /** A certificate in the chain matched an active pin. */
        MATCH,

        /** No certificate in the chain matched an active pin; reject the connection. */
        NO_MATCH,

        /** The host is not covered by the pin set; normal platform validation applies. */
        NOT_APPLICABLE,

        /** The pin set has passed its rotation deadline; reject until it is rotated. */
        PIN_SET_EXPIRED;

        fun isAllowed(): Boolean = this == MATCH || this == NOT_APPLICABLE
    }

    val RELAY_PIN_SET = PinSet(
        domains = listOf("white-rabbit.com.au", "comsend.com.au"),
        includeSubdomains = true,
        expiresAtMillis = RELAY_PIN_SET_EXPIRY_MILLIS,
        pins = listOf(
            Pin(ALGORITHM_SHA256, ISRG_ROOT_X2_SPKI_SHA256, "ISRG Root X2 (primary)"),
            Pin(ALGORITHM_SHA256, ISRG_ROOT_X1_SPKI_SHA256, "ISRG Root X1 (backup)"),
        ),
    )

    /** Base64 SHA-256 of the DER SubjectPublicKeyInfo for [publicKey]. */
    fun spkiSha256(publicKey: PublicKey): String =
        Base64.getEncoder().encodeToString(
            MessageDigest.getInstance(ALGORITHM_SHA256).digest(publicKey.encoded)
        )

    /** Base64 SHA-256 of the certificate's SubjectPublicKeyInfo. */
    fun spkiSha256(certificate: X509Certificate): String = spkiSha256(certificate.publicKey)

    /** Whether [host] is one of the pinned domains (or a subdomain when enabled). */
    fun hostMatches(host: String, pinSet: PinSet = RELAY_PIN_SET): Boolean {
        val normalised = host.trim().trimEnd('.').lowercase(Locale.US)
        if (normalised.isEmpty()) return false
        return pinSet.domains.any { domain ->
            val d = domain.lowercase(Locale.US)
            normalised == d || (pinSet.includeSubdomains && normalised.endsWith(".$d"))
        }
    }

    /** Evaluate a chain given as SPKI SHA-256 values (used by both TLS code and tests). */
    fun checkSpkiPins(
        host: String,
        chainSpkiSha256: List<String>,
        nowMillis: Long,
        pinSet: PinSet = RELAY_PIN_SET,
    ): Result {
        if (!hostMatches(host, pinSet)) return Result.NOT_APPLICABLE
        if (pinSet.isExpired(nowMillis)) return Result.PIN_SET_EXPIRED
        val active = pinSet.pins
            .filter { it.algorithm == ALGORITHM_SHA256 }
            .map { it.digestBase64 }
            .toSet()
        return if (chainSpkiSha256.any { it in active }) Result.MATCH else Result.NO_MATCH
    }

    /** Evaluate a certificate chain against the active relay pin set. */
    fun checkChain(
        host: String,
        chain: List<X509Certificate>,
        nowMillis: Long,
        pinSet: PinSet = RELAY_PIN_SET,
    ): Result = checkSpkiPins(host, chain.map { spkiSha256(it) }, nowMillis, pinSet)

    /**
     * Fail-closed socket factory for [host]. The platform trust manager validates the
     * chain and hostname; the returned validated chain (including the trust anchor) is
     * then checked against the pin set and its expiry.
     *
     * The custom trust manager delegates all validation to Android's default
     * X509TrustManager via X509TrustManagerExtensions and only adds the pin/expiry check;
     * the lint warning about custom trust managers is intentionally suppressed.
     */
    @SuppressLint("CustomX509TrustManager")
    fun pinnedSocketFactory(
        host: String,
        nowMillis: () -> Long = { System.currentTimeMillis() },
        pinSet: PinSet = RELAY_PIN_SET,
    ): SSLSocketFactory {
        val defaultFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        defaultFactory.init(null as KeyStore?)
        val defaultTm = defaultFactory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw IllegalStateException("No default X509TrustManager")
        val extensions = X509TrustManagerExtensions(defaultTm)
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val certs = chain?.filterNotNull()?.toTypedArray() ?: emptyArray()
                if (certs.isEmpty()) throw CertificateException("Empty certificate chain")
                val validated = extensions.checkServerTrusted(certs, authType ?: "", host)
                val result = checkChain(host, validated, nowMillis(), pinSet)
                if (!result.isAllowed()) {
                    throw CertificateException("Certificate pin check failed: $result")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = defaultTm.acceptedIssuers
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager), null)
        return context.socketFactory
    }
}
