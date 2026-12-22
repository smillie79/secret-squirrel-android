package au.com.whiterabbit.secretsquirrels

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class HandleClaimPolicyTest {
    @Test
    fun collisionRetrySuffixesHandleWithinCap() {
        val random = SecureRandom()
        val next = HandleClaimPolicy.nextHandle("#pinkelephant", 0, random)
        assertNotNull(next)
        assertTrue(Regex("^#pinkelephant[1-9][0-9]$").matches(next!!))
        assertTrue(Handles.isValid(next))
        assertNull(HandleClaimPolicy.nextHandle("#pinkelephant", HandleClaimPolicy.MAX_RETRIES, random))
    }

    @Test
    fun maximumLengthHandleFallsBackToFreshGeneratedHandle() {
        val current = "#" + "a".repeat(32)
        val next = HandleClaimPolicy.nextHandle(current, 1, SecureRandom())
        assertNotNull(next)
        assertTrue(Handles.isValid(next!!))
    }
}
