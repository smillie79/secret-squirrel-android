package au.com.whiterabbit.secretsquirrels.transport.secure

/**
 * Post from people who are not contacts waits on the relay, so it is still there if you add
 * them. Only a little of it may wait, or a stranger could fill the mailbox and hold up
 * messages from people you know.
 */
internal object StrangerPost {
    const val PER_PERSON = 3
    const val ALTOGETHER = 30

    /** Which waiting items to let go. The oldest are kept, as they hold the chat invitation. */
    fun toLetGo(rows: List<RelayEnvelopeRow>, isKnown: (String) -> Boolean): List<String> {
        val perPerson = HashMap<String, Int>()
        var kept = 0
        return rows.filter { row ->
            val sender = row.sender.lowercase()
            if (isKnown(sender)) return@filter false
            val fromThem = perPerson.merge(sender, 1, Int::plus) ?: 1
            val keep = fromThem <= PER_PERSON && kept < ALTOGETHER
            if (keep) kept++
            !keep
        }.map { it.id }
    }
}
