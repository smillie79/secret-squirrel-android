package au.com.whiterabbit.secretsquirrels.mlsdev

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineSnapshotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OfflineSnapshotStoreInstrumentedTest {
    @Test
    fun encryptedAuthenticatedAtomicStoragePreservesConsentAndFailsClosed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString().take(8)
        val fileName = "offline-test-$suffix.bin"
        val otherFileName = "offline-test-other-$suffix.bin"
        val keyAlias = "ss_offline_test_$suffix"
        val store = OfflineSnapshotStore(context, fileName, keyAlias)
        val other = OfflineSnapshotStore(context, otherFileName, keyAlias)
        val file = File(context.filesDir, fileName)
        try {
            val queue = OfflineConnectivity()
            queue.setMode(OfflineConnectivity.Mode.NEARBY_ONLY)
            val marker = "OFFLINE-PLAINTEXT-CANARY-123456".toByteArray()
            val packet = OfflineConnectivity.Packet(
                UUID.randomUUID(),
                UUID.randomUUID(),
                OfflineConnectivity.Mode.NEARBY_ONLY,
                600,
                marker
            )
            assertEquals(OfflineConnectivity.Result.STORED, queue.enqueue(packet, true, 1))
            val snapshot = queue.snapshot(2)

            store.save(snapshot)
            assertTrue(store.hasSnapshot())
            assertTrue(store.hasKey())
            assertTrue(store.load()!!.contentEquals(snapshot))

            // Stored bytes must be encrypted, not the raw snapshot or plaintext marker.
            val raw = file.readBytes()
            assertFalse(raw.contentEquals(snapshot))
            assertFalse(raw.toString(Charsets.ISO_8859_1).contains(String(marker)))

            // Authenticated restore through storage cannot widen Nearby-only consent.
            val restored = store.restore(OfflineConnectivity.Mode.CARRY, 3)!!
            assertEquals(1, restored.size(3))
            val courier = OfflineConnectivity.Contact(
                OfflineConnectivity.Link.LAN,
                OfflineConnectivity.Mode.CARRY,
                true
            )
            assertFalse(restored.canOffer(packet, courier, false, 4))
            assertFalse(restored.renewForCarry(packet.id, false, 4))
            assertTrue(restored.renewForCarry(packet.id, true, 4))
            assertTrue(
                restored.canOffer(
                    packet.withConsent(OfflineConnectivity.Mode.CARRY),
                    courier,
                    false,
                    4
                )
            )

            // Failed validation preserves the previously committed snapshot.
            try {
                store.save(ByteArray(0))
                fail("empty snapshot accepted")
            } catch (_: IllegalArgumentException) {
            }
            assertTrue(store.load()!!.contentEquals(snapshot))

            // Tampering fails authentication; a subsequent valid save replaces it.
            val tampered = raw.clone()
            tampered[tampered.size - 1] =
                (tampered[tampered.size - 1].toInt() xor 0x5a).toByte()
            FileOutputStream(file).use { it.write(tampered) }
            try {
                store.load()
                fail("tampered snapshot accepted")
            } catch (_: Exception) {
            }
            store.save(snapshot)
            assertTrue(store.load()!!.contentEquals(snapshot))

            // AAD binds the snapshot to its file name; copied bytes fail authentication.
            File(context.filesDir, other.fileName).writeBytes(file.readBytes())
            try {
                other.load()
                fail("snapshot accepted under a different file name AAD")
            } catch (_: Exception) {
            }
            other.delete()

            // Missing Keystore key fails closed and never returns plaintext.
            assertTrue(MlsDevKeystore(keyAlias).deleteKey())
            try {
                store.load()
                fail("load succeeded without Keystore key")
            } catch (_: Exception) {
            }
            assertTrue(store.hasSnapshot())

            // Revocation purge removes both persisted snapshot and key.
            assertTrue(store.destroy())
            assertFalse(store.hasSnapshot())
            assertFalse(store.hasKey())
        } finally {
            store.destroy()
            other.destroy()
            file.delete()
            File(context.filesDir, otherFileName).delete()
        }
    }
}
