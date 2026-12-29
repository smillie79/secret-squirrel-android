package au.com.whiterabbit.secretsquirrels.calling

/**
 * For a call on a town box with "Hide my address in calls" on and no call relay to use. Only
 * addresses that mean nothing outside the building are kept, ours and theirs. Ours so the
 * other phone never learns this phone's internet address, and theirs so this phone never
 * sends anything that would show it.
 */
object LocalPaths {
    fun only(sdp: String): String = sdp.split("\r\n", "\n").filter { it.isNotEmpty() }.mapNotNull { line ->
        when {
            line.startsWith("a=candidate:") -> line.takeIf(::isLocal)
            // These two repeat one of the addresses. Nothing uses them.
            line.startsWith("c=IN ") -> "c=IN IP4 0.0.0.0"
            line.startsWith("a=rtcp:") -> "a=rtcp:9 IN IP4 0.0.0.0"
            else -> line
        }
    }.joinToString("") { it + "\r\n" }

    /** a=candidate:<id> <part> <protocol> <priority> <address> <port> typ <kind> ... */
    private fun isLocal(line: String): Boolean {
        val words = line.split(' ')
        return words.size >= 8 && words[6] == "typ" && words[7] == "host" && "raddr" !in words && isPrivate(words[4])
    }

    internal fun isPrivate(address: String): Boolean {
        val parts = address.split('.')
        if (parts.size != 4 || parts.any { part -> part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' } }) return false
        val (a, b) = parts.map { it.toInt() }.also { all -> if (all.any { it > 255 }) return false }
        return a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31
    }
}
