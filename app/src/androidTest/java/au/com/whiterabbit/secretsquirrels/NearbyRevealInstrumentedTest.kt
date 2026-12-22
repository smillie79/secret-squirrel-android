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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

@RunWith(AndroidJUnit4::class)
class NearbyRevealInstrumentedTest {
    private fun probeLocalResponder(): NearbyAdvertiser {
        val probeNonce = NearbyWire.newId()
        val probeText = NearbyWire.buildProbe(probeNonce).toByteArray(Charsets.UTF_8)
        val probeSocket = DatagramSocket().apply { soTimeout = 3000 }
        val hello = try {
            probeSocket.send(
                DatagramPacket(
                    probeText,
                    probeText.size,
                    InetAddress.getByName("127.0.0.1"),
                    NearbyWire.PORT,
                )
            )
            val buffer = ByteArray(NearbyWire.MAX_PACKET)
            val packet = DatagramPacket(buffer, buffer.size)
            probeSocket.receive(packet)
            NearbyWire.parseHello(
                JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8)),
                probeNonce,
            )
        } finally {
            probeSocket.close()
        }
        assertNotNull("responder did not return a hello", hello)
        return NearbyAdvertiser(
            id = hello!!.id,
            challenge = hello.challenge,
            address = InetAddress.getByName("127.0.0.1"),
            port = NearbyWire.PORT,
        )
    }

    private fun withLocalResponder(
        onRevealRequested: (NearbyRevealRequest) -> Unit,
        body: (NearbyPeer) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IdentityKeyStore.createFresh()
        val fingerprint = IdentityKeyStore.publicFingerprint()!!
        val publicKey = IdentityKeyStore.publicKeyBase64()!!
        val peer = NearbyPeer("#pinkelephant", "Ian", fingerprint, "ss_shadow", publicKey)

        NearbyDiscovery.localProfile = peer
        NearbyDiscovery.allowLocalProbeForTest = true
        NearbyDiscovery.onRevealRequested = onRevealRequested
        try {
            NearbyDiscovery.startResponder(context)
            body(peer)
        } finally {
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.allowLocalProbeForTest = false
            NearbyDiscovery.onRevealRequested = null
            NearbyDiscovery.localProfile = null
            IdentityKeyStore.deleteKey()
        }
    }

    @Test
    fun approvedRevealUsesKeystoreSignatureAndEncryptedProtocol() {
        withLocalResponder({ request ->
            NearbyDiscovery.approveReveal(request.requestId)
        }) { peer ->
            val advertiser = probeLocalResponder()
            val outcome = NearbyDiscovery.requestReveal(advertiser, 10_000L)
            assertTrue(
                "expected encrypted reveal, got $outcome",
                outcome is NearbyRevealOutcome.Revealed,
            )
            val revealed = (outcome as NearbyRevealOutcome.Revealed).peer
            assertEquals(peer.handle, revealed.handle)
            assertEquals(peer.fingerprint, revealed.fingerprint)
            assertEquals(peer.publicKey, revealed.publicKey)
        }
    }

    @Test
    fun declinedRevealReturnsDeclinedWithoutSharingIdentity() {
        withLocalResponder({ request ->
            NearbyDiscovery.denyReveal(request.requestId)
        }) { _ ->
            val advertiser = probeLocalResponder()
            val outcome = NearbyDiscovery.requestReveal(advertiser, 10_000L)
            assertEquals(NearbyRevealOutcome.Declined, outcome)
        }
    }

    @Test
    fun unansweredRevealTimesOut() {
        withLocalResponder({ _ -> }) { _ ->
            val advertiser = probeLocalResponder()
            val outcome = NearbyDiscovery.requestReveal(advertiser, 750L)
            assertEquals(NearbyRevealOutcome.TimedOut, outcome)
        }
    }
}
