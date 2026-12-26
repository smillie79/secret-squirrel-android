package au.com.whiterabbit.secretsquirrels.transport.secure.carry

/**
 * The parcels one phone is carrying: its own, and other people's.
 *
 * A phone's own parcels are never pushed out by someone else's. When the bag is full the
 * oldest carried parcel goes first. One pair of people, or one passing phone, can only take
 * up part of the bag, so a flood from one place cannot empty it of everyone else's.
 */
class Mailbag(
    private val maxCarried: Int = 500,
    private val maxOwn: Int = 100,
    private val maxPerTag: Int = 20,
    val maxPerMeeting: Int = 100
) {
    private val own = LinkedHashMap<String, CarryParcel>()
    private val carried = LinkedHashMap<String, CarryParcel>()
    private val seen = LinkedHashSet<String>()

    @Synchronized
    fun addOwn(parcel: CarryParcel) {
        if (parcel.id in own) return
        carried.remove(parcel.id)
        remember(parcel.id)
        own[parcel.id] = parcel
        while (own.size > maxOwn) own.remove(own.keys.first())
    }

    /** Takes parcels from one passing phone. Returns those never seen here before. */
    @Synchronized
    fun accept(parcels: List<CarryParcel>, today: Int): List<CarryParcel> {
        dropExpired(today)
        val fresh = ArrayList<CarryParcel>()
        for (parcel in parcels.take(maxPerMeeting)) {
            if (parcel.id in seen || parcel.expired(today)) continue
            if (carried.values.count { it.tag.contentEquals(parcel.tag) } >= maxPerTag) continue
            if (carried.size >= maxCarried) {
                val oldest = carried.values.minByOrNull { it.day } ?: continue
                if (oldest.day > parcel.day) continue
                carried.remove(oldest.id)
            }
            remember(parcel.id)
            carried[parcel.id] = parcel
            fresh.add(parcel)
        }
        return fresh
    }

    /** What this phone holds that the other one has never had, its own first. */
    @Synchronized
    fun parcelsFor(otherHasSeen: Set<String>, today: Int): List<CarryParcel> {
        dropExpired(today)
        return (own.values.reversed() + carried.values.reversed())
            .filter { it.id !in otherHasSeen }
            .take(maxPerMeeting)
    }

    @Synchronized
    fun seenIds(): Set<String> = seen.toSet()

    @Synchronized
    fun size(): Int = own.size + carried.size

    @Synchronized
    fun clear() {
        own.clear()
        carried.clear()
        seen.clear()
    }

    private fun dropExpired(today: Int) {
        own.values.removeAll { it.expired(today) }
        carried.values.removeAll { it.expired(today) }
    }

    private fun remember(id: String) {
        seen.add(id)
        while (seen.size > MAX_SEEN) seen.remove(seen.first())
    }

    companion object {
        private const val MAX_SEEN = 4000

        /** Two phones swapping parcels. Each side gives what it held before they met. */
        fun meet(a: CarryBridge, b: CarryBridge, today: Int) {
            val forB = a.bag.parcelsFor(b.bag.seenIds(), today)
            val forA = b.bag.parcelsFor(a.bag.seenIds(), today)
            b.received(forB.mapNotNull { CarryParcel.parse(it.bytes) }, today)
            a.received(forA.mapNotNull { CarryParcel.parse(it.bytes) }, today)
        }
    }
}
