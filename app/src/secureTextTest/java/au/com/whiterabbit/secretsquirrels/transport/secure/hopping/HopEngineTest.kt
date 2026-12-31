package au.com.whiterabbit.secretsquirrels.transport.secure.hopping

import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HopEngineTest {

    private val key = ByteArray(32) { (it * 7 + 3).toByte() }

    @Test
    fun hopClockSlotsAndTolerance() {
        val clock = HopClock(anchorMs = 1_000_000L, rateHz = 1)
        assertEquals(0L, clock.slotIndex(1_000_000L))
        assertEquals(0L, clock.slotIndex(1_000_999L))
        assertEquals(1L, clock.slotIndex(1_001_000L))
        assertEquals(-1L, clock.slotIndex(999_999L))
        assertEquals(1000.0, clock.slotDurationMs(), 0.0001)
        assertEquals(500.0, clock.clockToleranceMs(), 0.0001)

        val fast = HopClock(anchorMs = 0L, rateHz = 106)
        assertEquals(0L, fast.slotIndex(9L))
        assertEquals(1L, fast.slotIndex(10L))
        assertEquals(9.433962, fast.slotDurationMs(), 0.0001)

        assertTrue(runCatching { HopClock(0L, 0) }.isFailure)
        assertTrue(runCatching { HopClock(0L, 107) }.isFailure)
    }

    @Test
    fun channelScheduleIsKeyedUniformAndDeterministic() {
        val counts = IntArray(8)
        for (hop in 0L until 800L) {
            val channel = HopSchedule.channelFor(hop, 8, key)
            assertTrue(channel in 0..7)
            assertEquals(channel, HopSchedule.channelFor(hop, 8, key.copyOf()))
            counts[channel]++
        }
        assertTrue(counts.all { it > 40 })

        val otherKey = ByteArray(32) { ((it * 11) + 5).toByte() }
        var differences = 0
        for (hop in 0L until 50L) {
            if (HopSchedule.channelFor(hop, 8, key) != HopSchedule.channelFor(hop, 8, otherKey)) {
                differences++
            }
        }
        assertTrue(differences > 20)
        assertTrue(runCatching { HopSchedule.channelFor(0L, 8, ByteArray(15)) }.isFailure)
        assertTrue(runCatching { HopSchedule.channelFor(0L, 0, key) }.isFailure)
        assertTrue(runCatching { HopSchedule.channelFor(0L, 65, key) }.isFailure)
    }

    @Test
    fun channelMaskSkipsMaskedChannelsAndNeverDeadlocks() {
        val mask = ChannelMask(8).withChannel(0).withChannel(3).withChannel(7)
        assertEquals(3, mask.maskedCount)
        assertTrue(mask.isMasked(3))
        assertFalse(mask.isMasked(4))
        for (hop in 0L until 400L) {
            val channel = HopSchedule.channelFor(hop, 8, key, mask)
            assertTrue(channel in 0..7)
            assertFalse(mask.isMasked(channel))
        }
        val all = ChannelMask(8, 0xFFL)
        assertTrue(all.allMasked)
        assertEquals(8, all.maskedCount)
        assertTrue(HopSchedule.channelFor(5L, 8, key, all) in 0..7)
    }

    @Test
    fun transmitOffsetStaysInsideSlack() {
        val offsetKey = ByteArray(32) { (it + 1).toByte() }
        val first = HopSchedule.txOffsetMs(7L, offsetKey, windowMs = 1000L, airtimeMs = 800L)
        val second = HopSchedule.txOffsetMs(7L, offsetKey, windowMs = 1000L, airtimeMs = 800L)
        assertEquals(first, second)
        assertTrue(first in 0..200L)
        assertEquals(0L, HopSchedule.txOffsetMs(7L, offsetKey, 1000L, 1000L))
        assertEquals(0L, HopSchedule.txOffsetMs(7L, offsetKey, 1000L, 1200L))
        val other = ByteArray(32) { (it * 3 + 9).toByte() }
        var differences = 0
        for (hop in 0L until 50L) {
            if (HopSchedule.txOffsetMs(hop, offsetKey, 1000L, 800L) !=
                HopSchedule.txOffsetMs(hop, other, 1000L, 800L)
            ) {
                differences++
            }
        }
        assertTrue(differences > 20)
    }

    @Test
    fun loraAirtimeMatchesSemtechReferenceValues() {
        assertEquals(41.216, RadioFrames.loraTimeOnAirMs(10, 7, 125), 0.01)
        assertEquals(56.576, RadioFrames.loraTimeOnAirMs(20, 7, 125), 0.01)
        assertEquals(14.144, RadioFrames.loraTimeOnAirMs(20, 7, 500), 0.01)
        assertEquals(1318.912, RadioFrames.loraTimeOnAirMs(20, 12, 125), 0.01)
        assertEquals(8.192, RadioFrames.loraSymbolMs(10, 125), 0.0001)
        assertTrue(runCatching { RadioFrames.loraTimeOnAirMs(0, 7, 125) }.isFailure)
        assertTrue(runCatching { RadioFrames.loraTimeOnAirMs(10, 13, 125) }.isFailure)
    }

    @Test
    fun dwellClampRoundsUpWholeSlots() {
        val oneSecond = RadioFrames.dwell(slotMs = 1000L, frameAirtimeMs = 56.576)
        assertEquals(1000L, oneSecond.hopPeriodMs)
        assertEquals(1L, oneSecond.slotsPerHop)
        assertEquals(1.0, oneSecond.maxHopRateHz, 0.0001)

        val hundredMs = RadioFrames.dwell(slotMs = 100L, frameAirtimeMs = 56.576)
        assertEquals(200L, hundredMs.hopPeriodMs)
        assertEquals(2L, hundredMs.slotsPerHop)
        assertEquals(5.0, hundredMs.maxHopRateHz, 0.0001)

        val tenMs = RadioFrames.dwell(slotMs = 10L, frameAirtimeMs = 56.576)
        assertEquals(140L, tenMs.hopPeriodMs)
        assertEquals(14L, tenMs.slotsPerHop)
        assertTrue(tenMs.maxHopRateHz < 10.0)

        val longFrame = RadioFrames.dwell(slotMs = 1000L, frameAirtimeMs = 6398.0)
        assertEquals(7000L, longFrame.hopPeriodMs)
        assertEquals(7L, longFrame.slotsPerHop)
    }

    @Test
    fun qualityTrackerScoresAndMasksFailedChannel() {
        val tracker = ChannelQualityTracker(channelCount = 4, maskDurationMs = 1000L)
        assertEquals(0.5, tracker.score(0, 0L), 0.0001)
        tracker.record(0, success = true, snrDb = 10.0, nowMs = 0L)
        val good = tracker.score(0, 0L)
        assertTrue(good > 0.5)
        tracker.record(1, success = false, snrDb = -8.0, nowMs = 0L)
        tracker.record(1, success = false, snrDb = -8.0, nowMs = 1L)
        assertFalse(tracker.isMasked(1, 2L))
        tracker.record(1, success = false, snrDb = -8.0, nowMs = 2L)
        assertTrue(tracker.isMasked(1, 3L))
        assertTrue(tracker.mask(3L).isMasked(1))
        assertFalse(tracker.mask(3L).isMasked(0))
        assertEquals(0.0, tracker.score(1, 3L), 0.0001)
        assertFalse(tracker.isMasked(1, 1002L))
        assertEquals(0.5, tracker.score(1, 1002L), 0.0001)
    }

    @Test
    fun hfBetaChannelPlanStaysInsideHfBand() {
        val plan = HfHoppingBeta.DEFAULT_PLAN
        assertEquals(8, plan.channelCount)
        assertEquals(3_000_000L, plan.centerFrequencyHz(0))
        assertEquals(30_000_000L, plan.centerFrequencyHz(7))
        for (channel in 0 until plan.channelCount) {
            assertTrue(plan.centerFrequencyHz(channel) in ChannelPlan.HF_LOW_HZ..ChannelPlan.HF_HIGH_HZ)
        }
        assertTrue(runCatching { ChannelPlan("bad", 8, 1_000_000L, 30_000_000L) }.isFailure)
        assertTrue(runCatching { ChannelPlan("bad", 8, 3_500_000L, 3_500_000L) }.isFailure)
        assertTrue(HfHoppingBeta.BETA)
        assertFalse(BearerRouter.hfEligible("application", isGroup = false, plaintextBytes = 10))
    }

    @Test
    fun bearerRouterSelectsAvailableBearer() {
        assertTrue(BearerRouter.loraEligible("application", false, 1))
        assertTrue(BearerRouter.loraEligible("application", false, BearerRouter.MAX_LORA_TEXT_BYTES))
        assertFalse(BearerRouter.loraEligible("application", false, BearerRouter.MAX_LORA_TEXT_BYTES + 1))
        assertFalse(BearerRouter.loraEligible("application", true, 10))
        assertFalse(BearerRouter.loraEligible("welcome", false, 10))
        assertFalse(BearerRouter.loraEligible("application", false, 0))

        assertEquals(Bearer.INTERNET, BearerRouter.routeForText(SecureRoutePolicy.AUTO, true, 50))
        assertEquals(Bearer.INTERNET, BearerRouter.routeForText(SecureRoutePolicy.AUTO, false, 50))
        assertEquals(Bearer.LORA, BearerRouter.routeForText(SecureRoutePolicy.PREFER_LORA, true, 50))
        assertEquals(Bearer.INTERNET, BearerRouter.routeForText(SecureRoutePolicy.PREFER_LORA, false, 50))
        assertEquals(Bearer.INTERNET, BearerRouter.routeForText(SecureRoutePolicy.PREFER_LORA, true, 3000))
        assertEquals(Bearer.INTERNET, BearerRouter.routeForText(SecureRoutePolicy.INTERNET_ONLY, true, 50))
        assertNotEquals(Bearer.HF, BearerRouter.routeForText(SecureRoutePolicy.AUTO, true, 50))

        // Nearby (P2P) is the default-first bearer when available; relay is the failsafe.
        assertTrue(BearerRouter.p2pEligible(BearerRouter.KIND_APPLICATION, false, 510))
        assertFalse(BearerRouter.p2pEligible(BearerRouter.KIND_APPLICATION, false, 1025))
        assertFalse(BearerRouter.p2pEligible(BearerRouter.KIND_APPLICATION, true, 510))
        assertFalse(BearerRouter.p2pEligible("welcome", false, 510))
        assertEquals(
            Bearer.P2P,
            BearerRouter.routeForText(
                SecureRoutePolicy.P2P_FIRST, false, 50,
                p2pAvailable = true, p2pEligible = true
            )
        )
        assertEquals(
            Bearer.INTERNET,
            BearerRouter.routeForText(SecureRoutePolicy.P2P_FIRST, false, 50)
        )
        assertEquals(
            OutboxDispatch.P2P_THEN_RELAY,
            BearerRouter.outboxDispatch(
                SecureRoutePolicy.P2P_FIRST, false, false, false, false,
                p2pAvailable = true, p2pEligible = true
            )
        )
        assertEquals(
            OutboxDispatch.RELAY_ONLY,
            BearerRouter.outboxDispatch(
                SecureRoutePolicy.P2P_FIRST, true, true, false, false,
                p2pAvailable = true, p2pEligible = true, torOnly = true
            )
        )
        assertEquals(
            listOf(Bearer.P2P, Bearer.INTERNET, Bearer.LORA),
            BearerRouter.orderedChoices(
                policy = SecureRoutePolicy.P2P_FIRST,
                loraConnected = true,
                loraEligible = true,
                p2pAvailable = true,
                p2pEligible = true
            ).map { it.bearer }
        )
        assertEquals(
            listOf(Bearer.INTERNET),
            BearerRouter.orderedChoices(
                policy = SecureRoutePolicy.P2P_FIRST,
                loraConnected = true,
                loraEligible = true,
                p2pAvailable = true,
                p2pEligible = true,
                torOnly = true
            ).map { it.bearer }
        )
        assertFalse(
            BearerRouter.canFallbackToLoRa(
                SecureRoutePolicy.P2P_FIRST, true, true, torOnly = true
            )
        )
        assertFalse(BearerRouter.canFallbackToLoRa(SecureRoutePolicy.INTERNET_ONLY, true, true))
        assertTrue(BearerRouter.canFallbackToLoRa(SecureRoutePolicy.AUTO, true, true))
        assertFalse(BearerRouter.canFallbackToLoRa(SecureRoutePolicy.AUTO, false, true))
        assertFalse(BearerRouter.canFallbackToLoRa(SecureRoutePolicy.AUTO, true, false))
        assertTrue(BearerRouter.canFallbackToLoRa(SecureRoutePolicy.PREFER_LORA, true, true))
        assertFalse(BearerRouter.canFallbackToLoRa(SecureRoutePolicy.PREFER_LORA, false, true))

        val autoOnline = BearerRouter.orderedChoices(
            policy = SecureRoutePolicy.AUTO,
            loraConnected = true,
            loraEligible = true,
            internetAvailable = true
        )
        assertEquals(listOf(Bearer.INTERNET, Bearer.LORA), autoOnline.map { it.bearer })

        val autoOffline = BearerRouter.orderedChoices(
            policy = SecureRoutePolicy.AUTO,
            loraConnected = true,
            loraEligible = true,
            internetAvailable = false
        )
        assertEquals(listOf(Bearer.LORA, Bearer.INTERNET), autoOffline.map { it.bearer })

        val prefer = BearerRouter.orderedChoices(
            policy = SecureRoutePolicy.PREFER_LORA,
            loraConnected = true,
            loraEligible = true,
            internetAvailable = false
        )
        assertEquals(listOf(Bearer.LORA, Bearer.INTERNET), prefer.map { it.bearer })

        val internetOnly = BearerRouter.orderedChoices(
            policy = SecureRoutePolicy.INTERNET_ONLY,
            loraConnected = true,
            loraEligible = true,
            internetAvailable = false
        )
        assertEquals(listOf(Bearer.INTERNET), internetOnly.map { it.bearer })

        val withHfBeta = BearerRouter.orderedChoices(
            policy = SecureRoutePolicy.AUTO,
            loraConnected = false,
            loraEligible = false,
            internetAvailable = false,
            hfAvailable = true,
            hfEligible = true
        )
        assertEquals(listOf(Bearer.HF, Bearer.INTERNET), withHfBeta.map { it.bearer })
    }

    @Test
    fun queuedPreferLoRaRouteRechecksCurrentPolicyBeforeRadioUse() {
        // Sequence: Prefer LoRa -> queue -> switch to Internet only -> resume delivery.
        val queuedRoute = BearerRouter.routeForText(
            policy = SecureRoutePolicy.PREFER_LORA,
            loraConnected = true,
            plaintextBytes = 32
        )
        assertEquals(Bearer.LORA, queuedRoute)
        assertEquals(
            OutboxDispatch.LORA_THEN_RELAY,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.PREFER_LORA,
                loraConnected = true,
                loraEligible = true,
                isControlReceipt = false,
                queuedOnLoRa = true
            )
        )
        // After switching to Internet only the queued envelope must go via relay,
        // even though the radio is still connected and the stored route was LORA.
        assertEquals(
            OutboxDispatch.RELAY_ONLY,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.INTERNET_ONLY,
                loraConnected = true,
                loraEligible = true,
                isControlReceipt = false,
                queuedOnLoRa = true
            )
        )
        assertEquals(
            OutboxDispatch.RELAY_ONLY,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.INTERNET_ONLY,
                loraConnected = true,
                loraEligible = true,
                isControlReceipt = true,
                queuedOnLoRa = true
            )
        )
        // AUTO uses relay first; only eligible app texts may fall back; group/oversize stay relay.
        assertEquals(
            OutboxDispatch.RELAY_THEN_LORA,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.AUTO,
                loraConnected = true,
                loraEligible = true,
                isControlReceipt = false,
                queuedOnLoRa = false
            )
        )
        assertEquals(
            OutboxDispatch.RELAY_ONLY,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.AUTO,
                loraConnected = true,
                loraEligible = false,
                isControlReceipt = false,
                queuedOnLoRa = true
            )
        )
        assertEquals(
            OutboxDispatch.RELAY_ONLY,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.PREFER_LORA,
                loraConnected = false,
                loraEligible = true,
                isControlReceipt = false,
                queuedOnLoRa = true
            )
        )
        assertEquals(
            OutboxDispatch.LORA_THEN_RELAY,
            BearerRouter.outboxDispatch(
                policy = SecureRoutePolicy.PREFER_LORA,
                loraConnected = true,
                loraEligible = false,
                isControlReceipt = true,
                queuedOnLoRa = true
            )
        )
    }

    @Test
    fun hostSimulationAvoidsJammedChannel() {
        val txKey = ByteArray(32) { (it + 17).toByte() }
        val rxKey = txKey.copyOf()
        val jammed = 2
        val tracker = ChannelQualityTracker(channelCount = 8, maskDurationMs = 10_000L)
        var delivered = 0
        var maskedAtLeastOnce = false
        for (hop in 0L until 100L) {
            val now = hop * 1000L
            val sharedMask = tracker.mask(now)
            val txChannel = HopSchedule.channelFor(hop, 8, txKey, sharedMask)
            val rxChannel = HopSchedule.channelFor(hop, 8, rxKey, sharedMask)
            assertEquals(txChannel, rxChannel)
            if (txChannel == jammed) {
                tracker.record(jammed, success = false, snrDb = -12.0, nowMs = now)
                if (tracker.isMasked(jammed, now)) maskedAtLeastOnce = true
                val retryChannel = HopSchedule.channelFor(hop, 8, txKey, sharedMask.withChannel(jammed))
                assertEquals(retryChannel, HopSchedule.channelFor(hop, 8, rxKey, sharedMask.withChannel(jammed)))
                assertNotEquals(jammed, retryChannel)
            } else {
                tracker.record(txChannel, success = true, snrDb = 8.0, nowMs = now)
            }
            delivered++
        }
        assertEquals(100, delivered)
        assertTrue(maskedAtLeastOnce)
    }

    @Test
    fun routePolicyCyclesAndParsesPrefs() {
        assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRoutePolicy.fromPref(null))
        assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRoutePolicy.fromPref("bogus"))
        assertEquals(SecureRoutePolicy.PREFER_LORA, SecureRoutePolicy.P2P_FIRST.next())
        assertEquals(SecureRoutePolicy.INTERNET_ONLY, SecureRoutePolicy.PREFER_LORA.next())
        assertEquals(SecureRoutePolicy.AUTO, SecureRoutePolicy.INTERNET_ONLY.next())
        assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRoutePolicy.AUTO.next())
        for (policy in SecureRoutePolicy.values()) {
            assertEquals(policy, SecureRoutePolicy.fromPref(policy.prefValue))
        }
        assertEquals("Nearby first", SecureRoutePolicy.P2P_FIRST.label)
        // Builds without nearby carrying default to Internet first and skip Nearby first in the selector.
        assertEquals(SecureRoutePolicy.AUTO, SecureRoutePolicy.defaultFor(false))
        assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRoutePolicy.defaultFor(true))
        assertEquals(SecureRoutePolicy.AUTO, SecureRoutePolicy.fromPref(null, includeNearby = false))
        assertEquals(SecureRoutePolicy.AUTO, SecureRoutePolicy.fromPref("bogus", includeNearby = false))
        assertEquals(SecureRoutePolicy.P2P_FIRST, SecureRoutePolicy.fromPref("p2p_first", includeNearby = false))
        assertEquals(SecureRoutePolicy.PREFER_LORA, SecureRoutePolicy.AUTO.next(includeNearby = false))
        assertEquals(SecureRoutePolicy.INTERNET_ONLY, SecureRoutePolicy.PREFER_LORA.next(includeNearby = false))
        assertEquals(SecureRoutePolicy.AUTO, SecureRoutePolicy.INTERNET_ONLY.next(includeNearby = false))
        assertEquals(SecureRoutePolicy.PREFER_LORA, SecureRoutePolicy.P2P_FIRST.next(includeNearby = false))
    }
}
