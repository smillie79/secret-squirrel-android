package au.com.whiterabbit.secretsquirrels.transport.tor

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
    private val tokens = HashMap<String, String>()
    private val keyPackages = HashMap<String, RelayKeyPackage>()
    private val queues = HashMap<String, MutableList<Pair<String, RelayEnvelopeRow>>>()
    private var sequence = 0

    fun allow(handle: String, token: String) {
        tokens[handle.lowercase()] = token
    }

    private fun auth(handle: String, token: String) {
        val expected = tokens[handle.lowercase()]
        if (expected == null || expected != token) {
            throw java.io.IOException("Relay denied")
        }
    }

    override fun health(handle: String, token: String) {
        auth(handle, token)
    }

    override fun publish(
        handle: String,
        token: String,
        fingerprint: String,
        keyPackageB64: String
    ) {
        auth(handle, token)
        keyPackages[handle.lowercase()] = RelayKeyPackage(handle.lowercase(), fingerprint, keyPackageB64)
    }

    override fun take(handle: String, token: String, peerHandle: String): RelayKeyPackage {
        auth(handle, token)
        return keyPackages.remove(peerHandle.lowercase())
            ?: throw java.io.IOException("No key package")
    }

    override fun send(
        handle: String,
        token: String,
        toHandle: String,
        kind: String,
        ciphertextB64: String
    ): String {
        auth(handle, token)
        sequence++
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$sequence:$handle:$toHandle:$kind:$ciphertextB64".toByteArray())
        val id = digest.joinToString("") { "%02x".format(it) }.take(32)
        val row = RelayEnvelopeRow(id, handle.lowercase(), kind, ciphertextB64)
        queues.getOrPut(toHandle.lowercase()) { ArrayList() }.add(id to row)
        return id
    }

    override fun inbox(handle: String, token: String): List<RelayEnvelopeRow> {
        auth(handle, token)
        return queues[handle.lowercase()]?.map { it.second } ?: emptyList()
    }

    override fun ack(handle: String, token: String, id: String) {
        auth(handle, token)
        queues[handle.lowercase()]?.removeAll { it.first == id }
    }

    override fun cancel() {}
}

@RunWith(AndroidJUnit4::class)
class TorSecureTextTransportInstrumentedTest {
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
    private val tokenKeyAliasA = "ss_secure_text_test_tokens_a_$suffix"
    private val tokenKeyAliasB = "ss_secure_text_test_tokens_b_$suffix"
    private val transportA = TorSecureTextTransportImpl(relay, keyAliasA, tokenKeyAliasA)
    private val transportB = TorSecureTextTransportImpl(relay, keyAliasB, tokenKeyAliasB)
    private val handleA = "#testalpha"
    private val handleB = "#testbeta"
    private val tokenA = "a".repeat(64)
    private val tokenB = "b".repeat(64)

    @Before
    fun setUp() {
        rootDir.deleteRecursively()
        dirA.mkdirs()
        dirB.mkdirs()
        relay.allow(handleA, tokenA)
        relay.allow(handleB, tokenB)
    }

    @After
    fun tearDown() {
        runCatching { transportA.wipeAll(contextA) }
        runCatching { transportB.wipeAll(contextB) }
        runCatching { MlsKeystore(keyAliasA).deleteKey() }
        runCatching { MlsKeystore(keyAliasB).deleteKey() }
        runCatching { MlsKeystore(tokenKeyAliasA).deleteKey() }
        runCatching { MlsKeystore(tokenKeyAliasB).deleteKey() }
        rootDir.deleteRecursively()
    }

