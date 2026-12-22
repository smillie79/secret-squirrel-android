package au.com.whiterabbit.secretsquirrels

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

@RunWith(AndroidJUnit4::class)
class NearbyRevealInstrumentedTest {
    @Test
    fun approvedRevealUsesKeystoreSignatureAndEncryptedProtocol() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IdentityKeyStore.createFresh()
        val fingerprint = IdentityKeyStore.publicFingerprint()!!
        val publicKey = IdentityKeyStore.publicKeyBase64()!!
        val peer = NearbyPeer("#pinkelephant", "Ian", fingerprint, "ss_shadow", publicKey)

        NearbyDiscovery.localProfile = peer
        NearbyDiscovery.allowLocalProbeForTest = true
        NearbyDiscovery.onRevealRequested = { request ->
            NearbyDiscovery.approveReveal(request.requestId)
        }
        try {
            NearbyDiscovery.startResponder(context)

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
            assertTrue("responder did not return a hello", hello != null)

            val advertiser = NearbyAdvertiser(
                id = hello!!.id,
                challenge = hello.challenge,
                address = InetAddress.getByName("127.0.0.1"),
                port = NearbyWire.PORT,
            )
            val outcome = NearbyDiscovery.requestReveal(advertiser, 10_000L)
            assertTrue(
                "expected encrypted reveal, got $outcome",
                outcome is NearbyRevealOutcome.Revealed,
            )
            val revealed = (outcome as NearbyRevealOutcome.Revealed).peer
            assertEquals(peer.handle, revealed.handle)
            assertEquals(peer.fingerprint, revealed.fingerprint)
            assertEquals(peer.publicKey, revealed.publicKey)
        } finally {
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.allowLocalProbeForTest = false
            NearbyDiscovery.onRevealRequested = null
            NearbyDiscovery.localProfile = null
            IdentityKeyStore.deleteKey()
        }
    }
}
