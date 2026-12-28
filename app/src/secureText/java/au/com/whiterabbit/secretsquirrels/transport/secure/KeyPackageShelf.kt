package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import androidx.core.content.edit
import java.security.MessageDigest

/**
 * Remembers how many single-use keys this phone has waiting on the relay, and when to try
 * a contact that could not be set up early. Names are stored hashed.
 */
internal class KeyPackageShelf(
    context: Context,
    handle: String,
    private val clock: () -> Long
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val me = short(handle)

    private fun number(key: String): Long = prefs.getString(key, null)?.toLongOrNull() ?: 0L

    private fun put(vararg values: Pair<String, Long>) {
        prefs.edit {
            for ((key, value) in values) putString(key, value.toString())
        }
    }

    /** A key can be taken by someone whose chat never arrives, so add one each week anyway. */
    fun missing(): Int {
        val waiting = number("stock_$me").toInt().coerceIn(0, TARGET)
        val stale = clock() - number("stock_at_$me") > REFRESH_MS
        return if (waiting == TARGET && stale) 1 else TARGET - waiting
    }

    fun added() = put(
        "stock_$me" to (number("stock_$me") + 1).coerceAtMost(TARGET.toLong()),
        "stock_at_$me" to clock()
    )

    /**
     * Each chat invitation in the relay inbox used up one key, including those from people
     * who are not contacts and stay unanswered. Every invitation is counted once.
     */
    fun usedBy(invitationIds: List<String>) {
        val counted = prefs.getString("counted_$me", null).orEmpty().split(',').toSet()
        val fresh = invitationIds.count { it !in counted }
        prefs.edit { putString("counted_$me", invitationIds.joinToString(",")) }
        if (fresh > 0) put("stock_$me" to (number("stock_$me") - fresh).coerceAtLeast(0L))
    }

    /** The relay's own count wins: somebody may have taken keys without starting a chat. */
    fun counted(waiting: Int) {
        if (waiting < number("stock_$me")) put("stock_$me" to waiting.toLong().coerceAtLeast(0L))
    }

    fun pairedEarly(peerHandle: String) = put("early_${me}_${short(peerHandle)}" to clock())

    fun chatInUse(peerHandle: String) = put("early_${me}_${short(peerHandle)}" to 0L)

    /**
     * The relay drops an invitation after seven days. If this chat was set up early, has not
     * been used and is getting old, the other person may never have received it.
     */
    fun invitationMayBeGone(peerHandle: String): Boolean {
        val at = number("early_${me}_${short(peerHandle)}")
        return at > 0L && clock() - at > INVITATION_FRESH_MS
    }

    /**
     * When two people add each other, one side goes first and the other waits, otherwise
     * both would start a chat and use two slots each.
     */
    fun mayPairEarly(peerHandle: String, startsFirst: Boolean): Boolean {
        val key = waitKey(peerHandle)
        val notBefore = number(key)
        if (notBefore == 0L && !startsFirst) {
            put(key to clock() + OTHER_SIDE_FIRST_MS)
            return false
        }
        return clock() >= notBefore
    }

    fun pairLater(peerHandle: String) = put(waitKey(peerHandle) to clock() + RETRY_MS)

    private fun waitKey(peerHandle: String) = "wait_${me}_${short(peerHandle)}"

    companion object {
        private const val PREFS = "ss_secure_text_shelf"

        /** The relay holds at most five per person; leave room for one published by hand. */
        const val TARGET = 4
        const val OTHER_SIDE_FIRST_MS = 2 * 60_000L
        private const val INVITATION_FRESH_MS = 24 * 60 * 60_000L
        private const val RETRY_MS = 15 * 60_000L
        private const val REFRESH_MS = 7 * 24 * 60 * 60_000L

        fun clear(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit(commit = true) { clear() }
        }

        private fun short(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.trim().lowercase().toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
    }
}
