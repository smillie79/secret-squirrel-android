package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.mls.FfiException
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupSnapshot
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupStart
import au.com.whiterabbit.secretsquirrels.mls.FfiPublicIdentity
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient
import java.io.File

/** Raised when an interrupted identity wipe must be completed before opening. */
class MlsDevWipePendingException(message: String) : IllegalStateException(message)

/**
 * Development-only MLS outbox/inbox/message-ledger wiring.
 *
 * [MlsDevStore] remains the single owner of OpenMLS client/group state. The
 * outbox and inbox stores persist sealed wire envelopes; the sealed message
 * ledger keeps encrypted received plaintext and explicit local delivery states
 * so a crash after decryption can recover an undisplayed message without
 * duplicating conversation entries.
 *
 * State-changing operations use an encrypted write-ahead journal
 * ([MlsDevStateJournal]): post-operation MLS state, outbox, inbox and message
 * snapshots are committed before individual files are replaced, then replayed
 * idempotently on the next open if a crash interrupted the commit. Corrupt
 * journals and missing/invalidated Keystore keys fail closed.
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
    messagesFileName: String = "$stateFileName.messages",
    private val faults: MlsDevFaults? = null,
    private val deliveryReceiptsEnabled: Boolean = true,
    private val readReceiptsEnabled: Boolean = false
) : AutoCloseable {
    companion object {
        private const val WIPE_MARKER_SCHEMA = "ss-mls-dev-wipe-v1"

        fun wipeMarkerName(stateFileName: String): String = "$stateFileName.wipe-pending"

        /**
         * Deletes journal, state, queues, message ledger and Keystore key for a
         * dev identity without opening/recovering it. A marker is written first
         * and removed last so an interrupted wipe fails closed instead of
         * replaying pending recovery or resurrecting old messages.
         */
        fun wipeIdentity(
            context: Context,
            handle: String,
            keyAlias: String = MlsDevKeystore.DEFAULT_ALIAS,
            stateFileName: String = MlsDevStore.DEFAULT_FILE_NAME,
            outboxFileName: String = "ss_mls_dev_outbox.bin",
            inboxFileName: String = "ss_mls_dev_inbox.bin",
            journalFileName: String = "$stateFileName.journal",
            messagesFileName: String = "$stateFileName.messages",
            faults: MlsDevFaults? = null
        ) {
            val appContext = context.applicationContext
            val marker = File(appContext.filesDir, wipeMarkerName(stateFileName))
            val markerFile = AtomicFile(marker)
            val stream = markerFile.startWrite()
            try {
                stream.write((WIPE_MARKER_SCHEMA + "\n").toByteArray(Charsets.UTF_8))
                markerFile.finishWrite(stream)
            } catch (error: Exception) {
                markerFile.failWrite(stream)
                throw error
            }
            val keystore = MlsDevKeystore(keyAlias)
            val stateStore = MlsDevStore(context, handle, stateFileName, keyAlias)
            val outbox = MlsDevQueueStore(context, handle, "outbox", outboxFileName, keystore)
            val inbox = MlsDevQueueStore(context, handle, "inbox", inboxFileName, keystore)
            val journal = MlsDevStateJournal(context, handle, journalFileName, keystore)
            val messages = MlsDevMessageStore(context, handle, messagesFileName, keystore)

            // Delete the journal first so no pending recovery can run after a crash.
            journal.deleteFiles()
            faults?.hit(MlsDevCrashPoint.WIPE_AFTER_JOURNAL_DELETE)
            outbox.deleteFiles()
            inbox.deleteFiles()
            stateStore.deleteFiles()
            messages.deleteFiles()
            faults?.hit(MlsDevCrashPoint.WIPE_AFTER_DATA_FILES_DELETE)
            if (!keystore.deleteKey() || keystore.hasKey()) {
                throw IllegalStateException("Keystore key deletion failed")
            }
            faults?.hit(MlsDevCrashPoint.WIPE_AFTER_KEY_DELETE)

            val remaining = listOf(
                stateFileName, outboxFileName, inboxFileName, journalFileName, messagesFileName,
                MlsDevStore.setupMarkerName(stateFileName)
            ).flatMap { name ->
                listOf(
                    File(appContext.filesDir, name),
                    File(appContext.filesDir, "$name.bak"),
                    File(appContext.filesDir, "$name.new")
                )
            }.filter { it.exists() }
            if (remaining.isNotEmpty()) {
                throw IllegalStateException(
                    "Identity wipe incomplete: " + remaining.joinToString(",") { it.name }
                )
            }
            markerFile.delete()
            if (marker.exists()) {
                throw IllegalStateException("Identity wipe marker could not be removed")
            }
        }
    }

    data class DecryptedMessage(
        val envelopeId: String,
        val from: String,
        val plaintext: ByteArray
    )

    data class RejectedEnvelope(val envelopeId: String, val reason: String)

    data class DrainResult(
        val joinedGroups: List<String>,
        val messages: List<DecryptedMessage>,
        val rejected: List<RejectedEnvelope>,
        val alreadyDelivered: List<String> = emptyList(),
        val receipts: List<MlsDevReceiptEvent> = emptyList()
    )

    private val appContext = context.applicationContext
    private val wipeMarker = File(appContext.filesDir, wipeMarkerName(stateFileName))
    private val stateStore = MlsDevStore(context, handle, stateFileName, keyAlias, faults)
    private val keystore = MlsDevKeystore(keyAlias)
    private val outbox = MlsDevQueueStore(context, handle, "outbox", outboxFileName, keystore, faults)
    private val inbox = MlsDevQueueStore(context, handle, "inbox", inboxFileName, keystore, faults)
    private val journal = MlsDevStateJournal(context, handle, journalFileName, keystore, faults)
    private val messages = MlsDevMessageStore(context, handle, messagesFileName, keystore, faults)

    private val client: MlsFfiClient = run {
        if (wipeMarker.exists()) {
            throw MlsDevWipePendingException(
                "Identity wipe pending for $handle; complete MlsDevMessaging.wipeIdentity first"
            )
        }
        recoverJournalIfPresent()
        stateStore.loadOrCreate()
    }

    private fun recoverJournalIfPresent() {
        val entry = journal.load(identityEpoch) ?: return
        stateStore.saveSealed(entry.stateSealed)
        faults?.hit(MlsDevCrashPoint.RECOVERY_AFTER_STATE_WRITE)
        outbox.save(identityEpoch, entry.outbox)
        faults?.hit(MlsDevCrashPoint.RECOVERY_AFTER_OUTBOX_WRITE)
        inbox.save(identityEpoch, entry.inbox)
        faults?.hit(MlsDevCrashPoint.RECOVERY_AFTER_INBOX_WRITE)
        messages.save(identityEpoch, entry.messages)
        faults?.hit(MlsDevCrashPoint.RECOVERY_BEFORE_JOURNAL_CLEAR)
        journal.clear()
    }

    /**
     * Journal-first commit across state, outbox, message ledger and inbox.
     * The optional crash points preserve the historical boundary semantics:
     * [faultAfterState] crashes after MLS state replacement, and
     * [faultAfterAckWrite] crashes after outbox/ledger acknowledgement writes.
     */
    private fun commit(
        stateSealed: ByteArray,
        newOutbox: List<MlsDevEnvelope>,
        newInbox: List<MlsDevEnvelope>,
        newMessages: List<MlsDevMessageRecord>,
        faultAfterState: MlsDevCrashPoint? = null,
        faultAfterAckWrite: MlsDevCrashPoint? = null
    ) {
        val entry = MlsDevStateJournal.Entry(
            identityEpoch = identityEpoch,
            stateSealed = stateSealed,
            outbox = newOutbox,
            inbox = newInbox,
            messages = newMessages
        )
        journal.save(entry)
        stateStore.saveSealed(stateSealed)
        if (faultAfterState != null) faults?.hit(faultAfterState)
        outbox.save(identityEpoch, newOutbox)
        messages.save(identityEpoch, newMessages)
        inbox.save(identityEpoch, newInbox)
        if (faultAfterAckWrite != null) faults?.hit(faultAfterAckWrite)
        journal.clear()
    }

    private fun encryptControlEnvelope(
        toHandle: String,
        receipt: MlsDevReceipt,
        route: String
    ): MlsDevEnvelope {
        val control = MlsDevReceipts.encode(receipt.type, receipt.envelopeId)
        val ciphertext = try {
            faults?.hitReceiptEncryptionFailure()
            client.encrypt(control)
        } finally {
            control.fill(0)
        }
        return MlsDevEnvelope.create(
            from = handle,
            to = toHandle,
            kind = MlsDevEnvelope.KIND_APPLICATION,
            ciphertext = ciphertext,
            identityEpoch = identityEpoch
        ).copy(route = route)
    }

    private fun applyReceipt(
        ledger: List<MlsDevMessageRecord>,
        receipt: MlsDevReceipt
    ): MutableList<MlsDevMessageRecord> {
        val result = ledger.toMutableList()
        val index = result.indexOfFirst {
            it.direction == MlsDevMessageDirection.OUTBOUND &&
                it.envelopeId == receipt.envelopeId
        }
        if (index < 0) return result
        val record = result[index]
        val newState = when (receipt.type) {
            MlsDevReceiptType.DELIVERY -> when (record.state) {
                MlsDevDeliveryState.QUEUED,
                MlsDevDeliveryState.RELAY_ACCEPTED -> MlsDevDeliveryState.DELIVERED
                MlsDevDeliveryState.DELIVERED,
                MlsDevDeliveryState.READ -> record.state
            }
            MlsDevReceiptType.READ -> if (!readReceiptsEnabled) {
                record.state
            } else when (record.state) {
                MlsDevDeliveryState.QUEUED,
                MlsDevDeliveryState.RELAY_ACCEPTED,
                MlsDevDeliveryState.DELIVERED -> MlsDevDeliveryState.READ
                MlsDevDeliveryState.READ -> MlsDevDeliveryState.READ
            }
        }
        if (newState != record.state) result[index] = record.copy(state = newState)
        return result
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
        // Crash here leaves the on-disk MLS state, queues and ledger untouched.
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
        val ledger = messages.load(identityEpoch).toMutableList()
        if (ledger.none { it.envelopeId == envelope.id }) {
            ledger.add(
                MlsDevMessageRecord(
                    envelopeId = envelope.id,
                    direction = MlsDevMessageDirection.OUTBOUND,
                    peer = toHandle,
                    route = route,
                    state = MlsDevDeliveryState.QUEUED,
                    plaintext = plaintext.copyOf()
                )
            )
        }
        val sealedState = stateStore.exportSealed(client)
        commit(
            stateSealed = sealedState,
            newOutbox = queued,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger,
            faultAfterState = MlsDevCrashPoint.AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND
        )
        faults?.hit(MlsDevCrashPoint.AFTER_QUEUE_APPEND_BEFORE_TRANSMISSION)
        return envelope
    }

    @Synchronized
    fun outboxEnvelopes(): List<MlsDevEnvelope> = outbox.load(identityEpoch)

    /**
     * Removes a relay-accepted envelope from the outbox and advances its ledger
     * record to RELAY_ACCEPTED. Safe to retry after a crash before/after write.
     */
    @Synchronized
    fun ackOutbox(envelopeId: String, relayId: String? = null): Boolean {
        val queued = outbox.load(identityEpoch).toMutableList()
        val removed = queued.removeAll { it.id == envelopeId }
        if (!removed) return false
        val ledger = messages.load(identityEpoch).toMutableList()
        val index = ledger.indexOfFirst { it.envelopeId == envelopeId }
        if (index >= 0) {
            val record = ledger[index]
            if (record.direction == MlsDevMessageDirection.OUTBOUND) {
                when (record.state) {
                    MlsDevDeliveryState.QUEUED -> {
                        ledger[index] = record.copy(
                            state = MlsDevDeliveryState.RELAY_ACCEPTED,
                            relayId = relayId ?: record.relayId
                        )
                    }
                    MlsDevDeliveryState.RELAY_ACCEPTED -> {
                        if (relayId != null && relayId != record.relayId) {
                            ledger[index] = record.copy(relayId = relayId)
                        }
                    }
                    else -> Unit
                }
            }
        }
        val sealedState = stateStore.exportSealed(client)
        commit(
            stateSealed = sealedState,
            newOutbox = queued,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger,
            faultAfterAckWrite = MlsDevCrashPoint.AFTER_REMOTE_ACK
        )
        return true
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
     * Drains the durable inbox in order. A successful application decrypt is
     * durable in the encrypted message ledger and removed from the inbox in the
     * same journaled commit before this method returns, so remote ACK can only
     * happen after encrypted durable persistence. Duplicate envelope ids are
     * recognised without creating duplicate conversation entries.
     */
    @Synchronized
    fun drainInbox(): DrainResult {
        val queued = inbox.load(identityEpoch).toMutableList()
        val ledger = messages.load(identityEpoch).toMutableList()
        val joined = ArrayList<String>()
        val delivered = ArrayList<DecryptedMessage>()
        val rejected = ArrayList<RejectedEnvelope>()
        val alreadyDelivered = ArrayList<String>()
        val receiptEvents = ArrayList<MlsDevReceiptEvent>()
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
            if (ledger.any { it.envelopeId == envelope.id }) {
                val remaining = queued.toMutableList().also { it.removeAt(index) }
                commit(
                    stateSealed = stateStore.exportSealed(client),
                    newOutbox = outbox.load(identityEpoch),
                    newInbox = remaining,
                    newMessages = ledger
                )
                queued.removeAt(index)
                alreadyDelivered.add(envelope.id)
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
                        commit(
                            stateSealed = stateStore.exportSealed(client),
                            newOutbox = outbox.load(identityEpoch),
                            newInbox = remaining,
                            newMessages = ledger
                        )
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
                        val control = MlsDevReceipts.decode(plaintext)
                        if (control != null) {
                            plaintext.fill(0)
                            val remaining = queued.toMutableList().also { it.removeAt(index) }
                            val updatedLedger = applyReceipt(ledger, control)
                            commit(
                                stateSealed = stateStore.exportSealed(client),
                                newOutbox = outbox.load(identityEpoch),
                                newInbox = remaining,
                                newMessages = updatedLedger
                            )
                            ledger.clear()
                            ledger.addAll(updatedLedger)
                            queued.removeAt(index)
                            receiptEvents.add(
                                MlsDevReceiptEvent(envelope.id, control.type, control.envelopeId)
                            )
                            continue
                        }
                        val remaining = queued.toMutableList().also { it.removeAt(index) }
                        val record = MlsDevMessageRecord(
                            envelopeId = envelope.id,
                            direction = MlsDevMessageDirection.INBOUND,
                            peer = envelope.from,
                            route = envelope.route,
                            state = MlsDevDeliveryState.DELIVERED,
                            plaintext = plaintext
                        )
                        val newLedger = ledger.toMutableList().also { it.add(record) }
                        val newOutbox = outbox.load(identityEpoch).toMutableList()
                        if (deliveryReceiptsEnabled) {
                            // A receipt problem must never reject or drop the decrypted message.
                            try {
                                val receiptEnvelope = encryptControlEnvelope(
                                    envelope.from,
                                    MlsDevReceipt(MlsDevReceiptType.DELIVERY, envelope.id),
                                    envelope.route
                                )
                                if (newOutbox.none { it.id == receiptEnvelope.id }) {
                                    newOutbox.add(receiptEnvelope)
                                }
                            } catch (_: Exception) {
                                // Message still commits as DELIVERED; receipt is simply not queued.
                            }
                        }
                        commit(
                            stateSealed = stateStore.exportSealed(client),
                            newOutbox = newOutbox,
                            newInbox = remaining,
                            newMessages = newLedger,
                            faultAfterState = MlsDevCrashPoint.AFTER_DECRYPT_BEFORE_INBOX_UPDATE
                        )
                        ledger.add(record)
                        queued.removeAt(index)
                        delivered.add(DecryptedMessage(envelope.id, envelope.from, plaintext))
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
        return DrainResult(joined, delivered, rejected, alreadyDelivered, receiptEvents)
    }

    /** Plaintext-free status views for explicit delivery-state tracking. */
    @Synchronized
    fun messageStatuses(): List<MlsDevMessageStatus> =
        messages.load(identityEpoch).map {
            MlsDevMessageStatus(
                envelopeId = it.envelopeId,
                direction = it.direction,
                peer = it.peer,
                route = it.route,
                state = it.state,
                relayId = it.relayId
            )
        }

    @Synchronized
    fun messageState(envelopeId: String): MlsDevDeliveryState? =
        messages.load(identityEpoch).firstOrNull { it.envelopeId == envelopeId }?.state

    /** Returns copies of received, durably persisted but not yet READ messages. */
    @Synchronized
    fun pendingInbound(): List<DecryptedMessage> =
        messages.load(identityEpoch)
            .filter {
                it.direction == MlsDevMessageDirection.INBOUND &&
                    it.state == MlsDevDeliveryState.DELIVERED
            }
            .mapNotNull { record ->
                val plaintext = record.plaintext ?: return@mapNotNull null
                DecryptedMessage(record.envelopeId, record.peer, plaintext.copyOf())
            }

    @Synchronized
    fun markDelivered(envelopeId: String): Boolean {
        val ledger = messages.load(identityEpoch).toMutableList()
        val index = ledger.indexOfFirst { it.envelopeId == envelopeId }
        if (index < 0) return false
        val record = ledger[index]
        if (record.direction != MlsDevMessageDirection.OUTBOUND) {
            throw IllegalStateException("Only outbound messages can be marked delivered")
        }
        if (record.state == MlsDevDeliveryState.DELIVERED) return true
        if (record.state != MlsDevDeliveryState.RELAY_ACCEPTED) {
            throw IllegalStateException("Cannot mark ${record.state} message as DELIVERED")
        }
        ledger[index] = record.copy(state = MlsDevDeliveryState.DELIVERED)
        commit(
            stateSealed = stateStore.exportSealed(client),
            newOutbox = outbox.load(identityEpoch),
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger
        )
        return true
    }

    @Synchronized
    fun markRead(envelopeId: String): Boolean {
        val ledger = messages.load(identityEpoch).toMutableList()
        val index = ledger.indexOfFirst { it.envelopeId == envelopeId }
        if (index < 0) return false
        val record = ledger[index]
        if (record.state == MlsDevDeliveryState.READ) return true
        if (record.state != MlsDevDeliveryState.DELIVERED) {
            throw IllegalStateException("Cannot mark ${record.state} message as READ")
        }
        ledger[index] = record.copy(state = MlsDevDeliveryState.READ)
        val newOutbox = outbox.load(identityEpoch).toMutableList()
        if (readReceiptsEnabled && record.direction == MlsDevMessageDirection.INBOUND) {
            // A failed read-receipt encryption must not block marking the message READ.
            val receiptEnvelope = try {
                encryptControlEnvelope(
                    record.peer,
                    MlsDevReceipt(MlsDevReceiptType.READ, record.envelopeId),
                    record.route
                )
            } catch (_: Exception) {
                null
            }
            if (receiptEnvelope != null && newOutbox.none { it.id == receiptEnvelope.id }) {
                newOutbox.add(receiptEnvelope)
            }
        }
        commit(
            stateSealed = stateStore.exportSealed(client),
            newOutbox = newOutbox,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger
        )
        return true
    }

    @Synchronized
    fun saveState() {
        stateStore.save(client)
    }

    override fun close() {
        client.close()
    }
}
