package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.Base64
import au.com.whiterabbit.secretsquirrels.lora.LoraProtocol
import au.com.whiterabbit.secretsquirrels.lora.LoraRadio
import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy
import au.com.whiterabbit.secretsquirrels.messaging.MessageBody
import au.com.whiterabbit.secretsquirrels.messaging.SecurePushRegistrar
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncConfigStore
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncScheduler
import au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore
import au.com.whiterabbit.secretsquirrels.transport.CallServers
import au.com.whiterabbit.secretsquirrels.transport.FetchedFile
import au.com.whiterabbit.secretsquirrels.transport.FileMove
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import au.com.whiterabbit.secretsquirrels.transport.SecureGroupMemberInfo
import au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult
import au.com.whiterabbit.secretsquirrels.transport.SecureGroupSummary
import au.com.whiterabbit.secretsquirrels.transport.SecureTextGroupEvent
import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPairResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextQueueResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextStatus
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextTransport
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge
import au.com.whiterabbit.secretsquirrels.transport.secure.hopping.Bearer
import au.com.whiterabbit.secretsquirrels.transport.secure.hopping.BearerRouter
import au.com.whiterabbit.secretsquirrels.transport.secure.hopping.OutboxDispatch
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryBridge
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryParcel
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
    private val keyAlias: String = MlsKeystore.DEFAULT_ALIAS,
    private val loraConnected: () -> Boolean = { LoraRadio.phase == LoraRadio.Phase.CONNECTED },
    private val loraSend: (ByteArray) -> Boolean = { LoraRadio.sendRawPayload(it) },
    private val autoCommitProposals: Boolean = true,
    /** Phone-to-phone carrying. Null in builds without it. */
    private val carry: (Context) -> CarryBridge? = { null },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val p2pGraceMs: Long = 12_000L
) : SecureTextTransport {
    companion object {
        const val IDENTITY_EPOCH = 2L
        const val MESSAGES_DB = "ss_secure_text_internet_messages.db"
        private const val MAX_TEXT_BYTES = 4096
        private const val LORA_RETRY_MS = 60_000L
        private const val MAX_EARLY_PAIRS_PER_PASS = 8
        private const val RESERVED_CHAT_SLOTS = 4
        private const val HAND_IN_BATCHES = 10
        private const val MAX_LOOKED_AT = 500
        private const val NO_CARRY_DOOR_RETRY_MS = 60 * 60_000L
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
        val created: Boolean,
        val groupId: String
    )

    private val lock = Any()

    /** When an envelope was placed in the nearby carry bag, for the relay grace window. */
    private val p2pOfferedAt = HashMap<String, Long>()

    /** Set when the relay is too old to know about carried parcels. */
    private var carryDoorRetryAt = 0L

    /** Set when the deployed relay does not yet support the anonymous queue API. */
    @Volatile
    private var queueUnsupportedUntil = 0L

    /** Serialise local onboarding with all other MLS operations. Never wait for I/O on a peer here. */
    internal fun <T> localSession(context: Context, handle: String, operation: (MlsMessaging) -> T): T =
        synchronized(lock) {
            require(SecureRouteStore.get(context) != SecureRoutePolicy.INTERNET_ONLY)
            open(context, requireNotNull(normalizedHandle(handle))).use(operation)
        }
    private val files = FileRelay(relay)
    private val fingerprintCache = HashMap<String, String>()
    private val publishedHandles = HashSet<String>()

    init {
        SecureTextLoRaBridge.install()
    }

    private fun normalizedHandle(handle: String): String? =
        handle.trim().lowercase().takeIf { HANDLE.matches(it) }

    private fun routeForText(context: Context, plain: ByteArray): String {
        val policy = SecureRouteStore.get(context)
        if (policy == SecureRoutePolicy.P2P_FIRST) return MlsEnvelope.ROUTE_INTERNET
        val bearer = BearerRouter.routeForText(
            policy = policy,
            loraConnected = loraConnected(),
            plaintextBytes = plain.size,
            kind = MlsEnvelope.KIND_APPLICATION,
            isGroup = false
        )
        return when (bearer) {
            Bearer.LORA -> MlsEnvelope.ROUTE_LORA
            else -> MlsEnvelope.ROUTE_INTERNET
        }
    }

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
                runCatching { flushOutbox(session, normalized, context) }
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

    /**
     * Starts a chat with contacts that do not have one yet, so the first message does not
     * need the internet. Never frees or uses the last few chat slots, and stops at the first
     * sign that there is no connection. Returns how many contacts were set up.
     */
    override fun pairContacts(context: Context, handle: String, peers: List<SecureTextPeer>): Int {
        if (InternetRoute.light) return 0
        val normalized = normalizedHandle(handle) ?: return 0
        synchronized(lock) {
            val session = runCatching { open(context, normalized) }.getOrNull() ?: return 0
            try {
                val shelf = shelf(context, normalized)
                var paired = 0
                for (peer in peers) {
                    if (paired >= MAX_EARLY_PAIRS_PER_PASS) break
                    if (session.listGroups().size >= SecureGroupStore.MAX_GROUPS - RESERVED_CHAT_SLOTS) break
                    val peerHandle = normalizedHandle(peer.handle) ?: continue
                    if (peerHandle == normalized) continue
                    if (session.directGroupIdsFor(peerHandle).isNotEmpty()) continue
                    if (!shelf.mayPairEarly(peerHandle, startsFirst = normalized < peerHandle)) continue
                    try {
                        ensureGroup(session, normalized, peerHandle, peer.fingerprint)
                        shelf.pairedEarly(peerHandle)
                        paired++
                    } catch (_: RelayHttpException) {
                        shelf.pairLater(peerHandle)
                    } catch (_: SecurityException) {
                        shelf.pairLater(peerHandle)
                    } catch (_: IOException) {
                        break
                    }
                }
                if (paired > 0) runCatching { flushOutbox(session, normalized, context) }
                return paired
            } catch (_: Exception) {
                return 0
            } finally {
                session.close()
            }
        }
    }

    private fun shelf(context: Context, handle: String) = KeyPackageShelf(context, handle, clock)

    private fun topUpKeyPackages(context: Context, session: MlsMessaging, handle: String) {
        if (InternetRoute.light) return
        val shelf = shelf(context, handle)
        try {
            repeat(shelf.missing()) {
                val identity = session.identity()
                relay.publish(
                    handle,
                    identity.fingerprint,
                    Base64.encodeToString(session.createKeyPackage(), Base64.NO_WRAP)
                )
                publishedHandles.add(handle)
                shelf.added()
            }
        } catch (_: Exception) {
            // No connection, or the shelf is full. The next sync tries again.
        }
    }

    /** Messages other people's phones carried here, turned back into ordinary envelopes. */
    private fun carriedToMe(
        context: Context,
        session: MlsMessaging,
        handle: String,
        directPeers: Map<String, String>,
        collected: List<CarryParcel>
    ): List<MlsEnvelope> {
        val own = session.identity().fingerprint
        val parcels = carry(context)?.drainInbound().orEmpty() + collected
        return parcels.distinctBy { it.id }.mapNotNull { parcel ->
            directPeers.entries.firstOrNull { (_, fingerprint) -> parcel.isFor(fingerprint, own) }
                ?.let { (peer, fingerprint) ->
                    MlsEnvelope.create(
                        from = peer,
                        to = handle,
                        kind = MlsEnvelope.KIND_APPLICATION,
                        ciphertext = parcel.ciphertext,
                        identityEpoch = IDENTITY_EPOCH,
                        senderFingerprint = fingerprint
                    )
                }
        }
    }

    private fun <T> atCarryDoor(nothing: T, visit: () -> T): T {
        if (clock() < carryDoorRetryAt) return nothing
        return try {
            visit()
        } catch (error: Exception) {
            // Never holds up ordinary messages. Whatever was missed is still there next time.
            if (error is RelayHttpException && error.status == 404) {
                carryDoorRetryAt = clock() + NO_CARRY_DOOR_RETRY_MS
            }
            nothing
        }
    }

    /**
     * Messages for this phone that somebody else handed in. This works in every build and on
     * every route setting: it only uses the internet, and only the sender needed a carrier.
     */
    private fun collectFromRelay(handle: String, directPeers: Map<String, String>): List<CarryParcel> {
        val from = collectFrom(directPeers)
        if (from.isEmpty()) return emptyList()
        return atCarryDoor(emptyList()) {
            relay.collect(handle, from).mapNotNull { CarryParcel.parse(it) }
        }
    }

    private fun collectFrom(directPeers: Map<String, String>): List<String> =
        directPeers.values.distinct().take(RelayApi.MAX_COLLECT_FROM)

    /** Hands in what this phone carried for other people. They need not know each other. */
    private fun handInCarried(
        context: Context,
        session: MlsMessaging,
        handle: String,
        directPeers: Map<String, String>
    ) {
        val bridge = carry(context) ?: return
        val own = session.identity().fingerprint
        val waiting = bridge.toHandIn(CarryParcel.dayOf(clock()))
            .filter { parcel -> directPeers.values.none { parcel.isFor(it, own) } }
            .chunked(RelayApi.MAX_HAND_IN)
            .take(if (InternetRoute.light) 1 else HAND_IN_BATCHES)
        atCarryDoor(Unit) {
            for (batch in waiting) {
                val answers = relay.handIn(handle, batch.map { it.bytes })
                val done = batch.zip(answers).filter { it.second == HandIn.DONE }.map { it.first.id }
                bridge.handedIn(done)
                if (done.isEmpty()) break
            }
        }
    }

    /** True when an envelope fits one nearby carry parcel and is for one direct contact. */
    private fun p2pEligible(session: MlsMessaging, envelope: MlsEnvelope): Boolean {
        if (envelope.immediate) return false
        if (envelope.kind != MlsEnvelope.KIND_APPLICATION) return false
        if (envelope.ciphertext.size !in 1..CarryParcel.MAX_CIPHERTEXT) return false
        val isReceipt = session.messageState(envelope.id) == null
        if (!isReceipt && !session.canDeliverOverLoRa(envelope.id, MAX_TEXT_BYTES)) return false
        val groupId = session.directGroupIdFor(envelope.to) ?: return false
        return !session.isGroupChatGroup(groupId)
    }

    /** Hands a message to the nearby mailbag. It also stays queued here until a receipt arrives. */
    private fun offerToCarriers(context: Context, session: MlsMessaging, envelope: MlsEnvelope): Boolean {
        if (TopSecretBridge.isEnabled(context)) return false
        if (SecureRouteStore.get(context) == SecureRoutePolicy.INTERNET_ONLY) return false
        if (!p2pEligible(session, envelope)) return false
        val bridge = carry(context) ?: return false
        if (!bridge.allowed()) return false
        val groupId = session.directGroupIdFor(envelope.to) ?: return false
        val peer = session.snapshotGroup(groupId).members
            .firstOrNull { it.handle.equals(envelope.to, ignoreCase = true) } ?: return false
        if (peer.fingerprint.isBlank()) return false
        val offered = bridge.send(
            session.identity().fingerprint, peer.fingerprint, envelope.ciphertext, clock()
        )
        if (offered) p2pOfferedAt.putIfAbsent(envelope.id, clock())
        return offered
    }

    override fun putFile(handle: String, id: String, dropKey: String, locked: ByteArray): FileMove =
        files.put(handle, id, dropKey, locked)

    override fun getFile(handle: String, id: String, parts: Int): FetchedFile = files.get(handle, id, parts)

    override fun dropFile(handle: String, id: String, dropKey: String): Boolean = files.drop(handle, id, dropKey)

    override fun callServers(handle: String): CallServers? = files.callServers(handle)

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
        // Calls and file tickets go straight to the relay; ordinary words try nearby first.
        val body = runCatching { MessageBody.parse(text) }.getOrNull()
        val immediate = body != null && body !is MessageBody.Words
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                plain.fill(0)
                return SecureTextQueueResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val shelf = shelf(context, normalized)
                val group = if (shelf.invitationMayBeGone(normalizedPeer)) {
                    // Send a new invitation along with the message. Without a connection,
                    // carry on with the chat that is already there.
                    try {
                        ensureGroup(session, normalized, normalizedPeer, expected, startAgain = true)
                    } catch (_: IOException) {
                        ensureGroup(session, normalized, normalizedPeer, expected)
                    } catch (_: IllegalStateException) {
                        ensureGroup(session, normalized, normalizedPeer, expected)
                    }
                } else {
                    ensureGroup(session, normalized, normalizedPeer, expected)
                }
                shelf.chatInUse(normalizedPeer)
                val envelope = session.encryptAndQueue(
                    normalizedPeer,
                    plain,
                    routeForText(context, plain),
                    group.groupId,
                    immediate
                )
                if (!immediate &&
                    SecureRouteStore.get(context) == SecureRoutePolicy.P2P_FIRST &&
                    !TopSecretBridge.isEnabled(context)
                ) {
                    runCatching { offerToCarriers(context, session, envelope) }
                }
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

    override fun sendWaiting(context: Context, handle: String): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        SecureTextLoRaBridge.install()
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return false
            }
            return try {
                flushOutbox(session, normalized, context)
                true
            } catch (_: Exception) {
                false
            } finally {
                session.close()
            }
        }
    }

    private class QueuePass(
        val rows: List<RelayEnvelopeRow>,
        val credentials: Map<String, StoredRelayQueue>
    )

    /**
     * Registers rotating inbound queues for direct chats and collects queued
     * application envelopes. The relay never sees a handle in these rows.
     */
    private fun queuePass(
        context: Context,
        session: MlsMessaging,
        handle: String,
        directPeers: Map<String, String>,
        full: Boolean,
        registerOnly: Boolean = false
    ): QueuePass {
        val now = clock()
        if (now < queueUnsupportedUntil) return QueuePass(emptyList(), emptyMap())
        if (directPeers.isEmpty()) return QueuePass(emptyList(), emptyMap())
        val blocked = runCatching {
            SecureSyncConfigStore.load(context)?.blocked.orEmpty()
        }.getOrDefault(emptyList()).map { it.trim().lowercase() }.toSet()
        val store = RelayQueueStore(context, handle, keyAlias)
        val active = LinkedHashMap<String, StoredRelayQueue>()
        for (entry in store.load()) {
            if (entry.expiresAt > now) active[entry.id] = entry
        }
        val current = RelayQueueKeys.windowOf(now)
        val minWindow = current - RelayQueueKeys.PAST_WINDOWS
        val myFp = session.identity().fingerprint
        val derived = ArrayList<StoredRelayQueue>()
        for ((peerRaw, fpRaw) in directPeers) {
            val peer = peerRaw.trim().lowercase()
            if (peer in blocked) continue
            val fp = fpRaw.trim().lowercase()
            if (!FINGERPRINT.matches(fp)) continue
            val groupId = session.directGroupIdFor(peer, fp) ?: continue
            if (session.isGroupChatGroup(groupId)) continue
            val epochKey = runCatching { session.queueKey(groupId) }.getOrNull() ?: continue
            val dir = RelayQueueKeys.directionSecret(epochKey, fp, myFp, groupId)
            for (w in minWindow..(current + RelayQueueKeys.FUTURE_WINDOWS)) {
                val id = RelayQueueKeys.queueId(dir, w)
                val token = RelayQueueKeys.readToken(dir, w)
                val existing = active[id]
                val entry = StoredRelayQueue(
                    id = id,
                    readToken = token,
                    peerHandle = peer,
                    peerFingerprint = fp,
                    groupId = groupId,
                    window = w,
                    expiresAt = maxOf(now + RelayQueueKeys.QUEUE_TTL_MS, existing?.expiresAt ?: 0L),
                    registered = existing?.registered ?: false
                )
                active[id] = entry
                if (w >= current) derived.add(entry)
            }
        }
        val kept = active.values
            .filter { it.expiresAt > now && it.window >= minWindow }
            .sortedByDescending { it.expiresAt }
            .take(1024)
        active.clear()
        for (entry in kept) active[entry.id] = entry

        val toRegister = if (full) derived.mapNotNull { active[it.id] } else emptyList()
        val pushToken = SecurePushRegistrar.currentToken(context)
        for (batch in toRegister.chunked(RelayQueueKeys.MAX_QUEUES_PER_REQUEST)) {
            try {
                val ok = relay.queueRegister(
                    batch.map { RelayQueueCredential(it.id, it.readToken, it.expiresAt) },
                    pushToken
                )
                if (ok) {
                    for (entry in batch) {
                        active[entry.id]?.let { active[entry.id] = it.copy(registered = true) }
                    }
                }
            } catch (error: RelayHttpException) {
                if (error.status in setOf(400, 404, 405, 501)) {
                    // Older relay without the queue API: stay on the handle-addressed path.
                    queueUnsupportedUntil = now + 60 * 60_000L
                    runCatching { store.save(active.values.toList()) }
                    return QueuePass(emptyList(), emptyMap())
                }
            } catch (_: Exception) {
                break
            }
        }

        if (registerOnly) {
            runCatching { store.save(active.values.toList()) }
            return QueuePass(emptyList(), emptyMap())
        }

        val poll = active.values.filter {
            it.expiresAt > now && it.window in minWindow..current && it.peerHandle !in blocked
        }.sortedBy { it.window }
        val rows = ArrayList<RelayEnvelopeRow>()
        val credentials = HashMap<String, StoredRelayQueue>()
        for (batch in poll.chunked(RelayQueueKeys.MAX_QUEUES_PER_REQUEST)) {
            try {
                val received = relay.queueInbox(batch.map { it.id to it.readToken })
                for (row in received) {
                    val entry = active[row.queue] ?: continue
                    if (entry.peerHandle in blocked) continue
                    if (row.kind != MlsEnvelope.KIND_APPLICATION) continue
                    rows.add(
                        RelayEnvelopeRow(
                            id = row.id,
                            sender = entry.peerHandle,
                            kind = row.kind,
                            ciphertextB64 = row.ciphertextB64,
                            senderFingerprint = entry.peerFingerprint
                        )
                    )
                    credentials[row.id] = entry
                }
            } catch (error: RelayHttpException) {
                if (error.status in setOf(400, 404, 405, 501)) {
                    queueUnsupportedUntil = now + 60 * 60_000L
                    runCatching { store.save(active.values.toList()) }
                    return QueuePass(emptyList(), emptyMap())
                }
            } catch (_: Exception) {
                // Offline: sync continues on the legacy path.
            }
        }
        runCatching { store.save(active.values.toList()) }
        return QueuePass(rows, credentials)
    }

    /**
     * Direct-chat peers and their current MLS leaves. Group-chat members are
     * added to [allowed] so their messages can be opened.
     */
    private fun currentDirectPeerFingerprints(
        session: MlsMessaging,
        normalized: String,
        allowed: MutableMap<String, String>
    ): LinkedHashMap<String, String> {
        val direct = LinkedHashMap<String, String>()
        val registryChatGroups = runCatching { session.groupRegistry() }
            .getOrElse { emptyList() }
            .filter { it.isChat }
            .map { it.groupId }
            .toSet()
        runCatching {
            for (group in session.listGroups()) {
                val others = group.members.filter {
                    !it.handle.equals(normalized, ignoreCase = true) && it.handle.isNotBlank()
                }
                val isDirect = group.members.size == 2 && others.size == 1 &&
                    group.groupId !in registryChatGroups &&
                    !session.isGroupChatGroup(group.groupId)
                if (isDirect) {
                    val member = others.single()
                    val key = member.handle.lowercase()
                    // With two chats for one person, the one we send on decides.
                    if (group.groupId != session.directGroupIdFor(key)) continue
                    val fingerprint = member.fingerprint.lowercase()
                    if (key in allowed && FINGERPRINT.matches(fingerprint)) {
                        direct[key] = fingerprint
                        allowed[key] = fingerprint
                    }
                } else {
                    // Group chat members are allowed senders for their group messages.
                    for (member in group.members) {
                        val key = member.handle.lowercase()
                        val fingerprint = member.fingerprint.lowercase()
                        if (key != normalized && key.isNotBlank() &&
                            FINGERPRINT.matches(fingerprint)
                        ) {
                            allowed.putIfAbsent(key, fingerprint)
                        }
                    }
                }
            }
        }
        return direct
    }

    /** Envelopes a quick look has already reported, so one that never clears is reported once. */
    private val lookedAt = LinkedHashSet<String>()

    private fun firstLook(rows: List<RelayEnvelopeRow>): Boolean {
        val anyNew = rows.map { lookedAt.add(it.id) }.any { it }
        while (lookedAt.size > MAX_LOOKED_AT) lookedAt.remove(lookedAt.first())
        return anyNew
    }

    override fun sync(
        context: Context,
        handle: String,
        readReceiptsEnabled: Boolean,
        peers: List<SecureTextPeer>,
        quick: Boolean
    ): SecureTextSyncResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextSyncResult(false, message = "Invalid Secret Squirrel handle.")
        SecureTextLoRaBridge.install()
        synchronized(lock) {
            val allowed = HashMap<String, String>()
            for (peer in peers) {
                val key = normalizedHandle(peer.handle) ?: continue
                if (key != normalized) allowed[key] = peer.fingerprint.trim().lowercase()
            }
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
                val newMessageIds = HashSet<String>()
                val groupEvents = ArrayList<SecureTextGroupEvent>()

                // Current direct-chat MLS leaves are authoritative for paired contacts.
                // Re-reading them on every sync means a Welcome consumed by a background
                // wakeup still reaches the UI as a key change (and clears Verified) even
                // when no new message arrives and the user has not replied.
                val directPeerFingerprints =
                    currentDirectPeerFingerprints(session, normalized, allowed)
                for ((peerHandle, fingerprint) in directPeerFingerprints) {
                    paired.add(SecureTextPeer(peerHandle, fingerprint))
                }

                val relayRows = try {
                    relay.inbox(normalized)
                } catch (_: Exception) {
                    syncError = "Could not check the secure messaging service. Queued messages stay on this phone."
                    emptyList()
                }
                // Every new chat uses up one waiting key, so keep a few on the shelf.
                if (syncError == null) {
                    shelf(context, normalized).usedBy(
                        relayRows.filter { it.kind == MlsEnvelope.KIND_WELCOME }.map { it.id }
                    )
                    relay.keysWaiting()?.let { shelf(context, normalized).counted(it) }
                }
                if (!quick) topUpKeyPackages(context, session, normalized)
                val online = syncError == null
                val queuePass = if (online) {
                    try {
                        queuePass(context, session, normalized, directPeerFingerprints, !quick)
                    } catch (_: Exception) {
                        QueuePass(emptyList(), emptyMap())
                    }
                } else {
                    QueuePass(emptyList(), emptyMap())
                }
                val collected = if (online && !quick) {
                    collectFromRelay(normalized, directPeerFingerprints)
                } else {
                    emptyList()
                }
                val allRows = relayRows + queuePass.rows
                val incoming = ArrayList<Pair<RelayEnvelopeRow, MlsEnvelope>>()
                val fingerprintForWelcome = HashMap<String, String>()
                for (row in allRows) {
                    val sender = row.sender.lowercase()
                    if (sender !in allowed) {
                        rejected++
                        continue
                    }
                    val storedFingerprint = allowed[sender].orEmpty()
                    val relayFingerprint = row.senderFingerprint.trim().lowercase()
                    if (!FINGERPRINT.matches(relayFingerprint)) {
                        rejected++
                        continue
                    }
                    if (row.kind != MlsEnvelope.KIND_WELCOME &&
                        storedFingerprint.isNotBlank() &&
                        storedFingerprint != relayFingerprint
                    ) {
                        rejected++
                        continue
                    }
                    try {
                        val ciphertext = Base64.decode(row.ciphertextB64, Base64.NO_WRAP)
                        val envelope = MlsEnvelope.create(
                            from = sender,
                            to = normalized,
                            kind = row.kind,
                            ciphertext = ciphertext,
                            identityEpoch = IDENTITY_EPOCH,
                            senderFingerprint = relayFingerprint
                        )
                        incoming.add(row to envelope)
                        if (row.kind == MlsEnvelope.KIND_WELCOME) {
                            fingerprintForWelcome[envelope.from] = relayFingerprint
                        }
                    } catch (_: Exception) {
                        rejected++
                    }
                }
                val loraIncoming = ArrayList<MlsEnvelope>()
                for (envelope in SecureTextLoRaBridge.drain()) {
                    val sender = envelope.from.lowercase()
                    if (!envelope.to.equals(normalized, ignoreCase = true)) continue
                    if (envelope.kind != MlsEnvelope.KIND_APPLICATION) continue
                    if (sender !in allowed) {
                        rejected++
                        continue
                    }
                    if (envelope.identityEpoch != IDENTITY_EPOCH) {
                        rejected++
                        continue
                    }
                    val stored = allowed[sender].orEmpty()
                    val claimed = envelope.senderFingerprint.trim().lowercase()
                    if (claimed.isNotBlank() && !FINGERPRINT.matches(claimed)) {
                        rejected++
                        continue
                    }
                    if (stored.isNotBlank() && claimed.isNotBlank() && stored != claimed) {
                        rejected++
                        continue
                    }
                    loraIncoming.add(envelope)
                }
                loraIncoming.addAll(
                    carriedToMe(context, session, normalized, directPeerFingerprints, collected)
                )
                if (incoming.isNotEmpty() || loraIncoming.isNotEmpty()) {
                    try {
                        val newChats = incoming.count { it.second.kind == MlsEnvelope.KIND_WELCOME }
                        if (newChats > 0) runCatching { reclaimChatSlots(session, newChats) }
                        session.receive(incoming.map { it.second } + loraIncoming)
                        val drained = session.drainInbox()
                        val refresh = try {
                            refreshGroupRegistry(session, drained)
                        } catch (_: Exception) {
                            GroupRefresh(emptyList(), emptySet())
                        }
                        val rejectedIds = drained.rejected.map { it.envelopeId }.toSet()
                        rejected += drained.rejected.size
                        val consumedIds = incoming
                            .map { it.second.id }
                            .filter { it !in rejectedIds }
                        newMessageIds.addAll(drained.messages.map { it.envelopeId })
                        acceptedIds.addAll(newMessageIds)
                        acceptedIds.addAll(drained.alreadyDelivered)
                        acceptedIds.addAll(drained.receipts.map { it.envelopeId })
                        // Commit/Proposal/Welcome rows are consumed by drainInbox without a
                        // ledger row; ACK every successfully processed envelope so control
                        // notices cannot sit in the relay inbox forever.
                        acceptedIds.addAll(consumedIds)
                        for (peer in drained.messages.map { it.from } + incoming
                            .filter { it.second.kind == MlsEnvelope.KIND_WELCOME && it.second.id !in rejectedIds }
                            .map { it.second.from }
                        ) {
                            shelf(context, normalized).chatInUse(peer)
                        }
                        for (event in refresh.events) {
                            groupEvents.add(
                                SecureTextGroupEvent(event.groupId, event.kind, event.from, event.epoch)
                            )
                        }
                        val seen = HashSet<String>()
                        for (message in drained.messages) {
                            if (message.groupId in refresh.removedGroupIds) {
                                message.plaintext.fill(0)
                                continue
                            }
                            if (message.from.lowercase() !in allowed) {
                                message.plaintext.fill(0)
                                continue
                            }
                            val id = message.envelopeId
                            val body = try {
                                String(message.plaintext, Charsets.UTF_8)
                            } finally {
                                message.plaintext.fill(0)
                            }
                            if (seen.add(id)) {
                                val chatGroupId = if (message.isGroupChat) message.groupId else ""
                                inbound.add(SecureTextInbound(id, message.from, body, chatGroupId))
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
                            }
                        }
                    } catch (_: Exception) {
                        if (loraIncoming.isNotEmpty()) SecureTextLoRaBridge.requeue(loraIncoming)
                        syncError = "Could not decrypt messages from the secure messaging service."
                    }
                    if (syncError == null && collected.isNotEmpty()) {
                        // Anything that did not open is junk with a copied label, or a repeat.
                        // Letting it go keeps it from hiding real messages behind it.
                        atCarryDoor(Unit) {
                            relay.collected(
                                normalized,
                                collectFrom(directPeerFingerprints),
                                collected.map { it.id }.distinct()
                            )
                        }
                    }
                    try {
                        for ((row, envelope) in incoming) {
                            // After a quick look the full sync confirms the messages, so a call
                            // rings first. Everything else is confirmed now, as always.
                            if (quick && envelope.id in newMessageIds) continue
                            if (envelope.id in acceptedIds) {
                                val cred = queuePass.credentials[row.id]
                                if (cred != null) {
                                    relay.queueAck(cred.id, cred.readToken, row.id)
                                } else {
                                    relay.ack(normalized, row.id)
                                }
                            }
                        }
                    } catch (_: Exception) {
                        pendingAcks++
                    }
                }
                if (!quick) try {
                    StrangerPost.toLetGo(relayRows) { it in allowed }
                        .forEach { relay.ack(normalized, it) }
                } catch (_: Exception) {
                    // No connection. The next sync carries on.
                }
                runCatching { session.pruneReplacedDirectChats() }
                // A Welcome or Commit handled above can create a direct chat or
                // rotate its MLS exporter. Register its new inbound queues now so
                // the other phone can already use them on its next send, without
                // waiting for this phone's following sync.
                if (online && !quick && acceptedIds.isNotEmpty()) {
                    val refreshed = currentDirectPeerFingerprints(session, normalized, allowed)
                    directPeerFingerprints.putAll(refreshed)
                    if (directPeerFingerprints.isNotEmpty()) {
                        runCatching {
                            queuePass(
                                context, session, normalized, directPeerFingerprints,
                                full = true, registerOnly = true
                            )
                        }
                    }
                }
                // The owner confirms pending departures/other proposals on every sync,
                // including background wakeups and recovery from an earlier lost event.
                if (autoCommitProposals && !quick) {
                    runCatching {
                        for (event in commitPendingOwnedGroups(session, normalized)) {
                            groupEvents.add(
                                SecureTextGroupEvent(event.groupId, event.kind, event.from, event.epoch)
                            )
                        }
                    }
                }
                // Return messages that a background sync already drained into the encrypted
                // ledger but that the UI has not imported yet. UI de-duplicates by secureRef.
                try {
                    val seen = inbound.map { it.envelopeId }.toHashSet()
                    for (message in session.pendingInbound()) {
                        if (message.from.lowercase() !in allowed) {
                            message.plaintext.fill(0)
                            continue
                        }
                        if (message.envelopeId in seen) {
                            message.plaintext.fill(0)
                            continue
                        }
                        val body = try {
                            String(message.plaintext, Charsets.UTF_8)
                        } finally {
                            message.plaintext.fill(0)
                        }
                        if (seen.add(message.envelopeId)) {
                            val chatGroupId = if (message.isGroupChat) message.groupId else ""
                            inbound.add(
                                SecureTextInbound(message.envelopeId, message.from, body, chatGroupId)
                            )
                        }
                    }
                } catch (_: Exception) {
                    // Pending UI import is best-effort; the encrypted ledger remains intact.
                }
                if (!quick) try {
                    outboundSent = flushOutbox(session, normalized, context)
                } catch (_: Exception) {
                    if (syncError == null) {
                        syncError = "Messages are queued on this phone. Delivery could not be confirmed yet."
                    }
                }
                if (online && !quick) handInCarried(context, session, normalized, directPeerFingerprints)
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
                    message = message,
                    groupEvents = groupEvents,
                    unconfirmed = quick && firstLook(allRows)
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
                    runCatching { flushOutbox(session, normalized, context) }.isFailure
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
            SecureTextLoRaBridge.clear()
            queueUnsupportedUntil = 0L
            p2pOfferedAt.clear()
            carry(appContext)?.clear()
            KeyPackageShelf.clear(appContext)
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

    // ---- multi-person group chats (0.4.0 Stage A) ----

    private fun ensurePublished(session: MlsMessaging, handle: String) {
        if (handle in publishedHandles) return
        val identity = session.identity()
        val ownPackage = session.createKeyPackage()
        relay.publish(handle, identity.fingerprint, Base64.encodeToString(ownPackage, Base64.NO_WRAP))
        publishedHandles.add(handle)
    }

    private data class GroupRefresh(
        val events: List<MlsMessaging.GroupEvent>,
        val removedGroupIds: Set<String>
    )

    /**
     * Runs on every sync (foreground or background): an owner commits any pending
     * proposals, including a member's leave proposal, so a group cannot stay stuck
     * waiting for a UI event that a background wake already consumed.
     */
    private fun commitPendingOwnedGroups(
        session: MlsMessaging,
        handle: String
    ): List<MlsMessaging.GroupEvent> {
        val identity = session.identity()
        val registry = session.groupRegistry().toMutableList()
        val events = ArrayList<MlsMessaging.GroupEvent>()
        var changed = false
        for (index in registry.indices) {
            val info = registry[index]
            if (!info.isChat || info.ownerFingerprint != identity.fingerprint) continue
            val change = try {
                session.commitPendingGroup(info.groupId)
            } catch (_: Exception) {
                continue
            }
            val after = try {
                session.snapshotGroup(info.groupId)
            } catch (_: Exception) {
                continue
            }
            val others = after.members
                .map { it.handle.lowercase() }
                .filter { it.isNotBlank() && it != handle }
                .distinct()
            if (others.isNotEmpty()) {
                session.queueOutgoingMany(
                    others,
                    MlsEnvelope.KIND_COMMIT,
                    change.commit,
                    identity.fingerprint
                )
            }
            registry[index] = info.copy(
                members = after.members.map { SecureGroupMember(it.handle, it.fingerprint) }
            )
            changed = true
            events.add(MlsMessaging.GroupEvent(info.groupId, "commit", handle, change.epoch.toLong()))
        }
        if (changed) session.saveGroupRegistry(registry)
        return events
    }

    private fun refreshGroupRegistry(
        session: MlsMessaging,
        drained: MlsMessaging.DrainResult
    ): GroupRefresh {
        if (drained.groupEvents.isEmpty()) return GroupRefresh(emptyList(), emptySet())
        val identity = session.identity()
        val registry = session.groupRegistry().toMutableList()
        val visible = ArrayList<MlsMessaging.GroupEvent>()
        val removed = HashSet<String>()
        var registryChanged = false
        for (event in drained.groupEvents) {
            val snapshot = runCatching { session.snapshotGroup(event.groupId) }.getOrNull()
            val existingIndex = registry.indexOfFirst { it.groupId == event.groupId }
            val knownChat = existingIndex >= 0 && registry[existingIndex].isChat
            if (event.kind == "welcome") {
                // A two-member MLS group is a private 1:1 chat, never a "Group chat".
                if (snapshot == null || snapshot.members.size <= 2) {
                    val currentIndex = registry.indexOfFirst { it.groupId == event.groupId }
                    if (currentIndex >= 0 && !registry[currentIndex].isChat) {
                        registry.removeAt(currentIndex)
                        registryChanged = true
                    }
                    continue
                }
                val members = snapshot.members.map { SecureGroupMember(it.handle, it.fingerprint) }
                val ownerFp = members.firstOrNull {
                    it.handle.equals(event.from, ignoreCase = true)
                }?.fingerprint.orEmpty()
                if (existingIndex >= 0) {
                    registry[existingIndex] = registry[existingIndex].copy(
                        members = members,
                        isChat = true,
                        ownerFingerprint = registry[existingIndex].ownerFingerprint.ifBlank { ownerFp }
                    )
                } else {
                    registry.add(
                        SecureGroupInfo(
                            groupId = event.groupId,
                            name = "Group (${snapshot.members.size})",
                            ownerFingerprint = ownerFp,
                            createdAt = System.currentTimeMillis(),
                            members = members,
                            isChat = true
                        )
                    )
                }
                registryChanged = true
                visible.add(event)
                continue
            }
            if (event.kind == "commit") {
                val selfStillMember = snapshot?.members?.any {
                    it.handle.equals(identity.handle, ignoreCase = true) ||
                        it.fingerprint.equals(identity.fingerprint, ignoreCase = true)
                } == true
                if (!selfStillMember) {
                    if (existingIndex >= 0) {
                        registry.removeAt(existingIndex)
                        registryChanged = true
                    }
                    // Removed from (or dropped from) the group: clear local group copies,
                    // pending plaintext and MLS group keys so nothing can reappear.
                    session.purgeConversation(groupId = event.groupId)
                    session.dropGroupLocally(event.groupId)
                    removed.add(event.groupId)
                    visible.add(event.copy(kind = "removed"))
                    continue
                }
                val isChat = knownChat || snapshot.members.size > 2
                if (!isChat) {
                    if (existingIndex >= 0 && !registry[existingIndex].isChat) {
                        registry.removeAt(existingIndex)
                        registryChanged = true
                    }
                    continue
                }
                val members = snapshot.members.map { SecureGroupMember(it.handle, it.fingerprint) }
                val ownerFp = members.firstOrNull {
                    it.handle.equals(event.from, ignoreCase = true)
                }?.fingerprint.orEmpty()
                if (existingIndex >= 0) {
                    registry[existingIndex] = registry[existingIndex].copy(
                        members = members,
                        isChat = true
                    )
                } else {
                    registry.add(
                        SecureGroupInfo(
                            groupId = event.groupId,
                            name = "Group (${snapshot.members.size})",
                            ownerFingerprint = ownerFp,
                            createdAt = System.currentTimeMillis(),
                            members = members,
                            isChat = true
                        )
                    )
                }
                registryChanged = true
                visible.add(event)
                continue
            }
            if (event.kind == "proposal") {
                val isChat = knownChat || (snapshot != null && snapshot.members.size > 2)
                if (isChat) visible.add(event)
                continue
            }
            visible.add(event)
        }
        if (registryChanged) session.saveGroupRegistry(registry)
        return GroupRefresh(visible, removed)
    }

    override fun groups(context: Context, handle: String): List<SecureGroupSummary> {
        val normalized = normalizedHandle(handle) ?: return emptyList()
        synchronized(lock) {
            return try {
                val session = open(context, normalized)
                try {
                    val identity = session.identity().fingerprint
                    val registry = session.groupRegistry().associateBy { it.groupId }
                    session.listGroups()
                        .filter { session.isGroupChatGroup(it.groupId) }
                        .map { snapshot ->
                            val info = registry[snapshot.groupId]
                            SecureGroupSummary(
                                groupId = snapshot.groupId,
                                name = info?.name?.ifBlank { null } ?: "Group (${snapshot.members.size})",
                                ownerFingerprint = info?.ownerFingerprint ?: "",
                                localFingerprint = identity,
                                members = snapshot.members.map {
                                    SecureGroupMemberInfo(it.handle, it.fingerprint)
                                },
                                epoch = snapshot.epoch.toLong(),
                                isOwner = (info?.ownerFingerprint ?: "") == identity
                            )
                        }
                } finally {
                    session.close()
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    override fun createGroup(
        context: Context,
        handle: String,
        name: String,
        members: List<SecureTextPeer>
    ): SecureGroupResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureGroupResult(false, message = "Invalid Secret Squirrel handle.")
        val peers = members
            .mapNotNull { peer ->
                normalizedHandle(peer.handle)?.let { SecureTextPeer(it, peer.fingerprint.trim().lowercase()) }
            }
            .filter { it.handle != normalized }
            .distinctBy { it.handle }
        if (peers.size < 2) {
            return SecureGroupResult(false, message = "Choose at least two contacts to start a group chat.")
        }
        if (peers.size > 15) return SecureGroupResult(false, message = "A group can have at most 16 members.")
        for (peer in peers) {
            if (peer.fingerprint.isNotBlank() && !FINGERPRINT.matches(peer.fingerprint)) {
                return SecureGroupResult(false, message = "Security code mismatch. Verify this contact before adding them.")
            }
        }
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                checkChatSlotAvailable(session)
                ensurePublished(session, normalized)
                val packages = ArrayList<ByteArray>()
                val handles = ArrayList<String>()
                val fingerprints = ArrayList<String>()
                for (peer in peers) {
                    val row = relay.take(normalized, peer.handle)
                    if (!row.handle.equals(peer.handle, ignoreCase = true) || !FINGERPRINT.matches(row.fingerprint)) {
                        throw IOException("Relay returned an invalid key package")
                    }
                    if (peer.fingerprint.isNotBlank() && row.fingerprint != peer.fingerprint) {
                        throw SecurityException("Security code mismatch. Verify this contact before adding them.")
                    }
                    packages.add(Base64.decode(row.keyPackageB64, Base64.NO_WRAP))
                    handles.add(peer.handle)
                    fingerprints.add(row.fingerprint)
                }
                ensureChatSlot(session)
                val start = session.createGroupMulti(packages, handles, fingerprints)
                session.queueOutgoingMany(handles, MlsEnvelope.KIND_WELCOME, start.welcome, identity.fingerprint)
                val registry = session.groupRegistry().toMutableList()
                registry.add(
                    SecureGroupInfo(
                        groupId = start.groupId,
                        name = name.trim().take(64).ifBlank { "Group" },
                        ownerFingerprint = identity.fingerprint,
                        createdAt = System.currentTimeMillis(),
                        members = (listOf(SecureGroupMember(identity.handle, identity.fingerprint)) +
                            peers.mapIndexed { i, peer -> SecureGroupMember(peer.handle, fingerprints[i]) })
                            .distinctBy { it.handle.lowercase() }
                    )
                )
                session.saveGroupRegistry(registry)
                runCatching { flushOutbox(session, normalized, context) }
                return SecureGroupResult(
                    true,
                    start.groupId,
                    "Group chat created — invitations queued for ${handles.size} contact${if (handles.size == 1) "" else "s"}."
                )
            } catch (error: SecurityException) {
                return SecureGroupResult(false, message = error.message ?: "Security code mismatch.")
            } catch (error: RelayHttpException) {
                return SecureGroupResult(false, message = relayMessage(error, ""))
            } catch (error: IllegalStateException) {
                return SecureGroupResult(false, message = error.message ?: "Could not create the group.")
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Could not create the group.")
            } finally {
                session.close()
            }
        }
    }

    override fun addGroupMember(
        context: Context,
        handle: String,
        groupId: String,
        member: SecureTextPeer
    ): SecureGroupResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureGroupResult(false, message = "Invalid Secret Squirrel handle.")
        val peerHandle = normalizedHandle(member.handle)
            ?: return SecureGroupResult(false, message = "Choose a contact with a Secret Squirrel handle.")
        if (peerHandle == normalized) return SecureGroupResult(false, message = "That is your own handle.")
        val expected = member.fingerprint.trim().lowercase()
        if (expected.isNotBlank() && !FINGERPRINT.matches(expected)) {
            return SecureGroupResult(false, message = "Security code mismatch. Verify this contact before adding them.")
        }
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val registry = session.groupRegistry().toMutableList()
                val index = registry.indexOfFirst { it.groupId == groupId }
                if (index < 0) return SecureGroupResult(false, message = "Unknown group.")
                if (registry[index].ownerFingerprint != identity.fingerprint) {
                    return SecureGroupResult(false, message = "Only the group creator can add members in this version.")
                }
                val before = session.snapshotGroup(groupId)
                if (before.members.any { it.handle.equals(peerHandle, ignoreCase = true) }) {
                    return SecureGroupResult(false, message = "That contact is already in the group.")
                }
                if (before.members.size >= SecureGroupStore.MAX_MEMBERS) {
                    return SecureGroupResult(false, message = "A group can have at most ${SecureGroupStore.MAX_MEMBERS} members.")
                }
                ensurePublished(session, normalized)
                val row = relay.take(normalized, peerHandle)
                if (!row.handle.equals(peerHandle, ignoreCase = true) || !FINGERPRINT.matches(row.fingerprint)) {
                    throw IOException("Relay returned an invalid key package")
                }
                if (expected.isNotBlank() && row.fingerprint != expected) {
                    throw SecurityException("Security code mismatch. Verify this contact before adding them.")
                }
                val keyPackage = Base64.decode(row.keyPackageB64, Base64.NO_WRAP)
                val change = session.addGroupMembers(groupId, listOf(keyPackage), listOf(peerHandle), listOf(row.fingerprint))
                val existingOthers = before.members
                    .map { it.handle.lowercase() }
                    .filter { it != normalized }
                if (existingOthers.isNotEmpty()) {
                    session.queueOutgoingMany(existingOthers, MlsEnvelope.KIND_COMMIT, change.commit, identity.fingerprint)
                }
                session.queueOutgoingMany(listOf(peerHandle), MlsEnvelope.KIND_WELCOME, change.welcome, identity.fingerprint)
                registry[index] = registry[index].copy(
                    members = registry[index].members + SecureGroupMember(peerHandle, row.fingerprint)
                )
                session.saveGroupRegistry(registry)
                runCatching { flushOutbox(session, normalized, context) }
                return SecureGroupResult(true, groupId, "Added $peerHandle.")
            } catch (error: SecurityException) {
                return SecureGroupResult(false, message = error.message ?: "Security code mismatch.")
            } catch (error: RelayHttpException) {
                return SecureGroupResult(false, message = relayMessage(error, peerHandle))
            } catch (error: IllegalStateException) {
                return SecureGroupResult(false, message = error.message ?: "Could not add the member.")
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Could not add the member.")
            } finally {
                session.close()
            }
        }
    }

    override fun removeGroupMember(
        context: Context,
        handle: String,
        groupId: String,
        memberHandle: String
    ): SecureGroupResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureGroupResult(false, message = "Invalid Secret Squirrel handle.")
        val target = normalizedHandle(memberHandle)
            ?: return SecureGroupResult(false, message = "Invalid member handle.")
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val registry = session.groupRegistry().toMutableList()
                val index = registry.indexOfFirst { it.groupId == groupId }
                if (index < 0) return SecureGroupResult(false, message = "Unknown group.")
                if (registry[index].ownerFingerprint != identity.fingerprint) {
                    return SecureGroupResult(false, message = "Only the group creator can remove members in this version.")
                }
                val before = session.snapshotGroup(groupId)
                val targetLeaf = before.members.firstOrNull { it.handle.equals(target, ignoreCase = true) }
                    ?: return SecureGroupResult(false, message = "That contact is not in the group.")
                val change = session.removeGroupMember(groupId, targetLeaf.fingerprint)
                // The Commit must reach every other member, including the removed
                // member: existing members rotate the epoch and stop encrypting to
                // them, while the removed member learns the removal and drops its copy.
                val allOthers = before.members
                    .map { it.handle.lowercase() }
                    .filter { it != normalized }
                    .distinct()
                if (allOthers.isNotEmpty()) {
                    session.queueOutgoingMany(allOthers, MlsEnvelope.KIND_COMMIT, change.commit, identity.fingerprint)
                }
                registry[index] = registry[index].copy(
                    members = registry[index].members.filterNot { it.handle.equals(target, ignoreCase = true) }
                )
                session.saveGroupRegistry(registry)
                runCatching { flushOutbox(session, normalized, context) }
                return SecureGroupResult(true, groupId, "Removed $target. Members update on their next sync.")
            } catch (error: IllegalStateException) {
                return SecureGroupResult(false, message = error.message ?: "Could not remove the member.")
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Could not remove the member.")
            } finally {
                session.close()
            }
        }
    }

    override fun leaveGroup(context: Context, handle: String, groupId: String): SecureGroupResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureGroupResult(false, message = "Invalid Secret Squirrel handle.")
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val registry = session.groupRegistry().toMutableList()
                val index = registry.indexOfFirst { it.groupId == groupId }
                if (index < 0) return SecureGroupResult(false, message = "Unknown group.")
                val before = session.snapshotGroup(groupId)
                val others = before.members
                    .map { it.handle.lowercase() }
                    .filter { it != normalized }
                val proposal = session.leaveGroup(groupId)
                if (others.isNotEmpty()) {
                    session.queueOutgoingMany(others, MlsEnvelope.KIND_PROPOSAL, proposal.commit, identity.fingerprint)
                }
                registry.removeAt(index)
                session.saveGroupRegistry(registry)
                // Drop every local copy of this group's messages and queue rows. The
                // leave Proposal has no ledger row so it stays queued for delivery.
                session.purgeConversation(groupId = groupId)
                runCatching { flushOutbox(session, normalized, context) }
                return SecureGroupResult(true, groupId, "Left the group. The remaining members confirm the removal on their next sync.")
            } catch (error: IllegalStateException) {
                return SecureGroupResult(false, message = error.message ?: "Could not leave the group.")
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Could not leave the group.")
            } finally {
                session.close()
            }
        }
    }

    /**
     * Owner deletes the group: removes every other member with a Commit (so they learn
     * they were removed on their next sync), then purges messages and drops the local MLS
     * group and registry entry so its encrypted-chat slot is freed.
     */
    override fun deleteGroup(context: Context, handle: String, groupId: String): SecureGroupResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureGroupResult(false, message = "Invalid Secret Squirrel handle.")
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val registry = session.groupRegistry()
                val index = registry.indexOfFirst { it.groupId == groupId }
                if (index < 0) return SecureGroupResult(false, message = "Unknown group.")
                if (registry[index].ownerFingerprint != identity.fingerprint) {
                    return SecureGroupResult(
                        false,
                        message = "Only the group creator can delete the group. Leave the group instead."
                    )
                }
                while (true) {
                    val before = session.snapshotGroup(groupId)
                    val target = before.members.firstOrNull {
                        !it.handle.equals(normalized, ignoreCase = true)
                    } ?: break
                    val change = session.removeGroupMember(groupId, target.fingerprint)
                    val others = before.members
                        .map { it.handle.lowercase() }
                        .filter { it != normalized }
                        .distinct()
                    if (others.isNotEmpty()) {
                        session.queueOutgoingMany(others, MlsEnvelope.KIND_COMMIT, change.commit, identity.fingerprint)
                    }
                }
                // Commit envelopes have no ledger row, so purging group messages keeps
                // them queued for delivery; then drop the local keys and registry entry.
                session.purgeConversation(groupId = groupId)
                session.dropConversationKeys(groupId = groupId)
                runCatching { flushOutbox(session, normalized, context) }
                return SecureGroupResult(true, groupId, "Group deleted. The other members update on their next sync.")
            } catch (error: IllegalStateException) {
                return SecureGroupResult(false, message = error.message ?: "Could not delete the group.")
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Could not delete the group.")
            } finally {
                session.close()
            }
        }
    }

    override fun commitGroupPending(context: Context, handle: String, groupId: String): SecureGroupResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureGroupResult(false, message = "Invalid Secret Squirrel handle.")
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Secure messaging storage is unavailable.")
            }
            try {
                val identity = session.identity()
                val change = session.commitPendingGroup(groupId)
                val after = session.snapshotGroup(groupId)
                val others = after.members
                    .map { it.handle.lowercase() }
                    .filter { it != normalized }
                if (others.isNotEmpty()) {
                    session.queueOutgoingMany(others, MlsEnvelope.KIND_COMMIT, change.commit, identity.fingerprint)
                }
                val registry = session.groupRegistry().toMutableList()
                val index = registry.indexOfFirst { it.groupId == groupId }
                if (index >= 0) {
                    registry[index] = registry[index].copy(
                        members = after.members.map { SecureGroupMember(it.handle, it.fingerprint) }
                    )
                    session.saveGroupRegistry(registry)
                }
                runCatching { flushOutbox(session, normalized, context) }
                return SecureGroupResult(true, groupId, "Group updated.")
            } catch (error: IllegalStateException) {
                return SecureGroupResult(false, message = error.message ?: "Could not update the group.")
            } catch (_: Exception) {
                return SecureGroupResult(false, message = "Could not update the group.")
            } finally {
                session.close()
            }
        }
    }

    override fun queueGroupText(
        context: Context,
        handle: String,
        groupId: String,
        text: String
    ): SecureTextQueueResult {
        val normalized = normalizedHandle(handle)
            ?: return SecureTextQueueResult(false, message = "Invalid Secret Squirrel handle.")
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
                val identity = session.identity()
                val snapshot = session.snapshotGroup(groupId)
                val recipients = snapshot.members
                    .map { it.handle.lowercase() }
                    .filter { it != normalized }
                if (recipients.isEmpty()) {
                    return SecureTextQueueResult(false, message = "This group has no other members.")
                }
                val envelopes = session.encryptForGroup(groupId, plain, recipients, identity.fingerprint)
                runCatching { flushOutbox(session, normalized, context) }
                return SecureTextQueueResult(
                    ok = true,
                    envelopeId = envelopes.firstOrNull()?.id ?: "",
                    state = "queued",
                    message = "Encrypted to ${recipients.size} member${if (recipients.size == 1) "" else "s"} and queued.",
                    paired = true,
                    peerFingerprint = ""
                )
            } catch (error: IllegalStateException) {
                return SecureTextQueueResult(false, message = error.message ?: "Secure messaging is not ready yet.")
            } catch (_: Exception) {
                return SecureTextQueueResult(false, message = "Could not encrypt that group message.")
            } finally {
                plain.fill(0)
                session.close()
            }
        }
    }

    override fun scrubInbound(
        context: Context,
        handle: String,
        envelopeIds: List<String>
    ): Boolean {
        if (envelopeIds.isEmpty()) return true
        val normalized = normalizedHandle(handle) ?: return false
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return false
            }
            return try {
                session.scrubInboundPlaintext(envelopeIds)
                true
            } catch (_: Exception) {
                false
            } finally {
                session.close()
            }
        }
    }

    override fun purgeMessages(
        context: Context,
        handle: String,
        envelopeIds: List<String>
    ): Boolean {
        if (envelopeIds.isEmpty()) return true
        val normalized = normalizedHandle(handle) ?: return false
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return false
            }
            return try {
                session.purgeMessages(envelopeIds)
                true
            } catch (_: Exception) {
                false
            } finally {
                session.close()
            }
        }
    }

    override fun purgeConversation(
        context: Context,
        handle: String,
        peerHandle: String,
        groupId: String
    ): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        if (peerHandle.isBlank() && groupId.isBlank()) return false
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return false
            }
            return try {
                session.purgeConversation(peerHandle, groupId)
                true
            } catch (_: Exception) {
                false
            } finally {
                session.close()
            }
        }
    }

    override fun dropConversationKeys(
        context: Context,
        handle: String,
        peerHandle: String,
        groupId: String
    ): Boolean {
        val normalized = normalizedHandle(handle) ?: return false
        if (peerHandle.isBlank() && groupId.isBlank()) return false
        synchronized(lock) {
            val session = try {
                open(context, normalized)
            } catch (_: Exception) {
                return false
            }
            return try {
                session.dropConversationKeys(peerHandle, groupId)
            } catch (_: Exception) {
                false
            } finally {
                session.close()
            }
        }
    }

    /** Drops keys of replaced or deleted private chats until [needed] slots are free. */
    private fun reclaimChatSlots(session: MlsMessaging, needed: Int) {
        for (groupId in session.reclaimableChatIds()) {
            if (session.listGroups().size + needed <= SecureGroupStore.MAX_GROUPS) return
            runCatching { session.purgeConversation(groupId = groupId) }
            session.dropConversationKeys(groupId = groupId)
        }
    }

    /** Fails early, before using up anyone's key package, when no slot can be freed. */
    private fun checkChatSlotAvailable(session: MlsMessaging) {
        if (session.listGroups().size < SecureGroupStore.MAX_GROUPS) return
        if (session.reclaimableChatIds().isEmpty()) throw chatLimitReached()
    }

    /**
     * Makes room for one more chat. Only private chats that were replaced or that the
     * user deleted lose their keys. A chat in use is never dropped to make room: the
     * other person would keep sending messages that nobody could read.
     */
    private fun ensureChatSlot(session: MlsMessaging) {
        reclaimChatSlots(session, 1)
        if (session.listGroups().size >= SecureGroupStore.MAX_GROUPS) throw chatLimitReached()
    }

    private fun chatLimitReached() = IllegalStateException(
        "You already have ${SecureGroupStore.MAX_GROUPS} encrypted chats, which is the limit. " +
            "Delete a private conversation or leave a group, then try again."
    )

    private fun ensureGroup(
        session: MlsMessaging,
        handle: String,
        peerHandle: String,
        expectedFingerprint: String,
        startAgain: Boolean = false
    ): EnsuredGroup {
        val identity = session.identity()
        val expected = expectedFingerprint.trim().lowercase()
        val peerKey = peerHandle.lowercase()
        if (!startAgain && session.directGroupIdsFor(peerKey).isNotEmpty()) {
            val groupId = session.directGroupIdFor(peerKey, expected)
                ?: throw SecurityException("Security code mismatch. Verify this contact before sending.")
            val peer = session.snapshotGroup(groupId).members.first {
                it.handle.equals(peerKey, ignoreCase = true)
            }
            return EnsuredGroup(identity.fingerprint, peer.fingerprint, false, groupId)
        }
        checkChatSlotAvailable(session)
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
        if (expected.isNotBlank() && packageRow.fingerprint != expected) {
            throw SecurityException("Security code mismatch. Verify this contact before sending.")
        }
        val peerKeyPackage = Base64.decode(packageRow.keyPackageB64, Base64.NO_WRAP)
        ensureChatSlot(session)
        val groupStart = session.createGroup(
            peerKeyPackage,
            peerKey,
            packageRow.fingerprint
        )
        session.queueOutgoing(
            peerKey,
            MlsEnvelope.KIND_WELCOME,
            groupStart.welcome,
            identity.fingerprint,
            "INTERNET"
        )
        return EnsuredGroup(
            identity.fingerprint,
            packageRow.fingerprint,
            true,
            groupStart.groupId
        )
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

    /**
     * Build one bearer adapter for a single flush decision. The MLS message layer never
     * sees these adapters; they carry only opaque envelopes and update the local outbox
     * through the same paths the transport already used.
     */
    private fun transportFor(
        bearer: Bearer,
        env: EnvelopeContext,
        loraEligible: Boolean,
        torOnly: Boolean
    ): EnvelopeTransport? = when (bearer) {
        Bearer.P2P -> LambdaEnvelopeTransport(
            TransportCapabilities(
                bearer = Bearer.P2P,
                label = "Nearby phone carrying",
                maxCiphertextBytes = CarryParcel.MAX_CIPHERTEXT,
                supportsGroups = false,
                supportsControl = true,
                supportsStoreAndForward = true,
                usesInternet = false,
                available = !torOnly && carry(env.context)?.allowed() == true
            )
        ) { current ->
            if (offerToCarriers(current.context, current.session, current.envelope)) {
                TransportOutcome.HANDED_OFF
            } else {
                TransportOutcome.UNAVAILABLE
            }
        }
        Bearer.INTERNET -> LambdaEnvelopeTransport(
            TransportCapabilities(
                bearer = Bearer.INTERNET,
                label = if (torOnly) "Internet relay via Tor" else "Internet relay",
                maxCiphertextBytes = 12 * 1024,
                supportsGroups = true,
                supportsControl = true,
                supportsStoreAndForward = true,
                usesInternet = true,
                available = true
            )
        ) { current ->
            sendViaRelay(current.session, current.handle, current.envelope)
            TransportOutcome.ACCEPTED
        }
        Bearer.LORA -> LambdaEnvelopeTransport(
            TransportCapabilities(
                bearer = Bearer.LORA,
                label = "LoRa radio",
                maxCiphertextBytes = LoraProtocol.MAX_PAYLOAD,
                supportsGroups = false,
                supportsControl = false,
                supportsStoreAndForward = false,
                usesInternet = false,
                available = !torOnly && loraConnected() && loraEligible
            )
        ) { current ->
            if (!torOnly && sendViaLoRa(current.session, current.envelope, current.context)) {
                TransportOutcome.ACCEPTED
            } else {
                TransportOutcome.UNAVAILABLE
            }
        }
        Bearer.HF -> null
    }

    private fun flushOutbox(session: MlsMessaging, handle: String, context: Context): Int {
        var sent = 0
        var firstError: Exception? = null
        // Migrate older ledger rows that still carried outbound plaintext.
        runCatching { session.scrubOutboundPlaintext() }
        val torOnly = TopSecretBridge.isEnabled(context)
        for (envelope in session.outboxEnvelopes()) {
            try {
                // Re-read the preference for every envelope: a queued route is only a
                // hint and must not keep using the radio or nearby bag after a policy change.
                val policy = SecureRouteStore.get(context)
                val state = session.messageState(envelope.id)
                if (state == MlsDeliveryState.DELIVERED || state == MlsDeliveryState.READ) {
                    // A delivery receipt already confirmed this message; release the outbox entry.
                    session.discardOutbox(envelope.id)
                    p2pOfferedAt.remove(envelope.id)
                    continue
                }
                val isControlReceipt = state == null
                val loraEligible = !isControlReceipt &&
                    envelope.kind == MlsEnvelope.KIND_APPLICATION &&
                    session.canDeliverOverLoRa(envelope.id)
                val carryEligible = !torOnly && p2pEligible(session, envelope)
                val nearbyAvailable = carryEligible && carry(context)?.allowed() == true
                val dispatch = BearerRouter.outboxDispatch(
                    policy = policy,
                    loraConnected = loraConnected(),
                    loraEligible = loraEligible,
                    isControlReceipt = isControlReceipt,
                    queuedOnLoRa = envelope.route == MlsEnvelope.ROUTE_LORA,
                    p2pAvailable = nearbyAvailable,
                    p2pEligible = carryEligible,
                    torOnly = torOnly
                )
                val envContext = EnvelopeContext(
                    context = context,
                    session = session,
                    handle = handle,
                    envelope = envelope,
                    isControlReceipt = isControlReceipt,
                    policy = policy,
                    nowMs = clock()
                )
                val relayTransport = transportFor(Bearer.INTERNET, envContext, loraEligible, torOnly)!!
                val loraTransport = transportFor(Bearer.LORA, envContext, loraEligible, torOnly)
                when (dispatch) {
                    OutboxDispatch.P2P_THEN_RELAY -> {
                        val offered = transportFor(Bearer.P2P, envContext, loraEligible, torOnly)
                            ?.send(envContext) == TransportOutcome.HANDED_OFF
                        if (offered) {
                            val offeredAt = p2pOfferedAt.getOrPut(envelope.id) { clock() }
                            val elapsed = (clock() - offeredAt).coerceAtLeast(0L)
                            if (elapsed < p2pGraceMs) {
                                SecureSyncScheduler.scheduleNearbyFallback(
                                    context, p2pGraceMs - elapsed + 500L
                                )
                                continue
                            }
                        }
                        // Nearby grace ended (or the parcel did not fit): relay is the failsafe,
                        // then LoRa if the relay cannot be reached.
                        try {
                            relayTransport.send(envContext)
                            sent++
                            p2pOfferedAt.remove(envelope.id)
                        } catch (error: Exception) {
                            if (!torOnly && loraConnected() && loraEligible &&
                                !loraBackoffActive(session, envelope) &&
                                loraTransport?.send(envContext) == TransportOutcome.ACCEPTED
                            ) {
                                sent++
                                p2pOfferedAt.remove(envelope.id)
                            } else {
                                throw error
                            }
                        }
                    }
                    OutboxDispatch.LORA_THEN_RELAY -> {
                        // Back off retransmission of an application text already handed to the
                        // radio; a control receipt has no ledger state and is not retried here.
                        if (state == MlsDeliveryState.LORA_SENT && loraBackoffActive(session, envelope)) {
                            continue
                        }
                        if (loraTransport?.send(envContext) == TransportOutcome.ACCEPTED) {
                            sent++
                            p2pOfferedAt.remove(envelope.id)
                            continue
                        }
                        relayTransport.send(envContext)
                        sent++
                        p2pOfferedAt.remove(envelope.id)
                    }
                    OutboxDispatch.RELAY_THEN_LORA -> {
                        try {
                            relayTransport.send(envContext)
                            sent++
                            p2pOfferedAt.remove(envelope.id)
                        } catch (error: Exception) {
                            if (policy == SecureRoutePolicy.AUTO && !torOnly &&
                                loraConnected() &&
                                !loraBackoffActive(session, envelope) &&
                                loraTransport?.send(envContext) == TransportOutcome.ACCEPTED
                            ) {
                                sent++
                                p2pOfferedAt.remove(envelope.id)
                            } else {
                                throw error
                            }
                        }
                    }
                    OutboxDispatch.RELAY_ONLY -> {
                        relayTransport.send(envContext)
                        sent++
                        p2pOfferedAt.remove(envelope.id)
                    }
                }
            } catch (error: Exception) {
                // One stuck envelope must not block every message queued behind it.
                runCatching { offerToCarriers(context, session, envelope) }
                if (firstError == null) firstError = error
            }
        }
        if (p2pOfferedAt.size > 64) {
            val live = session.outboxEnvelopes().map { it.id }.toSet()
            p2pOfferedAt.keys.retainAll(live)
        }
        if (firstError != null) throw firstError
        return sent
    }

    private fun loraBackoffActive(session: MlsMessaging, envelope: MlsEnvelope): Boolean {
        val lastAttempt = session.messageAttemptMs(envelope.id)
        return lastAttempt > 0L &&
            System.currentTimeMillis() - lastAttempt < LORA_RETRY_MS
    }

    /** Current-window outbound queue for a direct-chat application envelope. */
    private fun outboundQueueId(session: MlsMessaging, envelope: MlsEnvelope): String? {
        if (envelope.kind != MlsEnvelope.KIND_APPLICATION || envelope.immediate) return null
        val groupId = session.directGroupIdFor(envelope.to) ?: return null
        if (session.isGroupChatGroup(groupId)) return null
        val peer = session.snapshotGroup(groupId).members
            .firstOrNull { it.handle.equals(envelope.to, ignoreCase = true) } ?: return null
        if (!FINGERPRINT.matches(peer.fingerprint.lowercase())) return null
        val epochKey = runCatching { session.queueKey(groupId) }.getOrNull() ?: return null
        val dir = RelayQueueKeys.directionSecret(
            epochKey, session.identity().fingerprint, peer.fingerprint, groupId
        )
        return RelayQueueKeys.queueId(dir, RelayQueueKeys.windowOf(clock()))
    }

    private fun sendViaRelay(session: MlsMessaging, handle: String, envelope: MlsEnvelope) {
        val ciphertextB64 = Base64.encodeToString(envelope.ciphertext, Base64.NO_WRAP)
        if (!envelope.immediate && clock() >= queueUnsupportedUntil) {
            val queueId = outboundQueueId(session, envelope)
            if (queueId != null) {
                try {
                    val queuedId = relay.queueSend(queueId, envelope.kind, ciphertextB64)
                    if (queuedId != null) {
                        check(session.ackOutbox(envelope.id, queuedId)) {
                            "Could not confirm queued envelope locally"
                        }
                        return
                    }
                } catch (error: RelayHttpException) {
                    if (error.error == "not_found") {
                        queueUnsupportedUntil = clock() + 60 * 60_000L
                    } else if (error.status !in setOf(400, 404, 405, 409, 501)) {
                        throw error
                    }
                }
            }
        }
        val relayId = relay.send(handle, envelope.to, envelope.kind, ciphertextB64)
        check(session.ackOutbox(envelope.id, relayId)) {
            "Could not confirm queued envelope locally"
        }
    }

    private fun sendViaLoRa(
        session: MlsMessaging,
        envelope: MlsEnvelope,
        context: Context
    ): Boolean {
        // Defence in depth: never touch the radio under the current Internet-only
        // preference even if the caller decided on an earlier policy read.
        if (SecureRouteStore.get(context) == SecureRoutePolicy.INTERNET_ONLY) return false
        if (!loraConnected()) return false
        if (envelope.kind != MlsEnvelope.KIND_APPLICATION) return false
        val wire = try {
            envelope.copy(route = MlsEnvelope.ROUTE_LORA)
                .toJson()
                .toString()
                .toByteArray(Charsets.UTF_8)
        } catch (_: Exception) {
            return false
        }
        if (wire.size > LoraProtocol.MAX_PAYLOAD) return false
        if (!loraSend(wire)) return false
        // Hand-off to the local radio is not relay acceptance or delivery. Application
        // texts stay in the outbox as LORA_SENT until a delivery receipt arrives (or the
        // policy falls back to the relay); receipts have no ledger row and are removed here.
        if (session.messageState(envelope.id) == null) {
            return session.discardOutbox(envelope.id)
        }
        return session.markLoRaSent(envelope.id)
    }

    private fun stateName(state: MlsDeliveryState): String = when (state) {
        MlsDeliveryState.QUEUED -> "queued"
        MlsDeliveryState.LORA_SENT -> "lora_sent"
        MlsDeliveryState.RELAY_ACCEPTED -> "relay_accepted"
        MlsDeliveryState.DELIVERED -> "delivered"
        MlsDeliveryState.READ -> "read"
    }
}
