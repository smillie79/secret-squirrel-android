package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.mls.FfiException
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupSnapshot
import au.com.whiterabbit.secretsquirrels.mls.FfiMembershipChange
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupStart
import au.com.whiterabbit.secretsquirrels.mls.FfiPublicIdentity
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient
import java.io.File

/** Raised when an interrupted identity wipe must be completed before opening. */
class MlsWipePendingException(message: String) : IllegalStateException(message)

/**
 * Internet-only MLS outbox/inbox and encrypted message-store wiring.
 *
 * [MlsStateStore] owns the OpenMLS client/group state. Outbox and inbox stores
 * persist sealed wire envelopes; [MlsMessageStore] persists each encrypted
 * message record as its own sealed SQLite row. State-changing operations write
 * an encrypted write-ahead journal ([MlsStateJournal]) before replacing the
 * individual stores, then replay it idempotently on the next open. Corrupt
 * journals and missing/invalidated Keystore keys fail closed.
 */
class MlsMessaging(
    context: Context,
    val handle: String,
    val identityEpoch: Long,
    keyAlias: String = MlsKeystore.DEFAULT_ALIAS,
    stateFileName: String = MlsStateStore.DEFAULT_FILE_NAME,
    outboxFileName: String = "ss_secure_text_internet_outbox.bin",
    inboxFileName: String = "ss_secure_text_internet_inbox.bin",
    journalFileName: String = "$stateFileName.journal",
    messagesFileName: String = "ss_secure_text_internet_messages.db",
    private val deliveryReceiptsEnabled: Boolean = true,
    private val readReceiptsEnabled: Boolean = false
) : AutoCloseable {
    companion object {
        private const val WIPE_MARKER_SCHEMA = "ss-secure-text-wipe-v1"

        fun wipeMarkerName(stateFileName: String): String = "$stateFileName.wipe-pending"

        /**
         * Deletes journal, state, queues, message ledger and Keystore key for an
         * internet identity without opening/recovering it. A marker is written first
         * and removed last so an interrupted wipe fails closed instead of
         * replaying pending recovery or resurrecting old messages.
         */
        fun wipeIdentity(
            context: Context,
            handle: String,
            keyAlias: String = MlsKeystore.DEFAULT_ALIAS,
            stateFileName: String = MlsStateStore.DEFAULT_FILE_NAME,
            outboxFileName: String = "ss_secure_text_internet_outbox.bin",
            inboxFileName: String = "ss_secure_text_internet_inbox.bin",
            journalFileName: String = "$stateFileName.journal",
            messagesFileName: String = "ss_secure_text_internet_messages.db"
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
            val keystore = MlsKeystore(keyAlias)
            val stateStore = MlsStateStore(context, handle, stateFileName, keyAlias)
            val outbox = MlsQueueStore(context, handle, "outbox", outboxFileName, keystore)
            val inbox = MlsQueueStore(context, handle, "inbox", inboxFileName, keystore)
            val journal = MlsStateJournal(context, handle, journalFileName, keystore)
            val messages = MlsMessageStore(context, handle, messagesFileName, keystore)

            // Delete the journal first so no pending recovery can run after a crash.
            journal.deleteFiles()
            outbox.deleteFiles()
            inbox.deleteFiles()
            stateStore.deleteFiles()
            messages.deleteFiles()
            SecureGroupStore(context, handle, keyAlias).deleteFiles()
            if (!keystore.deleteKey() || keystore.hasKey()) {
                throw IllegalStateException("Keystore key deletion failed")
            }

            val remaining = listOf(
                stateFileName, outboxFileName, inboxFileName, journalFileName, messagesFileName,
                SecureGroupStore.DEFAULT_FILE_NAME, MlsStateStore.setupMarkerName(stateFileName)
            ).flatMap { name ->
                listOf(
                    File(appContext.filesDir, name),
                    File(appContext.filesDir, "$name.bak"),
                    File(appContext.filesDir, "$name.new")
                )
            }.filter { it.exists() } + messages.remainingFiles()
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
        val plaintext: ByteArray,
        val groupId: String = ""
    )

    data class RejectedEnvelope(val envelopeId: String, val reason: String)

    data class GroupEvent(
        val groupId: String,
        val kind: String,
        val from: String,
        val epoch: Long
    )

    data class DrainResult(
        val joinedGroups: List<String>,
        val messages: List<DecryptedMessage>,
        val rejected: List<RejectedEnvelope>,
        val alreadyDelivered: List<String> = emptyList(),
        val receipts: List<MlsReceiptEvent> = emptyList(),
        val groupEvents: List<GroupEvent> = emptyList()
    )

    private val appContext = context.applicationContext
    private val wipeMarker = File(appContext.filesDir, wipeMarkerName(stateFileName))
    private val stateStore = MlsStateStore(context, handle, stateFileName, keyAlias )
    private val keystore = MlsKeystore(keyAlias)
    private val outbox = MlsQueueStore(context, handle, "outbox", outboxFileName, keystore )
    private val inbox = MlsQueueStore(context, handle, "inbox", inboxFileName, keystore )
    private val journal = MlsStateJournal(context, handle, journalFileName, keystore )
    private val messages = MlsMessageStore(context, handle, messagesFileName, keystore )
    private val groupStore = SecureGroupStore(context, handle, keyAlias)

    private val client: MlsFfiClient = run {
        if (wipeMarker.exists()) {
            throw MlsWipePendingException(
                "Identity wipe pending for $handle; complete MlsMessaging.wipeIdentity first"
            )
        }
        recoverJournalIfPresent()
        stateStore.loadOrCreate()
    }

    private fun recoverJournalIfPresent() {
        val entry = journal.load(identityEpoch) ?: return
        stateStore.saveSealed(entry.stateSealed)
        outbox.save(identityEpoch, entry.outbox)
        inbox.save(identityEpoch, entry.inbox)
        messages.save(identityEpoch, entry.messages)
        journal.clear()
    }

    /**
     * Journal-first commit across state, outbox, message ledger and inbox.
     * The optional crash points preserve the historical boundary semantics:
     */
    private fun commit(
        stateSealed: ByteArray,
        newOutbox: List<MlsEnvelope>,
        newInbox: List<MlsEnvelope>,
        newMessages: List<MlsMessageRecord>,
    ) {
        val entry = MlsStateJournal.Entry(
            identityEpoch = identityEpoch,
            stateSealed = stateSealed,
            outbox = newOutbox,
            inbox = newInbox,
            messages = newMessages
        )
        journal.save(entry)
        stateStore.saveSealed(stateSealed)
        outbox.save(identityEpoch, newOutbox)
        messages.save(identityEpoch, newMessages)
        inbox.save(identityEpoch, newInbox)
        journal.clear()
    }

    private fun encryptControlEnvelope(
        toHandle: String,
        receipt: MlsReceipt,
        route: String
    ): MlsEnvelope {
        val control = MlsReceipts.encode(receipt.type, receipt.envelopeId)
        val ciphertext = try {
            client.encrypt(control)
        } finally {
            control.fill(0)
        }
        return MlsEnvelope.create(
            from = handle,
            to = toHandle,
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = ciphertext,
            identityEpoch = identityEpoch
        ).copy(route = route)
    }

    private fun applyReceipt(
        ledger: List<MlsMessageRecord>,
        receipt: MlsReceipt
    ): MutableList<MlsMessageRecord> {
        val result = ledger.toMutableList()
        val index = result.indexOfFirst {
            it.direction == MlsMessageDirection.OUTBOUND &&
                it.envelopeId == receipt.envelopeId
        }
        if (index < 0) return result
        val record = result[index]
        val newState = when (receipt.type) {
            MlsReceiptType.DELIVERY -> when (record.state) {
                MlsDeliveryState.QUEUED,
                MlsDeliveryState.RELAY_ACCEPTED -> MlsDeliveryState.DELIVERED
                MlsDeliveryState.DELIVERED,
                MlsDeliveryState.READ -> record.state
            }
            MlsReceiptType.READ -> if (!readReceiptsEnabled) {
                record.state
            } else when (record.state) {
                MlsDeliveryState.QUEUED,
                MlsDeliveryState.RELAY_ACCEPTED,
                MlsDeliveryState.DELIVERED -> MlsDeliveryState.READ
                MlsDeliveryState.READ -> MlsDeliveryState.READ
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

    // ---- multi-person group chat (0.4.0 Stage A) ----

    @Synchronized
    fun groupRegistry(): List<SecureGroupInfo> = groupStore.load()

    @Synchronized
    fun saveGroupRegistry(groups: List<SecureGroupInfo>) = groupStore.save(groups)

    @Synchronized
    fun deleteGroupRegistry() = groupStore.deleteFiles()

    @Synchronized
    fun listGroups(): List<FfiGroupSnapshot> = client.listGroups()

    @Synchronized
    fun snapshotGroup(groupId: String): FfiGroupSnapshot = client.snapshotGroup(groupId)

    @Synchronized
    fun createGroupMulti(
        peerKeyPackages: List<ByteArray>,
        peerHandles: List<String>,
        peerFingerprints: List<String>
    ): FfiGroupStart {
        val start = client.createGroupMulti(peerKeyPackages, peerHandles, peerFingerprints)
        stateStore.save(client)
        return start
    }

    @Synchronized
    fun addGroupMembers(
        groupId: String,
        peerKeyPackages: List<ByteArray>,
        peerHandles: List<String>,
        peerFingerprints: List<String>
    ): FfiMembershipChange {
        val change = client.addMembers(groupId, peerKeyPackages, peerHandles, peerFingerprints)
        stateStore.save(client)
        return change
    }

    @Synchronized
    fun removeGroupMember(groupId: String, fingerprint: String): FfiMembershipChange {
        val change = client.removeMember(groupId, fingerprint)
        stateStore.save(client)
        return change
    }

    @Synchronized
    fun leaveGroup(groupId: String): FfiMembershipChange {
        val change = client.leaveGroup(groupId)
        stateStore.save(client)
        return change
    }

    @Synchronized
    fun commitPendingGroup(groupId: String): FfiMembershipChange {
        val change = client.commitPending(groupId)
        stateStore.save(client)
        return change
    }

    /**
     * Encrypts one group message and fans it out as one envelope per recipient.
     * One MLS ciphertext is shared by all envelopes (same group epoch).
     */
    @Synchronized
    fun encryptForGroup(
        groupId: String,
        plaintext: ByteArray,
        recipients: List<String>,
        senderFingerprint: String = ""
    ): List<MlsEnvelope> {
        require(plaintext.isNotEmpty() && plaintext.size <= 4096) { "invalid secure text size" }
        require(recipients.isNotEmpty()) { "no group recipients" }
        val ciphertext = client.encryptFor(groupId, plaintext)
        val queued = outbox.load(identityEpoch).toMutableList()
        val ledger = messages.load(identityEpoch).toMutableList()
        val created = ArrayList<MlsEnvelope>()
        for (toHandle in recipients) {
            val envelope = MlsEnvelope.create(
                from = handle,
                to = toHandle,
                kind = MlsEnvelope.KIND_APPLICATION,
                ciphertext = ciphertext,
                identityEpoch = identityEpoch,
                senderFingerprint = senderFingerprint
            )
            created.add(envelope)
            if (queued.none { it.id == envelope.id }) queued.add(envelope)
            if (ledger.none { it.envelopeId == envelope.id }) {
                ledger.add(
                    MlsMessageRecord(
                        envelopeId = envelope.id,
                        direction = MlsMessageDirection.OUTBOUND,
                        peer = toHandle,
                        route = "INTERNET",
                        state = MlsDeliveryState.QUEUED,
                        plaintext = plaintext.copyOf(),
                        groupId = groupId
                    )
                )
            }
        }
        commit(
            stateSealed = stateStore.exportSealed(client),
            newOutbox = queued,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger
        )
        return created
    }

    /** Queues one envelope per recipient (welcome, commit or proposal fan-out). */
    @Synchronized
    fun queueOutgoingMany(
        recipients: List<String>,
        kind: String,
        ciphertext: ByteArray,
        senderFingerprint: String = ""
    ): List<MlsEnvelope> {
        require(recipients.isNotEmpty()) { "no recipients" }
        val queued = outbox.load(identityEpoch).toMutableList()
        val created = ArrayList<MlsEnvelope>()
        for (toHandle in recipients) {
            val envelope = MlsEnvelope.create(
                from = handle,
                to = toHandle,
                kind = kind,
                ciphertext = ciphertext,
                identityEpoch = identityEpoch,
                senderFingerprint = senderFingerprint
            )
            created.add(envelope)
            if (queued.none { it.id == envelope.id }) queued.add(envelope)
        }
        outbox.save(identityEpoch, queued)
        return created
    }

    fun safetyNumber(other: FfiPublicIdentity): String = client.safetyNumber(other)

    @Synchronized
    fun queueOutgoing(
        toHandle: String,
        kind: String,
        ciphertext: ByteArray,
        senderFingerprint: String = "",
        route: String = "INTERNET"
    ): MlsEnvelope {
        val envelope = MlsEnvelope.create(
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
        return envelope
    }

    @Synchronized
    fun encryptAndQueue(toHandle: String, plaintext: ByteArray, route: String = "INTERNET"): MlsEnvelope {
        require(route == "INTERNET") { "secure text is internet-only" }
        require(plaintext.isNotEmpty() && plaintext.size <= 4096) { "invalid secure text size" }
        val ciphertext = client.encrypt(plaintext)
        val envelope = MlsEnvelope.create(
            from = handle,
            to = toHandle,
            kind = MlsEnvelope.KIND_APPLICATION,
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
                MlsMessageRecord(
                    envelopeId = envelope.id,
                    direction = MlsMessageDirection.OUTBOUND,
                    peer = toHandle,
                    route = route,
                    state = MlsDeliveryState.QUEUED,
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
        )
        return envelope
    }

    @Synchronized
    fun outboxEnvelopes(): List<MlsEnvelope> = outbox.load(identityEpoch)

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
            if (record.direction == MlsMessageDirection.OUTBOUND) {
                when (record.state) {
                    MlsDeliveryState.QUEUED -> {
                        ledger[index] = record.copy(
                            state = MlsDeliveryState.RELAY_ACCEPTED,
                            relayId = relayId ?: record.relayId
                        )
                    }
                    MlsDeliveryState.RELAY_ACCEPTED -> {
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
        )
        return true
    }

    /**
     * Accepts fetched envelopes into the durable inbox before decryption.
     * Rejects wrong-recipient or stale-epoch envelopes before they reach MLS.
     */
    @Synchronized
    fun receive(envelopes: List<MlsEnvelope>): Int {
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
        val receiptEvents = ArrayList<MlsReceiptEvent>()
        val groupEvents = ArrayList<GroupEvent>()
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
                MlsEnvelope.KIND_WELCOME,
                MlsEnvelope.KIND_APPLICATION,
                MlsEnvelope.KIND_COMMIT,
                MlsEnvelope.KIND_PROPOSAL -> {
                    if (envelope.kind == MlsEnvelope.KIND_WELCOME && envelope.senderFingerprint.isBlank()) {
                        rejected.add(RejectedEnvelope(envelope.id, "missing sender fingerprint"))
                        queued.removeAt(index)
                        inbox.save(identityEpoch, queued)
                        continue
                    }
                    try {
                        val result = client.processIncoming(envelope.ciphertext)
                        when (result.kind) {
                            "welcome" -> {
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                commit(
                                    stateSealed = stateStore.exportSealed(client),
                                    newOutbox = outbox.load(identityEpoch),
                                    newInbox = remaining,
                                    newMessages = ledger
                                )
                                queued.removeAt(index)
                                joined.add(result.groupId)
                                groupEvents.add(GroupEvent(result.groupId, "welcome", envelope.from, result.epoch.toLong()))
                            }
                            "application" -> {
                                val plaintext = result.plaintext
                                val control = MlsReceipts.decode(plaintext)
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
                                        MlsReceiptEvent(envelope.id, control.type, control.envelopeId)
                                    )
                                    continue
                                }
                                if (plaintext.isEmpty() || plaintext.size > 4096) {
                                    plaintext.fill(0)
                                    rejected.add(RejectedEnvelope(envelope.id, "invalid message size"))
                                    queued.removeAt(index)
                                    inbox.save(identityEpoch, queued)
                                    continue
                                }
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                val record = MlsMessageRecord(
                                    envelopeId = envelope.id,
                                    direction = MlsMessageDirection.INBOUND,
                                    peer = envelope.from,
                                    route = envelope.route,
                                    state = MlsDeliveryState.DELIVERED,
                                    plaintext = plaintext,
                                    groupId = result.groupId
                                )
                                val newLedger = ledger.toMutableList().also { it.add(record) }
                                val newOutbox = outbox.load(identityEpoch).toMutableList()
                                if (deliveryReceiptsEnabled) {
                                    // A receipt problem must never reject or drop the decrypted message.
                                    try {
                                        val receiptEnvelope = encryptControlEnvelope(
                                            envelope.from,
                                            MlsReceipt(MlsReceiptType.DELIVERY, envelope.id),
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
                                )
                                ledger.add(record)
                                queued.removeAt(index)
                                delivered.add(DecryptedMessage(envelope.id, envelope.from, plaintext, result.groupId))
                            }
                            "commit", "proposal" -> {
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                commit(
                                    stateSealed = stateStore.exportSealed(client),
                                    newOutbox = outbox.load(identityEpoch),
                                    newInbox = remaining,
                                    newMessages = ledger
                                )
                                queued.removeAt(index)
                                groupEvents.add(GroupEvent(result.groupId, result.kind, envelope.from, result.epoch.toLong()))
                            }
                            "own" -> {
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                commit(
                                    stateSealed = stateStore.exportSealed(client),
                                    newOutbox = outbox.load(identityEpoch),
                                    newInbox = remaining,
                                    newMessages = ledger
                                )
                                queued.removeAt(index)
                                alreadyDelivered.add(envelope.id)
                            }
                            else -> {
                                rejected.add(RejectedEnvelope(envelope.id, "unsupported MLS message"))
                                queued.removeAt(index)
                                inbox.save(identityEpoch, queued)
                            }
                        }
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
        return DrainResult(joined, delivered, rejected, alreadyDelivered, receiptEvents, groupEvents)
    }

    /** Plaintext-free status views for explicit delivery-state tracking. */
    @Synchronized
    fun messageStatuses(): List<MlsMessageStatus> =
        messages.load(identityEpoch).map {
            MlsMessageStatus(
                envelopeId = it.envelopeId,
                direction = it.direction,
                peer = it.peer,
                route = it.route,
                state = it.state,
                relayId = it.relayId
            )
        }

    @Synchronized
    fun messageState(envelopeId: String): MlsDeliveryState? =
        messages.load(identityEpoch).firstOrNull { it.envelopeId == envelopeId }?.state

    /** Returns copies of received, durably persisted but not yet READ messages. */
    @Synchronized
    fun pendingInbound(): List<DecryptedMessage> =
        messages.load(identityEpoch)
            .filter {
                it.direction == MlsMessageDirection.INBOUND &&
                    it.state == MlsDeliveryState.DELIVERED
            }
            .mapNotNull { record ->
                val plaintext = record.plaintext ?: return@mapNotNull null
                DecryptedMessage(record.envelopeId, record.peer, plaintext.copyOf(), record.groupId)
            }

    @Synchronized
    fun markDelivered(envelopeId: String): Boolean {
        val ledger = messages.load(identityEpoch).toMutableList()
        val index = ledger.indexOfFirst { it.envelopeId == envelopeId }
        if (index < 0) return false
        val record = ledger[index]
        if (record.direction != MlsMessageDirection.OUTBOUND) {
            throw IllegalStateException("Only outbound messages can be marked delivered")
        }
        if (record.state == MlsDeliveryState.DELIVERED) return true
        if (record.state != MlsDeliveryState.RELAY_ACCEPTED) {
            throw IllegalStateException("Cannot mark ${record.state} message as DELIVERED")
        }
        ledger[index] = record.copy(state = MlsDeliveryState.DELIVERED)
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
        if (record.state == MlsDeliveryState.READ) return true
        if (record.state != MlsDeliveryState.DELIVERED) {
            throw IllegalStateException("Cannot mark ${record.state} message as READ")
        }
        ledger[index] = record.copy(state = MlsDeliveryState.READ)
        val newOutbox = outbox.load(identityEpoch).toMutableList()
        if (readReceiptsEnabled && record.direction == MlsMessageDirection.INBOUND) {
            // A failed read-receipt encryption must not block marking the message READ.
            val receiptEnvelope = try {
                encryptControlEnvelope(
                    record.peer,
                    MlsReceipt(MlsReceiptType.READ, record.envelopeId),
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
