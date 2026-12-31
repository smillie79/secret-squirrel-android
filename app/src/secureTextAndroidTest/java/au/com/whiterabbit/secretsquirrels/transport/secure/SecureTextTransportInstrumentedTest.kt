package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy
import au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore
import au.com.whiterabbit.secretsquirrels.messaging.SecureBackgroundSync
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncConfig
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncConfigStore
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncWake
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import org.junit.Test
import org.junit.Assert.assertNotEquals
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.SealedBagStore
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryBridge
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarrySession
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryParcel
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.Mailbag
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

private class TestDirContext(base: Context, private val dir: File) : ContextWrapper(base) {
    override fun getFilesDir(): File {
        dir.mkdirs()
        return dir
    }

    override fun getApplicationContext(): Context = this

    override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
}

private class FakeRelay : RelayApi {
    private val identities = HashMap<String, String>()
    private val keyPackages = HashMap<String, ArrayDeque<RelayKeyPackage>>()
    private val queues = HashMap<String, MutableList<Pair<String, RelayEnvelopeRow>>>()
    private var sequence = 0
    val offline = HashSet<String>()
    var published = 0

    /** How many times each phone has gone to the relay. */
    val visits = HashMap<String, Int>()

    private fun needSignal(handle: String) {
        visits.merge(handle.lowercase(), 1, Int::plus)
        if (handle.lowercase() in offline) throw java.io.IOException("no signal")
    }

    override fun health(handle: String) = Unit

    override fun publish(handle: String, fingerprint: String, keyPackageB64: String) {
        needSignal(handle)
        published++
        val normalized = handle.lowercase()
        identities[normalized] = fingerprint
        keyPackages.getOrPut(normalized) { ArrayDeque() }
            .addLast(RelayKeyPackage(normalized, fingerprint, keyPackageB64))
    }

    override fun take(handle: String, peerHandle: String): RelayKeyPackage {
        needSignal(handle)
        val queue = keyPackages[peerHandle.lowercase()]
            ?: throw RelayHttpException(404, "key_package_unavailable")
        return queue.removeFirstOrNull()
            ?: throw RelayHttpException(404, "key_package_unavailable")
    }

    override fun send(
        handle: String,
        toHandle: String,
        kind: String,
        ciphertextB64: String
    ): String {
        needSignal(handle)
        val sender = handle.lowercase()
        val fingerprint = identities[sender] ?: throw java.io.IOException("unregistered sender")
        sequence++
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$sequence:$sender:$toHandle:$kind:$ciphertextB64".toByteArray())
        val id = digest.joinToString("") { "%02x".format(it) }.take(32)
        val row = RelayEnvelopeRow(id, sender, kind, ciphertextB64, fingerprint)
        queues.getOrPut(toHandle.lowercase()) { ArrayList() }.add(id to row)
        return id
    }

    override fun inbox(handle: String): List<RelayEnvelopeRow> {
        needSignal(handle)
        return queues[handle.lowercase()]?.map { it.second } ?: emptyList()
    }

    override fun keysWaiting(): Int? = keysLeft

    /** Set to what the real relay would report for the phone about to sync. */
    var keysLeft: Int? = null

    fun waitingFor(handle: String): Int = queues[handle.lowercase()]?.size ?: 0

    fun emptyShelf(handle: String) {
        keyPackages[handle.lowercase()]?.clear()
    }

    override fun ack(handle: String, id: String) {
        queues[handle.lowercase()]?.removeAll { it.first == id }
    }

    fun clearInbox(handle: String) {
        queues[handle.lowercase()]?.clear()
    }

    override fun registerPush(handle: String, pushToken: String) = Unit

    override fun syncBlocks(handle: String, blockedHandles: List<String>) = Unit

    /** The carried door. Null behaves like a relay from before it existed. */
    var door: LinkedHashMap<String, CarryParcel>? = LinkedHashMap()
    val doorDelivered = HashSet<String>()
    var doorVisits = 0
    var doorFull = false

    private fun openDoor(handle: String): LinkedHashMap<String, CarryParcel> {
        needSignal(handle)
        doorVisits++
        return door ?: throw RelayHttpException(404, "not_found")
    }

    override fun handIn(handle: String, parcels: List<ByteArray>): List<HandIn> {
        val held = openDoor(handle)
        return parcels.map { raw ->
            val parcel = CarryParcel.parse(raw) ?: return@map HandIn.DONE
            if (doorFull) return@map HandIn.LATER
            if (parcel.id !in doorDelivered) held[parcel.id] = parcel
            HandIn.DONE
        }
    }

    override fun collect(handle: String, fromFingerprints: List<String>): List<ByteArray> {
        val own = identities[handle.lowercase()] ?: return emptyList()
        return openDoor(handle).values
            .filter { parcel -> fromFingerprints.any { parcel.isFor(it, own) } }.map { it.bytes }
    }

    override fun collected(handle: String, fromFingerprints: List<String>, parcelIds: List<String>) {
        parcelIds.forEach { openDoor(handle).remove(it); doorDelivered += it }
    }

    var queueApi = false
    val queueCredentials = HashMap<String, String>()
    val queueRows = HashMap<String, MutableList<RelayQueueInboxRow>>()
    var queueSends = 0

    override fun queueRegister(queues: List<RelayQueueCredential>, pushToken: String?): Boolean {
        if (!queueApi) return false
        for (q in queues) queueCredentials[q.id] = q.readToken
        return true
    }

    override fun queueSend(queue: String, kind: String, ciphertextB64: String): String? {
        if (!queueApi) return null
        needSignal("queue-sender")
        if (queue !in queueCredentials) throw RelayHttpException(404, "queue_unavailable")
        sequence++
        val id = MessageDigest.getInstance("SHA-256")
            .digest("queue:$sequence:$queue:$kind:$ciphertextB64".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
        queueRows.getOrPut(queue) { ArrayList() }.add(RelayQueueInboxRow(id, queue, kind, ciphertextB64))
        queueSends++
        return id
    }

    override fun queueInbox(queues: List<Pair<String, String>>): List<RelayQueueInboxRow> {
        if (!queueApi) return emptyList()
        val out = ArrayList<RelayQueueInboxRow>()
        for ((id, token) in queues) {
            if (queueCredentials[id] != token) continue
            queueRows[id]?.let { out.addAll(it) }
        }
        return out
    }

    override fun queueAck(queue: String, readToken: String, id: String): Boolean {
        if (!queueApi) return false
        if (queueCredentials[queue] != readToken) throw RelayHttpException(404, "queue_unavailable")
        return queueRows[queue]?.removeAll { it.id == id } == true
    }

    override fun queueDelete(queue: String, readToken: String): Boolean {
        if (!queueApi) return false
        if (queueCredentials[queue] != readToken) return false
        queueCredentials.remove(queue)
        queueRows.remove(queue)
        return true
    }

    override fun cancel() = Unit
}

@RunWith(AndroidJUnit4::class)
class SecureTextTransportInstrumentedTest {
    private val baseContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val suffix = System.nanoTime().toString()
    private val rootDir = File(baseContext.filesDir, "securetest_e2e_$suffix")
    private val dirA = File(rootDir, "a")
    private val dirB = File(rootDir, "b")
    private val dirC = File(rootDir, "c")
    private val contextA = TestDirContext(baseContext, dirA)
    private val contextB = TestDirContext(baseContext, dirB)
    private val contextC = TestDirContext(baseContext, dirC)
    private val relay = FakeRelay()
    private val keyAliasA = "ss_secure_text_test_key_a_$suffix"
    private val keyAliasB = "ss_secure_text_test_key_b_$suffix"
    private val keyAliasC = "ss_secure_text_test_key_c_$suffix"
    private var loraConnected = false
    private var loraSends = 0
    private val transportA = SecureTextTransportImpl(
        relay,
        keyAliasA,
        loraConnected = { loraConnected },
        loraSend = {
            loraSends++
            true
        }
    )
    private val transportB = SecureTextTransportImpl(relay, keyAliasB)
    private val transportC = SecureTextTransportImpl(relay, keyAliasC)
    private val handleA = "#testalpha"
    private val handleB = "#testbeta"
    private val handleC = "#testgamma"

    @Before
    fun setUp() {
        rootDir.deleteRecursively()
        dirA.mkdirs()
        dirB.mkdirs()
        dirC.mkdirs()
        contextA.getSharedPreferences(SecureRouteStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        // The tests inject a CarryBridge directly, so exercise the nearby-first policy even in
        // the Play/CI production profile where the carry service is not compiled in.
        SecureRouteStore.set(contextA, SecureRoutePolicy.P2P_FIRST)
        loraConnected = false
        loraSends = 0
    }

    @After
    fun tearDown() {
        runCatching { transportA.wipeAll(contextA) }
        runCatching { transportB.wipeAll(contextB) }
        runCatching { transportC.wipeAll(contextC) }
        runCatching { MlsKeystore(keyAliasA).deleteKey() }
        runCatching { MlsKeystore(keyAliasB).deleteKey() }
        runCatching { MlsKeystore(keyAliasC).deleteKey() }
        contextA.getSharedPreferences(SecureRouteStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        rootDir.deleteRecursively()
    }

    @Test
    fun queuedPreferLoRaMessageUsesRelayAfterSwitchingToInternetOnly() {
        SecureRouteStore.set(contextA, SecureRoutePolicy.PREFER_LORA)
        loraConnected = true
        loraSends = 0
        try {
            assertTrue(transportB.publishPairing(contextB, handleB).ok)
            val queued = transportA.queueText(
                contextA, handleA, handleB, "", "route policy regression"
            )
            assertTrue(queued.message, queued.ok)

            // Precondition: with Prefer LoRa and a connected radio the queued text stored route LORA.
            val session = MlsMessaging(
                contextA,
                handleA,
                SecureTextTransportImpl.IDENTITY_EPOCH,
                keyAliasA
            )
            val storedRoute = try {
                session.outboxEnvelopes().single { it.id == queued.envelopeId }.route
            } finally {
                session.close()
            }
            assertEquals(MlsEnvelope.ROUTE_LORA, storedRoute)

            // Policy changes before delivery: Internet only must keep the radio unused.
            SecureRouteStore.set(contextA, SecureRoutePolicy.INTERNET_ONLY)
            val resumed = transportA.sync(
                contextA,
                handleA,
                readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, queued.peerFingerprint))
            )
            assertTrue(resumed.message, resumed.ok)
            assertEquals(0, loraSends)
            assertEquals(
                "relay_accepted",
                resumed.statuses.single { it.envelopeId == queued.envelopeId }.state
            )
            assertTrue(
                relay.inbox(handleB).any {
                    it.kind == MlsEnvelope.KIND_APPLICATION
                }
            )
        } finally {
            SecureRouteStore.set(contextA, SecureRoutePolicy.P2P_FIRST)
            loraConnected = false
            loraSends = 0
        }
    }

