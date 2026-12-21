package au.com.whiterabbit.secretsquirrels

import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
