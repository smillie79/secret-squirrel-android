package au.com.whiterabbit.secretsquirrels.calling

/**
 * When to stop looking for more ways to reach this phone and send the ones found.
 *
 * A way through the call relay works from anywhere, and it is the last kind to turn up. Once
 * there is one, waiting on slower servers only holds up the call. Ways found after that are
 * still tried by this phone, they are just not written in the message.
 */
internal class PathWait(private val relayExpected: Boolean) {
    private var settling = false

    fun begin() {
        settling = false
    }

    /** How much longer to wait after finding [candidate], or null to leave things as they are. */
    fun found(candidate: String, mending: Boolean): Long? {
        if (!relayExpected || settling || !RELAY.containsMatchIn(candidate)) return null
        settling = true
        return if (mending) MENDING_MS else SETTLE_MS
    }

    companion object {
        const val SETTLE_MS = 300L

        /** The network has just changed, and the new one may be slower to answer than the old. */
        const val MENDING_MS = 1_200L
        private val RELAY = Regex("\\styp relay(\\s|$)")
    }
}
