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
        val restored = OfflineConnectivity.restore(queue.snapshot(1), Mode.NEARBY_ONLY, 1)
        assertEquals(1, restored.size(1))
        assertTrue(restored.alreadyQueued(packet, 1))
        assertEquals(Result.ENDPOINT, restored.accept(packet, verified, true, 1))

        // Widening from nearby-only to carry clears local offline copies.
        queue.setMode(Mode.CARRY)
        assertEquals(0, queue.size(2))
    }
}
