package au.com.whiterabbit.secretsquirrels

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyDiscoveryTest {
    private val fingerprint = "ab".repeat(32)

    @Test
    fun peerJsonRoundTrips() {
        val peer = NearbyPeer("#pinkelephant", "Ian", fingerprint, "ss_shadow")
        val parsed = NearbyPeer.parse(JSONObject(peer.toJson().toString()))
        assertEquals(peer, parsed)
    }

    @Test
    fun peerParseRejectsInvalidFingerprintAndSanitisesAvatar() {
        assertNull(
            NearbyPeer.parse(
                JSONObject()
                    .put("t", NearbyPeer.TYPE_PEER)
                    .put("v", NearbyPeer.VERSION)
                    .put("handle", "#pinkelephant")
                    .put("fp", "not-a-fingerprint")
            )
        )
        val parsed = NearbyPeer.parse(
            JSONObject()
                .put("t", NearbyPeer.TYPE_PEER)
                .put("v", NearbyPeer.VERSION)
                .put("handle", "#PinkElephant")
                .put("name", "  Ian  ")
                .put("fp", fingerprint)
                .put("avatar", "not_a_mascot")
        )
        assertEquals("#pinkelephant", parsed?.handle)
        assertEquals("Ian", parsed?.displayName)
        assertEquals("ss_pip", parsed?.safeAvatar())
    }

    @Test
    fun settingsKeepNearbySwitch() {
        val settings = SettingsState(discoverNearby = true)
        val restored = SettingsState.fromJson(JSONObject(settings.toJson().toString()))
        assertTrue(restored.discoverNearby)
    }

    @Test
    fun v1ProbeIsRejected() {
        val old = JSONObject()
            .put("t", NearbyWire.TYPE_PROBE)
            .put("v", 1)
            .put("nonce", NearbyWire.newId())
        assertNull(NearbyWire.parseProbe(old))
    }

    @Test
    fun probeHelloContainsOnlyEphemeralValues() {
        val probeNonce = NearbyWire.newId()
        val probe = JSONObject(NearbyWire.buildProbe(probeNonce))
        assertEquals(probeNonce, NearbyWire.parseProbe(probe))
        val id = NearbyWire.newId()
        val challenge = NearbyWire.newId()
        assertEquals(32, id.length)
        assertEquals(32, challenge.length)
        val helloText = NearbyWire.buildHello(probeNonce, id, challenge)
        val hello = NearbyWire.parseHello(JSONObject(helloText), probeNonce)
        assertEquals(id, hello?.id)
        assertEquals(challenge, hello?.challenge)
        assertNull(NearbyWire.parseHello(JSONObject(helloText), NearbyWire.newId()))
        assertFalse(helloText.contains("handle"))
        assertFalse(helloText.contains("fingerprint"))
        assertFalse(helloText.contains(fingerprint))
        assertFalse(helloText.contains("avatar"))
    }

    @Test
    fun revealRequestAndResponseBindToEphemeralIds() {
        val toId = NearbyWire.newId()
        val challenge = NearbyWire.newId()
        val fromId = NearbyWire.newId()
        val fromNonce = NearbyWire.newId()
        val requestJson = JSONObject(
            NearbyWire.buildRevealRequest(toId, challenge, fromId, fromNonce)
        )
        val request = NearbyWire.parseRevealRequest(requestJson)
        assertEquals(toId, request?.toId)
        assertEquals(challenge, request?.challenge)
        assertEquals(fromId, request?.fromId)
        assertEquals(fromNonce, request?.fromNonce)
        assertNull(NearbyWire.parseRevealRequest(JSONObject().put("t", NearbyWire.TYPE_REQUEST).put("v", 2)))

        val peer = NearbyPeer("#pinkelephant", "Ian", fingerprint, "ss_shadow")
        val revealText = NearbyWire.buildReveal(peer, fromId, fromNonce)
        assertNull(NearbyWire.parseReveal(JSONObject(revealText), NearbyWire.newId(), fromNonce))
        assertNull(NearbyWire.parseReveal(JSONObject(revealText), fromId, NearbyWire.newId()))
        assertEquals(peer, NearbyWire.parseReveal(JSONObject(revealText), fromId, fromNonce))

        val decline = JSONObject(NearbyWire.buildDecline(fromId, fromNonce))
        assertTrue(NearbyWire.parseDecline(decline, fromId, fromNonce))
        assertFalse(NearbyWire.parseDecline(decline, fromId, NearbyWire.newId()))
    }

    @Test
    fun wireTypesAndRevealPayloadAreVersioned() {
        val peer = NearbyPeer("#pinkelephant", "Ian", fingerprint, "ss_shadow")
        val json = JSONObject(peer.toJson().toString())
        assertEquals("ss-nearby-reveal", json.getString("t"))
        assertEquals(2, json.getInt("v"))
        assertNull(NearbyPeer.parse(JSONObject().put("t", "ss-nearby-peer").put("v", 1)))
    }
}
