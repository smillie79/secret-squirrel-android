package au.com.whiterabbit.secretsquirrels.calling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPathsTest {
    private val sdp = listOf(
        "v=0", "o=- 1 2 IN IP4 127.0.0.1", "s=-", "t=0 0", "m=audio 40000 UDP/TLS/RTP/SAVPF 111", "c=IN IP4 203.0.113.9",
        "a=rtcp:40001 IN IP4 203.0.113.9",
        "a=candidate:1 1 udp 2122260223 192.168.8.23 40000 typ host generation 0 network-id 1",
        "a=candidate:2 1 udp 2122194687 203.0.113.9 40001 typ host generation 0",
        "a=candidate:3 1 udp 2122129151 2001:db8::7 40002 typ host generation 0",
        "a=candidate:4 1 udp 1686052607 203.0.113.9 40003 typ srflx raddr 192.168.8.23 rport 40000",
        "a=candidate:5 1 udp 41885439 198.51.100.4 50000 typ relay raddr 203.0.113.9 rport 40003",
        "a=candidate:6 1 udp 2122063615 100.72.1.2 40004 typ host",
        "a=candidate:7 1 udp 2122063615 192.168.8.23.example.com 40004 typ host",
        "a=candidate:8 1 udp 2122063615 10.1.2.3 40004 typ host raddr 203.0.113.9 rport 1",
        "a=ice-ufrag:abcd", "a=fingerprint:sha-256 AA:BB", ""
    ).joinToString("\r\n")

    @Test
    fun onlyAddressesInsideTheBuildingAreLeft() {
        val kept = LocalPaths.only(sdp)
        assertEquals(1, kept.lines().count { it.startsWith("a=candidate:") })
        assertTrue(kept.contains("192.168.8.23 40000 typ host"))
        for (public in listOf("203.0.113.9", "198.51.100.4", "2001:db8", "100.72", "example.com")) assertFalse(public, kept.contains(public))
        assertTrue(kept.contains("a=ice-ufrag:abcd\r\n") && kept.contains("a=fingerprint:sha-256 AA:BB\r\n"))
        assertEquals(kept, LocalPaths.only(kept))
    }

    @Test
    fun whatCountsAsPrivate() {
        for (yes in listOf("10.0.0.1", "172.16.0.1", "172.31.255.1", "192.168.0.1")) assertTrue(yes, LocalPaths.isPrivate(yes))
        for (no in listOf("172.15.0.1", "172.32.0.1", "192.169.0.1", "169.254.1.1", "8.8.8.8", "10.0.0", "10.0.0.256", "10.0.0.1x", "", "fd00::1")) {
            assertFalse(no, LocalPaths.isPrivate(no))
        }
    }
}
