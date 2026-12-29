package au.com.whiterabbit.secretsquirrels

import org.junit.Assert.assertEquals
import org.junit.Test

class PinWaitTest {
    private val wait = PinWait(failures = 7, waitMs = 120_000, since = 1_000_000, boot = 3)

    @Test
    fun itRunsDownWhileThePhoneIsOn() {
        assertEquals(120_000, wait.left(1_000_000, 3).waitMs)
        assertEquals(20_000, wait.left(1_100_000, 3).waitMs)
        assertEquals(0, wait.left(9_000_000, 3).waitMs)
        assertEquals("checked often", 60_000, wait.left(1_020_000, 3).left(1_060_000, 3).waitMs)
    }

    @Test
    fun restartingThePhoneDoesNotSkipIt() {
        assertEquals("only the time since the restart counts", 115_000, wait.left(5_000, 4).waitMs)
        assertEquals("again and again", 110_000, wait.left(5_000, 4).left(5_000, 5).waitMs)
        assertEquals("and it still ends", 0, wait.left(5_000, 4).left(120_000, 4).waitMs)
        assertEquals(7, wait.left(5_000, 4).failures)
    }

    @Test
    fun aPhoneThatWillNotCountRestartsNeverGivesTimeAway() {
        val unknown = PinWait(failures = 7, waitMs = 120_000, since = 1_000_000, boot = 0)
        assertEquals("restarted", 115_000, unknown.left(5_000, 0).waitMs)
        assertEquals("restarted, or not: at most what really passed", 20_000, unknown.left(1_100_000, 0).waitMs)
    }

    @Test
    fun aWaitThatIsOverStaysOver() {
        assertEquals(0, wait.left(9_000_000, 3).left(5_000, 4).waitMs)
    }
}
