package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.mls.FfiException
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupSnapshot
import au.com.whiterabbit.secretsquirrels.mls.FfiMembershipChange
import au.com.whiterabbit.secretsquirrels.mls.FfiGroupStart
import au.com.whiterabbit.secretsquirrels.mls.FfiPublicIdentity
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient
import au.com.whiterabbit.secretsquirrels.transport.secure.hopping.BearerRouter
import java.io.File

/** Raised when an interrupted identity wipe must be completed before opening. */
class MlsWipePendingException(message: String) : IllegalStateException(message)

/**
 * Internet-only MLS outbox/inbox and encrypted message-store wiring.
 *
 * [MlsStateStore] owns the OpenMLS client/group state in a Rust-owned SQLCipher
 * database. Every mutating FFI entry point commits one SQLite transaction, so
 * MLS state no longer needs an export or write-ahead journal. Outbox and inbox
 * stores persist sealed wire envelopes; [MlsMessageStore] persists each
 * encrypted message record as its own sealed SQLite row. The retired 0.4.0
 * journal ([MlsStateJournal]) is read only once during the state migration and
 * deleted afterwards. Missing/invalidated Keystore keys fail closed.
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
            File(appContext.filesDir, RelayQueueStore.FILE_NAME).delete()
            if (!keystore.deleteKey() || keystore.hasKey()) {
                throw IllegalStateException("Keystore key deletion failed")
            }

            val remaining = buildList {
                addAll(stateStore.remainingFiles())
                addAll(messages.remainingFiles())
                listOf(
                    outboxFileName, inboxFileName, journalFileName, SecureGroupStore.DEFAULT_FILE_NAME,
                    RelayQueueStore.FILE_NAME
                ).flatMap { name ->
                    listOf(
                        File(appContext.filesDir, name),
                        File(appContext.filesDir, "$name.bak"),
                        File(appContext.filesDir, "$name.new")
                    )
                }.filter { it.exists() }.forEach { add(it) }
            }.distinct()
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
        val groupId: String = "",
        val isGroupChat: Boolean = false
    )

    data class RejectedEnvelope(val envelopeId: String, val reason: String)

    data class GroupEvent(
        val groupId: String,
        val kind: String,
        val from: String,
        val epoch: Long,
        val envelopeId: String = ""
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
        // 0.4.0 wrote a sealed write-ahead journal holding the MLS state blob and
        // the queues. Before the one-shot SQLCipher migration, replay any such
        // journal into the queues and hand its sealed state to the migration.
        val pendingLegacyJournal =
            if (!stateStore.hasDatabase()) journal.load(identityEpoch) else null
        if (pendingLegacyJournal != null) {
            outbox.save(identityEpoch, pendingLegacyJournal.outbox)
            inbox.save(identityEpoch, pendingLegacyJournal.inbox)
            messages.save(identityEpoch, pendingLegacyJournal.messages)
        }
        val opened = stateStore.loadOrCreate(pendingLegacyJournal?.stateSealed)
        // Once the database opens, any legacy blob or journal is spent.
        if (journal.exists()) journal.clear()
        opened
    }

    /**
     * Persists the queue/ledger side of an operation. MLS group state was
     * already committed atomically by the FFI call that produced it; the
     * retired MlsStateJournal no longer participates in normal operation.
     */
    private fun commit(
        newOutbox: List<MlsEnvelope>,
        newInbox: List<MlsEnvelope>,
        newMessages: List<MlsMessageRecord>,
    ) {
        outbox.save(identityEpoch, newOutbox)
        messages.save(identityEpoch, newMessages)
        inbox.save(identityEpoch, newInbox)
    }

    private fun encryptControlEnvelope(
        toHandle: String,
        receipt: MlsReceipt,
        route: String,
        groupId: String = ""
    ): MlsEnvelope {
        val targetGroup = groupId.ifBlank {
            directGroupIdFor(toHandle) ?: primaryGroupId()
                ?: throw IllegalStateException("No encrypted chat with $toHandle")
        }
        val control = MlsReceipts.encode(receipt.type, receipt.envelopeId)
        val ciphertext = try {
            client.encryptFor(targetGroup, control)
        } finally {
            control.fill(0)
        }
        return MlsEnvelope.create(
            from = handle,
            to = toHandle,
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = ciphertext,
            identityEpoch = identityEpoch,
            senderFingerprint = client.identity().fingerprint
        ).copy(route = route)
    }

    /**
     * Private two-member MLS groups with [peerHandle], the one to send on first. There
     * can briefly be two: when both people start a chat at the same moment, each phone
     * must keep reading the other's.
     */
    @Synchronized
    fun directGroupIdsFor(peerHandle: String, expectedFingerprint: String = ""): List<String> {
        val wanted = peerHandle.trim().lowercase()
        val expected = expectedFingerprint.trim().lowercase()
        if (wanted.isBlank() || wanted == handle.lowercase()) return emptyList()
        val groups = runCatching { client.listGroups() }.getOrNull() ?: return emptyList()
        val chatGroups = runCatching { groupStore.load() }.getOrElse { emptyList() }
            .filter { it.isChat }
            .map { it.groupId }
            .toSet()
        val newest = runCatching { client.directGroupFor(wanted) }.getOrNull()
        return groups
            .filter { group ->
                group.members.size == 2 &&
                    group.groupId !in chatGroups &&
                    group.members.any { it.handle.equals(handle, ignoreCase = true) } &&
                    group.members.any {
                        it.handle.equals(wanted, ignoreCase = true) &&
                            (expected.isBlank() || it.fingerprint.equals(expected, ignoreCase = true))
                    }
            }
            .map { it.groupId }
            .sortedBy { if (it == newest) 0 else 1 }
    }

    /** The private chat to send on for [peerHandle] (and optional fingerprint). */
    @Synchronized
    fun directGroupIdFor(peerHandle: String, expectedFingerprint: String = ""): String? =
        directGroupIdsFor(peerHandle, expectedFingerprint).firstOrNull()

    @Synchronized
    fun primaryGroupId(): String? =
        runCatching { client.snapshot().groupId }.getOrNull()

    /** Drops a local MLS group without sending a protocol message (e.g. after being removed). */
    @Synchronized
    fun dropGroupLocally(groupId: String): Boolean =
        runCatching {
            client.dropGroup(groupId)
            true
        }.getOrDefault(false)

    /** True when [groupId] is a registered multi-person group chat (or has >2 members). */
    @Synchronized
    fun isGroupChatGroup(groupId: String): Boolean {
        if (groupId.isBlank()) return false
        val registry = runCatching { groupStore.load() }.getOrElse { emptyList() }
        registry.firstOrNull { it.groupId == groupId }?.let { return it.isChat }
        val snapshot = runCatching { client.snapshotGroup(groupId) }.getOrNull() ?: return false
        return snapshot.members.size > 2
    }

    private fun applyReceipt(
        ledger: List<MlsMessageRecord>,
        receipt: MlsReceipt,
        sender:String,
        fingerprint:String,
        group:String
    ): MutableList<MlsMessageRecord>? {
        val result = ledger.toMutableList()
        val index = result.indexOfFirst {
            it.direction == MlsMessageDirection.OUTBOUND &&
                it.envelopeId == receipt.envelopeId
        }
        if (index < 0) return null
        val record = result[index]
        val members = runCatching { client.snapshotGroup(group).members }.getOrNull() ?: return null
        val peer = members.singleOrNull { it.handle.equals(sender, true) } ?: return null
        if (!record.isGroupChat && members.size != 2) return null
        if (!ReceiptBinding.matches(receipt.envelopeId, record.envelopeId, record.peer,
                record.groupId, sender, group, fingerprint, peer.fingerprint)) return null
        val newState = when (receipt.type) {
            MlsReceiptType.DELIVERY -> when (record.state) {
                MlsDeliveryState.QUEUED,
                MlsDeliveryState.LORA_SENT,
                MlsDeliveryState.RELAY_ACCEPTED -> MlsDeliveryState.DELIVERED
                MlsDeliveryState.DELIVERED,
                MlsDeliveryState.READ -> record.state
            }
            MlsReceiptType.READ -> if (!readReceiptsEnabled) {
                record.state
            } else when (record.state) {
                MlsDeliveryState.QUEUED,
                MlsDeliveryState.LORA_SENT,
                MlsDeliveryState.RELAY_ACCEPTED,
                MlsDeliveryState.DELIVERED -> MlsDeliveryState.READ
                MlsDeliveryState.READ -> MlsDeliveryState.READ
            }
        }
        if (newState != record.state) result[index] = record.copy(state = newState)
        return result
    }

    fun identity(): FfiPublicIdentity = client.identity()

    /**
     * Purpose-bound radio hop key derived from the group's current MLS epoch
     * exporter (`channel` or `offset`). Both members of the group derive the
     * same bytes; nothing is sent over the air.
     */
    @Synchronized
    fun hopKey(groupId: String, purpose: String): ByteArray =
        client.groupHopKey(groupId, purpose, 32u)

    /**
     * Per-conversation queue secret derived from the current MLS epoch exporter.
     * The relay sees only rotating queue ids derived from this, never this secret.
     */
    @Synchronized
    fun queueKey(groupId: String): ByteArray = client.groupHopKey(groupId, "queue", 32u)

    @Synchronized
    fun createKeyPackage(): ByteArray {
        val keyPackage = client.createKeyPackage()
        return keyPackage
    }

    @Synchronized
    fun createGroup(
        peerKeyPackage: ByteArray,
        peerHandle: String,
        peerFingerprint: String
    ): FfiGroupStart {
        val start = client.createGroup(peerKeyPackage, peerHandle, peerFingerprint)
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
        return change
    }

    @Synchronized
    fun removeGroupMember(groupId: String, fingerprint: String): FfiMembershipChange {
        val change = client.removeMember(groupId, fingerprint)
        return change
    }

    @Synchronized
    fun leaveGroup(groupId: String): FfiMembershipChange {
        val change = client.leaveGroup(groupId)
        return change
    }

    @Synchronized
    fun commitPendingGroup(groupId: String): FfiMembershipChange {
        val change = client.commitPending(groupId)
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
                        groupId = groupId,
                        isGroupChat = true,
                        payloadBytes = plaintext.size
                    )
                )
            }
        }
        commit(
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
    fun encryptAndQueue(
        toHandle: String,
        plaintext: ByteArray,
        route: String = MlsEnvelope.ROUTE_INTERNET,
        groupId: String = "",
        immediate: Boolean = false
    ): MlsEnvelope {
        require(route in MlsEnvelope.ROUTES) { "unsupported secure-text route: $route" }
        require(plaintext.isNotEmpty() && plaintext.size <= 4096) { "invalid secure text size" }
        if (route == MlsEnvelope.ROUTE_LORA) {
            require(plaintext.size <= BearerRouter.MAX_LORA_TEXT_BYTES) {
                "LoRa text is limited to ${BearerRouter.MAX_LORA_TEXT_BYTES} bytes"
            }
        }
        val targetGroup = groupId.ifBlank {
            directGroupIdFor(toHandle) ?: primaryGroupId()
                ?: throw IllegalStateException("No encrypted chat with $toHandle")
        }
        val fingerprint = client.identity().fingerprint
        val ciphertext = client.encryptFor(targetGroup, plaintext)
        val envelope = MlsEnvelope.create(
            from = handle,
            to = toHandle,
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = ciphertext,
            identityEpoch = identityEpoch,
            senderFingerprint = fingerprint
        ).copy(route = route, immediate = immediate)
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
                    groupId = targetGroup,
                    isGroupChat = false,
                    payloadBytes = plaintext.size
                )
            )
        }
        commit(
            newOutbox = queued,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger,
        )
        reviveDirectChat(targetGroup)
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
                    MlsDeliveryState.QUEUED,
                    MlsDeliveryState.LORA_SENT -> {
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
        commit(
            newOutbox = queued,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger,
        )
        return true
    }

    /**
     * Records that a LoRa-route envelope was handed to the connected radio. The envelope
     * stays in the outbox (state LORA_SENT) until a delivery receipt arrives or the policy
     * falls back to the relay, so local radio hand-off is not reported as relay acceptance
     * or delivery.
     */
    @Synchronized
    fun markLoRaSent(envelopeId: String, atMs: Long = System.currentTimeMillis()): Boolean {
        val ledger = messages.load(identityEpoch).toMutableList()
        val index = ledger.indexOfFirst { it.envelopeId == envelopeId }
        if (index < 0) return false
        val record = ledger[index]
        if (record.direction != MlsMessageDirection.OUTBOUND) return false
        if (record.state == MlsDeliveryState.DELIVERED ||
            record.state == MlsDeliveryState.READ ||
            record.state == MlsDeliveryState.RELAY_ACCEPTED
        ) {
            return false
        }
        ledger[index] = record.copy(
            state = MlsDeliveryState.LORA_SENT,
            lastAttemptMs = atMs
        )
        commit(
            newOutbox = outbox.load(identityEpoch),
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger,
        )
        return true
    }

    /** Removes an outbox entry without changing its ledger state (e.g. already delivered). */
    @Synchronized
    fun discardOutbox(envelopeId: String): Boolean {
        val queued = outbox.load(identityEpoch).toMutableList()
        val removed = queued.removeAll { it.id == envelopeId }
        if (!removed) return false
        outbox.save(identityEpoch, queued)
        return true
    }

    /** Last local LoRa hand-off attempt (ms) for retry backoff; 0 when never attempted. */
    @Synchronized
    fun messageAttemptMs(envelopeId: String): Long =
        messages.load(identityEpoch).firstOrNull { it.envelopeId == envelopeId }?.lastAttemptMs ?: 0L

    /**
     * True when an outbound envelope is a one-to-one application text whose plaintext fits
     * the LoRa bearer. Group messages never qualify for LoRa fallback.
     */
    @Synchronized
    fun canDeliverOverLoRa(
        envelopeId: String,
        maxPlaintextBytes: Int = BearerRouter.MAX_LORA_TEXT_BYTES
    ): Boolean {
        val record = messages.load(identityEpoch)
            .firstOrNull { it.envelopeId == envelopeId } ?: return false
        if (record.direction != MlsMessageDirection.OUTBOUND) return false
        if (record.isGroupChat) return false
        // Legacy group-chat rows had plaintext + non-blank groupId and no flag.
        if (record.payloadBytes == 0 && record.groupId.isNotBlank()) return false
        val bytes = if (record.payloadBytes > 0) {
            record.payloadBytes
        } else {
            record.plaintext?.size ?: return false
        }
        return bytes in 1..maxPlaintextBytes
    }

    /**
     * Accepts fetched envelopes into the durable inbox before decryption.
     * Rejects wrong-recipient or stale-epoch envelopes before they reach MLS.
     */
    @Synchronized
    fun receive(envelopes: List<MlsEnvelope>): Int {
        val queued = inbox.load(identityEpoch).toMutableList()
        var added = 0
        val allowedKinds = setOf(
            MlsEnvelope.KIND_WELCOME,
            MlsEnvelope.KIND_APPLICATION,
            MlsEnvelope.KIND_COMMIT,
            MlsEnvelope.KIND_PROPOSAL
        )
        for (envelope in envelopes) {
            require(envelope.to == handle) {
                "envelope for ${envelope.to} cannot enter $handle inbox"
            }
            require(envelope.kind in allowedKinds) { "unsupported envelope kind" }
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
                        // The sender is checked inside the MLS transaction, so a forged
                        // envelope is rolled back before it can touch a real chat.
                        val result = client.processIncomingFrom(
                            envelope.ciphertext,
                            envelope.from,
                            envelope.senderFingerprint
                        )
                        val authHandle = result.senderHandle.trim().lowercase()
                        val authFingerprint = result.senderFingerprint.trim().lowercase()
                        val headerFrom = envelope.from.trim().lowercase()
                        val headerFingerprint = envelope.senderFingerprint.trim().lowercase()
                        val fingerprintMatches = headerFingerprint.isBlank() ||
                            (authFingerprint.isNotBlank() && headerFingerprint == authFingerprint)
                        val welcomeHasFingerprint = result.kind != "welcome" ||
                            (headerFingerprint.isNotBlank() && headerFingerprint == authFingerprint)
                        if (authHandle.isBlank() || authHandle != headerFrom ||
                            !fingerprintMatches || !welcomeHasFingerprint
                        ) {
                            // The MLS sender leaf is authenticated; never attribute a message
                            // to a different handle/fingerprint supplied in a plaintext header.
                            rejected.add(
                                RejectedEnvelope(envelope.id, "authenticated sender mismatch")
                            )
                            queued.removeAt(index)
                            inbox.save(identityEpoch, queued)
                            continue
                        }
                        when (result.kind) {
                            "welcome" -> {
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                commit(
                                    newOutbox = outbox.load(identityEpoch),
                                    newInbox = remaining,
                                    newMessages = ledger
                                )
                                queued.removeAt(index)
                                joined.add(result.groupId)
                                groupEvents.add(
                                    GroupEvent(
                                        result.groupId,
                                        "welcome",
                                        authHandle,
                                        result.epoch.toLong(),
                                        envelope.id
                                    )
                                )
                            }
                            "application" -> {
                                val plaintext = result.plaintext
                                val control = MlsReceipts.decode(plaintext)
                                if (control != null) {
                                    plaintext.fill(0)
                                    val remaining = queued.toMutableList().also { it.removeAt(index) }
                                    val updatedLedger = applyReceipt(ledger, control, authHandle,
                                        authFingerprint, result.groupId)
                                    if (updatedLedger == null) {
                                        // For a message since deleted, or not from the person it was
                                        // sent to. It changes nothing, but it must still be finished
                                        // with, or the relay hands it back on every sync.
                                        commit(
                                            newOutbox = outbox.load(identityEpoch),
                                            newInbox = remaining,
                                            newMessages = ledger
                                        )
                                        queued.removeAt(index)
                                        alreadyDelivered.add(envelope.id)
                                        continue
                                    }
                                    commit(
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
                                val groupChat = isGroupChatGroup(result.groupId)
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                val record = MlsMessageRecord(
                                    envelopeId = envelope.id,
                                    direction = MlsMessageDirection.INBOUND,
                                    peer = authHandle,
                                    route = envelope.route,
                                    state = MlsDeliveryState.DELIVERED,
                                    plaintext = plaintext,
                                    groupId = result.groupId,
                                    isGroupChat = groupChat,
                                    payloadBytes = plaintext.size
                                )
                                val newLedger = ledger.toMutableList().also { it.add(record) }
                                val newOutbox = outbox.load(identityEpoch).toMutableList()
                                if (deliveryReceiptsEnabled) {
                                    // A receipt problem must never reject or drop the decrypted message.
                                    try {
                                        val receiptEnvelope = encryptControlEnvelope(
                                            authHandle,
                                            MlsReceipt(MlsReceiptType.DELIVERY, envelope.id),
                                            envelope.route,
                                            result.groupId
                                        )
                                        if (newOutbox.none { it.id == receiptEnvelope.id }) {
                                            newOutbox.add(receiptEnvelope)
                                        }
                                    } catch (_: Exception) {
                                        // Message still commits as DELIVERED; receipt is simply not queued.
                                    }
                                }
                                commit(
                                    newOutbox = newOutbox,
                                    newInbox = remaining,
                                    newMessages = newLedger,
                                )
                                ledger.add(record)
                                queued.removeAt(index)
                                if (!groupChat) reviveDirectChat(result.groupId)
                                delivered.add(
                                    DecryptedMessage(
                                        envelope.id,
                                        authHandle,
                                        plaintext,
                                        result.groupId,
                                        groupChat
                                    )
                                )
                            }
                            "commit", "proposal" -> {
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                commit(
                                    newOutbox = outbox.load(identityEpoch),
                                    newInbox = remaining,
                                    newMessages = ledger
                                )
                                queued.removeAt(index)
                                groupEvents.add(
                                    GroupEvent(
                                        result.groupId,
                                        result.kind,
                                        authHandle,
                                        result.epoch.toLong(),
                                        envelope.id
                                    )
                                )
                            }
                            "own" -> {
                                val remaining = queued.toMutableList().also { it.removeAt(index) }
                                commit(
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
        // Everything the engine opened is safely saved on this side now.
        client.forgetOpened()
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
                    it.state == MlsDeliveryState.DELIVERED &&
                    (it.groupId.isBlank() ||
                        runCatching { client.snapshotGroup(it.groupId) }.isSuccess)
            }
            .mapNotNull { record ->
                val plaintext = record.plaintext ?: return@mapNotNull null
                DecryptedMessage(
                    record.envelopeId,
                    record.peer,
                    plaintext.copyOf(),
                    record.groupId,
                    record.isGroupChat || isGroupChatGroup(record.groupId)
                )
            }

    /**
     * Removes the redundant plaintext copy from the MLS ledger once the UI vault
     * has durably imported the message. Status metadata stays for delivery tracking.
     */
    @Synchronized
    fun scrubInboundPlaintext(envelopeIds: Collection<String>): Int {
        val ids = envelopeIds.toSet()
        if (ids.isEmpty()) return 0
        val ledger = messages.load(identityEpoch)
        var changed = 0
        val updated = ledger.map { record ->
            val plain = record.plaintext
            if (record.direction == MlsMessageDirection.INBOUND &&
                record.envelopeId in ids &&
                plain != null
            ) {
                changed++
                val groupChat = record.isGroupChat ||
                    (record.groupId.isNotBlank() && isGroupChatGroup(record.groupId))
                record.copy(
                    plaintext = null,
                    payloadBytes = maxOf(record.payloadBytes, plain.size),
                    isGroupChat = groupChat
                )
            } else {
                record
            }
        }
        if (changed > 0) {
            commit(
                newOutbox = outbox.load(identityEpoch),
                newInbox = inbox.load(identityEpoch),
                newMessages = updated
            )
        }
        return changed
    }

    /**
     * Drops legacy outbound plaintext and already-read inbound plaintext from the
     * ledger while retaining delivery metadata. Also removes pending inbound rows
     * whose MLS group no longer exists (for example an older left-removed group).
     */
    @Synchronized
    fun scrubOutboundPlaintext(): Int {
        val ledger = messages.load(identityEpoch)
        var changed = 0
        val orphanIds = HashSet<String>()
        val updated = ArrayList<MlsMessageRecord>(ledger.size)
        for (record in ledger) {
            val plain = record.plaintext
            val orphanedPendingGroup = record.direction == MlsMessageDirection.INBOUND &&
                record.state == MlsDeliveryState.DELIVERED &&
                record.groupId.isNotBlank() &&
                runCatching { client.snapshotGroup(record.groupId) }.isFailure
            if (orphanedPendingGroup) {
                orphanIds.add(record.envelopeId)
                changed++
                continue
            }
            if (plain != null &&
                (record.direction == MlsMessageDirection.OUTBOUND ||
                    record.state == MlsDeliveryState.READ)
            ) {
                changed++
                val groupChat = record.isGroupChat ||
                    (record.groupId.isNotBlank() && isGroupChatGroup(record.groupId))
                updated.add(
                    record.copy(
                        plaintext = null,
                        payloadBytes = maxOf(record.payloadBytes, plain.size),
                        isGroupChat = groupChat
                    )
                )
            } else {
                updated.add(record)
            }
        }
        if (changed > 0) {
            commit(
                newOutbox = outbox.load(identityEpoch).filterNot { it.id in orphanIds },
                newInbox = inbox.load(identityEpoch).filterNot { it.id in orphanIds },
                newMessages = updated
            )
        }
        return changed
    }

    /** Deletes specific messages from the ledger, outbox and encrypted inbox. */
    @Synchronized
    fun purgeMessages(envelopeIds: Collection<String>): Int {
        val ids = envelopeIds.toSet()
        if (ids.isEmpty()) return 0
        val ledger = messages.load(identityEpoch)
        val kept = ledger.filterNot { it.envelopeId in ids }
        val removed = ledger.size - kept.size
        val newOutbox = outbox.load(identityEpoch).filterNot { it.id in ids }
        val newInbox = inbox.load(identityEpoch).filterNot { it.id in ids }
        if (removed > 0 || newOutbox.size != outbox.load(identityEpoch).size ||
            newInbox.size != inbox.load(identityEpoch).size
        ) {
            commit(newOutbox, newInbox, kept)
        }
        return removed
    }

    /**
     * Wipes a direct conversation (by peer handle) or a group chat (by MLS group id)
     * from the local ledger and queues while keeping the MLS keys. The other phone can
     * keep sending and this phone will still decrypt; keys are only dropped by
     * [dropConversationKeys] (contact deletion) or when a slot is needed at the 8-chat
     * limit, which is why a deleted private chat is remembered as deleted.
     */
    @Synchronized
    fun purgeConversation(peerHandle: String? = null, groupId: String? = null): Int {
        val peer = peerHandle?.trim()?.lowercase().orEmpty()
        val group = groupId?.trim().orEmpty()
        if (peer.isBlank() && group.isBlank()) return 0
        val existingRegistry = runCatching { groupStore.load() }.getOrElse { emptyList() }
        val chatGroups = existingRegistry
            .filter { it.isChat }
            .map { it.groupId }
            .toSet()
        val directGroups = if (peer.isNotBlank()) {
            runCatching { client.listGroups() }.getOrNull().orEmpty()
                .filter { snapshot ->
                    snapshot.groupId !in chatGroups &&
                        snapshot.members.size == 2 &&
                        snapshot.members.any { it.handle.equals(peer, ignoreCase = true) }
                }
                .map { it.groupId }
                .toSet()
        } else {
            emptySet()
        }
        markDirectChatsDeleted(directGroups)
        val ledger = messages.load(identityEpoch)
        val dropIds = HashSet<String>()
        val kept = ledger.filterNot { record ->
            val byGroup = group.isNotBlank() && record.groupId == group
            val byPeer = peer.isNotBlank() &&
                !record.isGroupChat &&
                record.peer.equals(peer, ignoreCase = true) &&
                (record.groupId.isBlank() || record.groupId in directGroups)
            if (byGroup || byPeer) {
                dropIds.add(record.envelopeId)
                true
            } else {
                false
            }
        }
        val oldOutbox = outbox.load(identityEpoch)
        val oldInbox = inbox.load(identityEpoch)
        val newOutbox = oldOutbox.filterNot { it.id in dropIds }
        val newInbox = oldInbox.filterNot { it.id in dropIds }
        if (kept.size == ledger.size && newOutbox.size == oldOutbox.size &&
            newInbox.size == oldInbox.size
        ) {
            return 0
        }
        commit(newOutbox, newInbox, kept)
        return ledger.size - kept.size
    }

    /**
     * Drops local MLS keys and registry entries for a direct contact or group chat.
     * Only used when a contact is deleted or when a slot is needed at the 8-chat limit.
     */
    @Synchronized
    fun dropConversationKeys(peerHandle: String? = null, groupId: String? = null): Boolean {
        val peer = peerHandle?.trim()?.lowercase().orEmpty()
        val group = groupId?.trim().orEmpty()
        if (peer.isBlank() && group.isBlank()) return false
        val existingRegistry = runCatching { groupStore.load() }.getOrElse { emptyList() }
        val chatGroups = existingRegistry.filter { it.isChat }.map { it.groupId }.toSet()
        val directGroups = if (peer.isNotBlank()) {
            runCatching { client.listGroups() }.getOrNull().orEmpty()
                .filter { snapshot ->
                    snapshot.groupId !in chatGroups &&
                        snapshot.members.size == 2 &&
                        snapshot.members.any { it.handle.equals(peer, ignoreCase = true) }
                }
                .map { it.groupId }
                .toSet()
        } else {
            emptySet()
        }
        val dropGroupIds = LinkedHashSet<String>()
        if (group.isNotBlank()) dropGroupIds.add(group)
        dropGroupIds.addAll(directGroups)
        if (dropGroupIds.isEmpty()) return false
        var dropped = false
        for (gid in dropGroupIds) {
            if (runCatching { client.dropGroup(gid) }.isSuccess) dropped = true
        }
        val keptRegistry = existingRegistry.filterNot { info ->
            info.groupId in dropGroupIds ||
                (peer.isNotBlank() && !info.isChat && group.isBlank() &&
                    info.members.any { it.handle.equals(peer, ignoreCase = true) })
        }
        if (keptRegistry.size != existingRegistry.size) {
            groupStore.save(keptRegistry)
            dropped = true
        }
        return dropped
    }

    /** Remembers which private chats the user deleted; only those may lose their keys. */
    private fun markDirectChatsDeleted(groupIds: Set<String>) {
        if (groupIds.isEmpty()) return
        val now = System.currentTimeMillis()
        val registry = groupStore.load().filterNot { !it.isChat && it.groupId in groupIds }
        val deleted = client.listGroups().filter { it.groupId in groupIds }.map { snapshot ->
            SecureGroupInfo(
                groupId = snapshot.groupId,
                name = "",
                ownerFingerprint = "",
                createdAt = now,
                members = snapshot.members.map { SecureGroupMember(it.handle, it.fingerprint) },
                isChat = false,
                deletedAt = now
            )
        }
        groupStore.save(registry + deleted)
    }

    /** A new message in a deleted private chat brings it back into use. */
    private fun reviveDirectChat(groupId: String) {
        runCatching {
            val registry = groupStore.load()
            val kept = registry.filterNot {
                !it.isChat && it.deletedAt > 0L && it.groupId == groupId
            }
            if (kept.size != registry.size) groupStore.save(kept)
        }
    }

    /** Groups with a message still to be sent, or received but not yet shown to the user. */
    private fun groupIdsWithUnfinishedMessages(ledger: List<MlsMessageRecord>): Set<String> =
        ledger.filter { record ->
            when (record.direction) {
                MlsMessageDirection.INBOUND ->
                    record.state == MlsDeliveryState.DELIVERED && record.plaintext != null
                MlsMessageDirection.OUTBOUND ->
                    record.state == MlsDeliveryState.QUEUED ||
                        record.state == MlsDeliveryState.LORA_SENT
            }
        }.map { it.groupId }.toSet()

    /** Every private chat, grouped by person, newest first and then by latest message. */
    private fun directChatsByPerson(ledger: List<MlsMessageRecord>): List<List<String>> {
        val lastUse = HashMap<String, Int>()
        ledger.forEachIndexed { index, record -> lastUse[record.groupId] = index }
        return client.listGroups()
            .filter { it.members.size == 2 }
            .flatMap { it.members }
            .map { it.handle.lowercase() }
            .distinct()
            .map { directGroupIdsFor(it) }
            .filter { it.isNotEmpty() }
            .map { ids -> ids.take(1) + ids.drop(1).sortedByDescending { lastUse[it] ?: -1 } }
    }

    /**
     * Drops private chats that have been replaced: a third or older chat with the same
     * person, or one made with a key that person no longer uses. Chats with unfinished
     * messages wait for a later sync.
     */
    @Synchronized
    fun pruneReplacedDirectChats(): Int {
        val ledger = messages.load(identityEpoch)
        val unfinished = groupIdsWithUnfinishedMessages(ledger)
        val keys = client.listGroups().associate { group ->
            group.groupId to group.members.map { it.fingerprint.lowercase() }.toSet()
        }
        var dropped = 0
        for (ids in directChatsByPerson(ledger)) {
            val keep = ids.filter { keys[it] == keys[ids.first()] }
                .take(SecureGroupStore.MAX_DIRECT_CHATS_PER_PERSON)
            for (id in ids) {
                if (id in keep || id in unfinished) continue
                purgeConversation(groupId = id)
                if (dropConversationKeys(groupId = id)) dropped++
            }
        }
        return dropped
    }

    /**
     * Private chats whose keys may be dropped to make room, best candidate first:
     * replaced duplicates, then conversations the user deleted (oldest first). A chat
     * in use and a group chat are never listed.
     */
    @Synchronized
    fun reclaimableChatIds(): List<String> {
        val ledger = messages.load(identityEpoch)
        val unfinished = groupIdsWithUnfinishedMessages(ledger)
        val live = client.listGroups().map { it.groupId }.toSet()
        val duplicates = directChatsByPerson(ledger).flatMap { it.drop(1) }
        val deleted = groupStore.load()
            .filter { !it.isChat && it.deletedAt > 0L }
            .sortedBy { it.deletedAt }
            .map { it.groupId }
        return (duplicates + deleted).distinct().filter { it in live && it !in unfinished }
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
        if (record.state != MlsDeliveryState.RELAY_ACCEPTED &&
            record.state != MlsDeliveryState.LORA_SENT
        ) {
            throw IllegalStateException("Cannot mark ${record.state} message as DELIVERED")
        }
        ledger[index] = record.copy(state = MlsDeliveryState.DELIVERED)
        commit(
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
        if (record.state == MlsDeliveryState.READ) {
            val oldReadPlain = record.plaintext
            if (record.direction == MlsMessageDirection.INBOUND && oldReadPlain != null) {
                ledger[index] = record.copy(
                    plaintext = null,
                    payloadBytes = maxOf(record.payloadBytes, oldReadPlain.size),
                    isGroupChat = record.isGroupChat ||
                        (record.groupId.isNotBlank() && isGroupChatGroup(record.groupId))
                )
                commit(
                    newOutbox = outbox.load(identityEpoch),
                    newInbox = inbox.load(identityEpoch),
                    newMessages = ledger
                )
            }
            return true
        }
        if (record.state != MlsDeliveryState.DELIVERED) {
            throw IllegalStateException("Cannot mark ${record.state} message as READ")
        }
        val oldPlain = record.plaintext
        val inbound = record.direction == MlsMessageDirection.INBOUND
        val groupChat = record.isGroupChat ||
            (record.groupId.isNotBlank() && inbound && isGroupChatGroup(record.groupId))
        ledger[index] = record.copy(
            state = MlsDeliveryState.READ,
            plaintext = if (inbound) null else oldPlain,
            payloadBytes = if (inbound && oldPlain != null) {
                maxOf(record.payloadBytes, oldPlain.size)
            } else {
                record.payloadBytes
            },
            isGroupChat = groupChat
        )
        val newOutbox = outbox.load(identityEpoch).toMutableList()
        if (readReceiptsEnabled && record.direction == MlsMessageDirection.INBOUND) {
            // A failed read-receipt encryption must not block marking the message READ.
            val receiptEnvelope = try {
                encryptControlEnvelope(
                    record.peer,
                    MlsReceipt(MlsReceiptType.READ, record.envelopeId),
                    record.route,
                    record.groupId
                )
            } catch (_: Exception) {
                null
            }
            if (receiptEnvelope != null && newOutbox.none { it.id == receiptEnvelope.id }) {
                newOutbox.add(receiptEnvelope)
            }
        }
        commit(
            newOutbox = newOutbox,
            newInbox = inbox.load(identityEpoch),
            newMessages = ledger
        )
        return true
    }

    @Synchronized
    fun saveState() {
        // MLS state is committed transactionally inside each FFI mutation.
    }

    override fun close() {
        client.close()
    }
}
