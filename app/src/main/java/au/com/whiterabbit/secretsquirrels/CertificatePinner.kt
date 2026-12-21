package au.com.whiterabbit.secretsquirrels

import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale

/**
 * Certificate and public-key pinning policy for Secret Squirrel relay and directory
 * connections.
 *
 * This build has no INTERNET permission and makes no network requests. These pins are
 * the single source of truth for the future relay/directory client and mirror
 * `res/xml/network_security_config.xml` and `SECURITY.md`.
 *
 * Pins are SHA-256 hashes of the SubjectPublicKeyInfo (SPKI) of the Let's Encrypt roots
 * used by white-rabbit.com.au and comsend.com.au:
 *
 *  - ISRG Root X2 (ECDSA hierarchy, primary; valid to 2040-09-17)
 *  - ISRG Root X1 (RSA/cross-signed hierarchy, backup; valid to 2035-06-04)
 *
 * Rotation plan: review before [RELAY_PIN_SET_EXPIRY_MILLIS] (2027-12-31T00:00:00Z).
 * When the relay is deployed, add the relay leaf or intermediate SPKI as an additional
 * primary pin alongside the roots, and replace pins before any CA change. Never ship a
 * pin set with only one pin.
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

        /** The pin set has passed its rotation deadline; pins are no longer enforced. */
        PIN_SET_EXPIRED,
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
}
