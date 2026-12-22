package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import au.com.whiterabbit.secretsquirrels.mls.FfiException
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupSnapshot
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupStart
import au.com.whiterabbit.secretsquirrels.mls.FfiPublicIdentity
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient

/**
 * Development-only MLS outbox/inbox wiring.
 *
 * [MlsDevStore] remains the single owner of OpenMLS client/group state. The
 * outbox and inbox stores persist only sealed wire envelopes, bound to the
 * current identity epoch. Cold-restarting this class reloads MLS state and
 * queued envelopes; stale-epoch queues are refused before decryption, and
 * replayed envelopes are rejected by OpenMLS and reported instead of decrypted.
 *
 * State-changing queue operations use an encrypted write-ahead journal
 * ([MlsDevStateJournal]): the post-operation MLS state plus outbox/inbox
 * snapshots are committed before the individual files are replaced, then
 * replayed idempotently on the next open if a crash interrupted the commit.
 *
 * Compiled only with `-PssMlsSpike=true`; production vault and UI code untouched.
 */
class MlsDevMessaging(
    context: Context,
    val handle: String,
    val identityEpoch: Long,
    keyAlias: String = MlsDevKeystore.DEFAULT_ALIAS,
    stateFileName: String = MlsDevStore.DEFAULT_FILE_NAME,
    outboxFileName: String = "ss_mls_dev_outbox.bin",
    inboxFileName: String = "ss_mls_dev_inbox.bin",
    journalFileName: String = "$stateFileName.journal",
    private val faults: MlsDevFaults? = null
) : AutoCloseable {
    data class DecryptedMessage(
        val envelopeId: String,
        val from: String,
        val plaintext: ByteArray
    )

    data class RejectedEnvelope(val envelopeId: String, val reason: String)

    data class DrainResult(
        val joinedGroups: List<String>,
        val messages: List<DecryptedMessage>,
        val rejected: List<RejectedEnvelope>
    )

    private val stateStore = MlsDevStore(context, handle, stateFileName, keyAlias)
    private val keystore = MlsDevKeystore(keyAlias)
    private val outbox = MlsDevQueueStore(context, handle, "outbox", outboxFileName, keystore)
    private val inbox = MlsDevQueueStore(context, handle, "inbox", inboxFileName, keystore)
    private val journal = MlsDevStateJournal(context, handle, journalFileName, keystore)
    private val client: MlsFfiClient = run {
        recoverJournalIfPresent()
        stateStore.loadOrCreate()
    }

    private fun recoverJournalIfPresent() {
        val entry = journal.load(identityEpoch) ?: return
        stateStore.saveSealed(entry.stateSealed)
        outbox.save(identityEpoch, entry.outbox)
        inbox.save(identityEpoch, entry.inbox)
        journal.clear()
    }

    fun identity(): FfiPublicIdentity = client.identity()

    @Synchronized
    fun createKeyPackage(): ByteArray {
        val keyPackage = client.createKeyPackage()
        stateStore.save(client)
        return keyPackage
    }

    @Synchronized
    fun createGroup(
        peerKeyPackage: ByteArray,
        peerHandle: String,
        peerFingerprint: String
    ): FfiGroupStart {
        val start = client.createGroup(peerKeyPackage, peerHandle, peerFingerprint)
        stateStore.save(client)
        return start
    }

    @Synchronized
    fun snapshot(): FfiGroupSnapshot = client.snapshot()

    fun safetyNumber(other: FfiPublicIdentity): String = client.safetyNumber(other)

    @Synchronized
    fun queueOutgoing(
        toHandle: String,
        kind: String,
        ciphertext: ByteArray,
        senderFingerprint: String = "",
        route: String = "TOR"
    ): MlsDevEnvelope {
        val envelope = MlsDevEnvelope.create(
            from = handle,
            to = toHandle,
            kind = kind,
            ciphertext = ciphertext,
            identityEpoch = identityEpoch,
            senderFingerprint = senderFingerprint
        ).copy(route = route)
        val queued = outbox.load(identityEpoch).toMutableList()
        val existing = queued.firstOrNull { it.id == envelope.id }
        if (existing != null) {
            require(existing.route == route) { "Conflicting delivery route" }
            return existing
        }
        queued.add(envelope)
        outbox.save(identityEpoch, queued)
        faults?.hit(MlsDevCrashPoint.AFTER_QUEUE_APPEND_BEFORE_TRANSMISSION)
        return envelope
    }

    @Synchronized
    fun encryptAndQueue(toHandle: String, plaintext: ByteArray, route: String = "TOR"): MlsDevEnvelope {
        require(route == "TOR" || route == "DIRECT")
        val ciphertext = client.encrypt(plaintext)
        // Crash here leaves the on-disk MLS state and queues untouched.
        faults?.hit(MlsDevCrashPoint.BEFORE_MLS_STATE_SAVE)
        val envelope = MlsDevEnvelope.create(
            from = handle,
            to = toHandle,
            kind = MlsDevEnvelope.KIND_APPLICATION,
            ciphertext = ciphertext,
            identityEpoch = identityEpoch
        ).copy(route = route)
        val queued = outbox.load(identityEpoch).toMutableList()
        val existing = queued.firstOrNull { it.id == envelope.id }
        if (existing != null) {
            require(existing.route == route) { "Conflicting delivery route" }
            return existing
        }
        queued.add(envelope)
        val sealedState = stateStore.exportSealed(client)
        val entry = MlsDevStateJournal.Entry(
            identityEpoch = identityEpoch,
            stateSealed = sealedState,
            outbox = queued,
            inbox = inbox.load(identityEpoch)
        )
        // Write-ahead commit: journal -> MLS state -> outbox -> clear journal.
        journal.save(entry)
        stateStore.saveSealed(sealedState)
        faults?.hit(MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND)
        outbox.save(identityEpoch, queued)
        journal.clear()
        faults?.hit(MlsDevCrashPoint.AFTER_QUEUE_APPEND_BEFORE_TRANSMISSION)
        return envelope
    }

    @Synchronized
    fun outboxEnvelopes(): List<MlsDevEnvelope> = outbox.load(identityEpoch)

    @Synchronized
    fun ackOutbox(envelopeId: String): Boolean {
        val queued = outbox.load(identityEpoch).toMutableList()
        val removed = queued.removeAll { it.id == envelopeId }
        if (removed) {
            outbox.save(identityEpoch, queued)
            faults?.hit(MlsDevCrashPoint.AFTER_REMOTE_ACK)
        }
        return removed
    }

    /**
     * Accepts fetched envelopes into the durable inbox before decryption.
     * Rejects wrong-recipient or stale-epoch envelopes before they reach MLS.
     */
    @Synchronized
    fun receive(envelopes: List<MlsDevEnvelope>): Int {
        val queued = inbox.load(identityEpoch).toMutableList()
        var added = 0
        for (envelope in envelopes) {
            require(envelope.to == handle) {
                "envelope for ${envelope.to} cannot enter $handle inbox"
            }
            if (envelope.identityEpoch != identityEpoch) {
                throw StaleIdentityEpochException(
                    "envelope epoch ${envelope.identityEpoch} does not match identity epoch $identityEpoch"
                )
            }
            if (queued.none { it.id == envelope.id }) {
                queued.add(envelope)
                added++
            }
        }
        if (added > 0) inbox.save(identityEpoch, queued)
        return added
    }

    /**
     * Commits a successful decrypt/join and removes the processed envelope from
     * the durable inbox through the encrypted journal. If a crash occurs after
     * MLS state replacement but before the inbox update, recovery replays both
     * snapshots so the plaintext is never presented twice.
     */
    private fun commitInbound(remainingInbox: List<MlsDevEnvelope>) {
        val sealedState = stateStore.exportSealed(client)
        val entry = MlsDevStateJournal.Entry(
            identityEpoch = identityEpoch,
            stateSealed = sealedState,
            outbox = outbox.load(identityEpoch),
            inbox = remainingInbox
        )
        journal.save(entry)
        stateStore.saveSealed(sealedState)
        faults?.hit(MlsDevCrashPoint.AFTER_DECRYPT_BEFORE_INBOX_UPDATE)
        inbox.save(identityEpoch, remainingInbox)
        journal.clear()
    }

    /**
     * Drains the durable inbox in order. Successful operations persist MLS state
     * and remove the envelope from the inbox through the journal so a crash cannot
     * replay an already-decrypted message after restart. Replayed or malformed
     * envelopes are reported in [DrainResult.rejected].
     */
    @Synchronized
    fun drainInbox(): DrainResult {
        val queued = inbox.load(identityEpoch).toMutableList()
        val joined = ArrayList<String>()
        val messages = ArrayList<DecryptedMessage>()
        val rejected = ArrayList<RejectedEnvelope>()
        var index = 0
        while (index < queued.size) {
            val envelope = queued[index]
            if (envelope.to != handle) {
                rejected.add(RejectedEnvelope(envelope.id, "recipient mismatch"))
                queued.removeAt(index)
                inbox.save(identityEpoch, queued)
                continue
            }
            if (envelope.identityEpoch != identityEpoch) {
                rejected.add(RejectedEnvelope(envelope.id, "identity epoch mismatch"))
                queued.removeAt(index)
                inbox.save(identityEpoch, queued)
                continue
            }
            when (envelope.kind) {
                MlsDevEnvelope.KIND_WELCOME -> {
                    if (envelope.senderFingerprint.isBlank()) {
                        rejected.add(RejectedEnvelope(envelope.id, "missing sender fingerprint"))
                        queued.removeAt(index)
                        inbox.save(identityEpoch, queued)
                        continue
                    }
                    try {
                        val snapshot = client.joinGroup(
                            envelope.ciphertext,
                            envelope.from,
                            envelope.senderFingerprint
                        )
                        val remaining = queued.toMutableList().also { it.removeAt(index) }
                        commitInbound(remaining)
                        queued.removeAt(index)
                        joined.add(snapshot.groupId)
                    } catch (error: FfiException) {
                        rejected.add(
                            RejectedEnvelope(envelope.id, "MLS rejected welcome: ${error.message}")
                        )
                        queued.removeAt(index)
                        inbox.save(identityEpoch, queued)
                    }
                }
                MlsDevEnvelope.KIND_APPLICATION -> {
                    try {
                        val plaintext = client.decrypt(envelope.ciphertext)
                        val remaining = queued.toMutableList().also { it.removeAt(index) }
                        commitInbound(remaining)
                        queued.removeAt(index)
                        messages.add(
                            DecryptedMessage(envelope.id, envelope.from, plaintext)
                        )
                    } catch (error: FfiException) {
                        rejected.add(
                            RejectedEnvelope(envelope.id, "MLS rejected message: ${error.message}")
                        )
                        queued.removeAt(index)
                        inbox.save(identityEpoch, queued)
                    }
                }
                else -> {
                    rejected.add(
                        RejectedEnvelope(envelope.id, "unknown envelope kind ${envelope.kind}")
                    )
                    queued.removeAt(index)
                    inbox.save(identityEpoch, queued)
                }
            }
        }
        return DrainResult(joined, messages, rejected)
    }

    @Synchronized
    fun saveState() {
        stateStore.save(client)
    }

    override fun close() {
        client.close()
    }
}
