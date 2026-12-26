package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy
import au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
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

    override fun health(handle: String) = Unit

    override fun publish(handle: String, fingerprint: String, keyPackageB64: String) {
        val normalized = handle.lowercase()
        identities[normalized] = fingerprint
        keyPackages.getOrPut(normalized) { ArrayDeque() }
            .addLast(RelayKeyPackage(normalized, fingerprint, keyPackageB64))
    }

    override fun take(handle: String, peerHandle: String): RelayKeyPackage {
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

    override fun inbox(handle: String): List<RelayEnvelopeRow> =
        queues[handle.lowercase()]?.map { it.second } ?: emptyList()

    override fun ack(handle: String, id: String) {
        queues[handle.lowercase()]?.removeAll { it.first == id }
    }

    override fun registerPush(handle: String, pushToken: String) = Unit

    override fun syncBlocks(handle: String, blockedHandles: List<String>) = Unit

    override fun cancel() = Unit
}

@RunWith(AndroidJUnit4::class)
class SecureTextTransportInstrumentedTest {
    private val baseContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val suffix = System.nanoTime().toString()
    private val rootDir = File(baseContext.filesDir, "securetest_e2e_$suffix")
    private val dirA = File(rootDir, "a")
    private val dirB = File(rootDir, "b")
    private val contextA = TestDirContext(baseContext, dirA)
    private val contextB = TestDirContext(baseContext, dirB)
    private val relay = FakeRelay()
    private val keyAliasA = "ss_secure_text_test_key_a_$suffix"
    private val keyAliasB = "ss_secure_text_test_key_b_$suffix"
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
    private val handleA = "#testalpha"
    private val handleB = "#testbeta"

    @Before
    fun setUp() {
        rootDir.deleteRecursively()
        dirA.mkdirs()
        dirB.mkdirs()
        contextA.getSharedPreferences(SecureRouteStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        loraConnected = false
        loraSends = 0
    }

    @After
    fun tearDown() {
        runCatching { transportA.wipeAll(contextA) }
        runCatching { transportB.wipeAll(contextB) }
        runCatching { MlsKeystore(keyAliasA).deleteKey() }
        runCatching { MlsKeystore(keyAliasB).deleteKey() }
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
            SecureRouteStore.set(contextA, SecureRoutePolicy.AUTO)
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
}
