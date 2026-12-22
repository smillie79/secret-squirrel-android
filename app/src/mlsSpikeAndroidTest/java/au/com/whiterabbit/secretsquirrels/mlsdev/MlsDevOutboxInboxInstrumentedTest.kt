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

@RunWith(AndroidJUnit4::class)
class MlsDevOutboxInboxInstrumentedTest {
    private lateinit var context: Context
    private val suffix = System.nanoTime().toString()
    private val aliceKeyAlias = "ss_mls_dev_queue_key_alice_$suffix"
    private val bobKeyAlias = "ss_mls_dev_queue_key_bob_$suffix"
    private val aliceState = "ss_mls_dev_q_alice_state_$suffix.bin"
    private val aliceOutbox = "ss_mls_dev_q_alice_out_$suffix.bin"
    private val aliceInbox = "ss_mls_dev_q_alice_in_$suffix.bin"
    private val bobState = "ss_mls_dev_q_bob_state_$suffix.bin"
    private val bobOutbox = "ss_mls_dev_q_bob_out_$suffix.bin"
    private val bobInbox = "ss_mls_dev_q_bob_in_$suffix.bin"
    private val aliceJournal = "$aliceState.journal"
    private val aliceMessages = "$aliceState.messages"
    private val bobJournal = "$bobState.journal"
    private val bobMessages = "$bobState.messages"
    private val allFiles = listOf(
        aliceState, aliceOutbox, aliceInbox, aliceJournal, aliceMessages,
        MlsDevMessaging.wipeMarkerName(aliceState),
        bobState, bobOutbox, bobInbox, bobJournal, bobMessages,
        MlsDevMessaging.wipeMarkerName(bobState)
    )

