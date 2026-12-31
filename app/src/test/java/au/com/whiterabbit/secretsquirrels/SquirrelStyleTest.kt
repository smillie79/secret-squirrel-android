package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.messaging.MsgKind
import au.com.whiterabbit.secretsquirrels.ui.Appearance
import au.com.whiterabbit.secretsquirrels.ui.CharacterStyle
import au.com.whiterabbit.secretsquirrels.ui.SkySignal
import org.junit.Assert.*
import org.junit.Test

class SquirrelStyleTest {
    @Test fun unsetOrUnknownIsFriendlyFullSquirrel() {
        assertEquals(Appearance.FULL, Appearance.parse(null))
        assertEquals(Appearance.FULL, Appearance.parse("unknown"))
        Appearance.entries.forEach { assertEquals(it, Appearance.parse(it.name)) }
    }

    @Test fun onlyAnOutgoingRadioEventShowsTheStar() {
        assertTrue(SkySignal.radio(true, "lora_sent"))
        assertFalse(SkySignal.radio(false, "lora_sent"))
        for (s in listOf("local", "queued", "relay_accepted", "delivered", "read", "wifi_sent", "")) {
            assertFalse(SkySignal.radio(true, s))
        }
    }

    @Test fun wifiNeedsAnExchangeAndExcludesPairing() {
        for (m in listOf("Direct", "Join", "Publish")) {
            assertTrue(SkySignal.wifi(m, true))
            assertFalse(SkySignal.wifi(m, false))
        }
        for (m in listOf("BLE", "PairPublish", "PairJoin", "idle", "Tone", "")) {
            assertFalse(SkySignal.wifi(m, true))
        }
    }

    @Test fun newAvatarKeysSurviveValidation() {
        for (key in listOf("ss_ranger", "ss_rescue")) assertEquals(key, Handles.validAvatar(key))
        assertEquals("ss_pip", Handles.validAvatar("unknown"))
    }

    @Test fun useStructuredTypesOnly() {
        fun role(kind: String, mime: String = "", state: String = "local") =
            CharacterStyle.message(kind, mime, true, state)
        assertEquals(CharacterStyle.PIP, role(MsgKind.TEXT))
        assertEquals(CharacterStyle.RANGER, role(MsgKind.TEXT, state = "lora_sent"))
        assertEquals(CharacterStyle.CHATTER, role(MsgKind.VOICE))
        assertEquals(CharacterStyle.VIX, role(MsgKind.PHOTO))
        assertEquals(CharacterStyle.VIX, role(MsgKind.FILE, "video/mp4"))
        assertEquals(CharacterStyle.PROFESSOR, role(MsgKind.FILE, "application/pdf"))
        assertEquals(CharacterStyle.CHATTER, CharacterStyle.call(false))
        assertEquals(CharacterStyle.VIX, CharacterStyle.call(true))
        assertNull(role(MsgKind.SYSTEM))
        assertNull(role(MsgKind.CALL))
        assertNull(role("unknown"))
    }
}
