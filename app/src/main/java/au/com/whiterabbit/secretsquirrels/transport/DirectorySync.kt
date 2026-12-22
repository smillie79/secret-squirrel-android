package au.com.whiterabbit.secretsquirrels.transport

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import au.com.whiterabbit.secretsquirrels.discovery.*
/** A directory sync request tied to a specific privacy state and identity epoch. */
data class DirectorySyncRequest(val generation: Long, val epoch: Long)

/**
 * Thread-safe guard for directory sync completion.
 *
 * Every profile/discovery change starts a new generation; deleting an identity advances
 * the identity epoch. A completion callback (including one re-posted to the UI thread)
 * must call [isCurrent] immediately before changing pending state, so an older successful
 * response cannot clear the pending flag of a newer privacy change or a deleted identity.
 */
class DirectorySyncCoordinator {
    private val lock = Any()
    private var generation = 0L
    private var epoch = 0L

    fun begin(): DirectorySyncRequest = synchronized(lock) {
        generation++
        DirectorySyncRequest(generation, epoch)
    }

    fun invalidateIdentity() {
        synchronized(lock) {
            epoch++
            generation++
        }
    }

    fun isIdentityCurrent(request: DirectorySyncRequest): Boolean = synchronized(lock) {
        request.epoch == epoch
    }

    fun isCurrent(request: DirectorySyncRequest): Boolean = synchronized(lock) {
        request.epoch == epoch && request.generation == generation
    }

    fun shouldClearPending(request: DirectorySyncRequest, pending: Boolean): Boolean =
        synchronized(lock) {
            pending && request.epoch == epoch && request.generation == generation
        }
}
