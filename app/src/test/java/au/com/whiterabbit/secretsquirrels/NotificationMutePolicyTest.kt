package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.notifications.NotificationMutePolicy
import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationMutePolicyTest {
    private fun direct(from: String) = SecureTextInbound("e1", from, "hello")
    private fun group(id: String) = SecureTextInbound("e2", "#someone", "hello", groupId = id)

    @Test
    fun directChatsAreMutedByHandle() {
        val muted = listOf(NotificationMutePolicy.directKey("#BlueOtter"))
        assertEquals("#blueotter", muted.single())
        assertTrue(NotificationMutePolicy.isMuted(direct("#BLUEOTTER"), muted))
        assertFalse(NotificationMutePolicy.isMuted(direct("#pinkelephant"), muted))
    }

    @Test
    fun groupChatsAreMutedByGroupIdNotSender() {
        val gid = "ab".repeat(32)
        val muted = listOf(NotificationMutePolicy.groupKey(gid))
        assertTrue(NotificationMutePolicy.isMuted(group(gid.uppercase()), muted))
        assertFalse(NotificationMutePolicy.isMuted(group("cd".repeat(32)), muted))
        // A direct message from the same member must not inherit a group mute.
        assertFalse(NotificationMutePolicy.isMuted(direct("#someone"), muted))
    }

    @Test
    fun malformedOrUnsafeMuteKeysAreDropped() {
        val keys = listOf(
            "#blueotter",
            "#BlueOtter",
            "group:" + "AB".repeat(32),
            "group:not-hex",
            "not-a-handle",
            "#ab",
            "#" + "a".repeat(33),
            "group:",
            ""
        )
        assertEquals(
            listOf("#blueotter", "group:" + "ab".repeat(32)),
            NotificationMutePolicy.normalise(keys)
        )
    }
}
