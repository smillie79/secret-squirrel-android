package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 6D journal-resilience matrix: interrupted replay, storage failures, corrupt
 * journals, Keystore key invalidation, identity deletion during pending
 * recovery, and repeated process termination during recovery.
 */
@RunWith(AndroidJUnit4::class)
class MlsDevJournalResilienceInstrumentedTest {
    private lateinit var context: Context
    private val base = System.nanoTime().toString()

    private data class IdentityFiles(
        val handle: String,
        val keyAlias: String,
        val state: String,
        val out: String,
        val inbox: String,
        val journal: String,
        val messages: String,
        val wipeMarker: String
    )

    private data class Harness(val alice: IdentityFiles, val bob: IdentityFiles)

    private fun identityFiles(prefix: String, handle: String, role: String): IdentityFiles {
        val state = "${prefix}_${role}_state.bin"
        return IdentityFiles(
            handle = handle,
            keyAlias = "${prefix}_${role}_key",
            state = state,
            out = "${prefix}_${role}_out.bin",
            inbox = "${prefix}_${role}_in.bin",
            journal = "$state.journal",
            messages = "$state.messages",
            wipeMarker = MlsDevMessaging.wipeMarkerName(state)
        )
    }

    private fun harness(prefix: String) = Harness(
        alice = identityFiles(prefix, "#res-alice", "alice"),
        bob = identityFiles(prefix, "#res-bob", "bob")
    )

    private fun open(files: IdentityFiles, faults: MlsDevFaults? = null) = MlsDevMessaging(
        context = context,
        handle = files.handle,
        identityEpoch = EPOCH,
        keyAlias = files.keyAlias,
        stateFileName = files.state,
        outboxFileName = files.out,
        inboxFileName = files.inbox,
        journalFileName = files.journal,
        messagesFileName = files.messages,
        faults = faults
    )

    private fun openAlice(h: Harness, faults: MlsDevFaults? = null) = open(h.alice, faults)
    private fun openBob(h: Harness, faults: MlsDevFaults? = null) = open(h.bob, faults)

    private fun deleteOne(files: IdentityFiles) {
        listOf(files.state, files.out, files.inbox, files.journal, files.messages, files.wipeMarker)
            .forEach { name ->
                listOf(name, "$name.bak", "$name.new").forEach {
                    File(context.filesDir, it).delete()
                }
            }
        MlsDevKeystore(files.keyAlias).deleteKey()
    }

    private fun deleteHarness(h: Harness) {
        deleteOne(h.alice)
        deleteOne(h.bob)
    }

    private fun expectCrashOpen(files: IdentityFiles, faults: MlsDevFaults) {
        try {
            val leaked = open(files, faults)
            leaked.close()
            fail("expected simulated crash during recovery")
        } catch (_: MlsDevSimulatedCrash) {
            // expected
        }
    }

    private fun expectMsgCrash(block: () -> Unit, message: String) {
        try {
            block()
            fail(message)
        } catch (_: MlsDevSimulatedCrash) {
            // expected
        }
    }

    private fun expectStorageFailure(block: () -> Unit, message: String) {
        try {
            block()
            fail(message)
        } catch (_: MlsDevSimulatedStorageFailure) {
            // expected
        }
    }

