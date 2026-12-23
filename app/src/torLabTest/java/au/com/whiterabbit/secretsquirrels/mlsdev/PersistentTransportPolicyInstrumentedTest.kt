package au.com.whiterabbit.secretsquirrels.mlsdev

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersistentTransportPolicyInstrumentedTest {
    private val tokenA = "a".repeat(64)
    private val tokenB = "b".repeat(64)
    private val msNanos = 1_000_000L

    @Test
    fun sessionKeysSeparateRouteRoleIdentityAndToken() {
        val base = PersistentTransportPolicy.sessionKey(Route.Mode.TOR, "#lab-a", "epoch:101", tokenA)
        assertEquals(base, PersistentTransportPolicy.sessionKey(Route.Mode.TOR, "#lab-a", "epoch:101", tokenA))
        assertNotEquals(base, PersistentTransportPolicy.sessionKey(Route.Mode.DIRECT, "#lab-a", "epoch:101", tokenA))
        assertNotEquals(base, PersistentTransportPolicy.sessionKey(Route.Mode.TOR, "#lab-b", "epoch:101", tokenA))
        assertNotEquals(base, PersistentTransportPolicy.sessionKey(Route.Mode.TOR, "#lab-a", "epoch:102", tokenA))
        assertNotEquals(base, PersistentTransportPolicy.sessionKey(Route.Mode.TOR, "#lab-a", "epoch:101", tokenB))
        assertEquals(64, base.tokenHash.length)
        assertFalse(base.tokenHash.contains(tokenA))
        assertTrue(base.tokenHash.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun invalidTokensAreRejected() {
        try {
            PersistentTransportPolicy.sessionKey(Route.Mode.TOR, "#lab-a", "epoch:101", "not-a-token")
            throw AssertionError("invalid token accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun reuseRespectsIdleAndMaximumLifetimeBounds() {
        val opened = 1_000_000_000_000L
        val idle = PersistentTransportPolicy.IDLE_TIMEOUT_MS * msNanos
        val maxAge = PersistentTransportPolicy.MAX_CONNECTION_AGE_MS * msNanos
        assertTrue(PersistentTransportPolicy.canReuse(opened + msNanos, opened, opened))
        assertTrue(PersistentTransportPolicy.canReuse(opened + idle, opened, opened))
        assertFalse(PersistentTransportPolicy.canReuse(opened + idle + msNanos, opened, opened))

        val last = opened + 60_000 * msNanos
        assertTrue(PersistentTransportPolicy.canReuse(last + idle, opened, last))
        assertFalse(PersistentTransportPolicy.canReuse(last + idle + msNanos, opened, last))
        assertFalse(PersistentTransportPolicy.canReuse(opened + maxAge + msNanos, opened, opened + maxAge))
    }

    @Test
    fun idleTimeoutOverrideIsScopedAndResetsToDefault() {
        val opened = 1_000_000_000_000L
        val after45s = opened + 45_000 * msNanos
        try {
            assertEquals(PersistentTransportPolicy.IDLE_TIMEOUT_MS, PersistentTransportPolicy.idleTimeoutMs())
            PersistentTransportPolicy.setIdleTimeoutForTest(60_000L)
            assertEquals(60_000L, PersistentTransportPolicy.idleTimeoutMs())
            assertTrue(
                PersistentTransportPolicy.canReuse(
                    after45s, opened, opened, PersistentTransportPolicy.idleTimeoutMs()
                )
            )
            PersistentTransportPolicy.setIdleTimeoutForTest(30_000L)
            assertFalse(
                PersistentTransportPolicy.canReuse(
                    after45s, opened, opened, PersistentTransportPolicy.idleTimeoutMs()
                )
            )
        } finally {
            PersistentTransportPolicy.resetIdleTimeoutForTest()
        }
        assertEquals(PersistentTransportPolicy.IDLE_TIMEOUT_MS, PersistentTransportPolicy.idleTimeoutMs())
    }
}
