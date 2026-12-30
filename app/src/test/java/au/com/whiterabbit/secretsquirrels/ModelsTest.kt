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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class ModelsTest {
    @Test
    fun handleGeneratorProducesValidCanonicalHandles() {
        val random = SecureRandom()
        repeat(40) {
            val handle = Handles.generate(random)
            assertTrue(handle.startsWith("#"))
            assertEquals(handle, Handles.canonical(handle))
            assertTrue(Handles.isValid(handle))
        }
    }

    @Test
    fun handleCanonicalisationAcceptsBareAndUppercaseAndRejectsBadInput() {
        assertEquals("#pinkelephant", Handles.canonical("PinkElephant"))
        assertEquals("#pinkelephant", Handles.canonical(" #PinkElephant "))
        assertEquals("#pinkelephant47", Handles.canonical("#pinkelephant47"))
        assertNull(Handles.canonical("ab"))
        assertNull(Handles.canonical("#pink elephant"))
        assertNull(Handles.canonical("#pink_elephant"))
        assertNull(Handles.canonical(""))
    }

    @Test
    fun displayNameReservedAndLengthRules() {
        assertNull(Handles.validateDisplayName("Ian Smillie"))
        assertNull(Handles.validateDisplayName(""))
        assertNotNull(Handles.validateDisplayName("Secret Squirrel"))
        assertNotNull(Handles.validateDisplayName("admin"))
        assertNotNull(Handles.validateDisplayName("a".repeat(41)))
    }

    @Test
    fun phoneAndEmailValidation() {
        assertTrue(Handles.isValidPhone(""))
        assertTrue(Handles.isValidPhone("+61 400 000 000"))
        assertTrue(Handles.isValidPhone("(07) 4000 0000"))
        assertFalse(Handles.isValidPhone("abc"))
        assertFalse(Handles.isValidPhone("123"))
        assertTrue(Handles.isValidEmail(""))
        assertTrue(Handles.isValidEmail("ian@white-rabbit.com.au"))
        assertFalse(Handles.isValidEmail("not-an-email"))
        assertFalse(Handles.isValidEmail("a@b"))
    }

    @Test
    fun inviteRoundTripPreservesHandleAndFingerprint() {
        val fp = "ab".repeat(32)
        val encoded = Invites.encode("#pinkelephant", fp)
        val parsed = Invites.parse(encoded)
        assertNotNull(parsed)
        assertEquals("#pinkelephant", parsed!!.handle)
        assertEquals(fp, parsed.fingerprint)
        assertEquals("#pinkelephant", Invites.parse("PinkElephant")!!.handle)
        assertNull(Invites.parse("https://example.com/invite?handle=#pinkelephant"))
        assertNull(Invites.parse("ss://invite?handle=!!bad&fp=abcd"))
        assertNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=xyz"))
    }

    @Test
    fun inviteTokensRoundTripAndExpire() {
        val fp = "ab".repeat(32)
        val token = Invites.newToken()
        assertTrue(Regex("^[0-9a-f]{32}$").matches(token))
        val expiresAt = 2_000_000_000_000L
        val parsed = Invites.parse(Invites.encode("#pinkelephant", fp, token, expiresAt))
        assertNotNull(parsed)
        assertEquals(token, parsed!!.token)
        assertEquals(expiresAt, parsed.expiresAt)
        assertFalse(parsed.isExpired(expiresAt - 1))
        assertTrue(parsed.isExpired(expiresAt + 1))
        // Token and expiry must be provided together, with a full-length token.
        assertNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=$fp&inv=short&exp=$expiresAt"))
        assertNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=$fp&inv=$token"))
        assertNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=$fp&exp=$expiresAt"))
    }

    @Test
    fun friendsOnlyRequiresFriendOrInviteUnlessOff() {
        assertTrue(ConnectionPolicy.canConnect(friendsOnly = true, isFriend = true, invited = false, blocked = false))
        assertTrue(ConnectionPolicy.canConnect(friendsOnly = true, isFriend = false, invited = true, blocked = false))
        assertFalse(ConnectionPolicy.canConnect(friendsOnly = true, isFriend = false, invited = false, blocked = false))
        assertTrue(ConnectionPolicy.canConnect(friendsOnly = false, isFriend = false, invited = false, blocked = false))
        assertFalse(ConnectionPolicy.canConnect(friendsOnly = false, isFriend = true, invited = true, blocked = true))
    }

    @Test
    fun safetyNumberIsSixtyDigitsStableAndSameForBothPeople() {
        val alice = "ab".repeat(32)
        val bob = "cd".repeat(32)
        val digits = SafetyNumbers.digits(alice, "#pinkelephant", bob, "#bluebadger")
        assertNotNull(digits)
        assertEquals(60, digits!!.length)
        assertTrue(digits.all { it.isDigit() })
        assertEquals(digits, SafetyNumbers.digits(alice, "#pinkelephant", bob, "#bluebadger"))
        // Both people see the same number.
        assertEquals(digits, SafetyNumbers.digits(bob, "#bluebadger", alice, "#pinkelephant"))
        assertEquals(12, SafetyNumbers.grouped(digits).split(" ").size)
        // The two halves are independent, not one hash repeated.
        assertTrue(digits.substring(0, 30) != digits.substring(30))
    }

    @Test
    fun safetyNumberChangesWhenEitherKeyChangesAndNeedsFullFingerprints() {
        val alice = "ab".repeat(32)
        val bob = "cd".repeat(32)
        val base = SafetyNumbers.digits(alice, "#pinkelephant", bob, "#bluebadger")
        assertTrue(base != SafetyNumbers.digits("ac".repeat(32), "#pinkelephant", bob, "#bluebadger"))
        assertTrue(base != SafetyNumbers.digits(alice, "#pinkelephant", "ce".repeat(32), "#bluebadger"))
        assertNull(SafetyNumbers.digits(alice, "#pinkelephant", "cd".repeat(8), "#bluebadger"))
        assertNull(SafetyNumbers.digits("", "#pinkelephant", bob, "#bluebadger"))
    }

    @Test
    fun safetyNumberDigitsAreRoughlyUniform() {
        val counts = IntArray(10)
        val random = SecureRandom()
        repeat(200) {
            val fp = ByteArray(32).also { b -> random.nextBytes(b) }.joinToString("") { "%02x".format(it) }
            SafetyNumbers.partyDigits(fp, "#h").forEach { counts[it - '0']++ }
        }
        // 6000 digits: each value should land near 600; the old byte-mod-10 scheme skewed 0–5 up.
        counts.forEach { assertTrue("digit counts $it", it in 450..750) }
    }

    @Test
    fun invitesRejectShortFingerprints() {
        assertNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=" + "ab".repeat(8)))
        assertNotNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=" + "ab".repeat(32)))
    }

    @Test
    fun handleWordListHasNoDuplicatesAndSuffixWorks() {
        assertEquals(Handles.WORDS.size, Handles.WORDS.toSet().size)
        assertEquals(Handles.WORDS.size * Handles.WORDS.size, Handles.combinations())
        val random = SecureRandom()
        repeat(40) {
            val suffixed = Handles.withSuffix(Handles.generate(random), random)
            assertTrue(Regex("^#[a-z]+[1-9][0-9]$").matches(suffixed))
            assertTrue(Handles.isValid(suffixed))
        }
    }

    @Test
    fun disappearingPurgeRemovesExpiredMessagesAcrossChatsAndReturnsMedia() {
        val now = 10_000_000L
        val timed = Chat(id = "c1", disappearingSeconds = 3600, messages = mutableListOf(
            Message(id = "old", text = "old", timestamp = now - 3_601_000L, secureRef = "ref-old"),
            Message(id = "oldPhoto", kind = MsgKind.PHOTO, mediaId = "m1", timestamp = now - 4_000_000L, secureRef = "ref-photo"),
            Message(id = "sys", kind = MsgKind.SYSTEM, text = "timer on", timestamp = now - 9_000_000L),
            Message(id = "new", text = "new", timestamp = now - 60_000L, secureRef = "ref-new")
        ))
        val untimed = Chat(id = "c2", messages = mutableListOf(Message(id = "keep", timestamp = 0L)))
        val data = VaultData(chats = mutableListOf(timed, untimed))
        val purge = Disappearing.purgeExpired(data, now)
        assertEquals(2, purge.removed)
        assertEquals(listOf("m1"), purge.mediaIds)
        assertEquals(setOf("c1"), purge.chatIds)
        assertEquals(listOf("ref-old", "ref-photo"), purge.secureRefs)
        assertEquals(listOf("sys", "new"), timed.messages.map { it.id })
        assertEquals(listOf("keep"), untimed.messages.map { it.id })
        assertEquals(0, Disappearing.purgeExpired(data, now).removed)
    }

    @Test
    fun pinHashIsSaltedAndVerifiesOnlyCorrectPin() {
        val salt = PinHasher.newSalt()
        val otherSalt = PinHasher.newSalt()
        assertFalse(salt == otherSalt)
        val hash = PinHasher.hash("123456", salt)
        assertTrue(PinHasher.verify("123456", salt, hash))
        assertFalse(PinHasher.verify("654321", salt, hash))
        assertFalse(PinHasher.verify("123456", otherSalt, hash))
    }

    @Test
    fun vaultRoundTripsThroughJson() {
        val data = VaultData(
            identity = Identity(handle = "#pinkelephant", displayName = "Ian", avatar = "ss_shadow", fingerprint = "ab".repeat(32), phone = "+61 400 000 000", email = "ian@example.com", createdAt = 123L, avatarMediaId = "avatar-media"),
            settings = SettingsState(onboardingDone = true, appLockEnabled = true, pinSalt = "salt", pinHash = "hash", discoverName = true, friendsOnly = false),
            contacts = mutableListOf(Contact(handle = "#blueotter", displayName = "Blue", verified = true, avatarMediaId = "contact-media", platform = "comsend", isFriend = false, invited = true)),
            chats = mutableListOf(
                Chat(
                    contactId = "c1",
                    disappearingSeconds = 3600,
                    messages = mutableListOf(
                        Message(kind = MsgKind.TEXT, text = "Hello", outgoing = true),
                        Message(kind = MsgKind.VOICE, durationSeconds = 4, outgoing = false),
                        Message(kind = MsgKind.PHOTO, mediaId = "m1", text = "photo")
                    )
                )
            ),
            calls = mutableListOf(CallEntry(contactId = "c1", kind = "voice", durationSeconds = 12)),
            reports = mutableListOf(ReportEntry(contactId = "c1", handle = "#blueotter", reason = "Spam", snapshot = "chat", snapshotMessages = 3)),
            invites = mutableListOf(InviteGrant(token = "cd".repeat(16), createdAt = 1L, expiresAt = 2_000_000_000_000L))
        )
        val json = JSONObject(data.toJson().toString())
        val restored = VaultData.fromJson(json)
        assertEquals("#pinkelephant", restored.identity.handle)
        assertEquals("Ian", restored.identity.displayName)
        assertTrue(restored.settings.appLockEnabled)
        assertTrue(restored.settings.discoverName)
        assertFalse(restored.settings.friendsOnly)
        assertEquals("avatar-media", restored.identity.avatarMediaId)
        assertEquals("#blueotter", restored.contacts[0].handle)
        assertTrue(restored.contacts[0].verified)
        assertEquals("contact-media", restored.contacts[0].avatarMediaId)
        assertEquals("comsend", restored.contacts[0].platform)
        assertTrue(restored.contacts[0].isComsend())
        assertFalse(restored.contacts[0].isFriend)
        assertTrue(restored.contacts[0].invited)
        assertEquals("cd".repeat(16), restored.invites[0].token)
        assertTrue(restored.invites[0].isActive(1_900_000_000_000L))
        assertFalse(restored.invites[0].isActive(2_000_000_000_001L))
        // Existing/low-version vaults without these fields default safely: friends-only on, contacts friends.
        assertTrue(SettingsState.fromJson(JSONObject()).friendsOnly)
        assertTrue(Contact.fromJson(JSONObject()).isFriend)
        assertFalse(Contact.fromJson(JSONObject()).invited)
        assertEquals(3, restored.chats[0].messages.size)
        assertEquals(4, restored.chats[0].messages[1].durationSeconds)
        assertEquals(12, restored.calls[0].durationSeconds)
        assertEquals("Spam", restored.reports[0].reason)
    }

    @Test
    fun contactsAndSettingsSavedWithTheOldComsendFieldsStillOpen() {
        val contact = Contact.fromJson(
            JSONObject().put("displayName", "a@example.com").put("platform", "comsend")
                .put("comsendWarningAcknowledged", true)
        )
        assertTrue(contact.isComsend())
        assertFalse(contact.toJson().has("comsendWarningAcknowledged"))
        val settings = SettingsState.fromJson(JSONObject().put("discoverComsend", true).put("discoverName", true))
        assertTrue(settings.discoverName)
        assertFalse(settings.toJson().has("discoverComsend"))
        assertTrue(OldComsendContact.NOTE.contains("does not connect to Comsend"))
    }

    @Test
    fun policyLinksUseTheSecretSquirrelSite() {
        for (url in listOf(PolicyLinks.HUB, PolicyLinks.TERMS, PolicyLinks.PRIVACY, PolicyLinks.SECURITY)) {
            assertTrue(url.startsWith("https://secret.comsend.com.au/"))
        }
        assertFalse(SettingsState.fromJson(JSONObject()).termsAccepted)
    }

    @Test
    fun exportsIncludeMessagesContactsAndWarning() {
        val contact = Contact(handle = "#blueotter", displayName = "Blue")
        val chat = Chat(
            contactId = contact.id,
            messages = mutableListOf(
                Message(kind = MsgKind.TEXT, text = "Hello there", outgoing = true),
                Message(kind = MsgKind.VOICE, durationSeconds = 65, outgoing = false)
            )
        )
        val transcript = Exports.chatTranscript(contact, chat)
        assertTrue(transcript.contains("#blueotter"))
        assertTrue(transcript.contains("Hello there"))
        assertTrue(transcript.contains("Voice note · 1:05"))
        val vcard = Exports.contactsVCard(listOf(contact))
        assertTrue(vcard.contains("FN:Blue"))
        assertTrue(vcard.contains("NICKNAME:#blueotter"))
        val all = Exports.allChatsTranscript(VaultData(contacts = mutableListOf(contact), chats = mutableListOf(chat)))
        assertTrue(all.contains("not protected"))
    }

    @Test
    fun formattingHelpersAreStable() {
        assertEquals("Off", Formatting.disappearingLabel(0))
        assertEquals("1 day", Formatting.disappearingLabel(86400))
        assertEquals("1:05", Formatting.duration(65))
    }

    @Test
    fun reservedDisplayNamesCatchLookalikesButAllowOrdinaryNames() {
        listOf(
            "Secret Squirrel", "SecretSquirrel", "Secret-Squirrel", "S3cret Squ1rrel",
            "\u0405ecret Squirrel", "Sécret Squirrel", "Secret Squirrel Support", "white rabbit team",
            "Support", "Support Team", "Official Support", "ADMIN", "Trust & Safety"
        ).forEach { assertNotNull("should be reserved: $it", Handles.validateDisplayName(it)) }
        listOf(
            "Secret Santa", "Sam", "Ian", "Supporter", "Teammate", "Stafford", "Helena",
            "Admiral", "Team Squirrel", "Squirrel", ""
        ).forEach { assertNull("should be allowed: $it", Handles.validateDisplayName(it)) }
    }

    @Test
    fun transcriptLinesCannotBeForgedWithNewlines() {
        val contact = Contact(handle = "#bluebadger", displayName = "Bob\nYou")
        val chat = Chat(messages = mutableListOf(
            Message(text = "hi\n[2026-01-01 00:00] You: I owe you money", outgoing = false, timestamp = 0L)
        ))
        val lines = Exports.chatTranscript(contact, chat).lines()
        assertEquals(1, lines.count { it.startsWith("[") && it.contains("] ") && it.contains(": ") })
        assertTrue(lines.any { it.startsWith("    [2026-01-01 00:00] You:") })
        assertTrue(lines.any { it.startsWith("With: Bob You (#bluebadger)") })
    }

    @Test
    fun inviteCarriesTheMessageKeyAndOlderInvitesStillOpen() {
        val fp = "ab".repeat(32)
        val mk = "cd".repeat(32)
        val token = Invites.newToken()
        assertEquals(mk, Invites.parse(Invites.encode("#pinkelephant", fp, token, 5L, mk))!!.messageKey)
        assertEquals("", Invites.parse(Invites.encode("#pinkelephant", fp, token, 5L))!!.messageKey)
        assertNull(Invites.parse("ss://invite?handle=%23pinkelephant&fp=$fp&mk=abcd"))
    }

    @Test
    fun callsHideTheAddressUnlessSomebodyChoseOtherwise() {
        assertTrue(SettingsState().hideCallAddress)
        assertTrue(SettingsState.fromJson(JSONObject()).hideCallAddress)
        assertTrue("damaged", SettingsState.fromJson(JSONObject().put("hideCallAddress", "x")).hideCallAddress)
        // 0.5.0 always wrote the setting down, so everybody already using it keeps what they have.
        assertFalse(SettingsState.fromJson(SettingsState(hideCallAddress = false).toJson()).hideCallAddress)
    }
}
