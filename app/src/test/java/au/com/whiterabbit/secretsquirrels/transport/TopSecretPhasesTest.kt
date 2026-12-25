package au.com.whiterabbit.secretsquirrels.transport

import org.junit.Assert.assertEquals
import org.junit.Test

class TopSecretPhasesTest {

    @Test
    fun mapsTorServiceStatusStrings() {
        assertEquals(TopSecretPhases.Phase.STARTING, TopSecretPhases.forStatus("STARTING"))
        assertEquals(TopSecretPhases.Phase.ON, TopSecretPhases.forStatus("ON"))
        assertEquals(TopSecretPhases.Phase.CIRCUIT, TopSecretPhases.forStatus("CIRCUIT_ESTABLISHED"))
        assertEquals(TopSecretPhases.Phase.OFF, TopSecretPhases.forStatus("STOPPING"))
        assertEquals(TopSecretPhases.Phase.OFF, TopSecretPhases.forStatus("OFF"))
        assertEquals(TopSecretPhases.Phase.ERROR, TopSecretPhases.forStatus(null))
        assertEquals(TopSecretPhases.Phase.ERROR, TopSecretPhases.forStatus("something-else"))
    }

    @Test
    fun labelsAreHumanReadable() {
        assertEquals("Top Secret is off.", TopSecretPhases.label(TopSecretPhases.Phase.OFF))
        assertEquals("Connected to Tor.", TopSecretPhases.label(TopSecretPhases.Phase.ON))
        assertEquals(
            "Connected through Tor — circuit established.",
            TopSecretPhases.label(TopSecretPhases.Phase.CIRCUIT)
        )
    }
}
