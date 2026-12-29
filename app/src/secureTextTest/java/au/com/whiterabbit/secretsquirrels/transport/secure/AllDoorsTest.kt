package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.transport.CallServers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** The main relay and a town box, both make-believe. */
class AllDoorsTest {
    private class Door(private val name: String) : RelayApi {
        var up = true
        var refuse: Int? = null
        var refuseWhy = "refused"
        var knocks = 0
        val strangers = HashSet<String>()
        val post = ArrayList<RelayEnvelopeRow>()
        val parts = HashMap<String, ByteArray>()
        val dropped = ArrayList<String>()
        var reports = 0
        private var next = 0

        private fun knock() {
            knocks++
            if (!up) throw IOException("$name is out of reach")
            refuse?.let { throw RelayHttpException(it, refuseWhy) }
        }

        override fun health(handle: String) = knock()
        override fun publish(handle: String, fingerprint: String, keyPackageB64: String) = knock()
        override fun take(handle: String, peerHandle: String): RelayKeyPackage {
            knock()
            throw RelayHttpException(404, "none")
        }

        override fun send(handle: String, toHandle: String, kind: String, ciphertextB64: String): String {
            knock()
            if (toHandle in strangers) throw RelayHttpException(404, "recipient_unavailable")
            val id = "$name-${next++}"
            post.add(RelayEnvelopeRow(id, handle, kind, ciphertextB64))
            return id
        }

        override fun inbox(handle: String): List<RelayEnvelopeRow> {
            knock()
            return post.toList()
        }

        override fun ack(handle: String, id: String) {
            knock()
            post.removeAll { it.id == id }
        }

        override fun registerPush(handle: String, pushToken: String) = knock()
        override fun syncBlocks(handle: String, blockedHandles: List<String>) = knock()
        override fun handIn(handle: String, parcels: List<ByteArray>): List<HandIn> = emptyList()
        override fun collect(handle: String, fromFingerprints: List<String>): List<ByteArray> = emptyList()
        override fun collected(handle: String, fromFingerprints: List<String>, parcelIds: List<String>) = Unit
        override fun putPart(handle: String, id: String, part: Int, dropHash: String, bytes: ByteArray) {
            knock()
            parts["$id/$part"] = bytes
        }

        override fun getPart(handle: String, id: String, part: Int): ByteArray {
            knock()
            return parts["$id/$part"] ?: throw RelayHttpException(404, "not_found")
        }

        override fun dropFile(handle: String, id: String, dropKey: String) {
            knock()
            dropped.add(id)
        }

        override fun report(handle: String, sealed: ByteArray) {
            knock()
            reports++
        }

        override fun callServers(handle: String): CallServers {
            knock()
            return CallServers()
        }

        override fun cancel() = Unit
        fun texts() = post.map { it.ciphertextB64 }
    }

    private class Shelf : OwedStore {
        var owed = emptyList<Owed>()
        var seen = emptyList<String>()
        override fun load() = owed
        override fun save(owed: List<Owed>) {
            this.owed = owed
        }

        override fun loadFinished() = seen
        override fun saveFinished(prints: Collection<String>) {
            seen = prints.toList()
        }
    }

    private val main = Door("main")
    private val town = Door("town")
    private val shelf = Shelf()
    private var now = 1_000_000L
    private var joined = true

    private fun doors() = AllDoors(main, shelf, { now }) { if (joined) listOf(TownDoor("town", town)) else emptyList() }
    private val doors = doors()

    private fun AllDoors.receiveAll(): List<String> = inbox("#mum").map { row ->
        ack("#mum", row.id)
        row.ciphertextB64
    }

    @Test
    fun withNoTownItIsJustTheMainRelay() {
        joined = false
        doors.send("#son", "#mum", "application", "a")
        assertEquals(listOf("a"), doors.receiveAll())
        main.up = false
        repeat(3) { runCatching { doors.inbox("#mum") } }
        assertEquals("never rested, as before", 6, main.knocks)
        assertEquals(0, town.knocks)
        assertTrue(shelf.owed.isEmpty())
    }

    @Test
    fun aMessageAtBothDoorsIsShownOnceAndClearedFromBoth() {
        doors.send("#son", "#mum", "application", "a")
        assertEquals(listOf("a"), main.texts())
        assertEquals(listOf("a"), town.texts())
        assertEquals(listOf("a"), doors.receiveAll())
        assertTrue(main.post.isEmpty() && town.post.isEmpty())
    }

    @Test
    fun aLateCopyIsLetGoEvenAfterARestart() {
        doors.send("#son", "#mum", "application", "a")
        main.up = false
        assertEquals(listOf("a"), doors.receiveAll())
        main.up = true
        now += 60_000
        assertEquals(emptyList<String>(), doors().receiveAll())
        assertTrue(main.post.isEmpty())
    }

    @Test
    fun whatOnlyTheTownTookReachesTheMainRelayLaterInOrder() {
        main.up = false
        doors.putPart("#son", "f", 0, "h", byteArrayOf(1))
        doors.send("#son", "#mum", "application", "a")
        doors.send("#son", "#mum", "application", "b")
        assertEquals(3, shelf.owed.size)
        runCatching { doors.inbox("#son") }
        assertEquals(3, shelf.owed.size)
        main.up = true
        now += 60_000
        doors.inbox("#son")
        assertEquals(listOf("a", "b"), main.texts())
        assertArrayEquals(byteArrayOf(1), main.parts["f/0"])
        assertTrue(shelf.owed.isEmpty())
    }

