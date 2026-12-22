package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Encrypted MLS delivery/read receipts. Delivery receipts are automatic and
 * encrypted control frames; read receipts are optional and disabled by default.
 */
@RunWith(AndroidJUnit4::class)
class MlsDevReceiptsInstrumentedTest {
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
        identityFiles(prefix, "#rcpt-alice", "alice"),
        identityFiles(prefix, "#rcpt-bob", "bob")
    )

    private fun open(
        files: IdentityFiles,
        deliveryReceipts: Boolean = true,
        readReceipts: Boolean = false,
        faults: MlsDevFaults? = null
    ) = MlsDevMessaging(
        context = context,
        handle = files.handle,
        identityEpoch = EPOCH,
        keyAlias = files.keyAlias,
        stateFileName = files.state,
        outboxFileName = files.out,
        inboxFileName = files.inbox,
        journalFileName = files.journal,
        messagesFileName = files.messages,
        faults = faults,
        deliveryReceiptsEnabled = deliveryReceipts,
        readReceiptsEnabled = readReceipts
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

    private fun establish(
        h: Harness,
        aliceDelivery: Boolean = true,
        bobDelivery: Boolean = true,
        aliceRead: Boolean = false,
        bobRead: Boolean = false,
        bobFaults: MlsDevFaults? = null
    ): Pair<MlsDevMessaging, MlsDevMessaging> {
        val alice = open(h.alice, aliceDelivery, aliceRead)
        val bob = open(h.bob, bobDelivery, bobRead, bobFaults)
        try {
            val a = alice.identity()
            val b = bob.identity()
            val pkg = bob.createKeyPackage()
            val start = alice.createGroup(pkg, b.handle, b.fingerprint)
            val welcome = alice.queueOutgoing(
                h.bob.handle, MlsDevEnvelope.KIND_WELCOME, start.welcome, a.fingerprint
            )
            assertTrue(alice.ackOutbox(welcome.id, relayId(welcome)))
            assertEquals(1, bob.receive(listOf(welcome)))
            assertEquals(listOf(start.groupId), bob.drainInbox().joinedGroups)
            return Pair(alice, bob)
        } catch (error: Throwable) {
            alice.close()
            bob.close()
            throw error
        }
    }

    private fun relayId(envelope: MlsDevEnvelope) = envelope.id.take(32)
    private fun nextRelayId(envelope: MlsDevEnvelope, salt: String) =
        MlsDevEnvelope.stableId("relay", salt, "id", envelope.ciphertext, 1L).take(32)

    private fun assertPlaintext(expected: ByteArray, actual: MlsDevMessaging.DecryptedMessage) {
        try {
            assertArrayEquals(expected, actual.plaintext)
        } finally {
            actual.plaintext.fill(0)
        }
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
    }

    @Test
    fun controlFrameEncodingIsUnambiguous() {
        val id = "a".repeat(64)
        for (type in MlsDevReceiptType.values()) {
            val frame = MlsDevReceipts.encode(type, id)
            val decoded = MlsDevReceipts.decode(frame)
            assertNotNull(decoded)
            assertEquals(type, decoded!!.type)
            assertEquals(id, decoded.envelopeId)
        }
        assertNull(MlsDevReceipts.decode("hello world".toByteArray()))
        assertNull(MlsDevReceipts.decode(ByteArray(0)))
        val badType = MlsDevReceipts.encode(MlsDevReceiptType.DELIVERY, id).also {
            it[5] = 99
        }
        assertNull(MlsDevReceipts.decode(badType))
        val badId = MlsDevReceipts.encode(MlsDevReceiptType.READ, id).also {
            it[6] = 'z'.code.toByte()
        }
        assertNull(MlsDevReceipts.decode(badId))
    }

    @Test
    fun deliveryReceiptIsEncryptedControlAndUpdatesSender() {
        val h = harness("delivery_$base")
        val pair = establish(h)
        val alice = pair.first
        val bob = pair.second
        try {
            val message = "receipt-delivery-$base-CANARY".toByteArray()
            val envelope = alice.encryptAndQueue(h.bob.handle, message, "TOR")
            assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
            assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))

            assertEquals(1, bob.receive(listOf(envelope)))
            val drained = bob.drainInbox()
            assertEquals(1, drained.messages.size)
            assertPlaintext(message, drained.messages.single())
            assertTrue(drained.receipts.isEmpty())
            assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
            assertEquals(1, bob.messageStatuses().count { it.direction == MlsDevMessageDirection.INBOUND })

            // Delivery receipt is encrypted in Bob's outbox, not a plaintext/control leak.
            val receipts = bob.outboxEnvelopes()
            assertEquals(1, receipts.size)
            val receipt = receipts.single()
            assertEquals("TOR", receipt.route)
            assertEquals(MlsDevEnvelope.KIND_APPLICATION, receipt.kind)
            assertNull(MlsDevReceipts.decode(receipt.ciphertext))
            val rawOutbox = String(File(context.filesDir, h.bob.out).readBytes(), Charsets.ISO_8859_1)
            assertFalse(rawOutbox.contains(envelope.id))
            assertTrue(bob.ackOutbox(receipt.id, nextRelayId(receipt, "bob")))
            assertTrue(bob.outboxEnvelopes().isEmpty())

            // Sender still only knows relay acceptance until the encrypted receipt arrives.
            assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))
            assertEquals(1, alice.receive(listOf(receipt)))
            val processed = alice.drainInbox()
            assertTrue(processed.messages.isEmpty())
            assertTrue(processed.rejected.isEmpty())
            assertTrue(processed.alreadyDelivered.isEmpty())
            assertEquals(1, processed.receipts.size)
            val event = processed.receipts.single()
            assertEquals(receipt.id, event.envelopeId)
            assertEquals(MlsDevReceiptType.DELIVERY, event.type)
            assertEquals(envelope.id, event.targetEnvelopeId)
            assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(envelope.id))
            // Receipt control frame creates no conversation entry and no pending inbound text.
            assertEquals(1, alice.messageStatuses().size)
            assertEquals(MlsDevMessageDirection.OUTBOUND, alice.messageStatuses().single().direction)
            assertTrue(alice.pendingInbound().isEmpty())
            assertTrue(alice.inboxEmptyForTest())
            assertFalse(File(context.filesDir, h.alice.journal).exists())

            // Read receipts disabled by default: marking read queues no receipt.
            assertTrue(bob.markRead(envelope.id))
            assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
            assertTrue(bob.outboxEnvelopes().isEmpty())
            assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(envelope.id))
            message.fill(0)
            println("SS_RECEIPTS_PASS scenario=delivery_receipt_encrypted cycles=1")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    @Test
    fun readReceiptsOptionalAndDisabledByDefault() {
        // Bob has read receipts enabled; Alice leaves them disabled (default).
        val h = harness("read_$base")
        val pair = establish(h, aliceRead = false, bobRead = true)
        val alice = pair.first
        val bob = pair.second
        try {
            val message = "receipt-read-$base-CANARY".toByteArray()
            val envelope = alice.encryptAndQueue(h.bob.handle, message, "TOR")
            assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
            assertEquals(1, bob.receive(listOf(envelope)))
            val drained = bob.drainInbox()
            assertPlaintext(message, drained.messages.single())
            assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))

            val deliveryReceipts = bob.outboxEnvelopes()
            assertEquals(1, deliveryReceipts.size)
            val deliveryReceipt = deliveryReceipts.single()
            assertTrue(bob.ackOutbox(deliveryReceipt.id, nextRelayId(deliveryReceipt, "delivery")))

            assertTrue(bob.markRead(envelope.id))
            assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
            val bobOutbox = bob.outboxEnvelopes()
            assertEquals(1, bobOutbox.size)
            val readReceipt = bobOutbox.single()
            assertEquals("TOR", readReceipt.route)
            assertFalse(readReceipt.id == deliveryReceipt.id)
            assertNull(MlsDevReceipts.decode(readReceipt.ciphertext))
            assertTrue(bob.ackOutbox(readReceipt.id, nextRelayId(readReceipt, "read")))

            // Delivery receipt arrives first: sender transitions to DELIVERED.
            assertEquals(1, alice.receive(listOf(deliveryReceipt)))
            val deliveredResult = alice.drainInbox()
            assertTrue(deliveredResult.messages.isEmpty())
            assertEquals(MlsDevReceiptType.DELIVERY, deliveredResult.receipts.single().type)
            assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(envelope.id))

            // Read receipt arrives while Alice has read receipts disabled: ignored.
            assertEquals(1, alice.receive(listOf(readReceipt)))
            val readResult = alice.drainInbox()
            assertTrue(readResult.messages.isEmpty())
            assertEquals(MlsDevReceiptType.READ, readResult.receipts.single().type)
            assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(envelope.id))
            assertEquals(1, alice.messageStatuses().size)
            assertEquals(1, bob.messageStatuses().size)
            message.fill(0)
            println("SS_RECEIPTS_PASS scenario=read_receipt_toggle cycles=1")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }

        // Both sides enabled: read receipt advances sender to READ.
        val h2 = harness("readboth_$base")
        val pair2 = establish(h2, aliceRead = true, bobRead = true)
        val a2 = pair2.first
        val b2 = pair2.second
        try {
            val message = "receipt-read-both-$base-CANARY".toByteArray()
            val envelope = a2.encryptAndQueue(h2.bob.handle, message, "TOR")
            assertTrue(a2.ackOutbox(envelope.id, relayId(envelope)))
            assertEquals(1, b2.receive(listOf(envelope)))
            assertPlaintext(message, b2.drainInbox().messages.single())
            val delivery = b2.outboxEnvelopes().single()
            assertTrue(b2.ackOutbox(delivery.id, nextRelayId(delivery, "delivery2")))
            assertTrue(b2.markRead(envelope.id))
            val read = b2.outboxEnvelopes().single()
            assertTrue(b2.ackOutbox(read.id, nextRelayId(read, "read2")))

            assertEquals(1, a2.receive(listOf(delivery)))
            val dr = a2.drainInbox()
            assertEquals(MlsDevReceiptType.DELIVERY, dr.receipts.single().type)
            assertEquals(MlsDevDeliveryState.DELIVERED, a2.messageState(envelope.id))

            assertEquals(1, a2.receive(listOf(read)))
            val rr = a2.drainInbox()
            assertTrue(rr.messages.isEmpty())
            assertEquals(MlsDevReceiptType.READ, rr.receipts.single().type)
            assertEquals(MlsDevDeliveryState.READ, a2.messageState(envelope.id))
            assertEquals(1, a2.messageStatuses().size)
            assertEquals(1, b2.messageStatuses().size)
            message.fill(0)
            println("SS_RECEIPTS_PASS scenario=read_receipts_enabled cycles=1")
        } finally {
            runCatching { a2.close() }
            runCatching { b2.close() }
            deleteHarness(h2)
        }
    }

    @Test
    fun deliveryReceiptsCanBeDisabledForIsolatedSends() {
        val h = harness("nodelivery_$base")
        val pair = establish(h, aliceDelivery = false, bobDelivery = false)
        val alice = pair.first
        val bob = pair.second
        try {
            val message = "receipt-disabled-$base".toByteArray()
            val envelope = alice.encryptAndQueue(h.bob.handle, message, "TOR")
            assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))
            assertEquals(1, bob.receive(listOf(envelope)))
            assertPlaintext(message, bob.drainInbox().messages.single())
            assertTrue(bob.outboxEnvelopes().isEmpty())
            assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))
            assertTrue(bob.markRead(envelope.id))
            assertTrue(bob.outboxEnvelopes().isEmpty())
            message.fill(0)
            println("SS_RECEIPTS_PASS scenario=delivery_receipts_disabled cycles=1")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    @Test
    fun receiptEncryptionFailureNeverDropsDecryptedMessage() {
        val h = harness("rcptfail_$base")
        val faults = MlsDevFaults()
        val pair = establish(h, bobRead = true, bobFaults = faults)
        val alice = pair.first
        val bob = pair.second
        try {
            val message = "receipt-encryption-failure-$base-CANARY".toByteArray()
            val envelope = alice.encryptAndQueue(h.bob.handle, message, "TOR")
            assertTrue(alice.ackOutbox(envelope.id, relayId(envelope)))

            // Delivery receipt encryption fails: decrypted message must still be persisted.
            faults.armReceiptEncryptionFailure()
            assertEquals(1, bob.receive(listOf(envelope)))
            val drained = bob.drainInbox()
            assertTrue(drained.rejected.isEmpty())
            assertEquals(1, drained.messages.size)
            assertPlaintext(message, drained.messages.single())
            assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(envelope.id))
            assertEquals(1, bob.pendingInbound().size)
            assertEquals(1, bob.messageStatuses().size)
            assertTrue(bob.outboxEnvelopes().isEmpty())
            assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))

            // Read receipt encryption failure must not stop the display/read transition.
            faults.armReceiptEncryptionFailure()
            assertTrue(bob.markRead(envelope.id))
            assertEquals(MlsDevDeliveryState.READ, bob.messageState(envelope.id))
            assertTrue(bob.pendingInbound().isEmpty())
            assertTrue(bob.outboxEnvelopes().isEmpty())
            assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(envelope.id))
            message.fill(0)
            println("SS_RECEIPTS_PASS scenario=receipt_encryption_failure cycles=1")
        } finally {
            runCatching { alice.close() }
            runCatching { bob.close() }
            deleteHarness(h)
        }
    }

    /** True when no inbox file exists or its logical queue is empty. */
    private fun MlsDevMessaging.inboxEmptyForTest(): Boolean {
        // Opening a fresh inbox-only store is not exposed; after drain a new
        // instance sees any stale inbox. This helper checks via receive/drain no-op.
        return drainInbox().let { it.messages.isEmpty() && it.rejected.isEmpty() }
    }

    private companion object {
        const val EPOCH = 15L
    }
}
