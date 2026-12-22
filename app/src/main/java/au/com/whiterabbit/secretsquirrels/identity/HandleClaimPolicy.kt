package au.com.whiterabbit.secretsquirrels.identity

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import java.security.SecureRandom

/** Bounded handle-collision policy for directory registration (`409 handle_taken`). */
object HandleClaimPolicy {
    const val MAX_RETRIES = 5

    /**
     * Return the next handle to try, or null when the retry cap has been reached.
     * Normal handles gain a random two-digit suffix; a maximum-length handle that
     * cannot take a suffix falls back to a fresh generated handle.
     */
    fun nextHandle(
        current: String,
        attemptsAlreadyMade: Int,
        random: SecureRandom = SecureRandom(),
    ): String? {
        if (attemptsAlreadyMade >= MAX_RETRIES) return null
        return try {
            Handles.withSuffix(current, random)
        } catch (_: IllegalArgumentException) {
            Handles.generate(random)
        }
    }
}
