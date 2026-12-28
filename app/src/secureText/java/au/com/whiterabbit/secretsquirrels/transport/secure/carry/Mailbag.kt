package au.com.whiterabbit.secretsquirrels.transport.secure.carry

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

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
    /** One direction between two people for one day, receipts included. */
    private val maxPerTag: Int = 60,
    val maxPerMeeting: Int = 100
) {
    private val own = LinkedHashMap<String, CarryParcel>()
    private val carried = LinkedHashMap<String, CarryParcel>()
    private val seen = LinkedHashSet<String>()

    /** Carried parcels already handed in to the relay. Still passed on phone to phone. */
    private val handedIn = LinkedHashSet<String>()

    /** Goes up whenever there is something new to pass on. */
    @Volatile
    var version = 0L
        private set

    @Synchronized
    fun addOwn(parcel: CarryParcel) {
        if (parcel.id in own) return
        carried.remove(parcel.id)
        remember(parcel.id)
        own[parcel.id] = parcel
        version++
        while (own.size > maxOwn) own.remove(own.keys.first())
    }

    /** Well-timed parcels from one passing phone that were never stored here before. */
    @Synchronized
    fun unseen(parcels: List<CarryParcel>, today: Int): List<CarryParcel> =
        parcels.take(maxPerMeeting).filter { it.id !in seen && !it.expired(today) }.distinctBy { it.id }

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
        if (fresh.isNotEmpty()) version++
        return fresh
    }

    /** What this phone holds that the other one has never had, its own first. */
    @Synchronized
    fun parcelsFor(otherHasSeen: Set<String>, today: Int): List<CarryParcel> {
        dropExpired(today)
        return (own.values.reversed() + carried.values.reversed())
            .filter { shortId(it.id) !in otherHasSeen }
            .take(maxPerMeeting)
    }

    /** Short ids of everything held, plus the most recent parcels seen before. */
    @Synchronized
    fun seenIds(): Set<String> =
        (own.keys + carried.keys + seen.toList().takeLast(MAX_SEEN_SENT)).map { shortId(it) }.toSet()

    @Synchronized
    fun holdsOwn(ciphertext: ByteArray, today: Int): Boolean {
        dropExpired(today)
        return own.values.any { it.ciphertext.contentEquals(ciphertext) }
    }

    @Synchronized
    fun carriedParcels(): List<CarryParcel> = carried.values.toList()

    /** Parcels carried for other people that have not been handed in yet, oldest first. */
    @Synchronized
    fun toHandIn(today: Int): List<CarryParcel> {
        dropExpired(today)
        return carried.values.filter { it.id !in handedIn }
    }

    @Synchronized
    fun markHandedIn(ids: Collection<String>) {
        handedIn.addAll(ids)
        handedIn.retainAll(carried.keys)
    }

    /** Everything needed to carry on after the app has been closed. */
    @Synchronized
    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(FORMAT)
            for (group in listOf(own.values, carried.values)) {
                out.writeInt(group.size)
                for (parcel in group) {
                    out.writeShort(parcel.bytes.size)
                    out.write(parcel.bytes)
                }
            }
            out.writeInt(seen.size)
            seen.forEach { out.writeUTF(it) }
            val handed = handedIn.filter { it in carried }
            out.writeInt(handed.size)
            handed.forEach { out.writeUTF(it) }
        }
        return bytes.toByteArray()
    }

    /** Replaces the contents with a saved bag. False, and empty, when it cannot be read. */
    @Synchronized
    fun restore(saved: ByteArray): Boolean {
        clear()
        return try {
            DataInputStream(ByteArrayInputStream(saved)).use { input ->
                val format = input.readByte().toInt()
                if (format !in OLDEST_FORMAT..FORMAT) throw IOException("unknown format")
                for ((group, limit) in listOf(own to maxOwn, carried to maxCarried)) {
                    val count = input.readInt()
                    if (count !in 0..limit) throw IOException("bad count")
                    repeat(count) {
                        val raw = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
                        val parcel = CarryParcel.parse(raw) ?: throw IOException("bad parcel")
                        group[parcel.id] = parcel
                    }
                }
                val count = input.readInt()
                if (count !in 0..MAX_SEEN) throw IOException("bad count")
                repeat(count) { seen.add(input.readUTF()) }
                if (format >= FORMAT) {
                    val handed = input.readInt()
                    if (handed !in 0..maxCarried) throw IOException("bad count")
                    repeat(handed) { handedIn.add(input.readUTF()) }
                }
            }
            version++
            true
        } catch (_: IOException) {
            clear()
            false
        }
    }

    @Synchronized
    fun size(): Int = own.size + carried.size

    @Synchronized
    fun clear() {
        own.clear()
        carried.clear()
        seen.clear()
        handedIn.clear()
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
        private const val MAX_SEEN_SENT = 1000
        private const val FORMAT = 2

        /** Saved before parcels could be handed in to the relay. */
        private const val OLDEST_FORMAT = 1

        /** Eight bytes is plenty to tell parcels apart and halves what phones must swap. */
        fun shortId(id: String): String = id.take(16)

        /** Two phones swapping parcels. Each side gives what it held before they met. */
        fun meet(a: CarryBridge, b: CarryBridge, today: Int) {
            a.checkLink()
            b.checkLink()
            val forB = a.bag.parcelsFor(b.bag.seenIds(), today)
            val forA = b.bag.parcelsFor(a.bag.seenIds(), today)
            b.received(forB.mapNotNull { CarryParcel.parse(it.bytes) }, today)
            a.received(forA.mapNotNull { CarryParcel.parse(it.bytes) }, today)
        }
    }
}
