package au.com.whiterabbit.secretsquirrels.town

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TownTest {
    private val key = "A".repeat(43)

    @Test
    fun aCodeSurvivesTheTrip() {
        val town = Town("Aurukun & friends", "192.168.8.1:8470", key)
        assertEquals(town, Town.parse(town.link()))
        assertEquals(town, Town.parse("  " + town.link() + "\n"))
    }

    @Test
    fun aBoxOutOnTheInternetIsRefused() {
        for (at in listOf("8.8.8.8:443", "172.32.0.1:8470", "192.169.0.1:8470", "11.0.0.1:8470", "127.0.0.1:8470",
            "relay.example.com:8470", "10.0.0.256:8470", "10.0.0.1:99999", "10.0.0.1", "10.0.0.1:8470/x", "010.0.0.1:8470@evil:1")) {
            assertNull(at, Town.parse(Town("Town", at, key).link()))
        }
        for (at in listOf("10.0.0.1:8470", "172.16.0.9:8470", "192.168.1.1:443")) {
            assertTrue(at, Town.parse(Town("Town", at, key).link()) != null)
        }
    }

    @Test
    fun brokenCodesAreRefused() {
        assertFalse(Town.isLink("ss://verify?handle=%23mum"))
        assertNull(Town.parse(Town("Town", "10.0.0.1:8470", "A".repeat(42)).link()))
        assertNull(Town.parse(Town("   ", "10.0.0.1:8470", key).link()))
        assertNull(Town.parse(Town("x".repeat(41), "10.0.0.1:8470", key).link()))
        assertNull(Town.parse("ss://town?name=A&name=B&at=10.0.0.1:8470&key=$key"))
        assertNull(Town.parse("ss://town?name=%zz&at=10.0.0.1:8470&key=$key"))
        assertNull(Town.parse("ss://town?"))
    }

    @Test
    fun aNameCannotHideLettersOrLines() {
        assertEquals("Aurukun", Town.parse("ss://town?name=Auru%E2%80%AEkun%0A&at=10.0.0.1:8470&key=$key")?.name)
    }
}
