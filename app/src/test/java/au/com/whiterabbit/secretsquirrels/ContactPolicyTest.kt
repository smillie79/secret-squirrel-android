package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPolicyTest {
    private val oldFp = "ab".repeat(32)
    private val newFp = "cd".repeat(32)

    @Test
    fun directoryAndNearbyContactsNeverStartAsFriends() {
        for (via in listOf("directory", "nearby", "handle")) {
            val contact = ContactPolicy.newDiscoveredContact(
                handle = "#pinkelephant",
                displayName = "Ian",
                avatar = "ss_shadow",
                fingerprint = oldFp,
                discoveredVia = via,
            )
            assertFalse("$via discovery must not grant friend status", contact.isFriend)
            assertFalse("$via discovery must not count as invite admission", contact.invited)
            assertTrue(contact.localOnly)
            assertEquals(oldFp, contact.fingerprint)
        }
    }

    @Test
    fun inviteWithinOwnFlowIsInvitedButNotAFriend() {
        val contact = ContactPolicy.newDiscoveredContact(
            handle = "#pinkelephant",
            displayName = "",
            avatar = "ss_pip",
            fingerprint = oldFp,
            discoveredVia = "invite",
            invited = true,
        )
        assertFalse(contact.isFriend)
        assertTrue(contact.invited)
    }

    @Test
    fun verifiedContactKeySwapViaInviteIsDetectedAndDowngraded() {
        val contact = Contact(
            handle = "#pinkelephant",
            displayName = "Ian",
            fingerprint = oldFp,
            verified = true,
            profileSigned = true,
            isFriend = true,
        )
        assertTrue(ContactPolicy.changesSavedKey(contact, newFp))
        val changed = ContactPolicy.applyFingerprint(contact, newFp, profileSigned = false)
        assertTrue(changed)
        assertEquals(newFp, contact.fingerprint)
        assertTrue(contact.keyChanged)
        assertFalse("a swapped key must lose verified status", contact.verified)
        assertFalse("an invite link is not a signed profile", contact.profileSigned)
    }

    @Test
    fun sameInviteFingerprintDoesNotRaiseKeyChangeWarning() {
        val contact = Contact(
            handle = "#pinkelephant",
            fingerprint = oldFp,
            verified = true,
            profileSigned = true,
            isFriend = true,
        )
        assertFalse(ContactPolicy.changesSavedKey(contact, oldFp))
        val changed = ContactPolicy.applyFingerprint(contact, oldFp, profileSigned = true)
        assertFalse(changed)
        assertFalse(contact.keyChanged)
        assertTrue(contact.verified)
        assertTrue(contact.profileSigned)
    }

    @Test
    fun signedDirectoryRefreshPreservesVerifiedWhenKeyMatches() {
        val contact = Contact(
            handle = "#pinkelephant",
            fingerprint = oldFp,
            verified = true,
            profileSigned = false,
            isFriend = true,
        )
        val changed = ContactPolicy.applyFingerprint(contact, oldFp, profileSigned = true)
        assertFalse(changed)
        assertTrue(contact.verified)
        assertTrue(contact.profileSigned)
        assertFalse(contact.keyChanged)
    }

    @Test
    fun verifiedBeforeFirstMessageLosesShieldWhenNewMlsKeyArrives() {
        val contact = Contact(
            handle = "#pinkelephant",
            fingerprint = oldFp,
            verified = true,
            profileSigned = true,
            isFriend = true,
        )
        val changed = ContactPolicy.applySecureTextFingerprint(contact, newFp)
        assertTrue("new unchecked MLS key must flag a key change", changed)
        assertTrue(contact.secureTextPaired)
        assertEquals(newFp, contact.secureTextFingerprint)
        assertFalse("shield must not survive an unchecked key", contact.verified)
        assertTrue(contact.keyChanged)
    }

    @Test
    fun verifiedMlsKeyChangeDropsShieldAndSameKeyKeepsIt() {
        val contact = Contact(
            handle = "#pinkelephant",
            fingerprint = oldFp,
            secureTextPaired = true,
            secureTextFingerprint = oldFp,
            verified = true,
            isFriend = true,
        )
        assertFalse(ContactPolicy.applySecureTextFingerprint(contact, oldFp))
        assertTrue(contact.verified)
        assertFalse(contact.keyChanged)

        assertTrue(ContactPolicy.applySecureTextFingerprint(contact, newFp))
        assertFalse(contact.verified)
        assertTrue(contact.keyChanged)
        assertEquals(newFp, contact.secureTextFingerprint)
    }

    @Test
    fun firstMlsPairingForUnverifiedContactDoesNotClaimKeyChange() {
        val contact = Contact(
            handle = "#pinkelephant",
            fingerprint = oldFp,
            verified = false,
            isFriend = true,
        )
        assertFalse(ContactPolicy.applySecureTextFingerprint(contact, newFp))
        assertTrue(contact.secureTextPaired)
        assertFalse(contact.verified)
        assertFalse(contact.keyChanged)
    }

    @Test
    fun nothingIsSentToAChangedKeyUntilTheUserSaysItIsThem() {
        val contact = Contact(handle = "#mum", secureTextFingerprint = oldFp, secureTextPaired = true, verified = true)
        assertFalse(ContactPolicy.askBeforeSending(contact))
        ContactPolicy.applySecureTextFingerprint(contact, newFp)
        assertTrue(ContactPolicy.askBeforeSending(contact))
        ContactPolicy.acceptChangedKey(contact)
        assertFalse(ContactPolicy.askBeforeSending(contact))
        assertFalse("saying it is them does not earn the shield", contact.verified)
    }

    @Test
    fun inviteMessageKeyIsRememberedForTheFirstChat() {
        val contact = Contact(handle = "#mum")
        assertFalse(ContactPolicy.applyInviteMessageKey(contact, newFp))
        assertEquals(newFp, contact.secureTextFingerprint)
        assertFalse(contact.secureTextPaired)
        // The relay then offers a different key.
        ContactPolicy.applySecureTextFingerprint(contact, oldFp)
        assertTrue(ContactPolicy.askBeforeSending(contact))
    }

    @Test
    fun inviteNeverReplacesTheKeyOfAChatInUse() {
        val contact = Contact(handle = "#mum", secureTextFingerprint = oldFp, secureTextPaired = true, verified = true)
        assertFalse(ContactPolicy.applyInviteMessageKey(contact, oldFp))
        assertTrue(contact.verified)
        assertFalse(ContactPolicy.applyInviteMessageKey(contact, "short"))
        assertTrue(ContactPolicy.applyInviteMessageKey(contact, newFp))
        assertEquals(oldFp, contact.secureTextFingerprint)
        assertTrue(ContactPolicy.askBeforeSending(contact))
        assertFalse(contact.verified)
    }
}
