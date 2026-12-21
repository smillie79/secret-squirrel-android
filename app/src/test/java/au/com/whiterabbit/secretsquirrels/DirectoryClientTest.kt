package au.com.whiterabbit.secretsquirrels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
