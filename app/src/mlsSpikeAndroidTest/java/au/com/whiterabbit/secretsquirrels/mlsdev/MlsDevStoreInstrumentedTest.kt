package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import au.com.whiterabbit.secretsquirrels.mls.FfiException
import au.com.whiterabbit.secretsquirrels.mls.ffiProtocolInfo
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MlsDevStoreInstrumentedTest {
    private lateinit var context: Context
    private val suffix = System.nanoTime().toString()
    private val keyAlias = "ss_mls_dev_test_key_$suffix"
    private val bobKeyAlias = "ss_mls_dev_test_key_bob_$suffix"
    private val aliceFile = "ss_mls_dev_test_alice_$suffix.bin"
    private val bobFile = "ss_mls_dev_test_bob_$suffix.bin"
    private val tamperFile = "ss_mls_dev_test_tamper_$suffix.bin"
    private val swapFile = "ss_mls_dev_test_swap_$suffix.bin"
    private val aliceStore by lazy {
        MlsDevStore(context, "#dev-alice", aliceFile, keyAlias)
    }
    private val bobStore by lazy {
        MlsDevStore(context, "#dev-bob", bobFile, bobKeyAlias)
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        cleanup()
    }

    @After
    fun tearDown() {
        cleanup()
    }

    private fun cleanup() {
        listOf(aliceFile, bobFile, tamperFile, swapFile).forEach { name ->
            File(context.filesDir, name).delete()
            File(context.filesDir, "$name.bak").delete()
            File(context.filesDir, "$name.new").delete()
            File(context.filesDir, MlsDevStore.setupMarkerName(name)).delete()
        }
        MlsDevKeystore(keyAlias).deleteKey()
        MlsDevKeystore(bobKeyAlias).deleteKey()
    }

    @Test
    fun openMlsStateIsKeystoreSealedAndSurvivesReload() {
        var alice = aliceStore.loadOrCreate()
        var bob = bobStore.loadOrCreate()
        try {
            val aliceId = alice.identity()
            val bobId = bob.identity()
            assertEquals("#dev-alice", aliceId.handle)
            assertEquals("#dev-bob", bobId.handle)
            assertEquals(64, aliceId.fingerprint.length)
            assertEquals(64, bobId.fingerprint.length)
            assertTrue(aliceStore.hasKeystoreKey())

            val bobKeyPackage = bob.createKeyPackage()
            val start = alice.createGroup(bobKeyPackage, bobId.handle, bobId.fingerprint)
            val bobSnapshot = bob.joinGroup(start.welcome, aliceId.handle, aliceId.fingerprint)
            val aliceSnapshot = alice.snapshot()
            assertEquals(aliceSnapshot.groupId, bobSnapshot.groupId)
            assertEquals(aliceSnapshot.epoch, bobSnapshot.epoch)
            assertEquals(2, bobSnapshot.members.size)

            val aliceSafety = alice.safetyNumber(bobId)
            val bobSafety = bob.safetyNumber(aliceId)
            assertEquals(aliceSafety, bobSafety)
            assertEquals(60, aliceSafety.length)

            val canary = "SS-MLS-STATE-CANARY-91ab"
            val first = "before encrypted reload $canary".toByteArray()
            assertArrayEquals(first, bob.decrypt(alice.encrypt(first)))
            val reply = "reply before encrypted reload".toByteArray()
            assertArrayEquals(reply, alice.decrypt(bob.encrypt(reply)))

            aliceStore.save(alice)
            bobStore.save(bob)

            val aliceDisk = File(context.filesDir, aliceFile).readBytes()
            val bobDisk = File(context.filesDir, bobFile).readBytes()
            assertTrue(aliceDisk.isNotEmpty())
            assertTrue(bobDisk.isNotEmpty())
            assertTrue(aliceDisk.size < 8 * 1024 * 1024)
            val aliceDiskText = String(aliceDisk, Charsets.ISO_8859_1)
            assertFalse(aliceDiskText.contains("#dev-alice"))
            assertFalse(aliceDiskText.contains("ss-mls-spike-state-v1"))
            assertFalse(aliceDiskText.contains(canary))
            val bobDiskText = String(bobDisk, Charsets.ISO_8859_1)
            assertFalse(bobDiskText.contains("#dev-bob"))
            assertFalse(bobDiskText.contains("ss-mls-spike-state-v1"))

            // Tampering and handle/AAD swapping must be rejected before import.
            val tampered = aliceDisk.copyOf()
            tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 1).toByte()
            File(context.filesDir, tamperFile).writeBytes(tampered)
            var tamperRejected = false
            try {
                MlsDevStore(context, "#dev-alice", tamperFile, keyAlias).loadOrCreate()
            } catch (_: Exception) {
                tamperRejected = true
            }
            assertTrue("tampered state must be rejected", tamperRejected)

            File(context.filesDir, swapFile).writeBytes(aliceDisk)
            var swapRejected = false
            try {
                MlsDevStore(context, "#dev-bob", swapFile, keyAlias).loadOrCreate()
            } catch (_: Exception) {
                swapRejected = true
            }
            assertTrue("state copied to another handle must be rejected", swapRejected)

            alice.close()
            bob.close()
            alice = aliceStore.loadOrCreate()
            bob = bobStore.loadOrCreate()

            assertEquals(aliceId.fingerprint, alice.identity().fingerprint)
            assertEquals(bobId.fingerprint, bob.identity().fingerprint)
            assertEquals(aliceSnapshot.groupId, alice.snapshot().groupId)
            assertEquals(aliceSnapshot.epoch, alice.snapshot().epoch)
            assertEquals(bobSnapshot.groupId, bob.snapshot().groupId)
            assertEquals(bobSnapshot.epoch, bob.snapshot().epoch)

            val afterReload = "after encrypted reload".toByteArray()
            assertArrayEquals(afterReload, bob.decrypt(alice.encrypt(afterReload)))
            val afterReply = "reply after encrypted reload".toByteArray()
            assertArrayEquals(afterReply, alice.decrypt(bob.encrypt(afterReply)))

            val replayCheck = "replay after encrypted reload".toByteArray()
            val replayCiphertext = alice.encrypt(replayCheck)
            assertArrayEquals(replayCheck, bob.decrypt(replayCiphertext))
            var replayRejected = false
            try {
                bob.decrypt(replayCiphertext)
            } catch (_: FfiException) {
                replayRejected = true
            }
            assertTrue("replayed ciphertext must be rejected after reload", replayRejected)

            val info = ffiProtocolInfo()
            assertTrue(info.contains("mls=0.9.2"))
            assertTrue(info.contains("ss-mls-spike-v1"))
            println(
                "SS_MLS_DEV_STORE_PASS group=${start.groupId.take(12)} " +
                    "sealedBytes=${aliceDisk.size} protocol=$info"
            )
        } finally {
            alice.close()
            bob.close()
        }
    }

    @Test
    fun missingStateFileWithExistingKeyFailsClosedInsteadOfNewIdentity() {
        val original = aliceStore.loadOrCreate()
        val fingerprint = original.identity().fingerprint
        original.close()
        assertTrue(aliceStore.hasKeystoreKey())

        val stateFile = File(context.filesDir, aliceFile)
        assertTrue(stateFile.delete())
        var rejected = false
        try {
            aliceStore.loadOrCreate()
        } catch (_: MlsDevStateMissingException) {
            rejected = true
        }
        assertTrue("missing state with existing key must fail closed", rejected)
        assertFalse("must not create a new identity state file", stateFile.exists())
        assertTrue("existing key must remain for recovery", aliceStore.hasKeystoreKey())
        assertEquals(64, fingerprint.length)
    }

    @Test
    fun interruptedFirstSetupStartsAgainInsteadOfLockingOut() {
        val faults = MlsDevFaults()
        val store = MlsDevStore(context, "#dev-alice", aliceFile, keyAlias, faults)
        val marker = File(context.filesDir, MlsDevStore.setupMarkerName(aliceFile))
        val stateFile = File(context.filesDir, aliceFile)

        // Stop after the key exists but before the state is on disk.
        faults.armStorage(MlsDevStoragePoint.COMMIT_STATE_WRITE)
        var interrupted = false
        try {
            store.loadOrCreate().close()
        } catch (_: MlsDevSimulatedStorageFailure) {
            interrupted = true
        }
        assertTrue(interrupted)
        assertTrue("key was created", store.hasKeystoreKey())
        assertFalse("state was not saved", store.exists())
        assertTrue("marker records the unfinished setup", marker.exists())

        val created = store.loadOrCreate()
        val fingerprint = created.identity().fingerprint
        created.close()
        assertFalse("marker is removed once setup finishes", marker.exists())

        // Stop after the state is saved but before the marker is removed: same identity.
        marker.writeText("ss-mls-dev-setup-v1\n")
        val reopened = store.loadOrCreate()
        assertEquals(fingerprint, reopened.identity().fingerprint)
        reopened.close()
        assertFalse(marker.exists())

        // A finished identity that later loses its state must still fail closed.
        assertTrue(stateFile.delete())
        var rejected = false
        try {
            store.loadOrCreate().close()
        } catch (_: MlsDevStateMissingException) {
            rejected = true
        }
        assertTrue(rejected)
        assertFalse(stateFile.exists())
    }
}