    @Test
    fun pairSendReceiveReceiptsReadStateRestartAndWipe() {
        assertTrue(transportA.saveToken(contextA, handleA, tokenA))
        assertTrue(transportB.saveToken(contextB, handleB, tokenB))
        assertTrue(transportA.hasToken(contextA, handleA))
        assertTrue(transportB.hasToken(contextB, handleB))
        assertFalse(transportA.saveToken(contextA, handleA, "not-a-token"))

        val fingerprintA = transportA.localFingerprint(contextA, handleA)
        val fingerprintB = transportB.localFingerprint(contextB, handleB)
        assertNotNull(fingerprintA)
        assertNotNull(fingerprintB)
        assertTrue(Regex("[0-9a-f]{64}").matches(fingerprintA!!))
        assertTrue(Regex("[0-9a-f]{64}").matches(fingerprintB!!))

        val published = transportB.publishPairing(contextB, handleB)
        assertTrue(published.message, published.ok)
        assertTrue(published.published)

        val paired = transportA.pairWith(contextA, handleA, handleB, fingerprintB)
        assertTrue(paired.message, paired.ok)
        assertEquals(fingerprintB, paired.peerFingerprint)

        val joined = transportB.sync(
            contextB,
            handleB,
            readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fingerprintA))
        )
        assertTrue(joined.message, joined.ok)
        assertEquals(1, joined.pairedPeers.size)
        assertEquals(handleA, joined.pairedPeers.single().handle)
        assertEquals(fingerprintA, joined.pairedPeers.single().fingerprint)

        val canary = "SS-E2E-CANARY-4f9a"
        val queued = transportA.queueText(
            contextA, handleA, handleB, fingerprintB, "hello $canary"
        )
        assertTrue(queued.message, queued.ok)
        assertEquals("queued", queued.state)
        assertTrue(Regex("[0-9a-f]{64}").matches(queued.envelopeId))

        val sent = transportA.sync(
            contextA, handleA, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleB, fingerprintB))
        )
        assertTrue(sent.message, sent.ok)
        assertEquals(1, sent.outboundSent)
        assertEquals("relay_accepted", sent.statuses.single { it.envelopeId == queued.envelopeId }.state)

        val received = transportB.sync(
            contextB, handleB, readReceiptsEnabled = false,
            peers = listOf(SecureTextPeer(handleA, fingerprintA))
        )
        assertTrue(received.message, received.ok)
        assertEquals(1, received.inbound.size)
        assertEquals(handleA, received.inbound.single().fromHandle)
        assertEquals("hello $canary", received.inbound.single().text)
        assertEquals("delivered", received.statuses.single { it.envelopeId == received.inbound.single().envelopeId }.state)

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

        // Encrypted at rest: no candidate file under either test directory contains the canary or handles.
        listOf(dirA, dirB).forEach { dir ->
            dir.walkTopDown().filter { it.isFile }.forEach { file ->
                val raw = String(file.readBytes(), Charsets.ISO_8859_1)
                assertFalse("${file.name} leaked plaintext", raw.contains(canary))
                assertFalse("${file.name} leaked handle", raw.contains(handleA) || raw.contains(handleB))
            }
        }

        // Cold restart: a fresh transport instance reads the encrypted DB state and history.
        val restarted = TorSecureTextTransportImpl(relay, keyAliasA, tokenKeyAliasA)
        assertEquals(fingerprintA, restarted.localFingerprint(contextA, handleA))
        val statusesAfterRestart = restarted.statuses(contextA, handleA)
        assertTrue(statusesAfterRestart.any { it.envelopeId == queued.envelopeId && it.state == "delivered" })
        assertTrue(statusesAfterRestart.any { it.envelopeId == second.envelopeId && it.state == "read" })

        // Wipe removes every candidate file and both Keystore aliases.
        val wiped = restarted.wipeAll(contextA)
        assertTrue("wipe failed", wiped)
        assertTrue(dirA.walkTopDown().none { it.isFile && it.name.startsWith("ss_secure_text_") })
        assertFalse(MlsKeystore(keyAliasA).hasKey())
        assertFalse(MlsKeystore(tokenKeyAliasA).hasKey())
        assertFalse(restarted.hasToken(contextA, handleA))
    }
}