    private fun establish(h: Harness, aliceFaults: MlsDevFaults? = null, bobFaults: MlsDevFaults? = null):
        Pair<MlsDevMessaging, MlsDevMessaging> {
        val alice = openAlice(h, aliceFaults)
        val bob = openBob(h, bobFaults)
        try {
            val aliceId = alice.identity()
            val bobId = bob.identity()
            val pkg = bob.createKeyPackage()
            val start = alice.createGroup(pkg, bobId.handle, bobId.fingerprint)
            val welcome = alice.queueOutgoing(
                h.bob.handle, MlsDevEnvelope.KIND_WELCOME, start.welcome, aliceId.fingerprint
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

    private fun relayId(envelope: MlsDevEnvelope) = envelope.id.take(32)

    private fun assertNoFiles(files: IdentityFiles) {
        listOf(files.state, files.out, files.inbox, files.journal, files.messages)
            .forEach { name ->
                listOf(name, "$name.bak", "$name.new").forEach {
                    assertFalse("file still exists: $it", File(context.filesDir, it).exists())
                }
            }
        assertFalse(File(context.filesDir, files.wipeMarker).exists())
        assertFalse(MlsDevKeystore(files.keyAlias).hasKey())
    }

    private fun snapshot(files: IdentityFiles): Map<String, ByteArray?> =
        listOf(files.state, files.out, files.inbox, files.messages, files.journal)
            .associateWith { name ->
                File(context.filesDir, name).takeIf { it.isFile }?.readBytes()
            }

    private fun assertSnapshotUnchanged(files: IdentityFiles, before: Map<String, ByteArray?>) {
        before.forEach { (name, expected) ->
            val file = File(context.filesDir, name)
            if (expected == null) {
                assertFalse("unexpected file $name", file.exists())
            } else {
                assertTrue("missing file $name", file.isFile)
                assertArrayEquals("file changed: $name", expected, file.readBytes())
            }
        }
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
    }

    @After
    fun tearDown() {
        // Tests clean their own unique prefixes; nothing shared to remove.
    }

    private companion object {
        const val ALICE = "#res-alice"
        const val BOB = "#res-bob"
        const val EPOCH = 9L
        const val CYCLES_REPLAY = 100
        const val CYCLES_STORAGE = 120
        const val CYCLES_CORRUPT = 20
        const val CYCLES_KEY = 20
        const val CYCLES_WIPE = 20
        const val CYCLES_TERMINATE = 25
    }

    @Test
    fun interruptedJournalReplayReplaysExactlyOnce() {
        val h = harness("replay_$base")
        val aliceFaults = MlsDevFaults()
        val bobFaults = MlsDevFaults()
        val pair = establish(h, aliceFaults, bobFaults)
        var alice = pair.first
        val bob = pair.second
        try {
            repeat(CYCLES_REPLAY) { cycle ->
                val message = "interrupted-replay-$cycle".toByteArray()
                aliceFaults.arm(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
                expectMsgCrash({ alice.encryptAndQueue(BOB, message, "TOR") },
                    "expected commit crash before outbox append")
                alice.close()
                assertTrue(File(context.filesDir, h.alice.journal).exists())

                aliceFaults.arm(MlsDevCrashPoint.RECOVERY_AFTER_STATE_WRITE)
                expectCrashOpen(h.alice, aliceFaults)
                assertTrue(File(context.filesDir, h.alice.journal).exists())

                alice = openAlice(h, aliceFaults)
                assertFalse(File(context.filesDir, h.alice.journal).exists())
                val queued = alice.outboxEnvelopes()
                assertEquals(1, queued.size)
                val envelope = queued.single()
                assertEquals(MlsDevDeliveryState.QUEUED, alice.messageState(envelope.id))
                assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
                assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))

                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                assertTrue(drained.alreadyDelivered.isEmpty())
                assertTrue(bob.markRead(envelope.id))
                assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
                assertTrue(alice.markDelivered(envelope.id))
                assertTrue(alice.markRead(envelope.id))
                message.fill(0)
            }
            println("SS_JOURNAL_RESILIENCE_PASS scenario=interrupted_replay cycles=$CYCLES_REPLAY")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    @Test
    fun storageFailuresDuringCommitPreserveConsistency() {
        val h = harness("storage_$base")
        val aliceFaults = MlsDevFaults()
        val bobFaults = MlsDevFaults()
        val pair = establish(h, aliceFaults, bobFaults)
        var alice = pair.first
        var bob = pair.second
        val points = listOf(
            MlsDevStoragePoint.COMMIT_JOURNAL_WRITE,
            MlsDevStoragePoint.COMMIT_STATE_WRITE,
            MlsDevStoragePoint.COMMIT_OUTBOX_WRITE,
            MlsDevStoragePoint.COMMIT_MESSAGES_WRITE,
            MlsDevStoragePoint.COMMIT_JOURNAL_CLEAR,
            MlsDevStoragePoint.COMMIT_INBOX_WRITE
        )
        try {
            repeat(CYCLES_STORAGE) { cycle ->
                val target = points[cycle % points.size]
                val message = "storage-$target-$cycle".toByteArray()
                when (target) {
                    MlsDevStoragePoint.COMMIT_JOURNAL_WRITE -> {
                        aliceFaults.armStorage(target)
                        expectStorageFailure({ alice.encryptAndQueue(BOB, message, "TOR") },
                            "expected journal write failure")
                        alice.close()
                        alice = openAlice(h, aliceFaults)
                        assertTrue(File(context.filesDir, h.alice.journal).let { !it.exists() })
                        assertTrue(alice.outboxEnvelopes().isEmpty())
                        // Original state remains usable.
                        val probe = "storage-journal-recovered-$cycle".toByteArray()
                        val env = alice.encryptAndQueue(BOB, probe, "TOR")
                        assertTrue(alice.ackOutbox(env.id, relayId(env)))
                        assertEquals(1, bob.receive(listOf(env)))
                        val drained = bob.drainInbox()
                        assertPlaintext(probe, drained.messages.single())
                        assertTrue(bob.markRead(env.id))
                        probe.fill(0)
                    }
                    MlsDevStoragePoint.COMMIT_STATE_WRITE,
                    MlsDevStoragePoint.COMMIT_OUTBOX_WRITE,
                    MlsDevStoragePoint.COMMIT_MESSAGES_WRITE,
                    MlsDevStoragePoint.COMMIT_JOURNAL_CLEAR -> {
                        aliceFaults.armStorage(target)
                        expectStorageFailure({ alice.encryptAndQueue(BOB, message, "TOR") },
                            "expected $target failure")
                        alice.close()
                        assertTrue("journal should remain after $target",
                            File(context.filesDir, h.alice.journal).exists())
                        alice = openAlice(h, aliceFaults)
                        assertFalse(File(context.filesDir, h.alice.journal).exists())
                        val queued = alice.outboxEnvelopes()
                        assertEquals(1, queued.size)
                        val envelope = queued.single()
                        assertEquals(MlsDevDeliveryState.QUEUED, alice.messageState(envelope.id))
                        assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
                        assertEquals(1, bob.receive(listOf(envelope)))
                        val drained = bob.drainInbox()
                        assertEquals(1, drained.messages.size)
                        assertPlaintext(message, drained.messages.single())
                        assertTrue(drained.rejected.isEmpty())
                        assertTrue(bob.markRead(envelope.id))
                        assertTrue(alice.markDelivered(envelope.id))
                        assertTrue(alice.markRead(envelope.id))
                    }
                    MlsDevStoragePoint.COMMIT_INBOX_WRITE -> {
                        val env = alice.encryptAndQueue(BOB, message, "TOR")
                        assertTrue(alice.ackOutbox(env.id, relayId(env)))
                        assertEquals(1, bob.receive(listOf(env)))
                        bobFaults.armStorage(target)
                        expectStorageFailure({ bob.drainInbox() }, "expected inbox write failure")
                        bob.close()
                        assertTrue(File(context.filesDir, h.bob.journal).exists())
                        bob = openBob(h, bobFaults) // journal recovery restores inbox+ledger
                        assertFalse(File(context.filesDir, h.bob.journal).exists())
                        val pending = bob.pendingInbound().filter { it.envelopeId == env.id }
                        assertEquals(1, pending.size)
                        assertPlaintext(message, pending.single())
                        assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(env.id))
                        assertTrue(bob.drainInbox().messages.isEmpty())
                        assertTrue(bob.markRead(env.id))
                        assertEquals(MlsDevDeliveryState.READ, bob.messageState(env.id))
                        assertTrue(alice.markDelivered(env.id))
                        assertTrue(alice.markRead(env.id))
                    }
                    else -> error("unexpected storage point")
                }
                message.fill(0)
            }
            println("SS_JOURNAL_RESILIENCE_PASS scenario=storage_failures cycles=$CYCLES_STORAGE points=6")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    @Test
    fun corruptedOrTruncatedJournalFailsClosedWithoutMutation() {
        repeat(CYCLES_CORRUPT) { cycle ->
            val h = harness("corrupt_${base}_$cycle")
            val aliceFaults = MlsDevFaults()
            var pair: Pair<MlsDevMessaging, MlsDevMessaging>? = null
            try {
                val p = establish(h, aliceFaults)
                pair = p
                val message = "corrupt-journal-$cycle".toByteArray()
                aliceFaults.arm(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
                expectMsgCrash({ p.first.encryptAndQueue(BOB, message, "TOR") },
                    "expected pending journal")
                p.first.close()
                p.second.close()
                pair = null
                val journal = File(context.filesDir, h.alice.journal)
                assertTrue(journal.isFile)
                when (cycle % 4) {
                    0 -> {
                        val bytes = journal.readBytes()
                        journal.writeBytes(bytes.copyOf((bytes.size / 2).coerceAtLeast(1)))
                    }
                    1 -> journal.writeBytes(ByteArray(0))
                    2 -> {
                        val bytes = journal.readBytes()
                        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x5A).toByte()
                        journal.writeBytes(bytes)
                    }
                    else -> {
                        val sealed = MlsDevKeystore(h.alice.keyAlias).seal(
                            "{not-json".toByteArray(),
                            "ss-mls-dev-journal-v1:$ALICE".toByteArray()
                        )
                        journal.writeBytes(sealed)
                    }
                }
                val before = snapshot(h.alice)
                try {
                    val leaked = openAlice(h)
                    leaked.close()
                    fail("expected corrupt journal rejection")
                } catch (_: MlsDevJournalCorruptException) {
                    // fail closed
                }
                assertSnapshotUnchanged(h.alice, before)
                assertTrue(MlsDevKeystore(h.alice.keyAlias).hasKey())
                message.fill(0)
            } finally {
                pair?.let { runCatching { it.first.close() }; runCatching { it.second.close() } }
                deleteHarness(h)
            }
        }
        println("SS_JOURNAL_RESILIENCE_PASS scenario=corrupt_truncated_journal cycles=$CYCLES_CORRUPT")
    }

    @Test
    fun missingOrInvalidatedKeystoreKeyFailsClosed() {
        repeat(CYCLES_KEY) { cycle ->
            val h = harness("key_${base}_$cycle")
            var pair: Pair<MlsDevMessaging, MlsDevMessaging>? = null
            try {
                if (cycle % 2 == 0) {
                    val alice = openAlice(h)
                    alice.close()
                    val stateFile = File(context.filesDir, h.alice.state)
                    val before = stateFile.readBytes()
                    assertTrue(MlsDevKeystore(h.alice.keyAlias).deleteKey())
                    assertFalse(MlsDevKeystore(h.alice.keyAlias).hasKey())
                    try {
                        val leaked = openAlice(h)
                        leaked.close()
                        fail("expected missing Keystore key rejection")
                    } catch (_: MlsDevKeystoreUnavailableException) {
                        // fail closed
                    }
                    assertFalse(MlsDevKeystore(h.alice.keyAlias).hasKey())
                    assertArrayEquals(before, stateFile.readBytes())
                } else {
                    val aliceFaults = MlsDevFaults()
                    val p = establish(h, aliceFaults)
                    pair = p
                    aliceFaults.arm(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
                    expectMsgCrash({
                        p.first.encryptAndQueue(BOB, "key-invalidated-$cycle".toByteArray(), "TOR")
                    }, "expected pending journal")
                    p.first.close()
                    p.second.close()
                    pair = null
                    val before = snapshot(h.alice)
                    assertTrue(File(context.filesDir, h.alice.journal).isFile)
                    assertTrue(MlsDevKeystore(h.alice.keyAlias).deleteKey())
                    try {
                        val leaked = openAlice(h)
                        leaked.close()
                        fail("expected invalidated/missing Keystore key rejection")
                    } catch (_: MlsDevKeystoreUnavailableException) {
                        // fail closed without replacing key or replaying journal
                    }
                    assertFalse(MlsDevKeystore(h.alice.keyAlias).hasKey())
                    assertSnapshotUnchanged(h.alice, before)
                }
            } finally {
                pair?.let { runCatching { it.first.close() }; runCatching { it.second.close() } }
                deleteHarness(h)
            }
        }
        println("SS_JOURNAL_RESILIENCE_PASS scenario=keystore_invalidation cycles=$CYCLES_KEY")
    }

    @Test
    fun identityDeletionWhileRecoveryPendingDoesNotResurrectMessages() {
        repeat(CYCLES_WIPE) { cycle ->
            val h = harness("wipe_${base}_$cycle")
            val aliceFaults = MlsDevFaults()
            var pair: Pair<MlsDevMessaging, MlsDevMessaging>? = null
            try {
                val p = establish(h, aliceFaults)
                pair = p
                val oldFingerprint = p.first.identity().fingerprint
                aliceFaults.arm(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
                expectMsgCrash({
                    p.first.encryptAndQueue(BOB, "wipe-pending-$cycle".toByteArray(), "TOR")
                }, "expected pending recovery journal")
                p.first.close()
                p.second.close()
                pair = null
                assertTrue(File(context.filesDir, h.alice.journal).isFile)
                val mode = cycle % 4
                if (mode == 0) {
                    MlsDevMessaging.wipeIdentity(
                        context, ALICE, h.alice.keyAlias, h.alice.state, h.alice.out,
                        h.alice.inbox, h.alice.journal, h.alice.messages
                    )
                } else {
                    val wipeFaults = MlsDevFaults()
                    wipeFaults.arm(
                        when (mode) {
                            1 -> MlsDevCrashPoint.WIPE_AFTER_JOURNAL_DELETE
                            2 -> MlsDevCrashPoint.WIPE_AFTER_DATA_FILES_DELETE
                            else -> MlsDevCrashPoint.WIPE_AFTER_KEY_DELETE
                        }
                    )
                    expectMsgCrash({
                        MlsDevMessaging.wipeIdentity(
                            context, ALICE, h.alice.keyAlias, h.alice.state, h.alice.out,
                            h.alice.inbox, h.alice.journal, h.alice.messages, faults = wipeFaults
                        )
                    }, "expected interrupted wipe")
                    assertTrue(File(context.filesDir, h.alice.wipeMarker).exists())
                    try {
                        val leaked = openAlice(h)
                        leaked.close()
                        fail("open must fail closed while wipe is pending")
                    } catch (_: MlsDevWipePendingException) {
                        // fail closed; no recovery replay
                    }
                    MlsDevMessaging.wipeIdentity(
                        context, ALICE, h.alice.keyAlias, h.alice.state, h.alice.out,
                        h.alice.inbox, h.alice.journal, h.alice.messages
                    )
                }
                assertNoFiles(h.alice)
                val fresh = openAlice(h)
                try {
                    assertNotEquals(oldFingerprint, fresh.identity().fingerprint)
                    assertTrue(fresh.outboxEnvelopes().isEmpty())
                    assertTrue(fresh.messageStatuses().isEmpty())
                    assertTrue(fresh.pendingInbound().isEmpty())
                    assertFalse(File(context.filesDir, h.alice.journal).exists())
                } finally {
                    fresh.close()
                }
            } finally {
                pair?.let { runCatching { it.first.close() }; runCatching { it.second.close() } }
                deleteHarness(h)
            }
        }
        println("SS_JOURNAL_RESILIENCE_PASS scenario=identity_wipe_during_pending_recovery cycles=$CYCLES_WIPE")
    }

    @Test
    fun repeatedProcessTerminationDuringRecoveryCompletesOnce() {
        val h = harness("terminate_$base")
        val aliceFaults = MlsDevFaults()
        val bobFaults = MlsDevFaults()
        val pair = establish(h, aliceFaults, bobFaults)
        var alice = pair.first
        val bob = pair.second
        val recoveryPoints = listOf(
            MlsDevCrashPoint.RECOVERY_AFTER_STATE_WRITE,
            MlsDevCrashPoint.RECOVERY_AFTER_OUTBOX_WRITE,
            MlsDevCrashPoint.RECOVERY_AFTER_INBOX_WRITE,
            MlsDevCrashPoint.RECOVERY_BEFORE_JOURNAL_CLEAR
        )
        try {
            repeat(CYCLES_TERMINATE) { cycle ->
                val message = "repeated-termination-$cycle".toByteArray()
                aliceFaults.arm(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
                expectMsgCrash({ alice.encryptAndQueue(BOB, message, "TOR") },
                    "expected pending journal")
                alice.close()
                recoveryPoints.forEach { point ->
                    aliceFaults.arm(point)
                    expectCrashOpen(h.alice, aliceFaults)
                    assertTrue("journal must remain after $point",
                        File(context.filesDir, h.alice.journal).exists())
                }
                alice = openAlice(h, aliceFaults)
                assertFalse(File(context.filesDir, h.alice.journal).exists())
                val envelope = alice.outboxEnvelopes().single()
                assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())
                // Duplicate delivery after recovery does not create a second entry.
                assertEquals(1, bob.receive(listOf(envelope)))
                val duplicate = bob.drainInbox()
                assertTrue(duplicate.messages.isEmpty())
                assertEquals(listOf(envelope.id), duplicate.alreadyDelivered)
                assertEquals(
                    1,
                    bob.messageStatuses().count { it.envelopeId == envelope.id }
                )
                assertTrue(bob.markRead(envelope.id))
                assertTrue(alice.markDelivered(envelope.id))
                assertTrue(alice.markRead(envelope.id))
                message.fill(0)
            }
            println("SS_JOURNAL_RESILIENCE_PASS scenario=repeated_process_termination cycles=$CYCLES_TERMINATE terminations=${CYCLES_TERMINATE * recoveryPoints.size}")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }
}
