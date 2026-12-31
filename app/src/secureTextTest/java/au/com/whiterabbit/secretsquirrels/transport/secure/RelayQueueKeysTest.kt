package au.com.whiterabbit.secretsquirrels.transport.secure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayQueueKeysTest {
    private val epochKey = ByteArray(32) { (it * 7 + 3).toByte() }
    private val alice = "a".repeat(64)
    private val bob = "b".repeat(64)

    @Test
    fun windowsAreWholeDaysAndQueueIdsRotateEachDay() {
        assertEquals(0L, RelayQueueKeys.windowOf(0L))
        assertEquals(0L, RelayQueueKeys.windowOf(RelayQueueKeys.WINDOW_MS - 1))
        assertEquals(1L, RelayQueueKeys.windowOf(RelayQueueKeys.WINDOW_MS))
        val dir = RelayQueueKeys.directionSecret(epochKey, alice, bob, "group-1")
        val day1 = RelayQueueKeys.queueId(dir, 10)
        val day2 = RelayQueueKeys.queueId(dir, 11)
        assertEquals(32, day1.length)
        assertTrue(Regex("^[0-9a-f]{32}$").matches(day1))
        assertNotEquals(day1, day2)
        val token = RelayQueueKeys.readToken(dir, 10)
        assertEquals(64, token.length)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(token))
        assertEquals(day1, RelayQueueKeys.queueId(dir, 10))
        assertEquals(token, RelayQueueKeys.readToken(dir, 10))
        assertNotEquals(day1, token.take(32))
    }

    @Test
    fun directionGroupAndEpochAreDomainSeparated() {
        val ab = RelayQueueKeys.directionSecret(epochKey, alice, bob, "group-1")
        val ba = RelayQueueKeys.directionSecret(epochKey, bob, alice, "group-1")
        val otherGroup = RelayQueueKeys.directionSecret(epochKey, alice, bob, "group-2")
        val otherEpoch = RelayQueueKeys.directionSecret(
            epochKey.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
            alice, bob, "group-1"
        )
        assertFalse(ab.contentEquals(ba))
        assertFalse(ab.contentEquals(otherGroup))
        assertFalse(ab.contentEquals(otherEpoch))
        assertNotEquals(RelayQueueKeys.queueId(ab, 42), RelayQueueKeys.queueId(ba, 42))
        assertNotEquals(RelayQueueKeys.queueId(ab, 42), RelayQueueKeys.queueId(otherEpoch, 42))
    }

    @Test
    fun fingerprintsAreNormalisedButGroupIdsAreExact() {
        val upper = RelayQueueKeys.directionSecret(epochKey, alice.uppercase(), bob.uppercase(), "group-1")
        val lower = RelayQueueKeys.directionSecret(epochKey, alice, bob, "group-1")
        assertTrue(upper.contentEquals(lower))
        assertFalse(
            RelayQueueKeys.directionSecret(epochKey, alice, bob, "group-1")
                .contentEquals(RelayQueueKeys.directionSecret(epochKey, alice, bob, "Group-1"))
        )
    }
}
