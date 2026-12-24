package au.com.whiterabbit.secretsquirrels.transport.tor

import android.content.Context
import android.util.Base64
import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPairResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextQueueResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextStatus
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextTransport
import java.io.File

/**
 * Minimal production-candidate Tor text transport.
 *
 * It wires the tested OpenMLS envelope/receipt core and Tor-only relay client
 * to the production app seam. It is deliberately text-only and foreground
 * sync based: no direct WSS fallback, no background delivery claim, no 7E
 * assistance/wearable/offline/public-broadcast features.
 */
internal class TorSecureTextTransportImpl(
    private val relay: RelayApi,
    private val keyAlias: String = MlsKeystore.DEFAULT_ALIAS,
    private val tokenKeyAlias: String = TorTokenStore.KEY_ALIAS
) : SecureTextTransport {
    companion object {
        const val IDENTITY_EPOCH = 1L
        const val MESSAGES_DB = "ss_secure_text_messages.db"
        private const val MAX_TEXT_BYTES = 4096
        private val FINGERPRINT = Regex("[0-9a-f]{64}")
        private val HANDLE = Regex("^#[a-z0-9._-]{3,63}$")
        private val FILE_PREFIX = "ss_secure_text_"
    }

    private val lock = Any()
    private val fingerprintCache = HashMap<String, String>()

    private fun normalizedHandle(handle: String): String? =
        handle.trim().lowercase().takeIf { HANDLE.matches(it) }

    private fun token(context: Context, handle: String): String? =
        TorTokenStore(context.applicationContext, tokenKeyAlias).getToken(handle)

    private fun open(
        context: Context,
        handle: String,
        readReceiptsEnabled: Boolean = false
    ): MlsMessaging = MlsMessaging(
        context = context.applicationContext,
        handle = handle,
        identityEpoch = IDENTITY_EPOCH,
        keyAlias = keyAlias,
        messagesFileName = MESSAGES_DB,
        deliveryReceiptsEnabled = true,
        readReceiptsEnabled = readReceiptsEnabled
    )

    override fun localFingerprint(context: Context, handle: String): String? {
        val normalized = normalizedHandle(handle) ?: return null
        synchronized(lock) {
            fingerprintCache[normalized]?.let { return it }
            return try {
                val session = open(context, normalized)
                try {
                    val fingerprint = session.identity().fingerprint
                    fingerprintCache[normalized] = fingerprint
                    fingerprint
                } finally {
                    session.close()
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun saveToken(context: Context, handle: String, token: String): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        val store = TorTokenStore(context.applicationContext, tokenKeyAlias)
        if (!store.isValidToken(token.trim().lowercase())) return false
        synchronized(lock) {
            return store.saveToken(normalized, token.trim().lowercase())
        }
    }

    override fun hasToken(context: Context, handle: String): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        synchronized(lock) {
            return TorTokenStore(context.applicationContext, tokenKeyAlias).hasToken(normalized)
        }
    }

    override fun publishPairing(context: Context, handle: String): SecureTextPairResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextPairResult(false, message = "Invalid Secret Squirrel handle.")
        synchronized(lock) {
            val token = token(context, normalized)
                ?: return SecureTextPairResult(
                    false,
                    message = "Save your relay token before creating a secure-text invite."
                )
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureTextPairResult(false, message = "Secure text storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val keyPackage = session.createKeyPackage()
                relay.publish(
                    normalized,
                    token,
                    identity.fingerprint,
                    Base64.encodeToString(keyPackage, Base64.NO_WRAP)
                )
                return SecureTextPairResult(
                    ok = true,
                    localFingerprint = identity.fingerprint,
                    message = "Invite ready. Show your secure fingerprint to your contact, then tap Sync now after they pair.",
                    published = true
                )
            } catch (_: Exception) {
                return SecureTextPairResult(
                    false,
                    message = "Could not publish the invite over Tor. Check Orbot and your relay token."
                )
            } finally {
                session.close()
            }
        }
    }

    override fun pairWith(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String
    ): SecureTextPairResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextPairResult(false, message = "Invalid Secret Squirrel handle.")
        val normalizedPeer = normalizedHandle(peerHandle)
            ?: return SecureTextPairResult(false, message = "This contact has no Secret Squirrel handle.")
        if (normalized == normalizedPeer) {
            return SecureTextPairResult(false, message = "Choose the other person's contact.")
        }
        val expectedFingerprint = peerFingerprint.trim().lowercase()
        if (!FINGERPRINT.matches(expectedFingerprint)) {
            return SecureTextPairResult(
                false,
                message = "Enter the other phone's full 64-character secure fingerprint."
            )
        }
        synchronized(lock) {
            val token = token(context, normalized)
                ?: return SecureTextPairResult(
                    false,
                    message = "Save your relay token before pairing."
                )
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureTextPairResult(false, message = "Secure text storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val alreadyPaired = runCatching { session.snapshot() }.isSuccess
                if (alreadyPaired) {
                    return SecureTextPairResult(
                        false,
                        localFingerprint = identity.fingerprint,
                        message = "Secure text is already paired for this identity."
                    )
                }
                val packageRow = relay.take(normalized, token, normalizedPeer)
                if (!packageRow.handle.equals(normalizedPeer, ignoreCase = true) ||
                    packageRow.fingerprint != expectedFingerprint
                ) {
                    return SecureTextPairResult(
                        false,
                        localFingerprint = identity.fingerprint,
                        message = "The secure fingerprint does not match this contact. Pairing stopped."
                    )
                }
                val peerKeyPackage = Base64.decode(packageRow.keyPackageB64, Base64.NO_WRAP)
                val groupStart = session.createGroup(
                    peerKeyPackage,
                    normalizedPeer,
                    expectedFingerprint
                )
                session.queueOutgoing(
                    normalizedPeer,
                    MlsEnvelope.KIND_WELCOME,
                    groupStart.welcome,
                    identity.fingerprint
                )
                val flushError = runCatching {
                    flushOutbox(session, normalized, token)
                }.isFailure
                return SecureTextPairResult(
                    ok = true,
                    localFingerprint = identity.fingerprint,
                    peerFingerprint = expectedFingerprint,
                    message = if (flushError) {
                        "Paired on this phone. Welcome is queued and will retry when Tor is reachable."
                    } else {
                        "Paired. Ask your contact to sync, then compare the safety number before sharing anything private."
                    }
                )
            } catch (_: Exception) {
                return SecureTextPairResult(
                    false,
                    message = "Could not pair. Check the contact, fingerprint, relay token and Orbot."
                )
            } finally {
                session.close()
            }
        }
    }

    override fun queueText(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String,
        text: String
    ): SecureTextQueueResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextQueueResult(false, message = "Invalid Secret Squirrel handle.")
        val normalizedPeer = normalizedHandle(peerHandle)
            ?: return SecureTextQueueResult(false, message = "This contact has no Secret Squirrel handle.")
        val expectedFingerprint = peerFingerprint.trim().lowercase()
        val plain = text.toByteArray(Charsets.UTF_8)
        if (plain.isEmpty() || plain.size > MAX_TEXT_BYTES) {
            plain.fill(0)
            return SecureTextQueueResult(false, message = "Text must be 1–$MAX_TEXT_BYTES bytes.")
        }
        synchronized(lock) {
            if (token(context, normalized) == null) {
                plain.fill(0)
                return SecureTextQueueResult(false, message = "Save your relay token first.")
            }
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                plain.fill(0)
                return SecureTextQueueResult(false, message = "Secure text storage is unavailable.")
            }
            try {
                val snapshot = try {
                    session.snapshot()
                } catch (_: Exception) {
                    plain.fill(0)
                    return SecureTextQueueResult(
                        false,
                        message = "Set up secure text with this contact first."
                    )
                }
                val peer = snapshot.members.firstOrNull {
                    it.handle.equals(normalizedPeer, ignoreCase = true)
                }
                if (peer == null || peer.fingerprint != expectedFingerprint) {
                    plain.fill(0)
                    return SecureTextQueueResult(
                        false,
                        message = "Security code mismatch. Verify this contact before sending."
                    )
                }
                val envelope = session.encryptAndQueue(normalizedPeer, plain, "TOR")
                return SecureTextQueueResult(
                    ok = true,
                    envelopeId = envelope.id,
                    state = "queued",
                    message = "Queued on this phone."
                )
            } catch (_: Exception) {
                return SecureTextQueueResult(false, message = "Could not encrypt that message.")
            } finally {
                plain.fill(0)
                session.close()
            }
        }
    }

    override fun sync(
        context: Context,
        handle: String,
        readReceiptsEnabled: Boolean,
        peers: List<SecureTextPeer>
    ): SecureTextSyncResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextSyncResult(false, message = "Invalid Secret Squirrel handle.")
        synchronized(lock) {
            val token = token(context, normalized)
                ?: return SecureTextSyncResult(false, message = "Save your relay token first.")
            val allowed = peers
                .filter { it.handle.isNotBlank() && !it.handle.equals(normalized, ignoreCase = true) }
                .associateBy({ it.handle.lowercase() }, { it.fingerprint.lowercase() })
            val session = try {
                open(context, normalized, readReceiptsEnabled)
            } catch (_: Exception) {
                return SecureTextSyncResult(false, message = "Secure text storage is unavailable.")
            }
            try {
                var syncError: String? = null
                val inbound = ArrayList<SecureTextInbound>()
                val paired = ArrayList<SecureTextPeer>()
                var rejected = 0
                var outboundSent = 0
                var pendingAcks = 0
                var acceptedIds = HashSet<String>()
                val relayRows = try {
                    relay.inbox(normalized, token)
                } catch (_: Exception) {
                    syncError = "Could not check the relay over Tor. Queued messages stay on this phone."
                    emptyList()
                }
                if (relayRows.isNotEmpty()) {
                    val incoming = ArrayList<Pair<RelayEnvelopeRow, MlsEnvelope>>()
                    val fingerprintForWelcome = HashMap<String, String>()
                    for (row in relayRows) {
                        val sender = row.sender.lowercase()
                        if (sender !in allowed) {
                            rejected++
                            continue
                        }
                        val peerFingerprint = allowed[sender].orEmpty()
                        if (row.kind == MlsEnvelope.KIND_WELCOME &&
                            !FINGERPRINT.matches(peerFingerprint)
                        ) {
                            rejected++
                            continue
                        }
                        try {
                            val ciphertext = Base64.decode(row.ciphertextB64, Base64.NO_WRAP)
                            val envelope = MlsEnvelope.create(
                                from = row.sender,
                                to = normalized,
                                kind = row.kind,
                                ciphertext = ciphertext,
                                identityEpoch = IDENTITY_EPOCH,
                                senderFingerprint = if (row.kind == MlsEnvelope.KIND_WELCOME) {
                                    peerFingerprint
                                } else {
                                    ""
                                }
                            )
                            incoming.add(row to envelope)
                            if (row.kind == MlsEnvelope.KIND_WELCOME) {
                                fingerprintForWelcome[envelope.from] = peerFingerprint
                            }
                        } catch (_: Exception) {
                            rejected++
                        }
                    }
                    try {
                        session.receive(incoming.map { it.second })
                        val drained = session.drainInbox()
                        val rejectedIds = drained.rejected.map { it.envelopeId }.toSet()
                        rejected += drained.rejected.size
                        acceptedIds.addAll(drained.messages.map { it.envelopeId })
                        acceptedIds.addAll(drained.alreadyDelivered)
                        acceptedIds.addAll(drained.receipts.map { it.envelopeId })
                        for (message in drained.messages) {
                            if (message.from.lowercase() !in allowed) continue
                            val text = try {
                                String(message.plaintext, Charsets.UTF_8)
                            } finally {
                                message.plaintext.fill(0)
                            }
                            inbound.add(SecureTextInbound(message.envelopeId, message.from, text))
                        }
                        val welcomeAccepted = incoming
                            .filter { it.second.kind == MlsEnvelope.KIND_WELCOME }
                            .filter { it.second.id !in rejectedIds }
                        if (drained.joinedGroups.isNotEmpty() && welcomeAccepted.isNotEmpty()) {
                            for ((_, envelope) in welcomeAccepted) {
                                val fp = fingerprintForWelcome[envelope.from].orEmpty()
                                if (FINGERPRINT.matches(fp)) {
                                    paired.add(SecureTextPeer(envelope.from, fp))
                                }
                                acceptedIds.add(envelope.id)
                            }
                        }
                    } catch (_: Exception) {
                        syncError = "Could not decrypt messages from the relay."
                    }
                    try {
                        for ((row, envelope) in incoming) {
                            if (envelope.id in acceptedIds) {
                                relay.ack(normalized, token, row.id)
                            }
                        }
                    } catch (_: Exception) {
                        pendingAcks++
                    }
                }
                try {
                    outboundSent = flushOutbox(session, normalized, token)
                } catch (_: Exception) {
                    if (syncError == null) {
                        syncError = "Messages are queued on this phone. Tor delivery could not be confirmed."
                    }
                }
                val statuses = session.messageStatuses().map {
                    SecureTextStatus(it.envelopeId, stateName(it.state))
                }
                val message = when {
                    syncError != null -> syncError!!
                    rejected > 0 -> "Some items could not be accepted. Check fingerprints and try again."
                    outboundSent > 0 -> "Synced. Sent $outboundSent queued item${if (outboundSent == 1) "" else "s"}."
                    inbound.isNotEmpty() -> "Synced. Received ${inbound.size} message${if (inbound.size == 1) "" else "s"}."
                    pendingAcks > 0 -> "Messages received; relay confirmation will retry."
                    else -> "Synced."
                }
                return SecureTextSyncResult(
                    ok = syncError == null,
                    inbound = inbound,
                    statuses = statuses,
                    pairedPeers = paired,
                    rejectedCount = rejected,
                    outboundSent = outboundSent,
                    message = message
                )
            } finally {
                session.close()
            }
        }
    }

    override fun markRead(
        context: Context,
        handle: String,
        envelopeIds: List<String>,
        readReceiptsEnabled: Boolean
    ): SecureTextSyncResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextSyncResult(false, message = "Invalid Secret Squirrel handle.")
        if (envelopeIds.isEmpty()) return SecureTextSyncResult(true, message = "No messages to mark read.")
        synchronized(lock) {
            val session = try {
                open(context, normalized, readReceiptsEnabled)
            } catch (_: Exception) {
                return SecureTextSyncResult(false, message = "Secure text storage is unavailable.")
            }
            try {
                for (id in envelopeIds.distinct()) {
                    runCatching { session.markRead(id) }
                }
                val token = token(context, normalized)
                var sendError = false
                if (token != null && session.outboxEnvelopes().isNotEmpty()) {
                    sendError = runCatching { flushOutbox(session, normalized, token) }.isFailure
                }
                val statuses = session.messageStatuses().map {
                    SecureTextStatus(it.envelopeId, stateName(it.state))
                }
                return SecureTextSyncResult(
                    ok = !sendError,
                    statuses = statuses,
                    message = if (sendError) "Read state saved; receipt will retry." else "Read state saved."
                )
            } finally {
                session.close()
            }
        }
    }

    override fun statuses(context: Context, handle: String): List<SecureTextStatus> {
        val normalized = normalizedHandle(handle) ?: return emptyList()
        synchronized(lock) {
            return try {
                val session = open(context, normalized)
                try {
                    session.messageStatuses().map {
                        SecureTextStatus(it.envelopeId, stateName(it.state))
                    }
                } finally {
                    session.close()
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    override fun wipeAll(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(lock) {
            runCatching { relay.cancel() }
            fingerprintCache.clear()
            TorTokenStore(appContext, tokenKeyAlias).deleteAll()
            appContext.filesDir.listFiles()?.forEach { file ->
                if (file.name.startsWith(FILE_PREFIX)) {
                    runCatching { file.delete() }
                }
            }
            val filesGone = appContext.filesDir.listFiles()
                ?.none { it.name.startsWith(FILE_PREFIX) } ?: true
            val mainKey = MlsKeystore(keyAlias)
            val configKey = MlsKeystore(tokenKeyAlias)
            val keyGone = (mainKey.deleteKey() || !mainKey.hasKey()) &&
                (configKey.deleteKey() || !configKey.hasKey())
            return filesGone && keyGone
        }
    }

    private fun flushOutbox(
        session: MlsMessaging,
        handle: String,
        token: String
    ): Int {
        var sent = 0
        for (envelope in session.outboxEnvelopes()) {
            require(envelope.route == "TOR") { "Secure text is Tor-only" }
            val relayId = relay.send(
                handle,
                token,
                envelope.to,
                envelope.kind,
                Base64.encodeToString(envelope.ciphertext, Base64.NO_WRAP)
            )
            check(session.ackOutbox(envelope.id, relayId)) {
                "Could not confirm queued envelope locally"
            }
            sent++
        }
        return sent
    }

    private fun stateName(state: MlsDeliveryState): String = when (state) {
        MlsDeliveryState.QUEUED -> "queued"
        MlsDeliveryState.RELAY_ACCEPTED -> "relay_accepted"
        MlsDeliveryState.DELIVERED -> "delivered"
        MlsDeliveryState.READ -> "read"
    }
}
