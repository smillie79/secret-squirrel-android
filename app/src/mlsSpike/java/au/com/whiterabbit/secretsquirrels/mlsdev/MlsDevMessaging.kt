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
 * Compiled only with `-PssMlsSpike=true`; production vault and UI code untouched.
 */
class MlsDevMessaging(
    context: Context,
    val handle: String,
    val identityEpoch: Long,
    keyAlias: String = MlsDevKeystore.DEFAULT_ALIAS,
    stateFileName: String = MlsDevStore.DEFAULT_FILE_NAME,
    outboxFileName: String = "ss_mls_dev_outbox.bin",
    inboxFileName: String = "ss_mls_dev_inbox.bin"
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
    private val client: MlsFfiClient = stateStore.loadOrCreate()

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
        return envelope
    }

    @Synchronized
    fun encryptAndQueue(toHandle: String, plaintext: ByteArray, route: String = "TOR"): MlsDevEnvelope {
        require(route == "TOR" || route == "DIRECT")
        val ciphertext = client.encrypt(plaintext)
        stateStore.save(client)
        return queueOutgoing(toHandle, MlsDevEnvelope.KIND_APPLICATION, ciphertext, route = route)
    }

    @Synchronized
    fun outboxEnvelopes(): List<MlsDevEnvelope> = outbox.load(identityEpoch)

    @Synchronized
    fun ackOutbox(envelopeId: String): Boolean {
        val queued = outbox.load(identityEpoch).toMutableList()
        val removed = queued.removeAll { it.id == envelopeId }
        if (removed) outbox.save(identityEpoch, queued)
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
     * Drains the durable inbox in order. Successful operations persist MLS state
     * immediately so a crash cannot replay an already-decrypted message after restart.
     * Replayed or malformed envelopes are reported in [DrainResult.rejected].
     */
    @Synchronized
    fun drainInbox(): DrainResult {
        val queued = inbox.load(identityEpoch)
        val joined = ArrayList<String>()
        val messages = ArrayList<DecryptedMessage>()
        val rejected = ArrayList<RejectedEnvelope>()
        for (envelope in queued) {
            if (envelope.to != handle) {
                rejected.add(RejectedEnvelope(envelope.id, "recipient mismatch"))
                continue
            }
            if (envelope.identityEpoch != identityEpoch) {
                rejected.add(RejectedEnvelope(envelope.id, "identity epoch mismatch"))
                continue
            }
            when (envelope.kind) {
                MlsDevEnvelope.KIND_WELCOME -> {
                    if (envelope.senderFingerprint.isBlank()) {
                        rejected.add(RejectedEnvelope(envelope.id, "missing sender fingerprint"))
                        continue
                    }
                    try {
                        val snapshot = client.joinGroup(
                            envelope.ciphertext,
                            envelope.from,
                            envelope.senderFingerprint
                        )
                        stateStore.save(client)
                        joined.add(snapshot.groupId)
                    } catch (error: FfiException) {
                        rejected.add(
                            RejectedEnvelope(envelope.id, "MLS rejected welcome: ${error.message}")
                        )
                    }
                }
                MlsDevEnvelope.KIND_APPLICATION -> {
                    try {
                        val plaintext = client.decrypt(envelope.ciphertext)
                        stateStore.save(client)
                        messages.add(
                            DecryptedMessage(envelope.id, envelope.from, plaintext)
                        )
                    } catch (error: FfiException) {
                        rejected.add(
                            RejectedEnvelope(envelope.id, "MLS rejected message: ${error.message}")
                        )
                    }
                }
                else -> rejected.add(
                    RejectedEnvelope(envelope.id, "unknown envelope kind ${envelope.kind}")
                )
            }
        }
        inbox.save(identityEpoch, emptyList())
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
