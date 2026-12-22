package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Manual two-instance (two-emulator or emulator+device) Nearby test over a host UDP bridge.
 * Skipped during normal connected runs unless -e ssRole responder|requester is supplied.
 *
 * Emulator A (responder) must have `adb -s <serial> emu redir add udp:47821:47821`.
 * Emulator B (requester) reaches it at the emulator host alias 10.0.2.2:47821.
 */
@RunWith(AndroidJUnit4::class)
class NearbyTwoDeviceBridgeTest {
    private val role: String? =
        InstrumentationRegistry.getArguments().getString("ssRole")

    @Test
    fun responderRole() {
        assumeTrue("manual bridge responder role only", role == "responder")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IdentityKeyStore.createFresh()
        val fingerprint = IdentityKeyStore.publicFingerprint()!!
        val publicKey = IdentityKeyStore.publicKeyBase64()!!
        val peer = NearbyPeer("#pinkelephant", "Ian", fingerprint, "ss_shadow", publicKey)
        val approved = CountDownLatch(1)
        NearbyDiscovery.localProfile = peer
        NearbyDiscovery.onRevealRequested = { request ->
            approved.countDown()
            NearbyDiscovery.approveReveal(request.requestId)
        }
        try {
            NearbyDiscovery.startResponder(context)
            assertTrue(
                "timed out waiting for a bridged reveal request",
                approved.await(45, TimeUnit.SECONDS),
            )
            // Give the encrypted response time to leave the emulator bridge.
            Thread.sleep(2_000)
        } finally {
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.onRevealRequested = null
            NearbyDiscovery.localProfile = null
            IdentityKeyStore.deleteKey()
        }
    }

    @Test
    fun requesterRole() {
        assumeTrue("manual bridge requester role only", role == "requester")
        val host = InetAddress.getByName("10.0.2.2")
        val probeNonce = NearbyWire.newId()
        val probeText = NearbyWire.buildProbe(probeNonce).toByteArray(Charsets.UTF_8)
        val socket = DatagramSocket().apply { soTimeout = 5_000 }
        val hello = try {
            socket.send(DatagramPacket(probeText, probeText.size, host, NearbyWire.PORT))
            val buffer = ByteArray(NearbyWire.MAX_PACKET)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            NearbyWire.parseHello(
                JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8)),
                probeNonce,
            )
        } finally {
            socket.close()
        }
        assertTrue("no hello from bridged responder", hello != null)
        val advertiser = NearbyAdvertiser(
            id = hello!!.id,
            challenge = hello.challenge,
            address = host,
            port = NearbyWire.PORT,
        )
        val outcome = NearbyDiscovery.requestReveal(advertiser, 15_000L)
        assertTrue("expected encrypted reveal, got $outcome", outcome is NearbyRevealOutcome.Revealed)
        val peer = (outcome as NearbyRevealOutcome.Revealed).peer
        assertEquals("#pinkelephant", peer.handle)
        assertEquals("Ian", peer.displayName)
        assertTrue("identity public key missing", peer.publicKey.isNotBlank())
        assertEquals(64, peer.fingerprint.length)
    }
}
