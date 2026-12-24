package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.deletion.LocalWipeResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureTextModelTest {
    private val fingerprint = "0123456789abcdef".repeat(4)

    @Test
    fun contactAndMessageSecureFieldsRoundTripWithSafeDefaults() {
        val contact = Contact(
            handle = "#secureotter",
            secureTextPaired = true,
            secureTextFingerprint = fingerprint
        )
        val restoredContact = Contact.fromJson(JSONObject(contact.toJson().toString()))
        assertTrue(restoredContact.secureTextPaired)
        assertEquals(fingerprint, restoredContact.secureTextFingerprint)

        val legacyContact = Contact.fromJson(JSONObject().put("handle", "#oldotter"))
        assertFalse(legacyContact.secureTextPaired)
        assertEquals("", legacyContact.secureTextFingerprint)

        val message = Message(
            text = "hello",
            outgoing = true,
            state = "relay_accepted",
            secureRef = "a".repeat(64)
        )
        val restoredMessage = Message.fromJson(JSONObject(message.toJson().toString()))
        assertEquals("relay_accepted", restoredMessage.state)
        assertEquals("a".repeat(64), restoredMessage.secureRef)

        val legacyMessage = Message.fromJson(JSONObject().put("text", "old"))
        assertEquals("", legacyMessage.secureRef)
        assertEquals("local", legacyMessage.state)
    }

    @Test
    fun localWipeRequiresVerifiedSecureTextRemoval() {
        val complete = LocalWipeResult(
            vaultFilesRemoved = true,
            mediaRemoved = true,
            unreadableVaultRemoved = true,
            unreadableMediaRemoved = true,
            pinAttemptsRemoved = true,
            lockPrefsRemoved = true,
            tempRemoved = true,
            identityKeyAbsent = true,
            vaultKeyAbsent = true,
            pendingMarkerCleared = true,
        )
        assertTrue(complete.success)
        assertTrue(complete.failedItems.isEmpty())

        val secureTextLeft = complete.copy(secureTextRemoved = false)
        assertFalse(secureTextLeft.success)
        assertTrue(secureTextLeft.failedItems.contains("secure text data"))
    }
}
