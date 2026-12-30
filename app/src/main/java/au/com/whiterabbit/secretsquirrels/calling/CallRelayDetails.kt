package au.com.whiterabbit.secretsquirrels.calling

import au.com.whiterabbit.secretsquirrels.transport.CallServers

/**
 * How to reach the call relay, kept for a few minutes so answering or calling back does not
 * have to ask again. In memory only. The relay gives them out for four hours, so a call that
 * starts on kept ones still has hours left.
 */
internal class CallRelayDetails(
    private val clock: () -> Long,
    private val ask: (handle: String) -> CallServers?
) {
    private var kept: CallServers? = null
    private var keptFor = ""
    private var keptAt = 0L

    /** Null when the servers could not be asked. Two callers at once ask only once. */
    @Synchronized
    fun get(handle: String): CallServers? {
        kept?.takeIf { keptFor == handle && clock() - keptAt < KEEP_MS }?.let { return it }
        val answer = ask(handle)
        kept = answer?.takeIf { it.urls.isNotEmpty() }
        keptFor = handle
        keptAt = clock()
        return answer
    }

    companion object {
        const val KEEP_MS = 10 * 60_000L
    }
}
