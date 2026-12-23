package au.com.whiterabbit.secretsquirrels.mlsdev

import androidx.test.ext.junit.runners.AndroidJUnit4
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Contact
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Link
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Mode
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Packet
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OfflineConnectivityInstrumentedTest {
    @Test
    fun defaultOffConsentGatesAndSnapshotRoundTripWorkOnAndroid() {
        val queue = OfflineConnectivity()
        val packet = Packet(
            UUID.randomUUID(),
            UUID.randomUUID(),
            600,
            byteArrayOf(1, 2, 3, 4)
        )
        val verified = Contact(Link.LAN, Mode.NEARBY_ONLY, true)
        val unverified = Contact(Link.LAN, Mode.NEARBY_ONLY, false)

        // Default is OFF; explicit consent is required.
        assertEquals(Result.BLOCKED, queue.enqueue(packet, true, 0))
        queue.setMode(Mode.NEARBY_ONLY)
        assertEquals(Result.BLOCKED, queue.enqueue(packet, false, 0))
        assertEquals(Result.STORED, queue.enqueue(packet, true, 0))

        // Unverified contacts are rejected; verified recipient match is required.
        assertFalse(queue.canOffer(packet, unverified, true, 1))
        assertTrue(queue.canOffer(packet, verified, true, 1))
        assertEquals(Result.BLOCKED, queue.accept(packet, unverified, true, 1))
        assertEquals(Result.ENDPOINT, queue.accept(packet, verified, true, 1))

        // Android runtime can serialise and restore the merged offline queue.
        val savedNearby = queue.snapshot(1)
        val restored = OfflineConnectivity.restore(savedNearby, Mode.NEARBY_ONLY, 1)
        assertEquals(1, restored.size(1))
        assertTrue(restored.alreadyQueued(packet, 1))
        assertEquals(Result.ENDPOINT, restored.accept(packet, verified, true, 1))

        // Restoring a Nearby-only snapshot under Carry must not widen consent.
        val widened = OfflineConnectivity.restore(savedNearby, Mode.CARRY, 2)
        assertEquals(1, widened.size(2))
        val carryCourier = Contact(Link.LAN, Mode.CARRY, true)
        assertFalse(widened.canOffer(packet, carryCourier, false, 3))
        assertFalse(widened.renewForCarry(packet.id, false, 3))
        assertTrue(widened.renewForCarry(packet.id, true, 3))
        assertTrue(
            widened.canOffer(packet.withConsent(Mode.CARRY), carryCourier, false, 3)
        )

        // Widening from nearby-only to carry clears local offline copies.
        queue.setMode(Mode.CARRY)
        assertEquals(0, queue.size(2))
    }

    @Test
    fun nearbyOnlySnapshotRestoredUnderCarryDoesNotWidenConsent() {
        val queue = OfflineConnectivity()
        queue.setMode(Mode.NEARBY_ONLY)
        val packet = Packet(
            UUID.randomUUID(),
            UUID.randomUUID(),
            Mode.NEARBY_ONLY,
            600,
            byteArrayOf(9, 8, 7, 6)
        )
        assertEquals(Result.STORED, queue.enqueue(packet, true, 1))
        val snapshot = queue.snapshot(2)

        // Restoring under a broader mode must keep the originating consent and deny
        // courier forwarding until explicit renewal.
        val restored = OfflineConnectivity.restore(snapshot, Mode.CARRY, 3)
        assertEquals(1, restored.size(3))
        val courier = Contact(Link.BLUETOOTH, Mode.CARRY, true)
        assertFalse(restored.canOffer(packet, courier, false, 4))
        assertTrue(restored.canOffer(packet, courier, true, 4))
        val resaved = restored.snapshot(5)
        val again = OfflineConnectivity.restore(resaved, Mode.CARRY, 6)
        assertFalse(again.canOffer(packet, courier, false, 7))
        assertFalse(again.renewForCarry(packet.id, false, 8))
        assertTrue(again.renewForCarry(packet.id, true, 8))
        assertTrue(again.canOffer(packet.withConsent(Mode.CARRY), courier, false, 8))
        assertEquals(OfflineConnectivity.SNAPSHOT_VERSION, 2)
    }
}
