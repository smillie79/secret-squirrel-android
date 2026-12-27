package au.com.whiterabbit.secretsquirrels.transport.secure.carry

/**
 * Decides when to connect to a phone that is nearby.
 *
 * Both phones notice each other, so the one with the higher number connects and the other
 * waits. If nothing has happened after a while the other one tries too, because radios do
 * not always hear each other equally well.
 */
class MeetingPlanner {
    private class Other(
        var wantedSince: Long = 0L,
        var notBefore: Long = 0L,
        var metAt: Long = -1L,
        var bagVersion: Long = -1L,
        var lastSeen: Long = 0L
    )

    private val others = HashMap<Int, Other>()

    @Synchronized
    fun shouldConnect(own: Int, other: Int, bagVersion: Long, now: Long): Boolean {
        if (own == other) return false
        val seen = others.getOrPut(other) { Other() }
        seen.lastSeen = now
        if (others.size > MAX_OTHERS) {
            others.minByOrNull { it.value.lastSeen }?.let { others.remove(it.key) }
        }
        if (now < seen.notBefore) return false
        val nothingNew = seen.metAt >= 0 && seen.bagVersion == bagVersion
        if (nothingNew && now - seen.metAt < CHECK_AGAIN_MS) return false
        if (seen.wantedSince == 0L) seen.wantedSince = now
        return own.toUInt() > other.toUInt() || now - seen.wantedSince >= OTHER_SIDE_MS
    }

    @Synchronized
    fun met(other: Int, bagVersion: Long, now: Long) {
        others[other] = Other(
            notBefore = now + SETTLE_MS, metAt = now, bagVersion = bagVersion, lastSeen = now
        )
    }

    @Synchronized
    fun failed(other: Int, now: Long) {
        others.getOrPut(other) { Other(lastSeen = now) }.notBefore = now + RETRY_MS
    }

    private companion object {
        const val MAX_OTHERS = 300
        const val OTHER_SIDE_MS = 10_000L
        const val SETTLE_MS = 5_000L
        const val RETRY_MS = 5_000L
        const val CHECK_AGAIN_MS = 5 * 60_000L
    }
}
