package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Manual full MLS end-to-end test over the real Tor lab gateway (not in normal CI lists).
 *
 * Two independent local MLS identities (separate Keystores/files) exchange [count]
 * application messages in both directions using PersistentWire. Delivery receipts are
 * automatic encrypted control frames. Every accepted envelope is ACKed after the durable
 * drainInbox commit; final empty mailboxes are asserted. Both token files and a connected
 * Orbot are required; the lab mailboxes are rotated after the run.
 */
@RunWith(AndroidJUnit4::class)
class MlsBidirectional100InstrumentedTest {
    private companion object {
        const val TAG = "SS_MLS100"
        const val HANDLE_A = "#lab-a"
        const val HANDLE_B = "#lab-b"
        const val EPOCH = 101L
    }

    private data class FetchOutcome(
        val incomingCount: Int,
        val drain: MlsDevMessaging.DrainResult
    )

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)
    private fun ms(startNanos: Long): Double = (System.nanoTime() - startNanos) / 1_000_000.0

    private var transportRetries = 0
    private var ackedCount = 0

    private fun logSummary(payload: JSONObject) {
        Log.i(TAG, payload.toString())
    }

    private fun callWithRetry(
        wire: PersistentWire,
        ticket: Route.Ticket,
        token: String,
        role: String,
        op: String,
        body: JSONObject,
        scope: String
    ): JSONObject {
        var lastError: Exception? = null
        for (attempt in 1..2) {
            try {
                return wire.call(ticket, token, role, op, body, scope)
            } catch (error: Exception) {
                lastError = error
                if (attempt == 1) {
                    transportRetries++
                    Log.i(
                        TAG,
                        JSONObject().put("event", "transport_retry").put("op", op).put("role", role)
                            .toString()
                    )
                    Thread.sleep(500)
                }
            }
        }
        throw AssertionError("$op failed after retry", lastError)
    }

    private fun sendOutbox(
        session: MlsDevMessaging,
        wire: PersistentWire,
        ticket: Route.Ticket,
        token: String,
        role: String,
        scope: String
    ): Int {
        val queued = session.outboxEnvelopes()
        for (envelope in queued) {
            assertEquals("TOR", envelope.route)
            val body = JSONObject()
                .put("kind", envelope.kind)
                .put("ciphertext_b64", b64(envelope.ciphertext))
            val result = callWithRetry(wire, ticket, token, role, "send", body, scope)
            val relayId = result.getString("id")
            assertTrue(relayId.matches(Regex("[0-9a-f]{32}")))
            assertTrue("outbox ack failed", session.ackOutbox(envelope.id, relayId))
        }
        return queued.size
    }

    private fun fetchAndReceive(
        session: MlsDevMessaging,
        wire: PersistentWire,
        ticket: Route.Ticket,
        token: String,
        role: String,
        me: String,
        peer: String,
        peerFingerprint: String,
        scope: String
    ): FetchOutcome {
        val response = callWithRetry(wire, ticket, token, role, "inbox", JSONObject(), scope)
        val rows = response.getJSONArray("envelopes")
        val incoming = ArrayList<MlsDevEnvelope>(rows.length())
        val gatewayIds = ArrayList<String>(rows.length())
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val kind = row.getString("kind")
            assertEquals("unexpected sender", peer, row.getString("sender"))
            assertTrue(
                "unexpected kind",
                kind == MlsDevEnvelope.KIND_WELCOME || kind == MlsDevEnvelope.KIND_APPLICATION
            )
            val welcome = kind == MlsDevEnvelope.KIND_WELCOME
            val envelope = MlsDevEnvelope.create(
                peer,
                me,
                kind,
                unb64(row.getString("ciphertext_b64")),
                EPOCH,
                if (welcome) peerFingerprint else ""
            ).copy(route = "TOR")
            incoming.add(envelope)
            gatewayIds.add(row.getString("id"))
        }
        session.receive(incoming)
        val drain = session.drainInbox()
        // Complete acknowledgement lifecycle: ACK every accepted envelope only after the
        // durable drainInbox commit, matching the lab's Receive semantics.
        val accepted = (
            drain.messages.map { it.envelopeId } +
                drain.alreadyDelivered +
                drain.receipts.map { it.envelopeId }
            ).toSet()
        for (index in incoming.indices) {
            val envelope = incoming[index]
            val welcomeAccepted = envelope.kind == MlsDevEnvelope.KIND_WELCOME &&
                drain.joinedGroups.isNotEmpty() &&
                drain.rejected.none { it.envelopeId == envelope.id }
            if (envelope.id !in accepted && !welcomeAccepted) continue
            val ack = callWithRetry(
                wire, ticket, token, role, "ack",
                JSONObject().put("id", gatewayIds[index]), scope
            )
            assertTrue("ack failed", ack.optBoolean("acked", false))
            ackedCount++
        }
        return FetchOutcome(incoming.size, drain)
    }

    private fun verifyPlaintexts(
        messages: List<MlsDevMessaging.DecryptedMessage>,
        expected: Set<String>
    ) {
        val seen = ArrayList<String>(messages.size)
        for (message in messages) {
            seen.add(String(message.plaintext, Charsets.UTF_8))
            message.plaintext.fill(0)
        }
        assertEquals("message count mismatch", expected.size, seen.size)
        assertEquals("message plaintext mismatch", expected, seen.toSet())
    }

    private fun cleanup(context: Context, name: String, keyAlias: String) {
        listOf(name, "$name.bak", "$name.new").forEach { file ->
            File(context.filesDir, file).delete()
        }
        MlsDevKeystore(keyAlias).deleteKey()
    }

    @Test
    fun fullBidirectionalMlsWithEncryptedReceipts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val count = args.getString("count")?.toIntOrNull() ?: 100
        require(count in 1..200)
        val tokenA = File(context.filesDir, "persist-token-a").readText().trim()
        val tokenB = File(context.filesDir, "persist-token-b").readText().trim()
        assertTrue(tokenA.matches(Regex("[a-f0-9]{64}")))
        assertTrue(tokenB.matches(Regex("[a-f0-9]{64}")))

        transportRetries = 0
        ackedCount = 0
        val base = "mls100_" + System.nanoTime()
        val aliasA = "$base-a"
        val aliasB = "$base-b"
        val stateA = "$base-a.state.bin"
        val outA = "$base-a.out.bin"
        val inboxA = "$base-a.in.bin"
        val journalA = "$stateA.journal"
        val messagesA = "$stateA.messages"
        val stateB = "$base-b.state.bin"
        val outB = "$base-b.out.bin"
        val inboxB = "$base-b.in.bin"
        val journalB = "$stateB.journal"
        val messagesB = "$stateB.messages"
        val allFiles = listOf(
            stateA, outA, inboxA, journalA, messagesA,
            MlsDevMessaging.wipeMarkerName(stateA),
            stateB, outB, inboxB, journalB, messagesB,
            MlsDevMessaging.wipeMarkerName(stateB)
        )

        var alice: MlsDevMessaging? = null
        var bob: MlsDevMessaging? = null
        val wireA = PersistentWire()
        val wireB = PersistentWire()
        val totalStarted = System.nanoTime()
        try {
            alice = MlsDevMessaging(
                context = context,
                handle = HANDLE_A,
                identityEpoch = EPOCH,
                keyAlias = aliasA,
                stateFileName = stateA,
                outboxFileName = outA,
                inboxFileName = inboxA,
                journalFileName = journalA,
                messagesFileName = messagesA,
                deliveryReceiptsEnabled = true,
                readReceiptsEnabled = false
            )
            bob = MlsDevMessaging(
                context = context,
                handle = HANDLE_B,
                identityEpoch = EPOCH,
                keyAlias = aliasB,
                stateFileName = stateB,
                outboxFileName = outB,
                inboxFileName = inboxB,
                journalFileName = journalB,
                messagesFileName = messagesB,
                deliveryReceiptsEnabled = true,
                readReceiptsEnabled = false
            )
            val identityA = alice.identity()
            val identityB = bob.identity()
            assertEquals(HANDLE_A, identityA.handle)
            assertEquals(HANDLE_B, identityB.handle)

            val ticketA = Route().ticket()
            val ticketB = Route().ticket()
            val scopeA = "mls100-a"
            val scopeB = "mls100-b"

            // Establish the MLS group.
            val keyPackage = bob.createKeyPackage()
            callWithRetry(
                wireB, ticketB, tokenB, HANDLE_B, "publish",
                JSONObject()
                    .put("identity_fingerprint", identityB.fingerprint)
                    .put("key_package_b64", b64(keyPackage)),
                scopeB
            )
            val taken = callWithRetry(wireA, ticketA, tokenA, HANDLE_A, "take", JSONObject(), scopeA)
            assertEquals(identityB.fingerprint, taken.getString("identity_fingerprint"))
            assertEquals(HANDLE_B, taken.getString("handle"))
            val start = alice.createGroup(
                unb64(taken.getString("key_package_b64")),
                identityB.handle,
                identityB.fingerprint
            )
            alice.queueOutgoing(
                HANDLE_B,
                MlsDevEnvelope.KIND_WELCOME,
                start.welcome,
                identityA.fingerprint,
                "TOR"
            )
            assertEquals("welcome send count", 1, sendOutbox(alice, wireA, ticketA, tokenA, HANDLE_A, scopeA))
            val welcomeFetch = fetchAndReceive(
                bob, wireB, ticketB, tokenB, HANDLE_B, HANDLE_B, HANDLE_A,
                identityA.fingerprint, scopeB
            )
            assertEquals("welcome incoming", 1, welcomeFetch.incomingCount)
            assertEquals("joined groups", listOf(start.groupId), welcomeFetch.drain.joinedGroups)
            assertTrue("welcome rejected", welcomeFetch.drain.rejected.isEmpty())
            assertEquals(start.groupId, bob.snapshot().groupId)
            Log.i(TAG, JSONObject().put("event", "group_established").put("groupIdMatches", true).toString())

            // Phase 1: A -> B application messages and encrypted delivery receipts.
            val phase1 = System.nanoTime()
            val a2bEnvelopes = ArrayList<MlsDevEnvelope>(count)
            val a2bPlain = LinkedHashSet<String>()
            for (index in 0 until count) {
                val text = "A2B-$index-$base"
                a2bPlain.add(text)
                a2bEnvelopes.add(alice.encryptAndQueue(HANDLE_B, text.toByteArray()))
            }
            assertEquals(count, alice.outboxEnvelopes().size)
            assertEquals(count, sendOutbox(alice, wireA, ticketA, tokenA, HANDLE_A, scopeA))
            assertTrue(alice.outboxEnvelopes().isEmpty())
            a2bEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, alice.messageState(it.id))
            }
            val bFetch1 = fetchAndReceive(
                bob, wireB, ticketB, tokenB, HANDLE_B, HANDLE_B, HANDLE_A,
                identityA.fingerprint, scopeB
            )
            assertEquals("B incoming", count, bFetch1.incomingCount)
            assertEquals("B decrypted", count, bFetch1.drain.messages.size)
            assertTrue("B rejected", bFetch1.drain.rejected.isEmpty())
            verifyPlaintexts(bFetch1.drain.messages, a2bPlain)
            a2bEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(it.id))
            }
            val bReceipts = bob.outboxEnvelopes()
            assertEquals("B receipt count", count, bReceipts.size)
            bReceipts.forEach {
                assertEquals(MlsDevEnvelope.KIND_APPLICATION, it.kind)
                assertEquals("TOR", it.route)
                assertNull("receipt ciphertext must be encrypted", MlsDevReceipts.decode(it.ciphertext))
            }
            assertEquals("B receipt send count", count, sendOutbox(bob, wireB, ticketB, tokenB, HANDLE_B, scopeB))
            assertTrue(bob.outboxEnvelopes().isEmpty())
            Log.i(
                TAG,
                JSONObject().put("event", "phase1_complete").put("messages", count)
                    .put("receipts", count).put("ms", Math.round(ms(phase1) * 1000.0) / 1000.0)
                    .toString()
            )

            // Phase 2: B -> A application messages; A receives B's receipts and messages.
            val phase2 = System.nanoTime()
            val b2aEnvelopes = ArrayList<MlsDevEnvelope>(count)
            val b2aPlain = LinkedHashSet<String>()
            for (index in 0 until count) {
                val text = "B2A-$index-$base"
                b2aPlain.add(text)
                b2aEnvelopes.add(bob.encryptAndQueue(HANDLE_A, text.toByteArray()))
            }
            assertEquals(count, sendOutbox(bob, wireB, ticketB, tokenB, HANDLE_B, scopeB))
            assertTrue(bob.outboxEnvelopes().isEmpty())
            b2aEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.RELAY_ACCEPTED, bob.messageState(it.id))
            }
            val aFetch = fetchAndReceive(
                alice, wireA, ticketA, tokenA, HANDLE_A, HANDLE_A, HANDLE_B,
                identityB.fingerprint, scopeA
            )
            assertEquals("A incoming (receipts + messages)", 2 * count, aFetch.incomingCount)
            assertEquals("A decrypted B messages", count, aFetch.drain.messages.size)
            assertEquals("A received B receipts", count, aFetch.drain.receipts.size)
            assertTrue("A rejected", aFetch.drain.rejected.isEmpty())
            verifyPlaintexts(aFetch.drain.messages, b2aPlain)
            a2bEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(it.id))
            }
            val aReceipts = alice.outboxEnvelopes()
            assertEquals("A receipt count", count, aReceipts.size)
            aReceipts.forEach {
                assertEquals(MlsDevEnvelope.KIND_APPLICATION, it.kind)
                assertEquals("TOR", it.route)
                assertNull("receipt ciphertext must be encrypted", MlsDevReceipts.decode(it.ciphertext))
            }
            assertEquals("A receipt send count", count, sendOutbox(alice, wireA, ticketA, tokenA, HANDLE_A, scopeA))
            assertTrue(alice.outboxEnvelopes().isEmpty())
            Log.i(
                TAG,
                JSONObject().put("event", "phase2_complete").put("messages", count)
                    .put("receipts", count).put("ms", Math.round(ms(phase2) * 1000.0) / 1000.0)
                    .toString()
            )

            // Phase 3: B receives and ACKs A's receipts; earlier A messages were already ACKed.
            val phase3 = System.nanoTime()
            val bFetch2 = fetchAndReceive(
                bob, wireB, ticketB, tokenB, HANDLE_B, HANDLE_B, HANDLE_A,
                identityA.fingerprint, scopeB
            )
            assertEquals("B incoming (receipts)", count, bFetch2.incomingCount)
            assertEquals("B messages empty", 0, bFetch2.drain.messages.size)
            assertEquals("B alreadyDelivered empty", 0, bFetch2.drain.alreadyDelivered.size)
            assertEquals("B received A receipts", count, bFetch2.drain.receipts.size)
            assertTrue("B rejected phase3", bFetch2.drain.rejected.isEmpty())
            b2aEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(it.id))
            }
            assertTrue(bob.outboxEnvelopes().isEmpty())
            Log.i(
                TAG,
                JSONObject().put("event", "phase3_complete").put("alreadyDelivered", 0)
                    .put("receipts", count).put("ms", Math.round(ms(phase3) * 1000.0) / 1000.0)
                    .toString()
            )

            // Final assertions: both directions delivered and all receipts consumed.
            a2bEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(it.id))
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(it.id))
            }
            b2aEnvelopes.forEach {
                assertEquals(MlsDevDeliveryState.DELIVERED, bob.messageState(it.id))
                assertEquals(MlsDevDeliveryState.DELIVERED, alice.messageState(it.id))
            }
            // Full ACK lifecycle: no accepted envelope remains in either mailbox.
            val bobRemaining = callWithRetry(
                wireB, ticketB, tokenB, HANDLE_B, "inbox", JSONObject(), scopeB
            ).getJSONArray("envelopes").length()
            val aliceRemaining = callWithRetry(
                wireA, ticketA, tokenA, HANDLE_A, "inbox", JSONObject(), scopeA
            ).getJSONArray("envelopes").length()
            assertEquals("Bob inbox remaining", 0, bobRemaining)
            assertEquals("Alice inbox remaining", 0, aliceRemaining)
            assertEquals("total acked envelopes", 4 * count + 1, ackedCount)
            val summary = JSONObject()
                .put("event", "summary")
                .put("countPerDirection", count)
                .put("totalMessages", 2 * count)
                .put("receiptsPerDirection", count)
                .put("totalReceipts", 2 * count)
                .put("allDelivered", true)
                .put("rejectedTotal", 0)
                .put("transportRetries", transportRetries)
                .put("ackedEnvelopes", ackedCount)
                .put("unackedBulkEnvelopes", 0)
                .put("finalInboxesEmpty", true)
                .put("totalMs", Math.round(ms(totalStarted) * 1000.0) / 1000.0)
            logSummary(summary)
        } finally {
            runCatching { wireA.cancel() }
            runCatching { wireB.cancel() }
            runCatching { alice?.close() }
            runCatching { bob?.close() }
            allFiles.forEach { name ->
                File(context.filesDir, name).delete()
                File(context.filesDir, "$name.bak").delete()
                File(context.filesDir, "$name.new").delete()
            }
            cleanup(context, stateA, aliasA)
            cleanup(context, outA, aliasA)
            cleanup(context, inboxA, aliasA)
            cleanup(context, journalA, aliasA)
            cleanup(context, messagesA, aliasA)
            cleanup(context, stateB, aliasB)
            cleanup(context, outB, aliasB)
            cleanup(context, inboxB, aliasB)
            cleanup(context, journalB, aliasB)
            cleanup(context, messagesB, aliasB)
        }
    }
}
