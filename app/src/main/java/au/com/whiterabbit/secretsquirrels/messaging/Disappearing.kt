package au.com.whiterabbit.secretsquirrels.messaging

import au.com.whiterabbit.secretsquirrels.VaultData

/** Removes disappearing messages that have expired, across every chat. */
object Disappearing {
    class Purge(
        val removed: Int,
        val mediaIds: List<String>,
        val chatIds: Set<String>,
        val secureRefs: List<String> = emptyList()
    )

    fun purgeExpired(data: VaultData, now: Long): Purge {
        var removed = 0
        val media = mutableListOf<String>()
        val chats = mutableSetOf<String>()
        val secureRefs = mutableListOf<String>()
        for (chat in data.chats) {
            if (chat.disappearingSeconds <= 0) continue
            val cutoff = now - chat.disappearingSeconds * 1000L
            val it = chat.messages.iterator()
            while (it.hasNext()) {
                val m = it.next()
                if (m.kind != MsgKind.SYSTEM && m.timestamp < cutoff) {
                    if (m.mediaId.isNotBlank()) media.add(m.mediaId)
                    if (m.secureRef.isNotBlank()) secureRefs.add(m.secureRef)
                    it.remove()
                    removed++
                    chats.add(chat.id)
                }
            }
        }
        return Purge(removed, media, chats, secureRefs)
    }
}
