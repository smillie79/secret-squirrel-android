package au.com.whiterabbit.secretsquirrels.mlsdev

import java.security.MessageDigest

/** Secret-free composite key for one route/identity/credential session. */
internal data class PersistentSessionKey(
    val route: Route.Mode,
    val role: String,
    val identityScope: String,
    val tokenHash: String
)

/** Bounds and key-separation rules for experimental persistent transport. */
internal object PersistentTransportPolicy {
    const val IDLE_TIMEOUT_MS = 30_000L
    const val MAX_CONNECTION_AGE_MS = 5 * 60_000L

    @Volatile
    private var idleTimeoutOverrideMs = IDLE_TIMEOUT_MS

    /** Default remains 30 s in the lab UI; instrumentation tests may override this. */
    fun idleTimeoutMs(): Long = idleTimeoutOverrideMs

    fun setIdleTimeoutForTest(timeoutMs: Long) {
        require(timeoutMs in 1_000L..300_000L) { "Invalid idle timeout" }
        idleTimeoutOverrideMs = timeoutMs
    }

    fun resetIdleTimeoutForTest() {
        idleTimeoutOverrideMs = IDLE_TIMEOUT_MS
    }

    fun sessionKey(
        mode: Route.Mode,
        role: String,
        identityScope: String,
        token: String
    ): PersistentSessionKey {
        require(role.isNotBlank()) { "Missing role" }
        require(identityScope.isNotBlank()) { "Missing identity scope" }
        require(token.matches(Regex("[a-f0-9]{64}"))) { "Invalid token" }
        return PersistentSessionKey(mode, role, identityScope, tokenHash(token))
    }

    fun tokenHash(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }

    fun canReuse(
        nowNanos: Long,
        openedAtNanos: Long,
        lastUsedAtNanos: Long,
        idleTimeoutMs: Long = IDLE_TIMEOUT_MS
    ): Boolean {
        if (openedAtNanos <= 0L || lastUsedAtNanos < openedAtNanos || nowNanos < lastUsedAtNanos) {
            return false
        }
        val idleNanos = nowNanos - lastUsedAtNanos
        val ageNanos = nowNanos - openedAtNanos
        return idleNanos <= idleTimeoutMs * 1_000_000L &&
            ageNanos <= MAX_CONNECTION_AGE_MS * 1_000_000L
    }
}
