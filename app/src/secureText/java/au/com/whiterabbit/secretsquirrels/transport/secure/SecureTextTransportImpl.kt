package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.Base64
import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPairResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextQueueResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextStatus
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextTransport
import java.io.IOException

/**
 * Minimal encrypted internet messaging transport for 0.3.0.
 *
 * The production identity key authenticates requests to the Secret Squirrel
 * relay (secret.comsend.com.au); peer MLS key packages are fetched automatically and bound to the
 * signed relay sender fingerprint. No manual relay token or fingerprint entry
 * is required. Scope is one-to-one text only, with automatic delivery receipts
 * and read receipts off by default.
 *
 * A single MLS group is supported per identity in this release. Background
 * polling is provided by the foreground sync service using the same transport.
 */
internal class SecureTextTransportImpl(
    private val relay: RelayApi,
    private val keyAlias: String = MlsKeystore.DEFAULT_ALIAS
) : SecureTextTransport {
    companion object {
        const val IDENTITY_EPOCH = 2L
        const val MESSAGES_DB = "ss_secure_text_internet_messages.db"
        private const val MAX_TEXT_BYTES = 4096
        private val FINGERPRINT = Regex("[0-9a-f]{64}")
        private val HANDLE = Regex("^#[a-z0-9]{4,32}$")
        private const val FILE_PREFIX = "ss_secure_text_"
        private val LEGACY_KEY_ALIASES = listOf(
            "ss_secure_text_key_v1",
            "ss_secure_text_config_key_v1"
        )
    }

    private data class EnsuredGroup(
        val localFingerprint: String,
        val peerFingerprint: String,
        val created: Boolean
    )

    private val lock = Any()
    private val fingerprintCache = HashMap<String, String>()
    private val publishedHandles = HashSet<String>()

    private fun normalizedHandle(handle: String): String? =
        handle.trim().lowercase().takeIf { HANDLE.matches(it) }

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

    /** No manual relay token is used for internet messaging; kept for bridge compatibility. */
    override fun saveToken(context: Context, handle: String, token: String): Boolean =
        normalizedHandle(handle) != null

    override fun hasToken(context: Context, handle: String): Boolean =
        normalizedHandle(handle) != null

    override fun publishPairing(context: Context, handle: String): SecureTextPairResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextPairResult(false, message = "Invalid Secret Squirrel handle.")
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureTextPairResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val keyPackage = session.createKeyPackage()
                relay.publish(
                    normalized,
                    identity.fingerprint,
                    Base64.encodeToString(keyPackage, Base64.NO_WRAP)
                )
                publishedHandles.add(normalized)
                return SecureTextPairResult(
                    ok = true,
                    localFingerprint = identity.fingerprint,
                    message = "Secure messaging is ready. Messages send automatically when you both have internet.",
                    published = true
                )
            } catch (_: Exception) {
                return SecureTextPairResult(
                    false,
                    message = "Could not reach the secure messaging service. Check your internet connection."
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
        val expected = peerFingerprint.trim().lowercase()
        if (expected.isNotBlank() && !FINGERPRINT.matches(expected)) {
            return SecureTextPairResult(false, message = "Invalid secure fingerprint.")
        }
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureTextPairResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val group = ensureGroup(session, normalized, normalizedPeer, expected)
                runCatching { flushOutbox(session, normalized) }
                return SecureTextPairResult(
                    ok = true,
                    localFingerprint = group.localFingerprint,
                    peerFingerprint = group.peerFingerprint,
                    message = "Secure messaging is ready. Compare the safety number before sharing anything private."
                )
            } catch (error: SecurityException) {
                return SecureTextPairResult(
                    false,
                    message = "The secure fingerprint does not match this contact. Pairing stopped."
                )
            } catch (error: RelayHttpException) {
                return SecureTextPairResult(false, message = relayMessage(error, normalizedPeer))
            } catch (_: Exception) {
                return SecureTextPairResult(
                    false,
                    message = "Could not set up secure messaging. Ask your contact to open Secret Squirrel with internet, then try again."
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
        if (normalized == normalizedPeer) {
            return SecureTextQueueResult(false, message = "Choose the other person's contact.")
        }
        val expected = peerFingerprint.trim().lowercase()
        if (expected.isNotBlank() && !FINGERPRINT.matches(expected)) {
            return SecureTextQueueResult(false, message = "Security code mismatch. Verify this contact before sending.")
        }
        val plain = text.toByteArray(Charsets.UTF_8)
        if (plain.isEmpty() || plain.size > MAX_TEXT_BYTES) {
            plain.fill(0)
            return SecureTextQueueResult(false, message = "Text must be 1–$MAX_TEXT_BYTES bytes.")
        }
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                plain.fill(0)
                return SecureTextQueueResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val group = ensureGroup(session, normalized, normalizedPeer, expected)
                val envelope = session.encryptAndQueue(normalizedPeer, plain, "INTERNET")
                return SecureTextQueueResult(
                    ok = true,
                    envelopeId = envelope.id,
                    state = "queued",
                    message = "Encrypted and queued on this phone.",
                    paired = true,
                    peerFingerprint = group.peerFingerprint
                )
            } catch (error: SecurityException) {
                return SecureTextQueueResult(
                    false,
                    message = error.message ?: "Security code mismatch. Verify this contact before sending."
                )
            } catch (error: RelayHttpException) {
                return SecureTextQueueResult(
                    false,
                    message = relayMessage(error, normalizedPeer)
                )
            } catch (error: IllegalStateException) {
                return SecureTextQueueResult(
                    false,
                    message = error.message ?: "Secure messaging is not ready yet."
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
            val allowed = peers
                .mapNotNull { peer ->
                    val key = normalizedHandle(peer.handle) ?: return@mapNotNull null
                    if (key == normalized) null else key to peer.fingerprint.trim().lowercase()
                }
                .toMap()
            val session = try {
                open(context, normalized, readReceiptsEnabled)
            } catch (_: Exception) {
                return SecureTextSyncResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                var syncError: String? = null
                val inbound = ArrayList<SecureTextInbound>()
                val paired = ArrayList<SecureTextPeer>()
                var rejected = 0
                var outboundSent = 0
                var pendingAcks = 0
                val acceptedIds = HashSet<String>()

                val snapshotBefore = runCatching { session.snapshot() }.getOrNull()
                if (snapshotBefore == null && normalized !in publishedHandles) {
                    // Publish our key package so a contact can start a session when we are online.
                    try {
                        val identity = session.identity()
                        val keyPackage = session.createKeyPackage()
                        relay.publish(
                            normalized,
                            identity.fingerprint,
                            Base64.encodeToString(keyPackage, Base64.NO_WRAP)
                        )
                        publishedHandles.add(normalized)
                    } catch (_: Exception) {
                        // Inbox/flush errors below report connectivity; a paired user can still send.
                    }
                }
                if (snapshotBefore != null) {
                    for (member in snapshotBefore.members) {
                        val key = member.handle.lowercase()
                        if (key in allowed) paired.add(SecureTextPeer(member.handle.lowercase(), member.fingerprint))
                    }
                }

                val relayRows = try {
                    relay.inbox(normalized)
                } catch (_: Exception) {
                    syncError = "Could not check the secure messaging service. Queued messages stay on this phone."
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
                        val storedFingerprint = allowed[sender].orEmpty()
                        var welcomeFingerprint = ""
                        if (row.kind == MlsEnvelope.KIND_WELCOME) {
                            val relayFingerprint = row.senderFingerprint.lowercase()
                            if (!FINGERPRINT.matches(relayFingerprint)) {
                                rejected++
                                continue
                            }
                            if (storedFingerprint.isNotBlank() && storedFingerprint != relayFingerprint) {
                                rejected++
                                continue
                            }
                            welcomeFingerprint = relayFingerprint
                        }
                        try {
                            val ciphertext = Base64.decode(row.ciphertextB64, Base64.NO_WRAP)
                            val envelope = MlsEnvelope.create(
                                from = sender,
                                to = normalized,
                                kind = row.kind,
                                ciphertext = ciphertext,
                                identityEpoch = IDENTITY_EPOCH,
                                senderFingerprint = welcomeFingerprint
                            )
                            incoming.add(row to envelope)
                            if (row.kind == MlsEnvelope.KIND_WELCOME) {
                                fingerprintForWelcome[envelope.from] = welcomeFingerprint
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
                        val seen = HashSet<String>()
                        for (message in drained.messages) {
                            if (message.from.lowercase() !in allowed) continue
                            val id = message.envelopeId
                            val body = try {
                                String(message.plaintext, Charsets.UTF_8)
                            } finally {
                                message.plaintext.fill(0)
                            }
                            if (seen.add(id)) {
                                inbound.add(SecureTextInbound(id, message.from, body))
                            }
                        }
                        val welcomeAccepted = incoming
                            .filter { it.second.kind == MlsEnvelope.KIND_WELCOME }
                            .filter { it.second.id !in rejectedIds }
                        if (drained.joinedGroups.isNotEmpty() && welcomeAccepted.isNotEmpty()) {
                            for ((_, envelope) in welcomeAccepted) {
                                val fingerprint = fingerprintForWelcome[envelope.from].orEmpty()
                                if (FINGERPRINT.matches(fingerprint)) {
                                    paired.add(SecureTextPeer(envelope.from, fingerprint))
                                }
                                acceptedIds.add(envelope.id)
                            }
                        }
                    } catch (_: Exception) {
                        syncError = "Could not decrypt messages from the secure messaging service."
                    }
                    try {
                        for ((row, envelope) in incoming) {
                            if (envelope.id in acceptedIds) {
                                relay.ack(normalized, row.id)
                            }
                        }
                    } catch (_: Exception) {
                        pendingAcks++
                    }
                }
                // Return messages that a background sync already drained into the encrypted
                // ledger but that the UI has not imported yet. UI de-duplicates by secureRef.
                try {
                    val seen = inbound.map { it.envelopeId }.toHashSet()
                    for (message in session.pendingInbound()) {
                        if (message.from.lowercase() !in allowed) continue
                        if (message.envelopeId in seen) continue
                        val body = try {
                            String(message.plaintext, Charsets.UTF_8)
                        } finally {
                            message.plaintext.fill(0)
                        }
                        if (seen.add(message.envelopeId)) {
                            inbound.add(SecureTextInbound(message.envelopeId, message.from, body))
                        }
                    }
                } catch (_: Exception) {
                    // Pending UI import is best-effort; the encrypted ledger remains intact.
                }
                try {
                    outboundSent = flushOutbox(session, normalized)
                } catch (_: Exception) {
                    if (syncError == null) {
                        syncError = "Messages are queued on this phone. Delivery could not be confirmed yet."
                    }
                }
                val uniquePaired = paired.distinctBy { it.handle.lowercase() to it.fingerprint }
                val statuses = session.messageStatuses().map {
                    SecureTextStatus(it.envelopeId, stateName(it.state))
                }
                val message = when {
                    syncError != null -> syncError!!
                    rejected > 0 -> "Some items could not be accepted. Check the contact and try again."
                    outboundSent > 0 -> "Synced. Sent $outboundSent queued item${if (outboundSent == 1) "" else "s"}."
                    inbound.isNotEmpty() -> "Synced. Received ${inbound.size} message${if (inbound.size == 1) "" else "s"}."
                    pendingAcks > 0 -> "Messages received; relay confirmation will retry."
                    else -> "Synced."
                }
                return SecureTextSyncResult(
                    ok = syncError == null,
                    inbound = inbound,
                    statuses = statuses,
                    pairedPeers = uniquePaired,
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
                return SecureTextSyncResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                for (id in envelopeIds.distinct()) {
                    runCatching { session.markRead(id) }
                }
                val sendError = if (session.outboxEnvelopes().isNotEmpty()) {
                    runCatching { flushOutbox(session, normalized) }.isFailure
                } else {
                    false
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

    override fun registerPushToken(context: Context, handle: String, pushToken: String): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        return try {
            relay.registerPush(normalized, pushToken)
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun syncBlocks(
        context: Context,
        handle: String,
        blockedHandles: List<String>
    ): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        val valid = blockedHandles
            .mapNotNull { normalizedHandle(it) }
            .filter { it != normalized }
            .distinct()
            .take(500)
        return try {
            relay.syncBlocks(normalized, valid)
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun wipeAll(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(lock) {
            runCatching { relay.cancel() }
            fingerprintCache.clear()
            publishedHandles.clear()
            appContext.filesDir.listFiles()?.forEach { file ->
                if (file.name.startsWith(FILE_PREFIX)) {
                    runCatching { file.delete() }
                }
            }
            val filesGone = appContext.filesDir.listFiles()
                ?.none { it.name.startsWith(FILE_PREFIX) } ?: true
            val aliases = (LEGACY_KEY_ALIASES + keyAlias).distinct()
            val keysGone = aliases.all { alias ->
                val store = MlsKeystore(alias)
                store.deleteKey() || !store.hasKey()
            }
            return filesGone && keysGone
        }
    }

    private fun ensureGroup(
        session: MlsMessaging,
        handle: String,
        peerHandle: String,
        expectedFingerprint: String
    ): EnsuredGroup {
        val identity = session.identity()
        val snapshot = runCatching { session.snapshot() }.getOrNull()
        if (snapshot != null) {
            val peer = snapshot.members.firstOrNull {
                it.handle.equals(peerHandle, ignoreCase = true)
            } ?: throw IllegalStateException(
                "This build supports one secure contact per identity. Use the paired contact or delete this identity to pair again."
            )
            if (expectedFingerprint.isNotBlank() && expectedFingerprint != peer.fingerprint) {
                throw SecurityException("Security code mismatch. Verify this contact before sending.")
            }
            return EnsuredGroup(identity.fingerprint, peer.fingerprint, false)
        }
        if (handle !in publishedHandles) {
            // Register this identity's MLS fingerprint and key package before sending a welcome.
            val ownPackage = session.createKeyPackage()
            relay.publish(
                handle,
                identity.fingerprint,
                Base64.encodeToString(ownPackage, Base64.NO_WRAP)
            )
            publishedHandles.add(handle)
        }
        val packageRow = relay.take(handle, peerHandle)
        if (!packageRow.handle.equals(peerHandle, ignoreCase = true) ||
            !FINGERPRINT.matches(packageRow.fingerprint)
        ) {
            throw IOException("Relay returned an invalid key package")
        }
        if (expectedFingerprint.isNotBlank() && packageRow.fingerprint != expectedFingerprint) {
            throw SecurityException("Security code mismatch. Verify this contact before sending.")
        }
        val peerKeyPackage = Base64.decode(packageRow.keyPackageB64, Base64.NO_WRAP)
        val groupStart = session.createGroup(
            peerKeyPackage,
            peerHandle.lowercase(),
            packageRow.fingerprint
        )
        session.queueOutgoing(
            peerHandle.lowercase(),
            MlsEnvelope.KIND_WELCOME,
            groupStart.welcome,
            identity.fingerprint,
            "INTERNET"
        )
        return EnsuredGroup(identity.fingerprint, packageRow.fingerprint, true)
    }

    private fun relayMessage(error: RelayHttpException, peerHandle: String): String = when {
        error.status == 404 && error.error == "key_package_unavailable" ->
            "${peerHandle.ifBlank { "This contact" }} has not opened Secret Squirrel with internet yet. Ask them to open the app once, then try again."
        error.status == 401 ->
            "This device is not registered with the secure messaging service yet. Open Secret Squirrel with internet once, then retry."
        error.status == 429 ->
            "The secure messaging service is busy. Try again in a moment."
        error.status == 409 ->
            "Secure messaging is not registered yet. Open the app with internet once, then retry."
        else -> "Could not reach the secure messaging service. Check your internet connection."
    }

    private fun flushOutbox(session: MlsMessaging, handle: String): Int {
        var sent = 0
        for (envelope in session.outboxEnvelopes()) {
            require(envelope.route == "INTERNET") { "Secure text is internet-only" }
            val relayId = relay.send(
                handle,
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