    @Test
    fun aBusyRelayIsTriedAgainAndARefusalIsNot() {
        main.refuse = 503
        doors.send("#son", "#mum", "application", "a")
        assertEquals(1, shelf.owed.size)
        main.refuse = 403
        doors.send("#son", "#mum", "application", "b")
        assertEquals("the relay will never take b", 1, shelf.owed.size)
        doors.inbox0()
        main.refuse = null
        doors.inbox("#son")
        assertEquals(listOf("a"), main.texts())
    }

    private fun AllDoors.inbox0() = runCatching { inbox("#son") }

    @Test
    fun withNeitherDoorTheMessageStaysOnThePhone() {
        main.up = false
        town.up = false
        try {
            doors.send("#son", "#mum", "application", "a")
            fail("nothing took it")
        } catch (_: IOException) {
        }
        assertTrue(shelf.owed.isEmpty())
    }

    @Test
    fun aDoorThatDoesNotAnswerIsLeftAloneForAMoment() {
        town.up = false
        repeat(5) { doors.send("#son", "#mum", "application", "$it") }
        assertEquals(1, town.knocks)
        town.up = true
        now += 60_000
        doors.send("#son", "#mum", "application", "x")
        assertEquals(listOf("x"), town.texts())
    }

    @Test
    fun aFileIsFoundAtWhicheverDoorHasIt() {
        main.parts["f/0"] = byteArrayOf(7)
        assertArrayEquals(byteArrayOf(7), doors.getPart("#mum", "f", 0))
        town.up = false
        now += 60_000
        try {
            doors.getPart("#mum", "g", 0)
            fail("nobody has it")
        } catch (error: IOException) {
            assertTrue("the box may still have it", error !is RelayHttpException)
        }
    }

    @Test
    fun aReportNeverGoesToATownBox() {
        doors.report("#son", ByteArray(200))
        assertEquals(1, main.reports)
        main.up = false
        runCatching { doors.report("#son", ByteArray(200)) }
        assertEquals(0, town.reports)
    }

    @Test
    fun aBlockIsNotCalledSavedUntilTheMainRelayHasIt() {
        doors.syncBlocks("#mum", listOf("#junk"))
        main.up = false
        try {
            doors.syncBlocks("#mum", listOf("#junk"))
            fail("only the box took it")
        } catch (_: IOException) {
        }
    }

    @Test
    fun aCallKnowsWhenOnlyTheTownAnswered() {
        assertFalse(doors.callServers("#mum").fromTown)
        main.up = false
        assertTrue(doors.callServers("#mum").fromTown)
        town.up = false
        now += 60_000
        try {
            doors.callServers("#mum")
            fail("nobody answered")
        } catch (_: IOException) {
        }
    }

    @Test
    fun oldDebtsAreForgotten() {
        main.up = false
        doors.send("#son", "#mum", "application", "a")
        now += 8L * 24 * 60 * 60_000
        main.up = true
        doors.inbox("#son")
        assertTrue(main.post.isEmpty())
        assertTrue(shelf.owed.isEmpty())
    }

    @Test
    fun whatTheTownTookIsOwedUntilTheRecipientReachesMain() {
        main.refuse = 404
        main.refuseWhy = "recipient_unavailable"
        doors.send("#son", "#mum", "application", "a")
        assertEquals(1, shelf.owed.size)
        assertEquals(emptyList<String>(), main.texts())
        main.refuse = null
        doors.inbox("#son")
        assertEquals(listOf("a"), main.texts())
        assertTrue(shelf.owed.isEmpty())
    }

    @Test
    fun somebodyNotOnTheMainRelayYetIsWaitedForAndHoldsNobodyElseUp() {
        main.strangers.add("#mum")
        doors.send("#son", "#mum", "application", "a")
        doors.send("#son", "#mum", "application", "b")
        main.up = false
        now += 60_000
        doors.send("#son", "#dad", "application", "c")
        main.up = true
        now += 60_000
        main.knocks = 0
        repeat(3) { doors.inbox("#son") }
        assertEquals("dad's went; mum's still wait", listOf("c"), main.texts())
        assertEquals(2, shelf.owed.size)
        assertEquals("asked about mum once a sync", 3 + 1 + 3, main.knocks)
        main.strangers.clear()
        doors.inbox("#son")
        assertEquals(listOf("c", "a", "b"), main.texts())
        assertTrue(shelf.owed.isEmpty())
    }

    @Test
    fun aSenderTheMainRelayDoesNotKnowYetLosesNothing() {
        main.refuse = 409
        main.refuseWhy = "not_registered"
        doors.send("#son", "#mum", "application", "a")
        main.up = false
        now += 60_000
        doors.send("#son", "#mum", "application", "b")
        assertEquals(2, shelf.owed.size)
        main.up = true
        main.refuse = null
        now += 60_000
        doors.inbox("#son")
        assertEquals(listOf("a", "b"), main.texts())
    }
}
