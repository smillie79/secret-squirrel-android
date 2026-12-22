package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Development-only crash-injection matrix. Each test performs 100 consecutive
 * failure/recovery cycles at one persistence boundary using real Android
 * Keystore-sealed MLS state and queues. Simulated crashes throw after the
 * boundary and abandon the in-memory session; recovery always starts from disk.
 */
@RunWith(AndroidJUnit4::class)
class MlsDevCrashRecoveryInstrumentedTest {
    private lateinit var context: Context
    private val suffix = System.nanoTime().toString()
    private val aliceKeyAlias = "ss_mls_crash_key_alice_$suffix"
    private val bobKeyAlias = "ss_mls_crash_key_bob_$suffix"

    private val aliceState = "ss_mls_crash_alice_state_$suffix.bin"
    private val aliceOut = "ss_mls_crash_alice_out_$suffix.bin"
    private val aliceIn = "ss_mls_crash_alice_in_$suffix.bin"
    private val aliceJournal = "$aliceState.journal"
    private val aliceMessages = "$aliceState.messages"
    private val aliceWipeMarker = MlsDevMessaging.wipeMarkerName(aliceState)

    private val bobState = "ss_mls_crash_bob_state_$suffix.bin"
    private val bobOut = "ss_mls_crash_bob_out_$suffix.bin"
    private val bobIn = "ss_mls_crash_bob_in_$suffix.bin"
    private val bobJournal = "$bobState.journal"
    private val bobMessages = "$bobState.messages"
    private val bobWipeMarker = MlsDevMessaging.wipeMarkerName(bobState)

    private val allFiles = listOf(
        aliceState, aliceOut, aliceIn, aliceJournal, aliceMessages, aliceWipeMarker,
        bobState, bobOut, bobIn, bobJournal, bobMessages, bobWipeMarker
    )

    private companion object {
        const val CYCLES = 100
        const val ALICE = "#crash-alice"
        const val BOB = "#crash-bob"
        const val EPOCH = 7L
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
        allFiles.forEach { name ->
            File(context.filesDir, name).delete()
            File(context.filesDir, "$name.bak").delete()
            File(context.filesDir, "$name.new").delete()
        }
        MlsDevKeystore(aliceKeyAlias).deleteKey()
        MlsDevKeystore(bobKeyAlias).deleteKey()
    }

    private fun openAlice(faults: MlsDevFaults? = null) = MlsDevMessaging(
        context = context,
        handle = ALICE,
        identityEpoch = EPOCH,
        keyAlias = aliceKeyAlias,
        stateFileName = aliceState,
        outboxFileName = aliceOut,
        inboxFileName = aliceIn,
        journalFileName = aliceJournal,
        faults = faults
    )

    private fun openBob(faults: MlsDevFaults? = null) = MlsDevMessaging(
        context = context,
        handle = BOB,
        identityEpoch = EPOCH,
        keyAlias = bobKeyAlias,
        stateFileName = bobState,
        outboxFileName = bobOut,
        inboxFileName = bobIn,
        journalFileName = bobJournal,
        faults = faults
    )

    private data class Pair(val alice: MlsDevMessaging, val bob: MlsDevMessaging)

    /** Creates a pair with a joined MLS group and empty queues. */
    private fun establishPair(faults: MlsDevFaults? = null): Pair {
        val alice = openAlice(faults)
        val bob = openBob(faults)
        try {
            val aliceId = alice.identity()
            val bobId = bob.identity()
            val keyPackage = bob.createKeyPackage()
            val start = alice.createGroup(keyPackage, bobId.handle, bobId.fingerprint)
            val welcome = alice.queueOutgoing(
                BOB,
                MlsDevEnvelope.KIND_WELCOME,
                start.welcome,
                aliceId.fingerprint
            )
            assertTrue(alice.ackOutbox(welcome.id))
            assertEquals(1, bob.receive(listOf(welcome)))
            val joined = bob.drainInbox()
            assertEquals(listOf(start.groupId), joined.joinedGroups)
            assertTrue(joined.messages.isEmpty())
            assertTrue(joined.rejected.isEmpty())
            return Pair(alice, bob)
        } catch (error: Throwable) {
            alice.close()
            bob.close()
            throw error
        }
    }

    private fun assertPlaintext(expected: ByteArray, actual: MlsDevMessaging.DecryptedMessage) {
        try {
            assertArrayEquals(expected, actual.plaintext)
        } finally {
            actual.plaintext.fill(0)
        }
    }

    private class FakeIdempotentRelay {
        private val acceptedByEnvelope = HashMap<String, String>()
        var duplicateAccepts = 0

        val uniqueAccepted: Int get() = acceptedByEnvelope.size

