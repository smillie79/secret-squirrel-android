package au.com.whiterabbit.secretsquirrels.lora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoraRoutingGuideTest {
    @Test fun meshCoreIsDescribedAsACompanionThatDoesNotRelay() {
        val guide = LoraRoutingGuide.forKind(LoraRadio.KIND_MESHCORE)
        assertEquals("MeshCore companion", guide.title)
        assertTrue(guide.body.contains("not a repeater"))
        assertTrue(guide.body.contains("does not forward"))
        assertTrue(guide.body.contains("finds a path"))
    }

    @Test fun meshtasticShowsItsRelayAndBatteryTradeOff() {
        val guide = LoraRoutingGuide.forKind(LoraRadio.KIND_MESHTASTIC)
        assertEquals("Meshtastic mesh", guide.title)
        assertTrue(guide.body.contains("relay for each other"))
        assertTrue(guide.body.contains("battery"))
    }

    @Test fun unknownOrDisconnectedRadioExplainsBothModes() {
        val guide = LoraRoutingGuide.forKind("")
        assertEquals("LoRa routing", guide.title)
        assertTrue(guide.body.contains("Meshtastic"))
        assertTrue(guide.body.contains("MeshCore"))
        assertEquals(guide, LoraRoutingGuide.forKind("something-else"))
    }
}
