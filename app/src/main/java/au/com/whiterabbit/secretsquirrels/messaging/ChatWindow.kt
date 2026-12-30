package au.com.whiterabbit.secretsquirrels.messaging

/**
 * How much of a long chat is drawn. Every message on the screen is a view of its own, so a
 * chat with thousands of them would be slow to open. The newest are drawn, and older ones
 * when asked for. Opening another chat starts again from the newest.
 */
internal class ChatWindow {
    private var chatId = ""
    private var shown = FIRST
    private var added = 0

    fun <T> of(id: String, all: List<T>): List<T> {
        if (id != chatId) {
            chatId = id
            shown = FIRST
            added = 0
        }
        return all.takeLast(shown)
    }

    fun hasEarlier(total: Int): Boolean = total > shown

    fun showEarlier(total: Int) {
        val before = minOf(shown, total)
        shown += MORE
        added = minOf(shown, total) - before
    }

    /** Where the reader was before the last "show earlier", once. Null means the newest message. */
    fun takePlace(): Int? = added.takeIf { it > 0 }.also { added = 0 }

    companion object {
        const val FIRST = 100
        const val MORE = 200
    }
}