    private companion object {
        const val ALICE = "#queue-alice"
        const val BOB = "#queue-bob"
        const val CANARY = "SS-OUTBOX-CANARY-4c1d"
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

    private fun newAlice(epoch: Long = 1L) = MlsDevMessaging(
        context, ALICE, epoch, aliceKeyAlias, aliceState, aliceOutbox, aliceInbox
    )

    private fun newBob(epoch: Long = 1L) = MlsDevMessaging(
        context, BOB, epoch, bobKeyAlias, bobState, bobOutbox, bobInbox
    )

    private fun expectStaleEpoch(block: () -> Unit) {
        try {
            block()
            fail("expected StaleIdentityEpochException")
        } catch (_: StaleIdentityEpochException) {
            // expected
        }
    }

    @Test
    fun offlineQueueDrainsAfterColdRestartWithReplayAndEpochChecks() {
        lateinit var start: au.com.whiterabbit.secretsquirrels.mls.FfiGroupStart
        val m1 = "offline one $CANARY".toByteArray()
        val m2 = "offline two $CANARY".toByteArray()

        // Session 1: establish group, queue Welcome + two app messages offline.
        val alice1 = newAlice(1L)
        val bob1 = newBob(1L)
        val aliceId = alice1.identity()
        val bobId = bob1.identity()
        val bobKeyPackage = bob1.createKeyPackage()
        start = alice1.createGroup(bobKeyPackage, bobId.handle, bobId.fingerprint)
        val welcome = alice1.queueOutgoing(
            BOB, MlsDevEnvelope.KIND_WELCOME, start.welcome, aliceId.fingerprint
        )
        val e1 = alice1.encryptAndQueue(BOB, m1)
        val e2 = alice1.encryptAndQueue(BOB, m2)
        try {
            val outgoing = alice1.outboxEnvelopes()
            assertEquals(listOf(welcome.id, e1.id, e2.id), outgoing.map { it.id })
            assertEquals(3, bob1.receive(outgoing))
            assertEquals(0, bob1.receive(outgoing))
            val inboxRaw = String(
                File(context.filesDir, bobInbox).readBytes(),
                Charsets.ISO_8859_1
            )
            assertFalse(inboxRaw.contains(BOB))
            assertFalse(inboxRaw.contains(CANARY))
            assertFalse(inboxRaw.contains("welcome"))

            outgoing.forEach { assertTrue(alice1.ackOutbox(it.id)) }
            assertFalse(alice1.ackOutbox(e1.id))
            assertTrue(alice1.outboxEnvelopes().isEmpty())
        } finally {
            alice1.close()
            bob1.close()
        }

        // Session 2: cold restart; Bob drains durably queued Welcome + messages.
        val alice2 = newAlice(1L)
        val bob2 = newBob(1L)
        try {
            assertEquals(aliceId.fingerprint, alice2.identity().fingerprint)
            assertEquals(bobId.fingerprint, bob2.identity().fingerprint)

            val drained = bob2.drainInbox()
            assertEquals(listOf(start.groupId), drained.joinedGroups)
            assertEquals(2, drained.messages.size)
            assertArrayEquals(m1, drained.messages[0].plaintext)
            assertArrayEquals(m2, drained.messages[1].plaintext)
            assertTrue(drained.rejected.isEmpty())
            assertEquals(start.groupId, bob2.snapshot().groupId)
            assertEquals(2, bob2.snapshot().members.size)
            assertTrue(bob2.drainInbox().messages.isEmpty())

            val aliceSafety = alice2.safetyNumber(bob2.identity())
            val bobSafety = bob2.safetyNumber(alice2.identity())
            assertEquals(aliceSafety, bobSafety)
            assertEquals(60, aliceSafety.length)

            val replyPlain = "bob reply after cold restart $CANARY".toByteArray()
            val replyEnvelope = bob2.encryptAndQueue(ALICE, replyPlain)
            assertEquals(1, alice2.receive(listOf(replyEnvelope)))
            val aliceDrained = alice2.drainInbox()
            assertEquals(1, aliceDrained.messages.size)
            assertArrayEquals(replyPlain, aliceDrained.messages.single().plaintext)
            assertTrue(bob2.ackOutbox(replyEnvelope.id))
        } finally {
            alice2.close()
            bob2.close()
        }

        // Session 3: replay of a pre-restart envelope is rejected across restart;
        // a fresh message afterwards still decrypts.
        val alice3 = newAlice(1L)
        val bob3 = newBob(1L)
        lateinit var e4: MlsDevEnvelope
        try {
            assertEquals(1, bob3.receive(listOf(e1)))
            val replayDrain = bob3.drainInbox()
            assertTrue(replayDrain.messages.isEmpty())
            assertTrue(replayDrain.rejected.isEmpty())
            assertEquals(listOf(e1.id), replayDrain.alreadyDelivered)
            assertEquals(MlsDevDeliveryState.DELIVERED, bob3.messageState(e1.id))

            val m3 = "after replay $CANARY".toByteArray()
            val e3 = alice3.encryptAndQueue(BOB, m3)
            assertEquals(1, bob3.receive(listOf(e3)))
            val drained3 = bob3.drainInbox()
            assertArrayEquals(m3, drained3.messages.single().plaintext)
            assertTrue(drained3.rejected.isEmpty())

            e4 = alice3.encryptAndQueue(BOB, "epoch check $CANARY".toByteArray())
            assertTrue(alice3.ackOutbox(e4.id))
        } finally {
            alice3.close()
            bob3.close()
        }

        // Session 4: stale identity epoch cannot accept or drain queued envelopes.
        val staleBob = newBob(2L)
        try {
            expectStaleEpoch { staleBob.receive(listOf(e4)) }
            expectStaleEpoch { staleBob.drainInbox() }
        } finally {
            staleBob.close()
        }

        // Verify the queue files stayed sealed at rest.
        listOf(aliceOutbox, aliceInbox, bobOutbox, bobInbox, aliceMessages, bobMessages).forEach { name ->
            val file = File(context.filesDir, name)
            if (file.exists()) {
                val raw = String(file.readBytes(), Charsets.ISO_8859_1)
                assertFalse("$name leaked handle", raw.contains(ALICE) || raw.contains(BOB))
                assertFalse("$name leaked canary", raw.contains(CANARY))
                assertFalse("$name leaked schema", raw.contains("envelopes"))
            }
        }
        println("SS_MLS_OUTBOX_INBOX_PASS group=${start.groupId.take(12)}")
    }
}
