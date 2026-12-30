package au.com.whiterabbit.secretsquirrels.calling

import java.util.UUID

/**
 * Main-thread only. Use a local opaque identifier for Android actions. A delayed
 * notification tap must never answer a replacement call. Decline also expires
 * on answer, so an old Decline cannot hang up the newly connected conversation.
 */
internal class CallActions {
    private var owner: Triple<String, String, Boolean>? = null
    private var ringing = false
    var token: String? = null
        private set

    fun follow(info: CallInfo?) {
        val next = info?.let { Triple(it.id, it.peer, it.outgoing) }
        val incoming = info?.phase == CallPhase.RINGING
        if (next != owner || incoming != ringing) {
            token = if (next == null) null else UUID.randomUUID().toString()
            owner = next
            ringing = incoming
        }
    }

    fun accepts(value: String?): Boolean = value != null && value == token
}
