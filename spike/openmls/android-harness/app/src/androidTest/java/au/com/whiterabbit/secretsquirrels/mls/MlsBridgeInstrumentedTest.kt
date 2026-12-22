package au.com.whiterabbit.secretsquirrels.mls

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MlsBridgeInstrumentedTest {
    @Test
    fun twoClientsExchangeEncryptedMessagesThroughUniFfi() {
        val alice = MlsFfiClient("#bridge-alice")
        val bob = MlsFfiClient("#bridge-bob")
        try {
            val aliceId = alice.identity()
            val bobId = bob.identity()
            assertEquals("#bridge-alice", aliceId.handle)
            assertEquals("#bridge-bob", bobId.handle)
            assertEquals(64, aliceId.fingerprint.length)
            assertEquals(64, bobId.fingerprint.length)

            val keyPackage = bob.createKeyPackage()
            assertTrue(keyPackage.isNotEmpty())
            val inspected = ffiInspectKeyPackage(keyPackage)
            assertEquals(bobId.handle, inspected.handle)
            assertEquals(bobId.fingerprint, inspected.fingerprint)

            val start = alice.createGroup(keyPackage, bobId.handle, bobId.fingerprint)
            assertTrue(start.commit.isNotEmpty())
            assertTrue(start.welcome.isNotEmpty())
            val bobSnapshot = bob.joinGroup(start.welcome, aliceId.handle, aliceId.fingerprint)
            val aliceSnapshot = alice.snapshot()
            assertEquals(aliceSnapshot.groupId, bobSnapshot.groupId)
            assertEquals(aliceSnapshot.epoch, bobSnapshot.epoch)
            assertEquals(2, bobSnapshot.members.size)

            val aliceSafety = alice.safetyNumber(bobId)
            val bobSafety = bob.safetyNumber(aliceId)
            assertEquals(aliceSafety, bobSafety)
            assertEquals(60, aliceSafety.length)
            assertTrue(aliceSafety.all { it.isDigit() })

            val plaintext = "hello from Kotlin UniFFI — SS-PLAINTEXT-CANARY-bridge-71c2".toByteArray()
            val ciphertext = alice.encrypt(plaintext)
            val rawCiphertext = String(ciphertext, Charsets.ISO_8859_1)
            assertFalse(rawCiphertext.contains("SS-PLAINTEXT-CANARY-bridge-71c2"))
            assertArrayEquals(plaintext, bob.decrypt(ciphertext))

            val reply = "reply from Bob over MLS".toByteArray()
            assertArrayEquals(reply, alice.decrypt(bob.encrypt(reply)))

            val tampered = ciphertext.copyOf()
            tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 1).toByte()
            var tamperRejected = false
            try {
                bob.decrypt(tampered)
            } catch (_: FfiException) {
                tamperRejected = true
            }
            assertTrue("tampered ciphertext must be rejected", tamperRejected)

            var replayRejected = false
            try {
                bob.decrypt(ciphertext)
            } catch (_: FfiException) {
                replayRejected = true
            }
            assertTrue("replayed ciphertext must be rejected", replayRejected)

            val info = ffiProtocolInfo()
            assertTrue(info.contains("mls=0.9.2"))
            assertTrue(info.contains("ss-mls-spike-v1"))
            println(
                "SS_MLS_BRIDGE_PASS $info group=${start.groupId.take(12)} " +
                    "epochs=${aliceSnapshot.epoch} safetyDigits=${aliceSafety.length}"
            )
        } finally {
            alice.close()
            bob.close()
        }
    }
}
