package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.attachments.SharedFile
import au.com.whiterabbit.secretsquirrels.transport.CallServers
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** One town box and the name to remember it by. */
internal class TownDoor(val id: String, val relay: RelayApi)

/**
 * Something a town box took while the main relay could not be reached. The person it is for
 * may be somewhere else, so it is sent to the main relay as well once that is back.
 */
internal sealed class Owed {
    abstract val at: Long

    data class Post(val handle: String, val to: String, val kind: String, val ciphertextB64: String, override val at: Long) : Owed()
    data class File(val handle: String, val door: String, val id: String, val part: Int, val dropHash: String, override val at: Long) : Owed()
}

internal interface OwedStore {
    fun load(): List<Owed>
    fun save(owed: List<Owed>)

    /** Messages already dealt with, so a copy at another door is let go, even after a restart. */
    fun loadFinished(): List<String>
    fun saveFinished(prints: Collection<String>)
}

/**
 * The main relay and any town boxes, as one. The phone itself is what joins the two
 * together: it sends through every door it can reach and collects from every door it can
 * reach, so the boxes and the main relay never need to talk to each other.
 *
 * With no town joined, or none in reach, everything goes straight to the main relay.
 */
internal class AllDoors(
    private val main: RelayApi,
    private val owed: OwedStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val joined: () -> List<TownDoor>
) : RelayApi {
    /** Doors that did not answer are left alone for a moment, or every message would wait. */
    private val resting = ConcurrentHashMap<String, Long>()

    private class Source(val print: String, val doors: MutableList<Pair<String, String>>)

    private val sources = ConcurrentHashMap<String, Source>()
    private val finished by lazy { LinkedHashSet(owed.loadFinished()) }

    private fun awake(id: String) = (resting[id] ?: 0L) <= clock()

    private fun towns(): List<TownDoor> = joined().filter { awake(it.id) }

    private fun <T> knock(id: String, relay: RelayApi, restMs: Long, action: (RelayApi) -> T): T {
        if (!awake(id)) throw IOException("No answer a moment ago")
        try {
            return action(relay).also { resting.remove(id) }
        } catch (error: RelayHttpException) {
            throw error
        } catch (error: IOException) {
            resting[id] = clock() + restMs
            throw error
        }
    }

    private fun <T> atTown(door: TownDoor, action: (RelayApi) -> T): T = knock(door.id, door.relay, TOWN_REST_MS, action)

    private fun <T> atMain(action: (RelayApi) -> T): T =
        if (joined().isEmpty()) action(main) else knock(MAIN, main, MAIN_REST_MS, action)

    /** The main relay, or the first box that can do it instead. The main relay's reason wins. */
    private fun <T> mainElseTown(action: (RelayApi) -> T): T {
        val reason = try {
            return atMain(action)
        } catch (error: IOException) {
            error
        }
        for (door in towns()) {
            try {
                return atTown(door, action)
            } catch (_: IOException) {
                // Try the next one.
            }
        }
        throw reason
    }

    /** Null if no box took it. */
    private fun <T> everyTown(action: (RelayApi) -> T): Pair<TownDoor, T>? {
        var first: Pair<TownDoor, T>? = null
        for (door in towns()) {
            try {
                val result = atTown(door, action)
                if (first == null) first = door to result
            } catch (_: IOException) {
                // Out of reach, full, or the other person is not in this town.
            }
        }
        return first
    }

    override fun health(handle: String) = main.health(handle)

    override fun publish(handle: String, fingerprint: String, keyPackageB64: String) =
        mainElseTown { it.publish(handle, fingerprint, keyPackageB64) }

    override fun take(handle: String, peerHandle: String): RelayKeyPackage =
        mainElseTown { it.take(handle, peerHandle) }

    override fun send(handle: String, toHandle: String, kind: String, ciphertextB64: String): String {
        val nearby = everyTown { it.send(handle, toHandle, kind, ciphertextB64) }
        return try {
            atMain { it.send(handle, toHandle, kind, ciphertextB64) }
        } catch (error: IOException) {
            val id = nearby?.second ?: throw error
            if (shouldOwe(error)) owe(Owed.Post(handle, toHandle, kind, ciphertextB64, clock()))
            id
        }
    }

    override fun inbox(handle: String): List<RelayEnvelopeRow> {
        val boxes = joined()
        if (boxes.isEmpty()) {
            sources.clear()
            return main.inbox(handle)
        }
        var reason: IOException? = null
        val fetched = ArrayList<Pair<String, List<RelayEnvelopeRow>>>()
        try {
            fetched.add(MAIN to atMain { it.inbox(handle) })
            payWhatIsOwed()
        } catch (error: IOException) {
            reason = error
        }
        for (door in towns()) {
            try {
                fetched.add(door.id to atTown(door) { it.inbox(handle) })
            } catch (error: IOException) {
                if (reason == null) reason = error
            }
        }
        if (fetched.isEmpty()) throw reason ?: IOException("No relay in reach")

        // The same message often waits at two doors. Show it once, and remember both places.
        sources.clear()
        val rows = LinkedHashMap<String, RelayEnvelopeRow>()
        val again = ArrayList<Pair<String, String>>()
        for ((door, waiting) in fetched) {
            for (row in waiting) {
                val print = print(row.ciphertextB64)
                if (synchronized(finished) { print in finished }) {
                    again.add(door to row.id)
                    continue
                }
                val shown = rows.getOrPut(print) { row }
                sources.getOrPut(shown.id) { Source(print, ArrayList()) }.doors.add(door to row.id)
            }
        }
        for ((door, id) in again) runCatching { ackAt(door, handle, id) }
        return rows.values.toList()
    }

    override fun ack(handle: String, id: String) {
        val source = sources[id] ?: return main.ack(handle, id)
        synchronized(finished) {
            finished.add(source.print)
            while (finished.size > REMEMBERED) finished.remove(finished.first())
            owed.saveFinished(finished)
        }
        var failed: IOException? = null
        for ((door, itsId) in source.doors) {
            try {
                ackAt(door, handle, itsId)
            } catch (error: IOException) {
                // It will be recognised and let go the next time that door is in reach.
                if (door == MAIN) failed = error
            }
        }
        failed?.let { throw it }
    }

    private fun ackAt(door: String, handle: String, id: String) {
        if (door == MAIN) {
            atMain { it.ack(handle, id) }
        } else {
            joined().firstOrNull { it.id == door }?.let { box -> atTown(box) { it.ack(handle, id) } }
        }
    }

    override fun keysWaiting(): Int? = main.keysWaiting()

    override fun eachDoor(): List<Pair<String, RelayApi>> =
        (if (joined().isEmpty() || awake(MAIN)) listOf(MAIN to main) else emptyList()) + towns().map { it.id to it.relay }

    override fun registerPush(handle: String, pushToken: String) = main.registerPush(handle, pushToken)

    override fun syncBlocks(handle: String, blockedHandles: List<String>) {
        everyTown { it.syncBlocks(handle, blockedHandles) }
        atMain { it.syncBlocks(handle, blockedHandles) }
    }

    // Parcels carried by other people's phones are only collected at the main relay.
    override fun handIn(handle: String, parcels: List<ByteArray>): List<HandIn> = atMain { it.handIn(handle, parcels) }

    override fun collect(handle: String, fromFingerprints: List<String>): List<ByteArray> =
        atMain { it.collect(handle, fromFingerprints) }

    override fun collected(handle: String, fromFingerprints: List<String>, parcelIds: List<String>) =
        atMain { it.collected(handle, fromFingerprints, parcelIds) }

    // ------------------------------------------------------------------ files and calls

    override fun putPart(handle: String, id: String, part: Int, dropHash: String, bytes: ByteArray) {
        val nearby = everyTown { it.putPart(handle, id, part, dropHash, bytes) }
        try {
            atMain { it.putPart(handle, id, part, dropHash, bytes) }
        } catch (error: IOException) {
            val door = nearby?.first
            if (door == null || !shouldOwe(error)) throw error
            owe(Owed.File(handle, door.id, id, part, dropHash, clock()))
        }
    }

    override fun getPart(handle: String, id: String, part: Int): ByteArray {
        var reason: IOException? = null
        for (door in joined()) {
            try {
                return atTown(door) { it.getPart(handle, id, part) }
            } catch (error: IOException) {
                // Out of reach is not the same as gone.
                if (error !is RelayHttpException) reason = error
            }
        }
        try {
            return atMain { it.getPart(handle, id, part) }
        } catch (error: RelayHttpException) {
            throw reason ?: error
        }
    }

    override fun dropFile(handle: String, id: String, dropKey: String) {
        everyTown { it.dropFile(handle, id, dropKey) }
        atMain { it.dropFile(handle, id, dropKey) }
    }

    override fun callServers(handle: String): CallServers = try {
        atMain { it.callServers(handle) }
    } catch (error: IOException) {
        everyTown { it.callServers(handle) }?.second?.copy(fromTown = true) ?: throw error
    }

    // A town box is run by neighbours. A report about one of them goes nowhere near it.
    override fun report(handle: String, sealed: ByteArray) = atMain { it.report(handle, sealed) }

    override fun cancel() = main.cancel()

    // ------------------------------------------------------------------ catching up

    private fun owe(item: Owed) = synchronized(owed) {
        val fresh = owed.load().filter { clock() - it.at < KEEP_MS }
        owed.save((fresh + item).takeLast(MOST_OWED))
    }

    /**
     * In the order they were sent, so a message never overtakes the photo it is about. A few
     * parts of a file at a time, because messages wait while this runs.
     *
     * Somebody the main relay does not know yet is asked about once each time, and what is
     * for them is kept without holding up anybody else.
     */
    private fun payWhatIsOwed() = synchronized(owed) {
        val waiting = owed.load()
        if (waiting.isEmpty()) return@synchronized
        var done = 0
        var bytes = 0
        val kept = ArrayList<Owed>()
        val notThereYet = HashSet<String>()
        for (item in waiting) {
            if (item is Owed.Post && item.to in notThereYet) {
                kept.add(item)
                done++
                continue
            }
            if (clock() - item.at < KEEP_MS) {
                try {
                    when (item) {
                        is Owed.Post -> atMain { it.send(item.handle, item.to, item.kind, item.ciphertextB64) }
                        is Owed.File -> {
                            if (bytes >= FILE_BYTES_PER_SYNC) break
                            val door = joined().firstOrNull { it.id == item.door }
                            val part = if (door == null) null else try {
                                atTown(door) { it.getPart(item.handle, item.id, item.part) }
                            } catch (error: RelayHttpException) {
                                null // Already collected and dropped.
                            }
                            if (part != null) {
                                bytes += part.size
                                atMain { it.putPart(item.handle, item.id, item.part, item.dropHash, part) }
                            }
                        }
                    }
                } catch (error: IOException) {
                    if (item is Owed.Post && isMissing(error)) {
                        notThereYet.add(item.to)
                        kept.add(item)
                    } else if (shouldOwe(error)) {
                        break
                    }
                }
            }
            done++
        }
        if (done > kept.size) owed.save(kept + waiting.drop(done))
    }

    /** Out of reach, full or busy. Any other answer will be the same next time. */
    private fun worthAnotherTry(error: IOException): Boolean =
        error !is RelayHttpException || error.status == 429 || error.status >= 500

    /**
     * What the town box took should still reach the main relay later when the main relay is
     * reachable but does not know one of the people yet (the sender has not registered there,
     * or the recipient is not there yet). A refusal such as 403 must not be retried.
     */
    private fun shouldOwe(error: IOException): Boolean =
        worthAnotherTry(error) || (error is RelayHttpException &&
            (error.status == 401 || isMissing(error) || error.error == "not_registered"))

    private fun isMissing(error: IOException): Boolean =
        error is RelayHttpException && error.error == "recipient_unavailable"

    private companion object {
        const val MAIN = ""
        const val MAIN_REST_MS = 15_000L
        const val TOWN_REST_MS = 30_000L
        const val KEEP_MS = 7 * 24 * 60 * 60_000L
        const val MOST_OWED = 1_500
        const val REMEMBERED = 1_000
        const val FILE_BYTES_PER_SYNC = 8 * SharedFile.PART_BYTES

        fun print(ciphertextB64: String): String = MessageDigest.getInstance("SHA-256")
            .digest(ciphertextB64.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    }
}
