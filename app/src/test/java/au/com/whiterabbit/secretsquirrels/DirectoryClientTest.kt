package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64

class DirectoryClientTest {
    private val fingerprint = "ab".repeat(32)

    private fun identity() = Identity(
        handle = "#pinkelephant",
        displayName = "Ian",
        avatar = "ss_shadow",
        fingerprint = fingerprint,
        phone = "+61 400 000 001",
        email = "ian@example.com",
    )

    @Test
    fun profileOnlyIncludesOptedInFields() {
        val settings = SettingsState(discoverName = false, discoverPhone = false, discoverEmail = false)
        val request = DirectoryClient.buildProfileRequest(identity(), settings)
        assertEquals("#pinkelephant", request.handle)
        assertEquals("", request.displayName)
        assertEquals("", request.phone)
        assertEquals("", request.email)
        assertFalse(request.discoverName)
        assertFalse(request.discoverPhone)
        assertFalse(request.discoverEmail)
        assertEquals("ss_shadow", request.avatar)
    }

    @Test
    fun profileIncludesSwitchedOnFieldsAndNeverUploadsPhotoAvatar() {
        val id = identity().copy(avatarMediaId = "media-id")
        val settings = SettingsState(discoverName = true, discoverPhone = true, discoverEmail = true)
        val request = DirectoryClient.buildProfileRequest(id, settings)
        assertEquals("Ian", request.displayName)
        assertEquals("+61 400 000 001", request.phone)
        assertEquals("ian@example.com", request.email)
        assertTrue(request.discoverName)
        assertTrue(request.discoverPhone)
        assertTrue(request.discoverEmail)
        assertEquals("", request.avatar)
    }

    @Test
    fun canonicalStringMatchesServerOrder() {
        val request = DirectoryClient.ProfileRequest(
            handle = "#pinkelephant",
            displayName = "Ian",
            fingerprint = fingerprint,
            publicKey = "PUB",
            discoverName = true,
            discoverPhone = false,
            discoverEmail = true,
            phone = "",
            email = "ian@example.com",
            avatar = "ss_shadow",
        )
        assertEquals(
            listOf(
                "ss-profile-v1",
                "#pinkelephant",
                "Ian",
                fingerprint,
                "PUB",
                "1",
                "0",
                "1",
                "",
                "ian@example.com",
                "ss_shadow",
            ).joinToString("\n"),
            request.canonical()
        )
    }

    @Test
    fun searchResultsAreSanitised() {
        val body = """
            {"results":[
              {"handle":"#PinkElephant","display_name":"  Ian  ","fingerprint":"$fingerprint","avatar":"ss_shadow","match":"name"},
              {"handle":"#bluebadger","display_name":"Blue","fingerprint":"${"cd".repeat(32)}","avatar":"evil_avatar","match":"handle"},
              {"handle":"bad handle","display_name":"No","fingerprint":"$fingerprint","avatar":"ss_pip","match":"name"},
              {"handle":"#shortfp","display_name":"No","fingerprint":"abcd","avatar":"ss_pip","match":"name"}
            ]}
        """.trimIndent()
        val results = DirectoryClient.parseSearchResults(body)
        assertEquals(2, results.size)
        assertEquals("#pinkelephant", results[0].handle)
        assertEquals("Ian", results[0].displayName)
        assertEquals("ss_shadow", results[0].safeAvatar())
        assertEquals("#bluebadger", results[1].handle)
        assertEquals("ss_pip", results[1].safeAvatar())
    }

    @Test
    fun emptySearchResultsParse() {
        assertTrue(DirectoryClient.parseSearchResults("{\"results\":[]}").isEmpty())
        assertTrue(DirectoryClient.parseSearchResults("{}").isEmpty())
    }

    @Test
    fun publicCardCanonicalMatchesServerOrder() {
        assertEquals(
            listOf("ss-card-v1", "#pinkelephant", "Ian", fingerprint, "PUB", "ss_shadow").joinToString("\n"),
            DirectoryClient.publicCardCanonical("#pinkelephant", "Ian", fingerprint, "PUB", "ss_shadow")
        )
    }

