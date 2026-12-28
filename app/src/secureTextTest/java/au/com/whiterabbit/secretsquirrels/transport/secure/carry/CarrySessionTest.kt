package au.com.whiterabbit.secretsquirrels.transport.secure.carry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CarrySessionTest {
    private val today = 20_000
    private val now = today * 24L * 60 * 60_000
    private val random = Random(3)

    private class MemoryStore : BagStore {
        var saved: ByteArray? = null
        override fun load() = saved
        override fun save(bag: ByteArray) { saved = bag }
        override fun delete() { saved = null }
    }

    private fun body(size: Int = 190) = ByteArray(size).also { random.nextBytes(it) }

    private fun CarryBridge.write(count: Int, size: Int = 190) =
        repeat(count) { send("$it".padStart(64, 'a'), "b".repeat(64), body(size), now) }

    private fun meet(a: CarryBridge, b: CarryBridge): Pair<CarrySession.Outcome, CarrySession.Outcome> {
        val pool = Executors.newSingleThreadExecutor()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            try {
                val answer = pool.submit(Callable {
                    server.accept().use {
                        CarrySession.run(it.getInputStream(), it.getOutputStream(), false, 2, b, today)
                    }
                })
                val dialled = Socket(server.inetAddress, server.localPort).use {
                    it.soTimeout = 5000
                    CarrySession.run(it.getInputStream(), it.getOutputStream(), true, 1, a, today)
                }
                return dialled to answer.get(5, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun bothSidesEndUpWithEverythingAndTheSecondMeetingSendsNothing() {
        val a = CarryBridge().apply { write(3) }
        val b = CarryBridge().apply { write(5) }
        val (first, second) = meet(a, b)
        assertEquals(CarrySession.Outcome(otherNonce = 2, received = 5, given = 3), first)
        assertEquals(CarrySession.Outcome(otherNonce = 1, received = 3, given = 5), second)
        val again = meet(b, a)
        assertEquals(0, again.first.received + again.second.received)
        assertEquals(0, again.first.given + again.second.given)
    }

    @Test
    fun fullBagsOfTheBiggestParcelsDoNotJam() {
        val a = CarryBridge().apply { write(100, CarryParcel.MAX_CIPHERTEXT) }
        val b = CarryBridge().apply { write(100, CarryParcel.MAX_CIPHERTEXT) }
        val (first, second) = meet(a, b)
        assertEquals(100, first.received)
        assertEquals(100, second.received)
    }

    @Test
    fun aRudeStrangerCannotBreakAnything() {
        fun hello(magic: Int = 0x53534331, ids: Int = 0, rest: DataOutputStream.() -> Unit = {}) =
            ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).run { writeInt(magic); writeInt(9); writeShort(ids); rest() }
            }.toByteArray()
        val junk = listOf(
            ByteArray(0), body(4000), hello(magic = 1), hello(ids = 65_535), hello(ids = 5),
            hello { writeShort(65_535) },
            hello { writeShort(1); writeShort(65_535) },
            hello { writeShort(1); writeShort(100); write(body(100)) },
            hello { writeShort(1); writeShort(100); write(body(20)) }
        )
        for ((index, bytes) in junk.withIndex()) for (dialled in listOf(true, false)) {
            val bridge = CarryBridge().apply { write(2) }
            val failed = try {
                CarrySession.run(ByteArrayInputStream(bytes), ByteArrayOutputStream(), dialled, 1, bridge, today)
                false
            } catch (_: IOException) {
                true
            }
            assertTrue("junk $index dialled $dialled", failed)
            assertEquals(2, bridge.bag.size())
        }
    }

    @Test
    fun theBagSurvivesTheAppBeingClosed() {
        val store = MemoryStore()
        val before = CarryBridge(store = store).apply { write(4) }
        val stranger = CarryBridge().apply { write(3) }
        meet(before, stranger)

        val after = CarryBridge(store = store)
        assertEquals(before.bag.parcelsFor(emptySet(), today).map { it.id }.toSet(),
            after.bag.parcelsFor(emptySet(), today).map { it.id }.toSet())
        assertEquals("not opened yet, so offered again", 3, after.drainInbound().size)
        assertEquals("still knows what it has seen", 0, meet(after, stranger).first.received)

        after.clear()
        assertEquals(null, store.saved)
        assertEquals(0, CarryBridge(store = store).bag.size())
    }

    @Test
    fun aBagSavedBeforeTheUpdateStillOpens() {
        val today = 20_000
        val bag = Mailbag()
        bag.accept(listOf(CarryParcel.create("1".repeat(64), "2".repeat(64), byteArrayOf(5), today)!!), today)
        // The earlier format is the same without the list of parcels handed in.
        val old = bag.encode().dropLast(4).toByteArray().also { it[0] = 1 }
        val opened = Mailbag()
        assertTrue(opened.restore(old))
        assertEquals(bag.carriedParcels().map { it.id }, opened.toHandIn(today).map { it.id })
    }

    @Test
    fun aDamagedBagStartsEmptyInsteadOfCrashing() {
        val good = CarryBridge().apply { write(3) }.bag.encode()
        for (cut in 0 until good.size) assertFalse(Mailbag().restore(good.copyOf(cut)))
        repeat(3000) {
            val bad = good.copyOf().also { b -> b[random.nextInt(b.size)] = random.nextInt().toByte() }
            val bag = Mailbag()
            if (!bag.restore(bad)) assertEquals(0, bag.size())
        }
        assertTrue(Mailbag().restore(good))
    }

    @Test
    fun onePhoneConnectsAndTheOtherStepsInOnlyIfNeeded() {
        val high = MeetingPlanner()
        val low = MeetingPlanner()
        assertTrue(high.shouldConnect(-1, 5, 0, 1000)) // -1 is the largest number there is
        assertFalse(low.shouldConnect(5, -1, 0, 1000))
        assertFalse(low.shouldConnect(5, -1, 0, 10_000))
        assertTrue(low.shouldConnect(5, -1, 0, 11_000))

        high.met(5, bagVersion = 1, now = 2000)
        assertFalse("just met", high.shouldConnect(-1, 5, 2, 3000))
        assertTrue("something new", high.shouldConnect(-1, 5, 2, 8000))
        assertFalse("nothing new", high.shouldConnect(-1, 5, 1, 60_000))
        assertTrue("check now and then", high.shouldConnect(-1, 5, 1, 400_000))
        high.failed(5, 400_000)
        assertFalse(high.shouldConnect(-1, 5, 1, 401_000))
        assertTrue(high.shouldConnect(-1, 5, 1, 406_000))
    }
}
