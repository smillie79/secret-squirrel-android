package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 6E delivery-guarantee matrix: encrypted durable persistence before remote
 * acknowledgement, recovery of received-but-undisplayed messages, no duplicate
 * conversation entries, and explicit QUEUED / RELAY_ACCEPTED / DELIVERED / READ
 * state transitions.
 */
@RunWith(AndroidJUnit4::class)
class MlsDevDeliveryGuaranteeInstrumentedTest {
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
            handle, "${prefix}_${role}_key", state,
            "${prefix}_${role}_out.bin", "${prefix}_${role}_in.bin",
            "$state.journal", "$state.messages", MlsDevMessaging.wipeMarkerName(state)
        )
    }

    private fun harness(prefix: String) = Harness(
        identityFiles(prefix, "#dev-alice", "alice"),
        identityFiles(prefix, "#dev-bob", "bob")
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

    private fun establish(h: Harness): Pair<MlsDevMessaging, MlsDevMessaging> {
        val alice = open(h.alice)
        val bob = open(h.bob)
        try {
            val a = alice.identity()
            val b = bob.identity()
            val pkg = bob.createKeyPackage()
            val start = alice.createGroup(pkg, b.handle, b.fingerprint)
            val welcome = alice.queueOutgoing(
                h.bob.handle, MlsDevEnvelope.KIND_WELCOME, start.welcome, a.fingerprint
            )
            assertTrue(alice.ackOutbox(welcome.id))
            assertEquals(1, bob.receive(listOf(welcome)))
            assertEquals(listOf(start.groupId), bob.drainInbox().joinedGroups)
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

    private fun expectIllegalState(message: String, block: () -> Unit) {
        try {
            block()
            fail(message)
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    private fun relayId(envelope: MlsDevEnvelope) = envelope.id.take(32)

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
    }

    @Test
    fun encryptedDurablePersistencePrecedesAckAndRecoversUndisplayed() {
        val h = harness("deliver_$base")
        val pair = establish(h)
        val alice = pair.first
        var bob = pair.second
        try {
            repeat(CYCLES_DELIVERY) { cycle ->
                val canary = "delivery-cycle-$cycle-CANARY-4a2f"
                val message = canary.toByteArray()
                val envelope = alice.encryptAndQueue(h.bob.handle, message, "TOR")
                assertEquals(MlsDevDeliveryState.QUEUED, alice.messageState(envelope.id))
                assertEquals("TOR", alice.messageStatuses().first { it.envelopeId == envelope.id }.route)

                val relay = relayId(envelope)
                assertTrue(alice.ackOutbox(envelope.id, relay))
                assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))
                assertEquals(relay, alice.messageStatuses().first { it.envelopeId == envelope.id }.relayId)
                assertTrue(alice.outboxEnvelopes().isEmpty())

                assertEquals(1, bob.receive(listOf(envelope)))
                assertEquals(null, bob.messageState(envelope.id))
                val drained = bob.drainInbox()
                assertEquals(1, drained.messages.size)
                assertPlaintext(message, drained.messages.single())
                assertTrue(drained.rejected.isEmpty())

                // Encrypted durable persistence exists before any remote ACK could occur.
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
                assertEquals(1, bob.messageStatuses().count { it.envelopeId == envelope.id })
                val pending = bob.pendingInbound().filter { it.envelopeId == envelope.id }
                assertEquals(1, pending.size)
                assertPlaintext(message, pending.single())
                val raw = String(
                    File(context.filesDir, h.bob.messages).readBytes(),
                    Charsets.ISO_8859_1
                )
                assertFalse(raw.contains(h.bob.handle))
                assertFalse(raw.contains(canary))
                assertFalse(raw.contains("plaintext_b64"))
                assertFalse(raw.contains("messages"))

                // Simulated process crash before display/remote ACK: message survives.
                bob.close()
                bob = open(h.bob)
                val recovered = bob.pendingInbound().filter { it.envelopeId == envelope.id }
                assertEquals(1, recovered.size)
                assertPlaintext(message, recovered.single())
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
                assertTrue(bob.drainInbox().messages.isEmpty())
                bob.close()
                bob = open(h.bob)
                val recoveredAgain = bob.pendingInbound().filter { it.envelopeId == envelope.id }
                assertEquals(1, recoveredAgain.size)
                assertPlaintext(message, recoveredAgain.single())
                assertEquals(1, bob.messageStatuses().count { it.envelopeId == envelope.id })

                // Duplicate envelope delivery before read creates no second entry.
                assertEquals(1, bob.receive(listOf(envelope)))
                val duplicate = bob.drainInbox()
                assertTrue(duplicate.messages.isEmpty())
                assertTrue(duplicate.rejected.isEmpty())
                assertEquals(listOf(envelope.id), duplicate.alreadyDelivered)
                assertEquals(1, bob.messageStatuses().count { it.envelopeId == envelope.id })
                assertEquals(1, bob.pendingInbound().count { it.envelopeId == envelope.id })

                // Remote acknowledgement may now proceed; local read marker follows display.
                assertTrue(bob.markRead(envelope.id))
                assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
                assertTrue(bob.pendingInbound().none { it.envelopeId == envelope.id })
                bob.close()
                bob = open(h.bob)
                assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
                assertTrue(bob.pendingInbound().none { it.envelopeId == envelope.id })
                assertEquals(1, bob.messageStatuses().count { it.envelopeId == envelope.id })

                assertTrue(alice.markDelivered(envelope.id))
                assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(envelope.id))
                assertTrue(alice.markRead(envelope.id))
                assertEquals(MlsDevDeliveryState.READ, alice.messageState(envelope.id))
                message.fill(0)
            }
            println("SS_DELIVERY_GUARANTEE_PASS scenario=durable_before_ack_undisplayed_recovery cycles=$CYCLES_DELIVERY")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    @Test
    fun explicitDeliveryStateTransitionsAndNoDuplicates() {
        val h = harness("states_$base")
        val pair = establish(h)
        val alice = pair.first
        val bob = pair.second
        try {
            val observed = mutableSetOf<MlsDevDeliveryState>()
            val msg = "state-model-$base".toByteArray()
            val envelope = alice.encryptAndQueue(h.bob.handle, msg, "TOR")
            observed.add(alice.messageState(envelope.id)!!)
            assertEquals(MlsDevDeliveryState.QUEUED, alice.messageState(envelope.id))
            expectIllegalState("markDelivered before relay acceptance must fail") {
                alice.markDelivered(envelope.id)
            }
            expectIllegalState("markRead before delivery must fail") {
                alice.markRead(envelope.id)
            }
            assertFalse(alice.markRead("missing-envelope-id"))

            val relay = relayId(envelope)
            assertTrue(alice.ackOutbox(envelope.id, relay))
            observed.add(alice.messageState(envelope.id)!!)
            assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))
            assertEquals(relay, alice.messageStatuses().single { it.envelopeId == envelope.id }.relayId)
            expectIllegalState("markRead before delivered must fail") {
                alice.markRead(envelope.id)
            }

            assertEquals(1, bob.receive(listOf(envelope)))
            val drained = bob.drainInbox()
            assertPlaintext(msg, drained.messages.single())
            observed.add(bob.messageState(envelope.id)!!)
            assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
            expectIllegalState("inbound message cannot be marked delivered again") {
                bob.markDelivered(envelope.id)
            }
            assertTrue(bob.markRead(envelope.id))
            observed.add(bob.messageState(envelope.id)!!)
            assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
            assertTrue(bob.markRead(envelope.id)) // idempotent

            assertTrue(alice.markDelivered(envelope.id))
            observed.add(alice.messageState(envelope.id)!!)
            assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(envelope.id))
            assertTrue(alice.markRead(envelope.id))
            observed.add(alice.messageState(envelope.id)!!)
            assertEquals(MlsDevDeliveryState.READ, alice.messageState(envelope.id))
            assertTrue(alice.markRead(envelope.id)) // idempotent
            expectIllegalState("cannot regress READ to DELIVERED") {
                alice.markDelivered(envelope.id)
            }
            assertEquals(
                setOf(
                    MlsDevDeliveryState.QUEUED,
                    MlsDevDeliveryState.RELAY_ACCEPTED,
                    MlsDevDeliveryState.DELIVERED,
                    MlsDevDeliveryState.READ
                ),
                observed
            )

            // Replay/duplicate delivery after READ does not duplicate the entry.
            assertEquals(1, bob.receive(listOf(envelope)))
            val duplicate = bob.drainInbox()
            assertTrue(duplicate.messages.isEmpty())
            assertEquals(listOf(envelope.id), duplicate.alreadyDelivered)
            assertEquals(1, bob.messageStatuses().count { it.envelopeId == envelope.id })
            assertTrue(bob.pendingInbound().isEmpty())
            msg.fill(0)
            println("SS_DELIVERY_GUARANTEE_PASS scenario=explicit_states_and_no_duplicates cycles=1")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    @Test
    fun receivedUndisplayedSurviveRepeatedProcessRestarts() {
        val h = harness("restarts_$base")
        val pair = establish(h)
        val alice = pair.first
        var bob = pair.second
        try {
            repeat(CYCLES_RESTARTS) { cycle ->
                val message = "undisplayed-restart-$cycle".toByteArray()
                val envelope = alice.encryptAndQueue(h.bob.handle, message, "TOR")
                assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
                assertEquals(1, bob.receive(listOf(envelope)))
                val drained = bob.drainInbox()
                assertPlaintext(message, drained.messages.single())
                val statusCount = bob.messageStatuses().size
                repeat(3) {
                    bob.close()
                    bob = open(h.bob)
                    val pending = bob.pendingInbound().filter { it.envelopeId == envelope.id }
                    assertEquals(1, pending.size)
                    assertPlaintext(message, pending.single())
                    assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
                    assertEquals(statusCount, bob.messageStatuses().size)
                    assertTrue(bob.drainInbox().messages.isEmpty())
                }
                assertTrue(bob.markRead(envelope.id))
                bob.close()
                bob = open(h.bob)
                assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
                assertTrue(bob.pendingInbound().none { it.envelopeId == envelope.id })
                message.fill(0)
            }
            println("SS_DELIVERY_GUARANTEE_PASS scenario=undisplayed_repeated_restarts cycles=$CYCLES_RESTARTS")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    private companion object {
        const val EPOCH = 11L
        const val CYCLES_DELIVERY = 50
        const val CYCLES_RESTARTS = 25
    }
}
