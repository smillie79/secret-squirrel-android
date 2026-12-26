package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class NearbyDiscoveryTest {
    private val fingerprint = "ab".repeat(32)

    private fun ecKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

    private fun peerFor(pair: KeyPair, handle: String = "#pinkelephant", name: String = "Ian"): NearbyPeer {
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        val fp = MessageDigest.getInstance("SHA-256")
            .digest(pair.public.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return NearbyPeer(handle, name, fp, "ss_shadow", publicKey)
    }

    private fun signer(pair: KeyPair): (ByteArray) -> String = { data ->
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(data)
        Base64.getEncoder().encodeToString(signer.sign())
    }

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
    fun settingsKeepNearbySwitchAndPendingSyncFlag() {
        val settings = SettingsState(discoverNearby = true, directorySyncPending = true)
        val restored = SettingsState.fromJson(JSONObject(settings.toJson().toString()))
        assertTrue(restored.discoverNearby)
        assertTrue(restored.directorySyncPending)
    }

    @Test
    fun oldProbeAndRequestVersionsAreRejected() {
        for (version in listOf(1, 2)) {
            val oldProbe = JSONObject()
                .put("t", NearbyWire.TYPE_PROBE)
                .put("v", version)
                .put("nonce", NearbyWire.newId())
            assertNull(NearbyWire.parseProbe(oldProbe))
        }
        val oldRequest = JSONObject()
            .put("t", NearbyWire.TYPE_REQUEST)
            .put("v", 2)
            .put("to", NearbyWire.newId())
            .put("challenge", NearbyWire.newId())
            .put("from", NearbyWire.newId())
            .put("nonce", NearbyWire.newId())
        assertNull(NearbyWire.parseRevealRequest(oldRequest))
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
    fun revealRequestCarriesRequesterEphemeralKeyAndValidatesIt() {
        val toId = NearbyWire.newId()
        val challenge = NearbyWire.newId()
        val fromId = NearbyWire.newId()
        val fromNonce = NearbyWire.newId()
        val requester = NearbyCrypto.newEphemeralKey()
        val requestJson = JSONObject(
            NearbyWire.buildRevealRequest(
                toId,
                challenge,
                fromId,
                fromNonce,
                requester.publicKeyBase64,
            )
        )
        val request = NearbyWire.parseRevealRequest(requestJson)
        assertEquals(toId, request?.toId)
        assertEquals(challenge, request?.challenge)
        assertEquals(fromId, request?.fromId)
        assertEquals(fromNonce, request?.fromNonce)
        assertEquals(requester.publicKeyBase64, request?.ephemeralPublicKey)
        assertNull(
            NearbyWire.parseRevealRequest(
                JSONObject(requestJson.toString()).put("eph", "not-a-key")
            )
        )
        assertNull(
            NearbyWire.parseRevealRequest(
                JSONObject(requestJson.toString()).put("eph", "")
            )
        )
    }

    @Test
    fun approvedRevealIsEncryptedSignedAndBoundToRequester() {
        val responder = ecKeyPair()
        // Long canary avoids a random base64 ciphertext containing a short name like "Ian".
        val peer = peerFor(responder, name = "Zx9Qv7Lm2Kp4Rt8Yc3")
        val requester = NearbyCrypto.newEphemeralKey()
        val toId = NearbyWire.newId()
        val nonce = NearbyWire.newId()

        val revealText = NearbyWire.buildReveal(
            peer,
            toId,
            nonce,
            requester.publicKeyBase64,
            signer(responder),
        )
        assertTrue(revealText != null)
        val envelope = revealText!!
        // No permanent identity fields appear in plaintext on the wire.
        assertFalse(envelope.contains(peer.handle))
        assertFalse(envelope.contains(peer.displayName))
        assertFalse(envelope.contains(peer.fingerprint))
        assertFalse(envelope.contains(peer.publicKey))

        val parsed = NearbyWire.openReveal(
            JSONObject(envelope),
            toId,
            nonce,
            requester,
        )
        assertEquals(peer, parsed)

        // Bound to the requester's nonce and ephemeral key.
        assertNull(NearbyWire.openReveal(JSONObject(envelope), toId, NearbyWire.newId(), requester))
        assertNull(
            NearbyWire.openReveal(
                JSONObject(envelope),
                toId,
                nonce,
                NearbyCrypto.newEphemeralKey(),
            )
        )

        // Tampered ciphertext fails GCM authentication.
        val tampered = JSONObject(envelope)
        val ciphertext = NearbyCrypto.b64d(tampered.getString("ct"))
        ciphertext[0] = (ciphertext[0].toInt() xor 0x01).toByte()
        tampered.put("ct", NearbyCrypto.b64(ciphertext))
        assertNull(NearbyWire.openReveal(tampered, toId, nonce, requester))

        // A response signed by a different identity key is rejected even though it
        // decrypts with the same requester key.
        val wrongSigner = NearbyWire.buildReveal(
            peer,
            toId,
            nonce,
            requester.publicKeyBase64,
            signer(ecKeyPair()),
        )
        assertTrue(wrongSigner != null)
        assertNull(NearbyWire.openReveal(JSONObject(wrongSigner!!), toId, nonce, requester))
    }

    @Test
    fun declineBindsToEphemeralIds() {
        val fromId = NearbyWire.newId()
        val fromNonce = NearbyWire.newId()
        val decline = JSONObject(NearbyWire.buildDecline(fromId, fromNonce))
        assertTrue(NearbyWire.parseDecline(decline, fromId, fromNonce))
        assertFalse(NearbyWire.parseDecline(decline, fromId, NearbyWire.newId()))
    }

    @Test
    fun wireTypesAndPayloadAreVersioned() {
        val responder = ecKeyPair()
        val peer = peerFor(responder)
        val json = JSONObject(peer.toJson().toString())
        assertEquals("ss-nearby-peer", json.getString("t"))
        assertEquals(3, json.getInt("v"))
        assertNull(NearbyPeer.parse(JSONObject().put("t", "ss-nearby-peer").put("v", 1)))
        assertNull(NearbyPeer.parse(JSONObject().put("t", "ss-nearby-reveal").put("v", 2)))
    }
}
