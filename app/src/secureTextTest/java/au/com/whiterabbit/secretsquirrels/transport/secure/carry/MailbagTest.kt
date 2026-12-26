package au.com.whiterabbit.secretsquirrels.transport.secure.carry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

class MailbagTest {
    private val today = 20_000
    private val alice = "a".repeat(64)
    private val bob = "b".repeat(64)
    private val random = Random(7)

    private fun parcel(from: String = alice, to: String = bob, day: Int = today, size: Int = 190) =
        CarryParcel.create(from, to, ByteArray(size).also { random.nextBytes(it) }, day)!!

    @Test
    fun parcelSurvivesTheTripAndOnlyItsPairKnowsIt() {
        val sent = parcel()
        val got = CarryParcel.parse(sent.bytes)!!
        assertEquals(sent.id, got.id)
        assertTrue(got.ciphertext.contentEquals(sent.ciphertext))
        assertTrue(got.isFor(alice, bob))
        assertFalse("direction matters", got.isFor(bob, alice))
        assertFalse(got.isFor(alice, "c".repeat(64)))
    }

    @Test
    fun brokenOrOversizeParcelsAreRefused() {
        val good = parcel().bytes
        assertNull(CarryParcel.parse(ByteArray(0)))
        assertNull(CarryParcel.parse(good.copyOf(good.size - 1)))
        assertNull(CarryParcel.parse(good + 0))
        assertNull(CarryParcel.parse(good.copyOf().also { it[0] = 9 }))
        assertNull(CarryParcel.create(alice, bob, ByteArray(1025), today))
        repeat(20_000) {
            CarryParcel.parse(ByteArray(random.nextInt(1200)).also { b -> random.nextBytes(b) })
        }
    }

    @Test
    fun noDoublesNothingOldAndNothingFromTheFuture() {
        val bag = Mailbag()
        val one = parcel()
        assertEquals(1, bag.accept(listOf(one, one), today).size)
        assertEquals(0, bag.accept(listOf(one), today).size)
        assertEquals(0, bag.accept(listOf(parcel(day = today - 8), parcel(day = today + 2)), today).size)
        assertEquals(1, bag.parcelsFor(emptySet(), today + 7).size)
        assertEquals(0, bag.parcelsFor(emptySet(), today + 8).size)
        assertEquals("not picked up again", 0, bag.accept(listOf(one), today).size)
    }

    @Test
    fun aFloodCannotPushOutThisPhonesOwnMessagesOrTakeTheWholeBag() {
        val bag = Mailbag(maxCarried = 50, maxPerTag = 5, maxPerMeeting = 20)
        val mine = parcel()
        bag.addOwn(mine)
        assertEquals("one pair", 5, bag.accept(List(30) { parcel() }, today).size)
        assertEquals("one meeting", 20, bag.accept(List(500) { parcel(from = "$it") }, today).size)
        repeat(50) { round -> bag.accept(List(20) { parcel(from = "$round-$it") }, today) }
        assertEquals(51, bag.size())
        assertEquals("own goes first", mine.id, bag.parcelsFor(emptySet(), today).first().id)
    }

    /**
     * A pretend town with no signal at all. People walk between a few places they like and
     * stop there for a while. Two phones swap parcels when they are within [rangeM] for a
     * step. Prints how many messages arrive and how long they take.
     */
    @Test
    fun pretendTown() {
        println("people w/app | side km | range m | arrived 6h | 24h | 72h | median h")
        var last = emptyList<Double>()
        for ((people, km, range) in listOf(
            Triple(10, 1.5, 20.0), Triple(30, 1.5, 20.0), Triple(100, 1.5, 20.0),
            Triple(300, 1.5, 20.0), Triple(100, 1.5, 50.0), Triple(30, 5.0, 20.0)
        )) {
            last = List(3) { town(people, km * 1000, range, seed = 11L + it) }.flatten()
            fun within(h: Int) = 100 * last.count { it <= h } / last.size
            val median = last.sorted()[last.size / 2]
            println(
                "%12d | %7.1f | %7.0f | %9d%% | %2d%% | %2d%% | %s".format(
                    people, km, range, within(6), within(24), within(72),
                    if (median.isInfinite()) "never" else "%.1f".format(median)
                )
            )
            if (people == 100) assertTrue("most should arrive in three days", within(72) >= 80)
        }
        assertNotNull(last)
    }

    /** Hours taken by each of 40 messages between random pairs; infinite when lost. */
    private fun town(people: Int, sideM: Double, rangeM: Double, seed: Long): List<Double> {
        val rnd = Random(seed)
        val step = 60 // seconds
        val shared = List(6) { rnd.nextDouble() * sideM to rnd.nextDouble() * sideM }
        class Person {
            val home = rnd.nextDouble() * sideM to rnd.nextDouble() * sideM
            var x = home.first; var y = home.second
            var goal = home; var waitUntil = rnd.nextInt(4 * 3600)
            val phone = CarryBridge()
            fun move(t: Int) {
                if (t < waitUntil || t % 86_400 > 14 * 3600) return // asleep ten hours
                val d = hypot(goal.first - x, goal.second - y)
                val stride = 1.2 * step
                if (d <= stride) {
                    x = goal.first; y = goal.second
                    waitUntil = t + 1200 + rnd.nextInt(3 * 3600)
                    goal = if (rnd.nextInt(3) == 0) home else shared[rnd.nextInt(shared.size)].let {
                        it.first + rnd.nextGaussian() * 15 to it.second + rnd.nextGaussian() * 15
                    }
                } else { x += (goal.first - x) / d * stride; y += (goal.second - y) / d * stride }
            }
        }
        val town = List(people) { Person() }
        val names = List(people) { "%064x".format(it + 1) }
        val waiting = HashMap<String, Int>()
        val took = ArrayList<Double>()
        repeat(40) {
            val a = rnd.nextInt(people); var b = rnd.nextInt(people - 1); if (b >= a) b++
            val body = ByteArray(190).also { bytes -> rnd.nextBytes(bytes) }
            val p = CarryParcel.create(names[a], names[b], body, today)!!
            town[a].phone.bag.addOwn(p); waiting[p.id] = b
        }
        val near = Array(people) { BooleanArray(people) }
        for (t in 0 until 72 * 3600 step step) {
            for (p in town) p.move(t)
            val day = today + t / 86_400
            for (i in 0 until people) for (j in i + 1 until people) {
                val close = hypot(town[i].x - town[j].x, town[i].y - town[j].y) <= rangeM
                // Swap on meeting, and every ten minutes while together.
                if (close && (!near[i][j] || t % 600 == 0)) Mailbag.meet(town[i].phone, town[j].phone, day)
                near[i][j] = close
            }
            if (waiting.isEmpty()) break
            for ((index, p) in town.withIndex()) for (got in p.phone.drainInbound()) {
                if (waiting[got.id] == index) { waiting.remove(got.id); took.add(t / 3600.0) }
            }
        }
        return took + List(waiting.size) { Double.POSITIVE_INFINITY }
    }
}