    @Test
    fun signedPublicCardVerifiesAndTamperingIsRejected() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        val fp = MessageDigest.getInstance("SHA-256")
            .digest(pair.public.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val card = DirectoryClient.publicCardCanonical("#pinkelephant", "Ian", fp, publicKey, "ss_shadow")
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(card.toByteArray(Charsets.UTF_8))
        }
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        assertTrue(DirectoryClient.verifyPublicCard("#pinkelephant", "Ian", fp, publicKey, "ss_shadow", signature))
        assertFalse(DirectoryClient.verifyPublicCard("#pinkelephant", "Mallory", fp, publicKey, "ss_shadow", signature))
        assertFalse(DirectoryClient.verifyPublicCard("#pinkelephant", "Ian", fingerprint, publicKey, "ss_shadow", signature))
    }

    @Test
    fun parseSearchResultsDropsInvalidCardsAndMarksLegacyUnverified() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        val fp = MessageDigest.getInstance("SHA-256")
            .digest(pair.public.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val card = DirectoryClient.publicCardCanonical("#pinkelephant", "Ian", fp, publicKey, "ss_shadow")
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(card.toByteArray(Charsets.UTF_8))
        }
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        val body = JSONObject().put(
            "results",
            JSONArray()
                .put(
                    JSONObject()
                        .put("handle", "#pinkelephant")
                        .put("display_name", "Ian")
                        .put("fingerprint", fp)
                        .put("avatar", "ss_shadow")
                        .put("match", "handle")
                        .put("public_key", publicKey)
                        .put("public_signature", signature)
                )
                .put(
                    JSONObject()
                        .put("handle", "#tampered")
                        .put("display_name", "Mallory")
                        .put("fingerprint", fp)
                        .put("avatar", "ss_shadow")
                        .put("match", "name")
                        .put("public_key", publicKey)
                        .put("public_signature", signature)
                )
                .put(
                    JSONObject()
                        .put("handle", "#legacy")
                        .put("display_name", "Legacy")
                        .put("fingerprint", "cd".repeat(32))
                        .put("avatar", "ss_pip")
                        .put("match", "name")
                        .put("public_key", "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAElegacy")
                        .put("public_signature", "")
                )
        ).toString()
        val results = DirectoryClient.parseSearchResults(body)
        assertEquals(2, results.size)
        assertEquals("#pinkelephant", results[0].handle)
        assertTrue(results[0].cardVerified)
        assertEquals("#legacy", results[1].handle)
        assertFalse(results[1].cardVerified)
    }

    @Test
    fun signedResultWithPhotoAvatarIsVerifiedUsingRawBlankAvatar() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        val fp = MessageDigest.getInstance("SHA-256")
            .digest(pair.public.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        // A photo avatar is represented by an empty string in the signed public card.
        val card = DirectoryClient.publicCardCanonical("#pinkelephant", "Ian", fp, publicKey, "")
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(card.toByteArray(Charsets.UTF_8))
        }
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        val body = JSONObject().put(
            "results",
            JSONArray().put(
                JSONObject()
                    .put("handle", "#pinkelephant")
                    .put("display_name", "Ian")
                    .put("fingerprint", fp)
                    .put("avatar", "")
                    .put("match", "handle")
                    .put("public_key", publicKey)
                    .put("public_signature", signature)
            )
        ).toString()
        val results = DirectoryClient.parseSearchResults(body)
        assertEquals(1, results.size)
        assertTrue("photo-avatar signed card must not be dropped", results[0].cardVerified)
        assertEquals("", results[0].avatar)
        assertEquals("ss_pip", results[0].safeAvatar())
    }

    @Test
    fun registerResponseDistinguishesHandleCollision() {
        assertEquals(
            DirectoryRegisterResult.REGISTERED,
            DirectoryClient.parseRegisterResponse(200, "{\"ok\":true}")
        )
        assertEquals(
            DirectoryRegisterResult.HANDLE_TAKEN,
            DirectoryClient.parseRegisterResponse(409, "{\"error\":\"handle_taken\"}")
        )
        assertEquals(
            DirectoryRegisterResult.FAILED,
            DirectoryClient.parseRegisterResponse(409, "{\"error\":\"other\"}")
        )
        assertEquals(
            DirectoryRegisterResult.FAILED,
            DirectoryClient.parseRegisterResponse(503, "{\"error\":\"server_error\"}")
        )
    }

    @Test
    fun unregisterCanonicalSupportsHandleAndKeyOnlyForms() {
        assertEquals(
            "ss-unregister-v1\n#pinkelephant\n$fingerprint\nPUB",
            DirectoryClient.unregisterCanonical("#PinkElephant", fingerprint, "PUB")
        )
        assertEquals(
            "ss-unregister-v2\n$fingerprint\nPUB",
            DirectoryClient.unregisterCanonical("", fingerprint, "PUB")
        )
    }

    @Test
    fun unregisterResponseDistinguishesRemovedAbsentUnconfirmedAndUnavailable() {
        assertEquals(
            DirectoryUnregisterResult.REMOVED,
            DirectoryClient.parseUnregisterResponse(200, "{\"ok\":true,\"deleted\":1}")
        )
        assertEquals(
            DirectoryUnregisterResult.ALREADY_ABSENT,
            DirectoryClient.parseUnregisterResponse(200, "{\"ok\":true,\"deleted\":0}")
        )
        assertEquals(
            DirectoryUnregisterResult.UNCONFIRMED,
            DirectoryClient.parseUnregisterResponse(200, "{\"ok\":true}")
        )
        assertEquals(
            DirectoryUnregisterResult.UNCONFIRMED,
            DirectoryClient.parseUnregisterResponse(200, "not json")
        )
        assertEquals(
            DirectoryUnregisterResult.UNCONFIRMED,
            DirectoryClient.parseUnregisterResponse(401, "{\"error\":\"bad_signature\"}")
        )
        assertEquals(
            DirectoryUnregisterResult.UNAVAILABLE,
            DirectoryClient.parseUnregisterResponse(503, "{\"error\":\"server_error\"}")
        )
        assertEquals(
            DirectoryUnregisterResult.UNAVAILABLE,
            DirectoryClient.parseUnregisterResponse(429, "{\"error\":\"rate_limited\"}")
        )
    }
}
