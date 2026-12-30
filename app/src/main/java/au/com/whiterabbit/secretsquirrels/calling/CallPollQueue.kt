package au.com.whiterabbit.secretsquirrels.calling

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Only periodic polls are coalesced. Signalling sends always use the executor directly. */
internal class CallPollQueue(private val worker: Executor) {
    private val pending = AtomicBoolean(false)
    @Volatile private var activeId: String? = null

    fun follow(callId: String?) {
        activeId = callId
    }

    fun request(sync: () -> Unit) {
        val id = activeId ?: return
        if (!pending.compareAndSet(false, true)) return
        worker.execute {
            try {
                if (activeId == id) sync()
            } finally {
                pending.set(false)
            }
        }
    }
}