        fun accept(envelope: MlsDevEnvelope): String {
            acceptedByEnvelope[envelope.id]?.let {
                duplicateAccepts++
                return it
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(envelope.id.toByteArray(Charsets.UTF_8) + envelope.ciphertext)
            val id = digest.copyOf(16).joinToString("") { "%02x".format(it) }
            acceptedByEnvelope[envelope.id] = id
            return id
        }
    }

    @Test
    fun beforeMlsStateSaveKeepsOriginalStateRecoverable() {
        val faults = MlsDevFaults()
        val pair = establishPair(faults)
        var alice = pair.alice
        val bob = pair.bob
        try {
            val fingerprint = alice.identity().fingerprint
            val groupId = alice.snapshot().groupId
            val safety = alice.safetyNumber(bob.identity())
            repeat(CYCLES) { cycle ->
                val lost = "crash-before-state-save-$cycle".toByteArray()
                faults.arm(MlsDevCrashPoint.BEFORE_MLS_STATE_SAVE)
                try {
                    alice.encryptAndQueue(BOB, lost, "TOR")
                    fail("expected simulated crash before MLS state save")
                } catch (_: MlsDevSimulatedCrash) {
                    // expected
                } finally {
                    lost.fill(0)
                }
                alice.close()
                alice = openAlice(faults)
                assertEquals(fingerprint, alice.identity().fingerprint)
                assertEquals(groupId, alice.snapshot().groupId)
                assertEquals(safety, alice.safetyNumber(bob.identity()))
                assertTrue(alice.outboxEnvelopes().isEmpty())
                assertFalse(File(context.filesDir, aliceJournal).exists())

                val probe = "recovery-before-state-save-probe-$cycle".toByteArray()
                val envelope = alice.encryptAndQueue(BOB, probe, "TOR")
                assertTrue(alice.ackOutbox(envelope.id))
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(probe, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                probe.fill(0)
            }
            println("SS_CRASH_RECOVERY_PASS scenario=before_mls_state_save cycles=$CYCLES")
        } finally {
            runCatching { alice.close() }
            bob.close()
        }
    }

    @Test
    fun afterMlsSaveBeforeQueueAppendPreservesMessage() {
        val faults = MlsDevFaults()
        val pair = establishPair(faults)
        var alice = pair.alice
        val bob = pair.bob
        try {
            repeat(CYCLES) { cycle ->
                val message = "crash-after-state-save-$cycle".toByteArray()
                faults.arm(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
                try {
                    alice.encryptAndQueue(BOB, message, "TOR")
                    fail("expected simulated crash after MLS state save")
                } catch (_: MlsDevSimulatedCrash) {
                    // expected
                }
                alice.close()
                alice = openAlice(faults) // journal recovery completes the queue append
                val queued = alice.outboxEnvelopes()
                assertEquals(1, queued.size)
                val envelope = queued.single()
                assertEquals("TOR", envelope.route)
                assertFalse(File(context.filesDir, aliceJournal).exists())
                assertTrue(alice.ackOutbox(envelope.id))
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                message.fill(0)
            }
            println("SS_CRASH_RECOVERY_PASS scenario=after_mls_save_before_queue_append cycles=$CYCLES")
        } finally {
            runCatching { alice.close() }
            bob.close()
        }
    }

    @Test
    fun afterQueueAppendBeforeTransmissionSurvivesRestart() {
        val faults = MlsDevFaults()
        val pair = establishPair(faults)
        var alice = pair.alice
        val bob = pair.bob
        try {
            repeat(CYCLES) { cycle ->
                val message = "crash-after-queue-append-$cycle".toByteArray()
                faults.arm(MlsDevCrashPoint.AFTER_QUEUE_APPEND_BEFORE_TRANSMISSION)
                try {
                    alice.encryptAndQueue(BOB, message, "TOR")
                    fail("expected simulated crash after queue append")
                } catch (_: MlsDevSimulatedCrash) {
                    // expected
                }
                alice.close()
                alice = openAlice(faults)
                val queued = alice.outboxEnvelopes()
                assertEquals(1, queued.size)
                val envelope = queued.single()
                assertFalse(File(context.filesDir, aliceJournal).exists())
                assertTrue(alice.ackOutbox(envelope.id))
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                message.fill(0)
            }
            println("SS_CRASH_RECOVERY_PASS scenario=after_queue_append_before_transmission cycles=$CYCLES")
        } finally {
            runCatching { alice.close() }
            bob.close()
        }
    }

    @Test
    fun afterRelayAcceptanceBeforeLocalAckRetriesIdempotently() {
        val pair = establishPair()
        var alice = pair.alice
        val bob = pair.bob
        val relay = FakeIdempotentRelay()
        try {
            repeat(CYCLES) { cycle ->
                val message = "crash-after-relay-accept-$cycle".toByteArray()
                val envelope = alice.encryptAndQueue(BOB, message, "TOR")
                val acceptedId = relay.accept(envelope)
                assertTrue(acceptedId.matches(Regex("[0-9a-f]{32}")))
                // Simulated crash after relay acceptance and before ackOutbox.
                alice.close()
                alice = openAlice()
                val pending = alice.outboxEnvelopes()
                assertEquals(1, pending.size)
                assertEquals(envelope.id, pending.single().id)
                val retryId = relay.accept(pending.single())
                assertEquals(acceptedId, retryId)
                assertTrue(alice.ackOutbox(envelope.id))
                assertTrue(alice.outboxEnvelopes().isEmpty())
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                message.fill(0)
            }
            assertEquals(CYCLES, relay.uniqueAccepted)
            assertEquals(CYCLES, relay.duplicateAccepts)
            println("SS_CRASH_RECOVERY_PASS scenario=after_relay_accept_before_ack cycles=$CYCLES")
        } finally {
            runCatching { alice.close() }
            bob.close()
        }
    }

    @Test
    fun afterDecryptionBeforeInboxUpdateDoesNotDuplicate() {
        val faults = MlsDevFaults()
        val pair = establishPair(faults)
        val alice = pair.alice
        var bob = pair.bob
        try {
            repeat(CYCLES) { cycle ->
                val message = "crash-after-decrypt-$cycle".toByteArray()
                val envelope = alice.encryptAndQueue(BOB, message, "TOR")
                assertTrue(alice.ackOutbox(envelope.id))
                assertEquals(1, bob.receive(listOf(envelope)))
                faults.arm(MlsDevCrashPoint.AFTER_DECRYPT_BEFORE_INBOX_UPDATE)
                try {
                    bob.drainInbox()
                    fail("expected simulated crash after decryption")
                } catch (_: MlsDevSimulatedCrash) {
                    // expected; plaintext was never returned to the UI
                }
                bob.close()
                bob = openBob(faults) // journal recovery applies MLS state + inbox removal
                val recovered = bob.drainInbox()
                assertTrue(recovered.messages.isEmpty())
                assertTrue(recovered.rejected.isEmpty())
                assertFalse(File(context.filesDir, bobJournal).exists())
                // 6E: the decrypted message is durably recovered as undisplayed
                // exactly once, then transitions to READ without duplication.
                val pending = bob.pendingInbound()
                assertEquals(1, pending.size)
                assertEquals(envelope.id, pending.single().envelopeId)
                assertPlaintext(message, pending.single())
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
                assertTrue(bob.markRead(envelope.id))
                assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
                assertTrue(bob.pendingInbound().isEmpty())

                val fresh = "recovery-after-decrypt-probe-$cycle".toByteArray()
                val freshEnvelope = alice.encryptAndQueue(BOB, fresh, "TOR")
                assertTrue(alice.ackOutbox(freshEnvelope.id))
                assertEquals(1, bob.receive(listOf(freshEnvelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(fresh, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                assertTrue(bob.markRead(freshEnvelope.id))
                fresh.fill(0)
                message.fill(0)
            }
            println("SS_CRASH_RECOVERY_PASS scenario=after_decrypt_before_inbox_update cycles=$CYCLES")
        } finally {
            alice.close()
            runCatching { bob.close() }
        }
    }

    @Test
    fun afterRemoteAcknowledgementLeavesConsistentLocalState() {
        val faults = MlsDevFaults()
        val pair = establishPair(faults)
        var alice = pair.alice
        val bob = pair.bob
        val relay = FakeIdempotentRelay()
        try {
            repeat(CYCLES) { cycle ->
                val message = "crash-after-ack-$cycle".toByteArray()
                val envelope = alice.encryptAndQueue(BOB, message, "TOR")
                relay.accept(envelope)
                faults.arm(MlsDevCrashPoint.AFTER_REMOTE_ACK)
                try {
                    alice.ackOutbox(envelope.id)
                    fail("expected simulated crash after acknowledgement")
                } catch (_: MlsDevSimulatedCrash) {
                    // expected; outbox removal already persisted
                }
                alice.close()
                alice = openAlice(faults)
                assertTrue(alice.outboxEnvelopes().isEmpty())
                assertFalse(File(context.filesDir, aliceJournal).exists())
                assertFalse(alice.ackOutbox(envelope.id))
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                message.fill(0)
            }
            assertEquals(CYCLES, relay.uniqueAccepted)
            assertEquals(0, relay.duplicateAccepts)
            println("SS_CRASH_RECOVERY_PASS scenario=after_remote_acknowledgement cycles=$CYCLES")
        } finally {
            runCatching { alice.close() }
            bob.close()
        }
    }
}