    @Test
    fun automaticPairingSendReceiveReceiptsReadStateBackgroundImportRestartAndWipe() {
        val fingerprintA = transportA.localFingerprint(contextA, handleA)
        val fingerprintB = transportB.localFingerprint(contextB, handleB)
        assertNotNull(fingerprintA)
        assertNotNull(fingerprintB)
        assertTrue(Regex("[0-9a-f]{64}").matches(fingerprintA!!))
        assertTrue(Regex("[0-9a-f]{64}").matches(fingerprintB!!))

        // No manual token or fingerprint: B opens the app, A sends a first message.
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val canary = "SS-E2E-CANARY-4f9a"
        val queued = transportA.queueText(
            contextA, handleA, handleB, "", "hello $canary"
        )
        assertTrue(queued.message, queued.ok)
        assertEquals("queued", queued.state)
        assertTrue(queued.paired)
        assertEquals(fingerprintB, queued.peerFingerprint)
        assertTrue(Regex("[0-9a-f]{64}").matches(queued.envelopeId))

        val sent = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, queued.peerFingerprint))
        )
        assertTrue(sent.message, sent.ok)
        // Welcome + first application envelope are flushed automatically.
        assertEquals(2, sent.outboundSent)
        assertEquals("relay_accepted", sent.statuses.single { it.envelopeId == queued.envelopeId }.state)

        // B has no stored fingerprint yet; welcome binding comes from the authenticated relay row.
        val received = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, ""))
        )
        assertTrue(received.message, received.ok)
        assertEquals(1, received.pairedPeers.size)
        assertEquals(handleA, received.pairedPeers.single().handle)
        assertEquals(fingerprintA, received.pairedPeers.single().fingerprint)
        assertEquals(1, received.inbound.size)
        assertEquals(handleA, received.inbound.single().fromHandle)
        assertEquals("hello $canary", received.inbound.single().text)
        assertEquals("delivered", received.statuses.single { it.envelopeId == received.inbound.single().envelopeId }.state)

        // A subsequent sync still returns the durably drained message so a background
        // sync can be imported by the UI without loss (UI deduplicates by secureRef).
        val replayedPending = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fingerprintA))
        )
        assertTrue(replayedPending.ok)
        assertTrue(replayedPending.inbound.any { it.envelopeId == received.inbound.single().envelopeId })

        val delivered = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fingerprintB))
        )
        assertTrue(delivered.message, delivered.ok)
        assertEquals("delivered", delivered.statuses.single { it.envelopeId == queued.envelopeId }.state)

        // Read receipts are off by default: reading locally must not advance sender to READ.
        val readOff = transportB.markRead(
            contextB, handleB, listOf(received.inbound.single().envelopeId), readReceiptsEnabled = false
        )
        assertTrue(readOff.message, readOff.ok)
        assertEquals("read", readOff.statuses.single { it.envelopeId == received.inbound.single().envelopeId }.state)
        val stillDelivered = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fingerprintB))
        )
        assertTrue(stillDelivered.message, stillDelivered.ok)
        assertEquals("delivered", stillDelivered.statuses.single { it.envelopeId == queued.envelopeId }.state)

        // With read receipts explicitly enabled, reading sends an authenticated receipt.
        val second = transportA.queueText(
            contextA, handleA, handleB, fingerprintB, "second $canary"
        )
        assertTrue(second.message, second.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, false, listOf(SecureTextPeer(handleB, fingerprintB))
            ).ok
        )
        val secondReceived = transportB.sync(
            contextB, handleB, readReceiptsEnabled = true,
            peers = listOf(SecureTextPeer(handleA, fingerprintA))
        )
        assertTrue(secondReceived.ok)
        assertEquals(1, secondReceived.inbound.size)
        val secondInboundId = secondReceived.inbound.single().envelopeId
        val readOn = transportB.markRead(
            contextB, handleB, listOf(secondInboundId), readReceiptsEnabled = true
        )
        assertTrue(readOn.message, readOn.ok)
        assertEquals("read", readOn.statuses.single { it.envelopeId == secondInboundId }.state)
        val advanced = transportA.sync(
            contextA, handleA, readReceiptsEnabled = true,
            peers = listOf(SecureTextPeer(handleB, fingerprintB))
        )
        assertTrue(advanced.ok)
        assertEquals("read", advanced.statuses.single { it.envelopeId == second.envelopeId }.state)

        // Encrypted at rest: no candidate file contains the canary or handles.
        listOf(dirA, dirB).forEach { dir ->
            dir.walkTopDown().filter { it.isFile }.forEach { file ->
                val raw = String(file.readBytes(), Charsets.ISO_8859_1)
                assertFalse("${file.name} leaked plaintext", raw.contains(canary))
                assertFalse("${file.name} leaked handle", raw.contains(handleA) || raw.contains(handleB))
            }
        }

        // Cold restart: a fresh transport instance reads the encrypted DB state and history.
        val restarted = SecureTextTransportImpl(relay, keyAliasA)
        assertEquals(fingerprintA, restarted.localFingerprint(contextA, handleA))
        val statusesAfterRestart = restarted.statuses(contextA, handleA)
        assertTrue(statusesAfterRestart.any { it.envelopeId == queued.envelopeId && it.state == "delivered" })
        assertTrue(statusesAfterRestart.any { it.envelopeId == second.envelopeId && it.state == "read" })

        // Wipe removes every candidate file and Keystore alias.
        val wiped = restarted.wipeAll(contextA)
        assertTrue("wipe failed", wiped)
        assertTrue(dirA.walkTopDown().none { it.isFile && it.name.startsWith("ss_secure_text_") })
        assertFalse(MlsKeystore(keyAliasA).hasKey())
    }

    private data class GroupFixture(
        val gid: String,
        val fpA: String,
        val fpB: String,
        val fpC: String
    )

    private fun createThreePersonGroup(): GroupFixture {
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        assertTrue(transportC.publishPairing(contextC, handleC).ok)
        val created = transportA.createGroup(
            contextA,
            handleA,
            "Test group",
            listOf(SecureTextPeer(handleB), SecureTextPeer(handleC))
        )
        assertTrue(created.message, created.ok)
        val gid = created.groupId
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        val fpC = transportC.localFingerprint(contextC, handleC)!!
        val sent = transportA.sync(
            contextA,
            handleA,
            readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fpB), SecureTextPeer(handleC, fpC))
        )
        assertTrue(sent.message, sent.ok)
        val bJoin = transportB.sync(
            contextB,
            handleB,
            readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fpA))
        )
        assertTrue(bJoin.message, bJoin.ok)
        assertTrue(bJoin.groupEvents.any { it.groupId == gid && it.kind == "welcome" })
        val cJoin = transportC.sync(
            contextC,
            handleC,
            readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fpA))
        )
        assertTrue(cJoin.message, cJoin.ok)
        assertTrue(cJoin.groupEvents.any { it.groupId == gid && it.kind == "welcome" })
        return GroupFixture(gid, fpA, fpB, fpC)
    }

    @Test
    fun multiplePrivateChatsWorkAndIncomingDirectMessagesStayPrivateAndTimed() {
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        assertTrue(transportC.publishPairing(contextC, handleC).ok)
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val qB = transportA.queueText(contextA, handleA, handleB, "", "hello beta")
        assertTrue(qB.message, qB.ok)
        val qC = transportA.queueText(contextA, handleA, handleC, "", "hello gamma")
        assertTrue(qC.message, qC.ok)
        val sent = transportA.sync(
            contextA,
            handleA,
            readReceiptsEnabled = false,
            peers = listOf(
                SecureTextPeer(handleB, qB.peerFingerprint),
                SecureTextPeer(handleC, qC.peerFingerprint)
            )
        )
        assertTrue(sent.message, sent.ok)

        val recB = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, ""))
        )
        assertTrue(recB.message, recB.ok)
        assertEquals(1, recB.inbound.size)
        assertEquals("hello beta", recB.inbound.single().text)
        assertEquals(handleA, recB.inbound.single().fromHandle)
        assertEquals(
            "a direct message must not be routed into a group chat",
            "",
            recB.inbound.single().groupId
        )
        assertTrue(recB.groupEvents.isEmpty())
        assertTrue(transportB.scrubInbound(contextB, handleB, recB.inbound.map { it.envelopeId }))

        val recC = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, ""))
        )
        assertTrue(recC.message, recC.ok)
        assertEquals(1, recC.inbound.size)
        assertEquals("hello gamma", recC.inbound.single().text)
        assertEquals("", recC.inbound.single().groupId)
        assertTrue(transportA.groups(contextA, handleA).isEmpty())

        // A second private message to the first contact must also succeed.
        val again = transportA.queueText(
            contextA, handleA, handleB, qB.peerFingerprint, "beta again"
        )
        assertTrue(again.message, again.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(
                    SecureTextPeer(handleB, qB.peerFingerprint),
                    SecureTextPeer(handleC, qC.peerFingerprint)
                )
            ).ok
        )
        val recB2 = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fpA))
        )
        assertTrue(recB2.message, recB2.ok)
        assertEquals(1, recB2.inbound.size)
        assertEquals("beta again", recB2.inbound.single().text)
        assertEquals("", recB2.inbound.single().groupId)
    }

    @Test
    fun groupRemovalDeliversCommitRotatesEpochAndPurgesRemovedMemberCopies() {
        val fx = createThreePersonGroup()
        val toSend = transportA.queueGroupText(contextA, handleA, fx.gid, "before removal")
        assertTrue(toSend.message, toSend.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(
                    SecureTextPeer(handleB, fx.fpB),
                    SecureTextPeer(handleC, fx.fpC)
                )
            ).ok
        )
        val bBefore = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fx.fpA))
        )
        assertTrue(bBefore.message, bBefore.ok)
        assertTrue(bBefore.inbound.any { it.groupId == fx.gid && it.text == "before removal" })
        val cBefore = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(
                SecureTextPeer(handleA, fx.fpA),
                SecureTextPeer(handleB, fx.fpB)
            )
        )
        assertTrue(cBefore.message, cBefore.ok)
        val cGroupEnvId = cBefore.inbound.single { it.groupId == fx.gid }.envelopeId

        val removed = transportA.removeGroupMember(contextA, handleA, fx.gid, handleC)
        assertTrue(removed.message, removed.ok)

        // Remaining member receives the Commit and updates the group membership.
        val bCommit = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(
                SecureTextPeer(handleA, fx.fpA),
                SecureTextPeer(handleC, fx.fpC)
            )
        )
        assertTrue(bCommit.message, bCommit.ok)
        assertTrue(bCommit.groupEvents.any { it.groupId == fx.gid && it.kind == "commit" })
        assertTrue(bCommit.groupEvents.none { it.groupId == fx.gid && it.kind == "removed" })

        // Removed member receives the Commit, is told it was removed, and loses access.
        val cCommit = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(
                SecureTextPeer(handleA, fx.fpA),
                SecureTextPeer(handleB, fx.fpB)
            )
        )
        assertTrue(cCommit.message, cCommit.ok)
        assertTrue(cCommit.groupEvents.any { it.groupId == fx.gid && it.kind == "removed" })
        assertTrue("Commit should be acked by the removed member", relay.inbox(handleC).isEmpty())
        assertTrue("Commit should be acked by remaining members", relay.inbox(handleB).isEmpty())

        val groupsB = transportB.groups(contextB, handleB)
        assertEquals(1, groupsB.size)
        assertEquals(fx.gid, groupsB.single().groupId)
        assertEquals(2, groupsB.single().members.size)
        assertTrue(transportC.groups(contextC, handleC).none { it.groupId == fx.gid })

        val sessionC = MlsMessaging(
            contextC, handleC, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasC
        )
        try {
            assertTrue(sessionC.pendingInbound().none { it.groupId == fx.gid })
            assertTrue(sessionC.messageStatuses().none { it.envelopeId == cGroupEnvId })
        } finally {
            sessionC.close()
        }

        // A later group message is decryptable by remaining members, not the removed one.
        val after = transportB.queueGroupText(contextB, handleB, fx.gid, "after removal")
        assertTrue(after.message, after.ok)
        assertTrue(
            transportB.sync(
                contextB, handleB, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleA, fx.fpA))
            ).ok
        )
        val aAfter = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fx.fpB))
        )
        assertTrue(aAfter.message, aAfter.ok)
        assertTrue(aAfter.inbound.any { it.groupId == fx.gid && it.text == "after removal" })
        val cAfter = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(
                SecureTextPeer(handleA, fx.fpA),
                SecureTextPeer(handleB, fx.fpB)
            )
        )
        assertTrue(cAfter.message, cAfter.ok)
        assertFalse(cAfter.inbound.any { it.text == "after removal" })
    }

    @Test
    fun loRaEnvelopeClaimingAnotherGroupMemberIsRejected() {
        val fx = createThreePersonGroup()
        val queued = transportC.queueGroupText(contextC, handleC, fx.gid, "spoofed text")
        assertTrue(queued.message, queued.ok)
        val rowToA = relay.inbox(handleA)
            .lastOrNull { it.sender == handleC && it.kind == MlsEnvelope.KIND_APPLICATION }
            ?: error("missing group envelope from C")
        val ciphertext = android.util.Base64.decode(rowToA.ciphertextB64, android.util.Base64.NO_WRAP)
        relay.clearInbox(handleA)
        val spoof = MlsEnvelope.create(
            from = handleB,
            to = handleA,
            kind = MlsEnvelope.KIND_APPLICATION,
            ciphertext = ciphertext,
            identityEpoch = SecureTextTransportImpl.IDENTITY_EPOCH,
            senderFingerprint = fx.fpB
        )
        SecureTextLoRaBridge.clear()
        assertTrue(
            SecureTextLoRaBridge.accept(spoof.toJson().toString().toByteArray(Charsets.UTF_8))
        )
        val synced = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(
                SecureTextPeer(handleB, fx.fpB),
                SecureTextPeer(handleC, fx.fpC)
            )
        )
        assertTrue(synced.message, synced.ok)
        assertFalse(
            "a forged sender header must not be attributed to another member",
            synced.inbound.any { it.fromHandle == handleB || it.text == "spoofed text" }
        )
        assertTrue("spoofed MLS sender header must be rejected", synced.rejectedCount > 0)
    }

    @Test
    fun scrubAndPurgeRemoveLedgerCopiesForImportedDeletedAndLeftMessages() {
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val q = transportA.queueText(contextA, handleA, handleB, "", "delete before send")
        assertTrue(q.message, q.ok)
        assertTrue(transportA.purgeMessages(contextA, handleA, listOf(q.envelopeId)))
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, q.peerFingerprint))
            ).ok
        )
        assertFalse(
            "purged queued message must not be sent",
            relay.inbox(handleB).any { it.kind == MlsEnvelope.KIND_APPLICATION }
        )

        val q2 = transportA.queueText(contextA, handleA, handleB, q.peerFingerprint, "delete after import")
        assertTrue(q2.message, q2.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, q.peerFingerprint))
            ).ok
        )
        val rec = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fpA))
        )
        assertTrue(rec.message, rec.ok)
        val inboundId = rec.inbound.single { it.text == "delete after import" }.envelopeId

        val before = MlsMessaging(
            contextB, handleB, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasB
        )
        try {
            assertTrue(before.pendingInbound().any { it.envelopeId == inboundId })
        } finally {
            before.close()
        }
        assertTrue(transportB.scrubInbound(contextB, handleB, listOf(inboundId)))
        val scrubbed = MlsMessaging(
            contextB, handleB, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasB
        )
        try {
            assertTrue(scrubbed.pendingInbound().none { it.envelopeId == inboundId })
            // Delivery status metadata remains; only the redundant plaintext is gone.
            assertTrue(scrubbed.messageState(inboundId) != null)
        } finally {
            scrubbed.close()
        }
        assertTrue(transportB.purgeMessages(contextB, handleB, listOf(inboundId)))
        val purged = MlsMessaging(
            contextB, handleB, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasB
        )
        try {
            assertTrue(purged.messageStatuses().none { it.envelopeId == inboundId })
        } finally {
            purged.close()
        }
        assertTrue(transportA.purgeConversation(contextA, handleA, handleB, ""))
        val senderLedger = MlsMessaging(
            contextA, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasA
        )
        try {
            assertTrue(senderLedger.messageStatuses().none { it.envelopeId == q2.envelopeId })
        } finally {
            senderLedger.close()
        }

        // Leaving a group purges its stored group messages on the leaver's phone.
        val fx = createThreePersonGroup()
        val gm = transportA.queueGroupText(contextA, handleA, fx.gid, "group secret")
        assertTrue(gm.message, gm.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(
                    SecureTextPeer(handleB, fx.fpB),
                    SecureTextPeer(handleC, fx.fpC)
                )
            ).ok
        )
        val bGroup = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fx.fpA))
        )
        assertTrue(bGroup.message, bGroup.ok)
        val groupEnvId = bGroup.inbound.single { it.text == "group secret" }.envelopeId
        val left = transportB.leaveGroup(contextB, handleB, fx.gid)
        assertTrue(left.message, left.ok)
        assertTrue(transportB.groups(contextB, handleB).none { it.groupId == fx.gid })
        val afterLeave = MlsMessaging(
            contextB, handleB, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasB
        )
        try {
            assertTrue(afterLeave.pendingInbound().none { it.groupId == fx.gid })
            assertTrue(afterLeave.messageStatuses().none { it.envelopeId == groupEnvId })
        } finally {
            afterLeave.close()
        }
    }

    @Test
    fun ownerCommitsPendingDepartureOnEverySyncEvenAfterBackgroundEventLoss() {
        val fx = createThreePersonGroup()
        val epochBefore = transportA.groups(contextA, handleA).single { it.groupId == fx.gid }.epoch
        val left = transportB.leaveGroup(contextB, handleB, fx.gid)
        assertTrue(left.message, left.ok)

        // Simulate a 0.4.5 background wake that drained the leave Proposal but threw
        // away the resulting group event, leaving the departure unconfirmed.
        val eventDroppingOwner = SecureTextTransportImpl(
            relay, keyAliasA, autoCommitProposals = false
        )
        val stale = eventDroppingOwner.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fx.fpB), SecureTextPeer(handleC, fx.fpC))
        )
        assertTrue(stale.message, stale.ok)
        assertTrue(
            transportA.groups(contextA, handleA).single { it.groupId == fx.gid }
                .members.any { it.handle == handleB }
        )

        assertTrue(
            SecureSyncConfigStore.save(
                contextA,
                SecureSyncConfig(handleA, false, listOf(handleB to fx.fpB, handleC to fx.fpC))
            )
        )
        // Normal background sync has no new inbox rows, but still checks every owned
        // group for unconfirmed proposals, commits the departure and sends the Commit.
        SecureBackgroundSync.runSync(
            contextA,
            sync = { _, _, readReceipts, peers ->
                transportA.sync(contextA, handleA, readReceipts, peers)
            },
            syncBlocks = { _, _, _ -> true }
        )
        val after = transportA.groups(contextA, handleA).single { it.groupId == fx.gid }
        assertFalse(after.members.any { it.handle == handleB })
        assertEquals(2, after.members.size)
        assertTrue(after.epoch > epochBefore)

        val cSync = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fx.fpA))
        )
        assertTrue(cSync.message, cSync.ok)
        assertTrue(cSync.groupEvents.any { it.groupId == fx.gid && it.kind == "commit" })

        val queued = transportA.queueGroupText(contextA, handleA, fx.gid, "after departure")
        assertTrue(queued.message, queued.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, fx.fpB), SecureTextPeer(handleC, fx.fpC))
            ).ok
        )
        val cMessage = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fx.fpA))
        )
        assertTrue(cMessage.message, cMessage.ok)
        assertTrue(cMessage.inbound.any { it.text == "after departure" })
    }

    @Test
    fun backgroundSyncPreservesNewContactKeyWithoutReply() {
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        assertTrue(transportA.publishPairing(contextA, handleA).ok)

        val queued = transportB.queueText(contextB, handleB, handleA, fpA, "new key hello")
        assertTrue(queued.message, queued.ok)
        val sent = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fpA))
        )
        assertTrue(sent.message, sent.ok)

        val staleFingerprint = "a".repeat(64)
        assertTrue(
            SecureSyncConfigStore.save(
                contextA,
                SecureSyncConfig(handleA, false, listOf(handleB to staleFingerprint))
            )
        )
        var wokeUi = false
        SecureSyncWake.onWake = { wokeUi = true }
        try {
            SecureBackgroundSync.runSync(
                contextA,
                sync = { _, _, readReceipts, peers ->
                    transportA.sync(contextA, handleA, readReceipts, peers)
                },
                syncBlocks = { _, _, _ -> true }
            )
        } finally {
            SecureSyncWake.onWake = null
        }
        assertTrue(wokeUi)
        assertEquals(
            fpB,
            SecureSyncConfigStore.load(contextA)!!.peers.single { it.first == handleB }.second
        )

        // No reply or new message: the next sync still reports the direct-chat leaf key
        // so the UI applies the key change and clears Verified.
        val quiet = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fpB))
        )
        assertTrue(quiet.ok)
        assertTrue(quiet.pairedPeers.any { it.handle == handleB && it.fingerprint == fpB })
    }

    @Test
    fun deletingPrivateChatKeepsKeysSoPeerMessageStillArrives() {
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val first = transportA.queueText(contextA, handleA, handleB, "", "before delete")
        assertTrue(first.message, first.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, fpB))
            ).ok
        )
        assertTrue(
            transportB.sync(
                contextB, handleB, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleA, fpA))
            ).ok
        )
        val before = MlsMessaging(contextB, handleB, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasB)
        val directGroupId = try {
            before.listGroups().single { it.members.size == 2 }.groupId
        } finally {
            before.close()
        }

        // Delete conversation wipes ledger/queues but keeps the MLS keys.
        assertTrue(transportA.purgeConversation(contextA, handleA, handleB, ""))
        val afterDelete = MlsMessaging(contextA, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasA)
        try {
            assertTrue(afterDelete.messageStatuses().isEmpty())
            assertTrue(afterDelete.listGroups().any { it.groupId == directGroupId })
        } finally {
            afterDelete.close()
        }

        // B keeps messaging with the existing keys; A still receives and decrypts it.
        val reply = transportB.queueText(contextB, handleB, handleA, fpA, "after delete")
        assertTrue(reply.message, reply.ok)
        assertTrue(
            transportB.sync(
                contextB, handleB, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleA, fpA))
            ).ok
        )
        val delivered = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fpB))
        )
        assertTrue(delivered.message, delivered.ok)
        assertTrue(delivered.inbound.any { it.text == "after delete" })
    }

    @Test
    fun newPrivateChatFromSamePeerIsUsedForReplies() {
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val first = transportA.queueText(contextA, handleA, handleB, "", "first chat")
        assertTrue(first.message, first.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, fpB))
            ).ok
        )
        assertTrue(
            transportB.sync(
                contextB, handleB, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleA, fpA))
            ).ok
        )

        // Contact deletion drops A's direct keys; messaging again creates a new private
        // chat, and B must drop the old direct group so replies use the newest keys.
        assertTrue(transportA.dropConversationKeys(contextA, handleA, handleB, ""))
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val fresh = transportA.queueText(contextA, handleA, handleB, fpB, "fresh chat")
        assertTrue(fresh.message, fresh.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, fpB))
            ).ok
        )
        val aState = MlsMessaging(contextA, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasA)
        val newGroupId = try {
            aState.listGroups().single { it.members.size == 2 }.groupId
        } finally {
            aState.close()
        }
        val joined = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fpA))
        )
        assertTrue(joined.message, joined.ok)
        assertTrue(joined.inbound.any { it.text == "fresh chat" })
        val bState = MlsMessaging(contextB, handleB, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasB)
        try {
            val directs = bState.listGroups().filter { it.members.size == 2 }
            // The old chat stays readable for messages already on their way, but replies
            // go out on the newest one.
            assertEquals(2, directs.size)
            assertEquals(newGroupId, bState.directGroupIdFor(handleA))
        } finally {
            bState.close()
        }

        val reply = transportB.queueText(contextB, handleB, handleA, fpA, "newest reply")
        assertTrue(reply.message, reply.ok)
        assertTrue(
            transportB.sync(
                contextB, handleB, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleA, fpA))
            ).ok
        )
        val got = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fpB))
        )
        assertTrue(got.message, got.ok)
        assertTrue(got.inbound.any { it.text == "newest reply" })
    }

    @Test
    fun chatLimitEvictsKeysWhenNewChatNeeded() {
        assertTrue(transportA.publishPairing(contextA, handleA).ok)
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val direct = transportA.queueText(contextA, handleA, handleB, "", "private for slot")
        assertTrue(direct.message, direct.ok)
        repeat(SecureGroupStore.MAX_GROUPS - 1) { index ->
            assertTrue(transportB.publishPairing(contextB, handleB).ok)
            assertTrue(transportC.publishPairing(contextC, handleC).ok)
            val created = transportA.createGroup(
                contextA,
                handleA,
                "Group $index",
                listOf(SecureTextPeer(handleB), SecureTextPeer(handleC))
            )
            assertTrue("create group $index: ${created.message}", created.ok)
        }

        // Delete conversation keeps keys, so the chat limit is still full.
        assertTrue(transportA.purgeConversation(contextA, handleA, handleB, ""))
        val afterDelete = MlsMessaging(contextA, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasA)
        try {
            assertEquals(SecureGroupStore.MAX_GROUPS, afterDelete.listGroups().size)
        } finally {
            afterDelete.close()
        }

        // Starting a new chat at the limit evicts an idle/deleted conversation key.
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        assertTrue(transportC.publishPairing(contextC, handleC).ok)
        val extra = transportA.createGroup(
            contextA,
            handleA,
            "One more",
            listOf(SecureTextPeer(handleB), SecureTextPeer(handleC))
        )
        assertTrue(extra.message, extra.ok)
        val afterEvict = MlsMessaging(contextA, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasA)
        try {
            assertEquals(SecureGroupStore.MAX_GROUPS, afterEvict.listGroups().size)
        } finally {
            afterEvict.close()
        }
    }

    private fun queueAndSend(
        from: SecureTextTransportImpl, context: Context, handle: String,
        peer: SecureTextPeer, text: String
    ) {
        val queued = from.queueText(context, handle, peer.handle, peer.fingerprint, text)
        assertTrue(queued.message, queued.ok)
        val sent = from.sync(context, handle, readReceiptsEnabled = false, peers = listOf(peer))
        assertTrue(sent.message, sent.ok)
    }

    @Test
    fun bothPeopleStartingAChatAtOnceCanKeepTalking() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        assertTrue(transportA.publishPairing(contextA, handleA).ok)
        assertTrue(transportB.publishPairing(contextB, handleB).ok)

        // Neither phone has synced yet, so each one starts its own private chat.
        assertTrue(transportA.queueText(contextA, handleA, handleB, "", "hey from A").ok)
        assertTrue(transportB.queueText(contextB, handleB, handleA, "", "hey from B").ok)
        val gotA = ArrayList<String>()
        val gotB = ArrayList<String>()
        fun syncBoth() {
            gotA += transportA.sync(contextA, handleA, false, listOf(peerB)).inbound.map { it.text }
            gotB += transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.map { it.text }
        }
        repeat(3) { syncBoth() }
        for (round in 1..3) {
            assertTrue(transportA.queueText(contextA, handleA, handleB, peerB.fingerprint, "A$round").ok)
            assertTrue(transportB.queueText(contextB, handleB, handleA, peerA.fingerprint, "B$round").ok)
            repeat(2) { syncBoth() }
        }
        assertTrue("A got $gotA", gotA.containsAll(listOf("hey from B", "B1", "B2", "B3")))
        assertTrue("B got $gotB", gotB.containsAll(listOf("hey from A", "A1", "A2", "A3")))
    }

    @Test
    fun contactPretendingToBeSomeoneElseCannotBreakTheirChat() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        queueAndSend(transportA, contextA, handleA, peerB, "real one")
        assertTrue(
            transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.any { it.text == "real one" }
        )

        // C runs a modified app whose MLS identity claims to be A, and sends B a Welcome.
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        val keyPackage = relay.take(handleC, handleB)
        val impostor = MlsMessaging(contextC, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasC)
        val welcome = try {
            relay.publish(handleC, impostor.identity().fingerprint, keyPackage.keyPackageB64)
            impostor.createGroup(
                android.util.Base64.decode(keyPackage.keyPackageB64, android.util.Base64.NO_WRAP),
                handleB,
                peerB.fingerprint
            ).welcome
        } finally {
            impostor.close()
        }
        relay.send(
            handleC, handleB, MlsEnvelope.KIND_WELCOME,
            android.util.Base64.encodeToString(welcome, android.util.Base64.NO_WRAP)
        )
        val peers = listOf(peerA, SecureTextPeer(handleC, ""))
        val attacked = transportB.sync(contextB, handleB, false, peers)
        assertTrue("the forged chat must be rejected", attacked.rejectedCount > 0)
        assertTrue(
            "A's key must not change",
            transportB.sync(contextB, handleB, false, peers).pairedPeers
                .filter { it.handle == handleA }.all { it.fingerprint == peerA.fingerprint }
        )

        queueAndSend(transportA, contextA, handleA, peerB, "still me")
        assertTrue(
            transportB.sync(contextB, handleB, false, peers).inbound.any { it.text == "still me" }
        )
        queueAndSend(transportB, contextB, handleB, peerA, "got you")
        assertTrue(
            transportA.sync(contextA, handleA, false, listOf(peerB)).inbound.any { it.text == "got you" }
        )
    }

    @Test
    fun chatLimitNeverDropsAChatInUse() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        queueAndSend(transportA, contextA, handleA, peerB, "private")
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        fun newGroup(name: String) = run {
            assertTrue(transportB.publishPairing(contextB, handleB).ok)
            assertTrue(transportC.publishPairing(contextC, handleC).ok)
            transportA.createGroup(
                contextA, handleA, name, listOf(SecureTextPeer(handleB), SecureTextPeer(handleC))
            )
        }
        val limit = SecureGroupStore.MAX_GROUPS
        repeat(limit - 1) { assertTrue(newGroup("Group $it").ok) }

        val refused = newGroup("One too many")
        assertFalse("a chat in use must not make way", refused.ok)
        assertTrue(refused.message, refused.message.contains("limit"))
        assertEquals(limit - 1, transportA.groups(contextA, handleA).size)
        queueAndSend(transportB, contextB, handleB, peerA, "still there?")
        assertTrue(
            transportA.sync(contextA, handleA, false, listOf(peerB)).inbound
                .any { it.text == "still there?" }
        )

        // Deleted, but B writes again: the chat is back in use and must survive.
        assertTrue(transportA.purgeConversation(contextA, handleA, handleB, ""))
        queueAndSend(transportB, contextB, handleB, peerA, "one more thing")
        val back = transportA.sync(contextA, handleA, false, listOf(peerB))
        assertTrue(back.inbound.any { it.text == "one more thing" })
        assertTrue(transportA.scrubInbound(contextA, handleA, back.inbound.map { it.envelopeId }))
        assertFalse(newGroup("Still too many").ok)

        // Deleted and left alone: now its slot can be reused.
        assertTrue(transportA.purgeConversation(contextA, handleA, handleB, ""))
        val allowed = newGroup("Fits at last")
        assertTrue(allowed.message, allowed.ok)
        assertEquals(limit, transportA.groups(contextA, handleA).size)
    }

    @Test
    fun aWholeFamilyCanAddTheSamePerson() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        val peerC = SecureTextPeer(handleC, transportC.localFingerprint(contextC, handleC)!!)
        val everyone = listOf(peerA, peerC)
        assertTrue(transportB.sync(contextB, handleB, false, everyone).ok)

        queueAndSend(transportA, contextA, handleA, peerB, "from A")
        assertTrue(transportB.sync(contextB, handleB, false, everyone).inbound.any { it.text == "from A" })

        // B has a chat now, but the next person must still find a key waiting.
        queueAndSend(transportC, contextC, handleC, peerB, "from C")
        assertTrue(transportB.sync(contextB, handleB, false, everyone).inbound.any { it.text == "from C" })
    }

    @Test
    fun aMessageManyPlacesLateStillOpens() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        queueAndSend(transportA, contextA, handleA, peerB, "hello")
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)

        queueAndSend(transportA, contextA, handleA, peerB, "on the roof")
        val late = relay.inbox(handleB).last()
        relay.clearInbox(handleB)
        repeat(20) { queueAndSend(transportA, contextA, handleA, peerB, "later $it") }
        val newer = transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.map { it.text }
        assertTrue("later 19" in newer)

        relay.send(handleA, handleB, late.kind, late.ciphertextB64)
        val got = transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.map { it.text }
        assertTrue("late message lost, got $got", "on the roof" in got)
    }

    @Test
    fun aContactCanBeMessagedForTheFirstTimeWithNoSignal() {
        val peerA = SecureTextPeer(handleA, "")
        val peerB = SecureTextPeer(handleB, "")
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        assertEquals(1, transportA.pairContacts(contextA, handleA, listOf(peerB)))
        assertEquals("already set up", 0, transportA.pairContacts(contextA, handleA, listOf(peerB)))
        // B waits its turn, then finds A's chat instead of starting a second one.
        assertEquals(0, transportB.pairContacts(contextB, handleB, listOf(peerA)))
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        assertEquals(0, transportB.pairContacts(contextB, handleB, listOf(peerA)))

        relay.offline += listOf(handleA, handleB)
        val fromA = transportA.queueText(contextA, handleA, handleB, "", "first ever")
        assertTrue(fromA.message, fromA.ok)
        val fromB = transportB.queueText(contextB, handleB, handleA, "", "me too")
        assertTrue(fromB.message, fromB.ok)
        assertEquals("no signal", 0, transportA.pairContacts(contextA, handleA, listOf(SecureTextPeer(handleC))))

        relay.offline.clear()
        transportA.sync(contextA, handleA, false, listOf(peerB))
        assertTrue(
            transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.any { it.text == "first ever" }
        )
        assertTrue(
            transportA.sync(contextA, handleA, false, listOf(peerB)).inbound.any { it.text == "me too" }
        )
    }

    /** Two phones connecting, the way the Bluetooth link does it. */
    private fun connect(dialler: CarryBridge, answerer: CarryBridge, today: Int) {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val answering = Thread {
            server.accept().use {
                CarrySession.run(it.getInputStream(), it.getOutputStream(), false, 2, answerer, today)
            }
        }.apply { start() }
        java.net.Socket(server.inetAddress, server.localPort).use {
            CarrySession.run(it.getInputStream(), it.getOutputStream(), true, 1, dialler, today)
        }
        answering.join(5000)
        server.close()
    }

    @Test
    fun threePhonesEvenWhenEveryAppIsClosedInBetween() {
        val today = CarryParcel.dayOf(System.currentTimeMillis())
        val keptA = SealedBagStore(contextA)
        val keptB = SealedBagStore(contextB)
        val keptC = SealedBagStore(contextC)
        // Every use opens the bag from storage again, as if the app had just started.
        fun phoneA(bag: CarryBridge = CarryBridge(store = keptA)) =
            SecureTextTransportImpl(relay, keyAliasA, loraConnected = { false }, carry = { bag })
        fun phoneC(bag: CarryBridge = CarryBridge(store = keptC)) =
            SecureTextTransportImpl(relay, keyAliasC, loraConnected = { false }, carry = { bag })
        val peerA = SecureTextPeer(handleA, phoneA().localFingerprint(contextA, handleA)!!)
        val peerC = SecureTextPeer(handleC, phoneC().localFingerprint(contextC, handleC)!!)
        assertTrue(phoneC().sync(contextC, handleC, false, listOf(peerA)).ok)
        assertEquals(1, phoneA().pairContacts(contextA, handleA, listOf(peerC)))
        assertTrue(phoneC().sync(contextC, handleC, false, listOf(peerA)).ok)

        relay.offline += listOf(handleA, handleC)
        val queued = phoneA().queueText(contextA, handleA, handleC, peerC.fingerprint, "I survived, Mum")
        assertTrue(queued.ok)
        phoneA().sync(contextA, handleA, false, listOf(peerC))

        connect(CarryBridge(store = keptA), CarryBridge(store = keptB), today) // B walks past A
        connect(CarryBridge(store = keptB), CarryBridge(store = keptC), today) // B reaches C
        val got = phoneC().sync(contextC, handleC, false, listOf(peerA)).inbound
        assertEquals(listOf("I survived, Mum"), got.map { it.text })
        phoneC().scrubInbound(contextC, handleC, got.map { it.envelopeId })

        connect(CarryBridge(store = keptC), CarryBridge(store = keptB), today)
        connect(CarryBridge(store = keptB), CarryBridge(store = keptA), today)
        phoneA().sync(contextA, handleA, false, listOf(peerC))
        assertEquals(
            "delivered",
            phoneA().statuses(contextA, handleA).first { it.envelopeId == queued.envelopeId }.state
        )
        // C's bag is read again after every restart; the message must not show twice.
        assertTrue(
            phoneC().sync(contextC, handleC, false, listOf(peerA)).inbound.none { it.text == "I survived, Mum" }
        )
    }

    @Test
    fun offlineFirstContactWithNoRelay() {
        relay.offline += listOf(handleA,handleB)
        val epoch=SecureTextTransportImpl.IDENTITY_EPOCH
        MlsMessaging(contextA,handleA,epoch,keyAliasA).use { a ->
            MlsMessaging(contextB,handleB,epoch,keyAliasB).use { b ->
                val fa=a.identity().fingerprint
                val fb=b.identity().fingerprint
                val start=a.createGroup(b.createKeyPackage(),handleB,fb)
                b.receive(listOf(MlsEnvelope.create(handleA,handleB,MlsEnvelope.KIND_WELCOME,start.welcome,epoch,fa)))
                assertTrue(b.drainInbox().joinedGroups.isNotEmpty())
                assertNotNull(b.directGroupIdFor(handleA,fa))
                val msg=a.encryptAndQueue(handleB,"offline first".toByteArray())
                b.receive(listOf(msg))
                assertEquals("offline first",String(b.drainInbox().messages.single().plaintext))
                val back=b.encryptAndQueue(handleA,"offline reply".toByteArray())
                a.receive(listOf(back))
                assertEquals("offline reply",String(a.drainInbox().messages.single().plaintext))
            }
        }
    }

    @Test
    fun internetOnlyKeepsMessagesOutOfOtherPeoplesPhones() {
        val bag = CarryBridge()
        val phoneA = SecureTextTransportImpl(relay, keyAliasA, loraConnected = { false }, carry = { bag })
        val peerB = SecureTextPeer(handleB, "")
        assertTrue(transportB.sync(contextB, handleB, false, emptyList()).ok)
        assertEquals(1, phoneA.pairContacts(contextA, handleA, listOf(peerB)))
        SecureRouteStore.set(contextA, SecureRoutePolicy.INTERNET_ONLY)
        relay.offline += handleA
        assertTrue(phoneA.queueText(contextA, handleA, handleB, "", "internet only").ok)
        phoneA.sync(contextA, handleA, false, listOf(peerB))
        assertEquals(0, bag.bag.size())
    }

    @Test
    fun someoneWhoAddsYouBackWeeksLaterStillGetsYourMessage() {
        var now = System.currentTimeMillis()
        val phoneA = SecureTextTransportImpl(relay, keyAliasA, loraConnected = { false }, clock = { now })
        val peerA = SecureTextPeer(handleA, "")
        val peerB = SecureTextPeer(handleB, "")
        assertTrue(transportB.sync(contextB, handleB, false, emptyList()).ok)
        assertEquals(1, phoneA.pairContacts(contextA, handleA, listOf(peerB)))
        transportB.sync(contextB, handleB, false, emptyList())
        relay.clearInbox(handleB) // the relay's seven days are up
        now += 20L * 24 * 60 * 60_000

        val queued = phoneA.queueText(contextA, handleA, handleB, "", "you there?")
        assertTrue(queued.message, queued.ok)
        phoneA.sync(contextA, handleA, false, listOf(peerB))
        assertTrue(
            transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.any { it.text == "you there?" }
        )
    }

    @Test
    fun strangersCannotUseUpAllTheWaitingKeys() {
        val peerB = SecureTextPeer(handleB, "")
        repeat(10) { round ->
            assertTrue(transportB.sync(contextB, handleB, false, emptyList()).ok)
            relay.take(handleC, handleB) // C asks for a key and invites B, who has not added C
            relay.publish(handleC, "c".repeat(64), "unused")
            relay.send(handleC, handleB, MlsEnvelope.KIND_WELCOME, "bm90aGluZyAk$round".take(12))
        }
        assertTrue(transportB.sync(contextB, handleB, false, emptyList()).ok)
        val first = transportA.queueText(contextA, handleA, handleB, peerB.fingerprint, "hi")
        assertTrue(first.message, first.ok)
    }

    @Test
    fun aStrangerWalkingPastCarriesTheMessageAndTheTickBack() {
        val today = CarryParcel.dayOf(System.currentTimeMillis())
        val bagA = CarryBridge()
        val bagC = CarryBridge()
        val stranger = CarryBridge()
        val phoneA = SecureTextTransportImpl(relay, keyAliasA, loraConnected = { false }, carry = { bagA })
        val phoneC = SecureTextTransportImpl(relay, keyAliasC, loraConnected = { false }, carry = { bagC })
        val peerA = SecureTextPeer(handleA, phoneA.localFingerprint(contextA, handleA)!!)
        val peerC = SecureTextPeer(handleC, phoneC.localFingerprint(contextC, handleC)!!)
        assertTrue(phoneC.sync(contextC, handleC, false, listOf(peerA)).ok)
        assertEquals(1, phoneA.pairContacts(contextA, handleA, listOf(peerC)))
        assertTrue(phoneC.sync(contextC, handleC, false, listOf(peerA)).ok)

        // The tower goes down. A and C never meet; the stranger sees A, then C, then A.
        relay.offline += listOf(handleA, handleC)
        val queued = phoneA.queueText(contextA, handleA, handleC, peerC.fingerprint, "come get me")
        assertTrue(queued.ok)
        repeat(3) { phoneA.sync(contextA, handleA, false, listOf(peerC)) }
        assertEquals("retries must not add copies", 1, bagA.bag.size())

        Mailbag.meet(bagA, stranger, today)
        for (parcel in stranger.bag.parcelsFor(emptySet(), today)) {
            val raw = String(parcel.bytes, Charsets.ISO_8859_1)
            for (secret in listOf("come get me", handleA, handleC, peerA.fingerprint)) {
                assertFalse("stranger can read $secret", raw.contains(secret))
            }
        }
        Mailbag.meet(stranger, bagC, today)
        val got = phoneC.sync(contextC, handleC, false, listOf(peerA)).inbound
        assertEquals(listOf("come get me"), got.map { it.text })
        assertTrue(phoneC.scrubInbound(contextC, handleC, got.map { it.envelopeId }))

        Mailbag.meet(bagC, stranger, today)
        Mailbag.meet(stranger, bagA, today)
        phoneA.sync(contextA, handleA, false, listOf(peerC))
        assertEquals(
            "delivered",
            phoneA.statuses(contextA, handleA).first { it.envelopeId == queued.envelopeId }.state
        )

        // When the tower comes back the same message arrives again and is not shown twice.
        relay.offline.clear()
        phoneA.sync(contextA, handleA, false, listOf(peerC))
        assertTrue(
            phoneC.sync(contextC, handleC, false, listOf(peerA)).inbound.none { it.text == "come get me" }
        )
    }

    /** Mum's handle is freed after months away, and a stranger registers it with a new key. */
    @Test
    fun strangerWithMumsHandleCannotBeSentTheNextMessage() {
        val son = SecureTextTransportImpl(relay, keyAliasA)
        val mum = SecureTextTransportImpl(relay, keyAliasC)
        val mumFp = mum.localFingerprint(contextC, handleC)!!
        val sonFp = son.localFingerprint(contextA, handleA)!!
        mum.sync(contextC, handleC, false, listOf(SecureTextPeer(handleA, sonFp)))
        assertTrue(son.queueText(contextA, handleA, handleC, mumFp, "hi mum").ok)
        son.sync(contextA, handleA, false, listOf(SecureTextPeer(handleC, mumFp)))

        val stranger = SecureTextTransportImpl(relay, keyAliasB)
        val strangerFp = stranger.localFingerprint(contextB, handleC)!!
        stranger.sync(contextB, handleC, false, listOf(SecureTextPeer(handleA, "")))
        assertTrue(stranger.queueText(contextB, handleC, handleA, "", "new phone, send money").ok)
        stranger.sync(contextB, handleC, false, listOf(SecureTextPeer(handleA, "")))

        val contact = au.com.whiterabbit.secretsquirrels.Contact(
            handle = handleC, secureTextFingerprint = mumFp, secureTextPaired = true, verified = true
        )
        val policy = au.com.whiterabbit.secretsquirrels.contacts.ContactPolicy
        assertFalse(policy.askBeforeSending(contact))
        val result = son.sync(contextA, handleA, false, listOf(SecureTextPeer(handleC, mumFp)))
        // Even before the screen hears about it, Mum's saved key no longer opens the way.
        assertFalse(son.queueText(contextA, handleA, handleC, mumFp, "my card is 1234").ok)
        result.pairedPeers.filter { it.handle.equals(handleC, true) }
            .forEach { policy.applySecureTextFingerprint(contact, it.fingerprint) }
        assertEquals(strangerFp, contact.secureTextFingerprint)
        assertTrue(policy.askBeforeSending(contact))
        assertFalse(contact.verified)
    }

    /** A scanned invite names Mum's key, so a relay handing out another key gets nowhere. */
    @Test
    fun keyFromTheInviteStopsASwappedKeyAtFirstContact() {
        val son = SecureTextTransportImpl(relay, keyAliasA)
        val mumFp = SecureTextTransportImpl(relay, keyAliasC).localFingerprint(contextC, handleC)!!
        val middle = SecureTextTransportImpl(relay, keyAliasB)
        middle.sync(contextB, handleC, false, emptyList())
        assertFalse(son.queueText(contextA, handleA, handleC, mumFp, "hello mum").ok)
    }

    /** Post from people who are not contacts may wait, but it must not pile up. */
    @Test
    fun strangersCannotFillTheMailbox() {
        val son = SecureTextTransportImpl(relay, keyAliasA)
        val mum = SecureTextTransportImpl(relay, keyAliasC)
        val stranger = SecureTextTransportImpl(relay, keyAliasB)
        val sonPeer = SecureTextPeer(handleA, son.localFingerprint(contextA, handleA)!!)
        val mumPeer = SecureTextPeer(handleC, mum.localFingerprint(contextC, handleC)!!)
        mum.sync(contextC, handleC, false, listOf(sonPeer))
        stranger.sync(contextB, handleB, false, emptyList())
        assertTrue(stranger.queueText(contextB, handleB, handleC, "", "hello, it is Dot from next door").ok)
        stranger.sync(contextB, handleB, false, emptyList())
        repeat(90) { relay.send(handleB, handleC, "application", "anVuaw==") }
        assertTrue(son.queueText(contextA, handleA, handleC, mumPeer.fingerprint, "come and get me").ok)
        son.sync(contextA, handleA, false, listOf(mumPeer))
        val first = mum.sync(contextC, handleC, false, listOf(sonPeer))
        assertEquals(listOf("come and get me"), first.inbound.map { it.text })
        assertEquals(StrangerPost.PER_PERSON, relay.waitingFor(handleC))
        // Mum adds Dot, and the first message is still there.
        val dot = SecureTextPeer(handleB, stranger.localFingerprint(contextB, handleB)!!)
        val later = mum.sync(contextC, handleC, false, listOf(sonPeer, dot))
        assertTrue(later.inbound.any { it.text == "hello, it is Dot from next door" })
    }

    /** Somebody takes every waiting key without ever starting a chat. */
    @Test
    fun takenKeysAreReplacedOnTheNextSync() {
        val son = SecureTextTransportImpl(relay, keyAliasA)
        val mum = SecureTextTransportImpl(relay, keyAliasC)
        mum.sync(contextC, handleC, false, emptyList())
        relay.emptyShelf(handleC)
        mum.sync(contextC, handleC, false, emptyList())
        assertFalse(son.queueText(contextA, handleA, handleC, "", "hello").ok)
        relay.keysLeft = 0
        mum.sync(contextC, handleC, false, emptyList())
        relay.keysLeft = null
        assertTrue(son.queueText(contextA, handleA, handleC, "", "hello").ok)
    }

    /** A has no signal. D is a stranger who walks past A, then finds signal. C is at home. */
    private inner class CarriedToSignal(
        val bagC: CarryBridge? = null,
        p2pGraceMs: Long = 12_000L
    ) {
        val today = CarryParcel.dayOf(System.currentTimeMillis())
        val bagA = CarryBridge()
        val bagD = CarryBridge()
        val phoneA = SecureTextTransportImpl(
            relay, keyAliasA, loraConnected = { false }, carry = { bagA }, p2pGraceMs = p2pGraceMs
        )
        val phoneD = SecureTextTransportImpl(relay, keyAliasB, loraConnected = { false }, carry = { bagD })
        val phoneC = SecureTextTransportImpl(relay, keyAliasC, loraConnected = { false }, carry = { bagC })
        val peerA = SecureTextPeer(handleA, phoneA.localFingerprint(contextA, handleA)!!)
        val peerC = SecureTextPeer(handleC, phoneC.localFingerprint(contextC, handleC)!!)

        init {
            assertTrue(syncC().ok)
            assertEquals(1, phoneA.pairContacts(contextA, handleA, listOf(peerC)))
            assertTrue(syncC().ok)
            assertTrue(syncD().ok)
            relay.offline += handleA
        }

        fun syncA() = phoneA.sync(contextA, handleA, false, listOf(peerC))
        fun syncC() = phoneC.sync(contextC, handleC, false, listOf(peerA))
        fun syncD() = phoneD.sync(contextB, handleB, false, emptyList())
        fun write(text: String) = phoneA.queueText(contextA, handleA, handleC, peerC.fingerprint, text)
    }

    @Test
    fun aStrangerWhoFindsSignalHandsTheMessageIn() {
        val town = CarriedToSignal()
        val queued = town.write("I survived, Mum, come pick me up")
        assertTrue(queued.ok)
        town.syncA()
        Mailbag.meet(town.bagA, town.bagD, town.today)
        assertTrue(town.syncD().ok)
        assertTrue("stranger must not see it", town.syncD().inbound.isEmpty())

        // C has an ordinary build with no carrying in it at all.
        val got = town.syncC().inbound
        assertEquals(listOf("I survived, Mum, come pick me up"), got.map { it.text })
        assertTrue(town.phoneC.scrubInbound(contextC, handleC, got.map { it.envelopeId }))
        assertTrue("collected parcels are let go", relay.door!!.isEmpty())

        // Another walker with the same copy, then A's own signal coming back: never twice.
        val second = CarryBridge()
        Mailbag.meet(town.bagD, second, town.today)
        SecureTextTransportImpl(relay, keyAliasB, loraConnected = { false }, carry = { second })
            .sync(contextB, handleB, false, emptyList())
        assertTrue(town.syncC().inbound.isEmpty())
        relay.offline.clear()
        town.syncA()
        assertTrue(town.syncC().inbound.isEmpty())
        town.syncA()
        assertEquals(
            "delivered",
            town.phoneA.statuses(contextA, handleA).first { it.envelopeId == queued.envelopeId }.state
        )
    }

    @Test
    fun handingInHappensOnceAndIsRememberedAfterARestart() {
        val town = CarriedToSignal()
        town.write("one"); town.syncA()
        Mailbag.meet(town.bagA, town.bagD, town.today)
        relay.doorFull = true
        town.syncD()
        assertEquals("a full relay means try again", 1, town.bagD.toHandIn(town.today).size)
        relay.doorFull = false
        town.syncD()
        assertTrue(town.bagD.toHandIn(town.today).isEmpty())
        assertEquals("still passed on phone to phone", 1, town.bagD.bag.size())
        val saved = Mailbag().also { assertTrue(it.restore(town.bagD.bag.encode())) }
        assertTrue(saved.toHandIn(town.today).isEmpty())
        assertEquals(1, saved.size())
    }

    @Test
    fun internetOnlyStillCollectsButDoesNotHandIn() {
        var carrying = true
        val bag = CarryBridge(permitted = { carrying })
        val town = CarriedToSignal(bagC = bag)
        town.write("for C"); town.syncA()
        Mailbag.meet(town.bagA, town.bagD, town.today)
        town.syncD()
        val other = CarryParcel.create("1".repeat(64), "2".repeat(64), byteArrayOf(1), town.today)!!
        bag.received(listOf(other), town.today)
        carrying = false
        assertEquals(listOf("for C"), town.syncC().inbound.map { it.text })
        assertTrue(relay.door!!.isEmpty())
        carrying = true
        town.syncC()
        assertEquals(setOf(other.id), relay.door!!.keys)
    }

    @Test
    fun aParcelForMeIsNotHandedBackIn() {
        val town = CarriedToSignal(bagC = CarryBridge())
        town.write("straight to C"); town.syncA()
        Mailbag.meet(town.bagA, town.phoneCBag(), town.today)
        assertEquals(listOf("straight to C"), town.syncC().inbound.map { it.text })
        assertTrue(relay.door!!.isEmpty())
    }

    private fun CarriedToSignal.phoneCBag(): CarryBridge = bagC!!

    @Test
    fun junkWithACopiedLabelIsClearedAndDoesNotHideTheRealMessage() {
        val town = CarriedToSignal()
        repeat(30) { i ->
            val junk = CarryParcel.create(
                town.peerA.fingerprint, town.peerC.fingerprint, "junk $i".toByteArray(), town.today
            )!!
            relay.door!![junk.id] = junk
        }
        town.write("the real one"); town.syncA()
        Mailbag.meet(town.bagA, town.bagD, town.today)
        town.syncD()
        assertEquals(listOf("the real one"), town.syncC().inbound.map { it.text })
        assertTrue(relay.door!!.isEmpty())
    }

    @Test
    fun anOlderRelayWithoutTheDoorChangesNothing() {
        relay.door = null
        // This test is about the older relay's missing carry door. Keep the
        // nearby-first grace at zero so the relay failsafe is immediate here.
        val town = CarriedToSignal(p2pGraceMs = 0L)
        town.write("later"); town.syncA()
        Mailbag.meet(town.bagA, town.bagD, town.today)
        repeat(5) { assertTrue(town.syncD().ok) }
        assertEquals("still waiting to be handed in", 1, town.bagD.toHandIn(town.today).size)
        assertTrue(town.syncC().ok)
        val visits = relay.doorVisits
        repeat(5) { assertTrue(town.syncD().ok); assertTrue(town.syncC().ok) }
        assertEquals("asks about once an hour", visits, relay.doorVisits)
        relay.offline.clear()
        assertTrue(town.syncA().ok)
        assertEquals(listOf("later"), town.syncC().inbound.map { it.text })
    }

    @Test
    fun anotherContactCannotFakeDelivered() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        val peerC = SecureTextPeer(handleC, transportC.localFingerprint(contextC, handleC)!!)
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        assertTrue(transportA.sync(contextA, handleA, false, listOf(peerB, peerC)).ok)
        assertTrue(transportC.queueText(contextC, handleC, handleA, peerA.fingerprint, "hi from C").ok)
        transportC.sync(contextC, handleC, false, listOf(peerA))
        transportA.sync(contextA, handleA, false, listOf(peerB, peerC))
        val sent = transportA.queueText(contextA, handleA, handleB, peerB.fingerprint, "to B only")
        transportA.sync(contextA, handleA, false, listOf(peerB, peerC))
        MlsMessaging(contextC, handleC, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasC).use { evil ->
            val fake = evil.encryptAndQueue(handleA, MlsReceipts.encode(MlsReceiptType.DELIVERY, sent.envelopeId))
            relay.send(handleC, handleA, fake.kind, java.util.Base64.getEncoder().encodeToString(fake.ciphertext))
        }
        transportA.sync(contextA, handleA, false, listOf(peerB, peerC))
        fun state() = transportA.statuses(contextA, handleA).first { it.envelopeId == sent.envelopeId }.state
        assertNotEquals("delivered", state())
        transportB.sync(contextB, handleB, false, listOf(peerA))
        transportA.sync(contextA, handleA, false, listOf(peerB, peerC))
        assertEquals("the real one still works", "delivered", state())
    }

    @Test
    fun aTamperingCarrierCannotReadChangeOrBlockAMessage() {
        val today = CarryParcel.dayOf(System.currentTimeMillis())
        val bagA = CarryBridge(); val bagC = CarryBridge()
        val phoneA = SecureTextTransportImpl(relay, keyAliasA, loraConnected = { false }, carry = { bagA })
        val phoneC = SecureTextTransportImpl(relay, keyAliasC, loraConnected = { false }, carry = { bagC })
        val peerA = SecureTextPeer(handleA, phoneA.localFingerprint(contextA, handleA)!!)
        val peerC = SecureTextPeer(handleC, phoneC.localFingerprint(contextC, handleC)!!)
        assertTrue(phoneC.sync(contextC, handleC, false, listOf(peerA)).ok)
        assertEquals(1, phoneA.pairContacts(contextA, handleA, listOf(peerC)))
        assertTrue(phoneC.sync(contextC, handleC, false, listOf(peerA)).ok)
        relay.offline += listOf(handleA, handleC)
        val sent = phoneA.queueText(contextA, handleA, handleC, peerC.fingerprint, "come get me")
        phoneA.sync(contextA, handleA, false, listOf(peerC))
        val good = bagA.bag.parcelsFor(emptySet(), today).single()
        // Evil carrier: flips bits all through the message, and re-labels copies with other days.
        val bad = (23 until good.bytes.size step 2).map { at ->
            CarryParcel.parse(good.bytes.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() })!!
        }
        var shown = 0
        for (chunk in bad.chunked(10)) {
            chunk.forEach { p -> CarryBridge().also { e -> e.bag.accept(listOf(p), today); Mailbag.meet(e, bagC, today) } }
            shown += phoneC.sync(contextC, handleC, false, listOf(peerA)).inbound.size
        }
        assertEquals(0, shown)
        // The evil carrier filled this pair's quota; does the real message still get in?
        CarryBridge().also { e -> e.bag.accept(listOf(good), today); Mailbag.meet(e, bagC, today) }
        val got = phoneC.sync(contextC, handleC, false, listOf(peerA)).inbound.map { it.text }
        assertEquals(listOf("come get me"), got)

        // Handing the same parcel over again and again never shows it twice.
        val replay = CarryBridge()
        repeat(5) { replay.received(listOf(good), today) }
        phoneC.scrubInbound(contextC, handleC, phoneC.statuses(contextC, handleC).map { it.envelopeId })
        val phoneC2 = SecureTextTransportImpl(relay, keyAliasC, loraConnected = { false }, carry = { replay })
        assertTrue(phoneC2.sync(contextC, handleC, false, listOf(peerA)).inbound.isEmpty())
    }

    @Test
    fun receiptForADeletedMessageDoesNotPileUpOnTheRelay() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        val sent = transportA.queueText(contextA, handleA, handleB, peerB.fingerprint, "oops")
        transportA.sync(contextA, handleA, false, listOf(peerB))
        transportA.purgeMessages(contextA, handleA, listOf(sent.envelopeId))
        transportB.sync(contextB, handleB, false, listOf(peerA))
        val r = List(3) { transportA.sync(contextA, handleA, false, listOf(peerB)) }
        assertEquals(0, relay.inbox(handleA).size)
    }

    @Test
    fun satelliteSendsMessagesAndLeavesHousekeepingForLater() {
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        val peerC = SecureTextPeer(handleC, "")
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        assertTrue(transportC.sync(contextC, handleC, false, emptyList()).ok)
        queueAndSend(transportA, contextA, handleA, peerB, "hello")
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        InternetRoute.light = true
        try {
            val before = relay.published
            assertEquals(0, transportA.pairContacts(contextA, handleA, listOf(peerC)))
            queueAndSend(transportA, contextA, handleA, peerB, "from the roof")
            assertTrue(
                transportB.sync(contextB, handleB, false, listOf(peerA)).inbound.any { it.text == "from the roof" }
            )
            assertEquals("no spare keys over satellite", before, relay.published)
        } finally {
            InternetRoute.light = false
        }
        assertEquals(1, transportA.pairContacts(contextA, handleA, listOf(peerC)))
    }

    @Test
    fun ownerDeletesGroupAndFreesSlotForEveryMember() {
        val fx = createThreePersonGroup()
        val queued = transportA.queueGroupText(contextA, handleA, fx.gid, "before delete")
        assertTrue(queued.message, queued.ok)
        assertTrue(
            transportA.sync(
                contextA, handleA, readReceiptsEnabled = false,
                peers = listOf(SecureTextPeer(handleB, fx.fpB), SecureTextPeer(handleC, fx.fpC))
            ).ok
        )

        // A non-owner cannot delete the whole group; they can only leave it.
        val refused = transportB.deleteGroup(contextB, handleB, fx.gid)
        assertFalse(refused.ok)
        assertTrue(transportB.groups(contextB, handleB).any { it.groupId == fx.gid })

        val deleted = transportA.deleteGroup(contextA, handleA, fx.gid)
        assertTrue(deleted.message, deleted.ok)
        assertTrue(transportA.groups(contextA, handleA).none { it.groupId == fx.gid })
        val ownerState = MlsMessaging(
            contextA, handleA, SecureTextTransportImpl.IDENTITY_EPOCH, keyAliasA
        )
        try {
            assertTrue(ownerState.listGroups().none { it.groupId == fx.gid })
            assertTrue(ownerState.messageStatuses().none { it.envelopeId == queued.envelopeId })
        } finally {
            ownerState.close()
        }

        // The slot is free again: the owner can start another group.
        assertTrue(transportB.publishPairing(contextB, handleB).ok)
        assertTrue(transportC.publishPairing(contextC, handleC).ok)
        val replacement = transportA.createGroup(
            contextA, handleA, "Replacement group",
            listOf(SecureTextPeer(handleB), SecureTextPeer(handleC))
        )
        assertTrue(replacement.message, replacement.ok)

        // Both other phones learn they were removed on their next sync and drop the group.
        val bSync = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fx.fpA))
        )
        assertTrue(bSync.message, bSync.ok)
        assertTrue(bSync.groupEvents.any { it.groupId == fx.gid && it.kind == "removed" })
        assertTrue(transportB.groups(contextB, handleB).none { it.groupId == fx.gid })
        val cSync = transportC.sync(
            contextC, handleC, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fx.fpA))
        )
        assertTrue(cSync.message, cSync.ok)
        assertTrue(cSync.groupEvents.any { it.groupId == fx.gid && it.kind == "removed" })
        assertTrue(transportC.groups(contextC, handleC).none { it.groupId == fx.gid })
    }

    private fun visitsBy(handle: String, action: () -> Unit): Int {
        val before = relay.visits[handle] ?: 0
        action()
        return (relay.visits[handle] ?: 0) - before
    }

    @Test
    fun aQuickLookBringsTheMessageInOneVisitAndTheFullSyncConfirmsItOnce() {
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        val toA = listOf(SecureTextPeer(handleA, fpA))
        val toB = listOf(SecureTextPeer(handleB, fpB))
        assertTrue(transportA.publishPairing(contextA, handleA).ok)
        assertTrue(transportB.queueText(contextB, handleB, handleA, fpA, "hello").ok)
        assertTrue(transportB.sync(contextB, handleB, true, toA).ok)
        assertTrue(transportA.sync(contextA, handleA, true, toB).ok)
        assertTrue(transportB.sync(contextB, handleB, true, toA).ok)
        assertEquals(0, relay.waitingFor(handleA))
        val nothing = visitsBy(handleA) {
            assertFalse(transportA.sync(contextA, handleA, true, toB, quick = true).unconfirmed)
        }
        assertEquals(1, nothing)

        // The caller sends with nothing else in the way.
        assertTrue(transportB.queueText(contextB, handleB, handleA, fpA, "ring").ok)
        assertEquals(1, visitsBy(handleB) { assertTrue(transportB.sendWaiting(contextB, handleB)) })

        var looked = transportA.sync(contextA, handleA, true, toB, quick = true)
        assertTrue(looked.message, looked.ok)
        assertEquals(1, looked.inbound.count { it.text == "ring" })
        assertTrue(looked.unconfirmed)
        assertEquals(1, relay.waitingFor(handleA))

        // Looking again before it is confirmed asks for nothing more and loses nothing.
        looked = transportA.sync(contextA, handleA, true, toB, quick = true)
        assertTrue(looked.message, looked.ok)
        assertFalse(looked.unconfirmed)
        assertEquals(0, looked.rejectedCount)

        val full = transportA.sync(contextA, handleA, true, toB)
        assertTrue(full.message, full.ok)
        assertEquals(0, full.rejectedCount)
        assertEquals(0, relay.waitingFor(handleA))
        val ids = (looked.inbound + full.inbound).filter { it.text == "ring" }.map { it.envelopeId }.toSet()
        assertEquals(1, ids.size)

        // The tick still gets back to the caller, through a quick look on that side too.
        val tick = transportB.sync(contextB, handleB, true, toA, quick = true)
        assertEquals(0, tick.rejectedCount)
        assertEquals(0, relay.waitingFor(handleB))
        assertTrue(transportB.statuses(contextB, handleB).all { it.state == "delivered" || it.state == "read" })
        assertTrue(transportB.queueText(contextB, handleB, handleA, fpA, "after").ok)
        assertTrue(transportB.sync(contextB, handleB, true, toA).ok)
        assertTrue(transportA.sync(contextA, handleA, true, toB).inbound.any { it.text == "after" })
    }

    @Test
    fun aNewChatThatArrivesInAQuickLookWorks() {
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        val toB = listOf(SecureTextPeer(handleB, fpB))
        assertTrue(transportA.publishPairing(contextA, handleA).ok)
        assertTrue(transportB.queueText(contextB, handleB, handleA, fpA, "first").ok)
        assertTrue(transportB.sendWaiting(contextB, handleB))
        val looked = transportA.sync(contextA, handleA, true, toB, quick = true)
        assertTrue(looked.message, looked.ok)
        assertTrue(looked.inbound.any { it.text == "first" })
        val full = transportA.sync(contextA, handleA, true, toB)
        assertTrue(full.message, full.ok)
        assertEquals(0, full.rejectedCount)
        assertEquals(0, relay.waitingFor(handleA))
        assertTrue(transportA.queueText(contextA, handleA, handleB, fpB, "reply").ok)
        assertTrue(transportA.sendWaiting(contextA, handleA))
        val back = transportB.sync(contextB, handleB, true, listOf(SecureTextPeer(handleA, fpA)), quick = true)
        assertTrue(back.inbound.any { it.text == "reply" })
    }

    @Test
    fun sendingWithNoSignalKeepsTheMessage() {
        val fpA = transportA.localFingerprint(contextA, handleA)!!
        val fpB = transportB.localFingerprint(contextB, handleB)!!
        assertTrue(transportA.publishPairing(contextA, handleA).ok)
        assertTrue(transportB.queueText(contextB, handleB, handleA, fpA, "one").ok)
        assertTrue(transportB.sendWaiting(contextB, handleB))
        relay.offline += handleB
        assertTrue(transportB.queueText(contextB, handleB, handleA, fpA, "two").ok)
        assertFalse(transportB.sendWaiting(contextB, handleB))
        relay.offline -= handleB
        assertTrue(transportB.sendWaiting(contextB, handleB))
        val got = transportA.sync(contextA, handleA, true, listOf(SecureTextPeer(handleB, fpB)))
        assertEquals(listOf("one", "two"), got.inbound.map { it.text })
    }

    @Test
    fun anonymousRotatingQueuesCarryApplicationTextAndReceiptsWithoutHandles() {
        relay.queueApi = true
        val peerA = SecureTextPeer(handleA, transportA.localFingerprint(contextA, handleA)!!)
        val peerB = SecureTextPeer(handleB, transportB.localFingerprint(contextB, handleB)!!)
        assertTrue(transportB.sync(contextB, handleB, false, listOf(peerA)).ok)
        val hello = transportA.queueText(contextA, handleA, handleB, peerB.fingerprint, "hello")
        assertTrue(hello.message, hello.ok)
        assertTrue(transportA.sync(contextA, handleA, false, listOf(peerB)).ok)
        val first = transportB.sync(contextB, handleB, false, listOf(peerA))
        assertTrue(first.inbound.any { it.text == "hello" })
        assertTrue(transportB.scrubInbound(contextB, handleB, first.inbound.map { it.envelopeId }))
        // Both sides have now registered rotating inbound queues for their direct chat.
        assertTrue(relay.queueCredentials.isNotEmpty())
        // The receipt for the initial legacy message may still be legacy; drain it.
        assertTrue(transportA.sync(contextA, handleA, false, listOf(peerB)).ok)

        val beforeQueueSends = relay.queueSends
        val queued = transportA.queueText(contextA, handleA, handleB, peerB.fingerprint, "queue only words")
        assertTrue(queued.message, queued.ok)
        val sent = transportA.sync(contextA, handleA, false, listOf(peerB))
        assertTrue(sent.message, sent.ok)
        assertTrue("application envelope should use the anonymous queue", relay.queueSends > beforeQueueSends)
        assertTrue("legacy inbox must not receive queue-routed application text",
            relay.inbox(handleB).none { it.kind == MlsEnvelope.KIND_APPLICATION && it.sender == handleA.lowercase() && it.ciphertextB64.isNotBlank() && relay.queueRows.values.flatten().any { q -> q.ciphertextB64 == it.ciphertextB64 } })
        val got = transportB.sync(contextB, handleB, false, listOf(peerA))
        assertTrue(got.ok)
        assertEquals(listOf("queue only words"), got.inbound.map { it.text })
        // B acknowledged the decrypted message row; its delivery receipt is now
        // waiting in A's reverse rotating queue for A's next sync.
        val delivered = transportA.sync(contextA, handleA, false, listOf(peerB))
        assertTrue(delivered.ok)
        assertEquals("delivered", delivered.statuses.first { it.envelopeId == queued.envelopeId }.state)
        // Every queue row is acknowledged after durable decrypt, in both directions.
        assertTrue(relay.queueRows.values.all { it.isEmpty() })
    }

}
