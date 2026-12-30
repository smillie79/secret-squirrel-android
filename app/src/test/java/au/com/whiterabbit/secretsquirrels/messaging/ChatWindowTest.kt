package au.com.whiterabbit.secretsquirrels.messaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWindowTest {
    @Test fun newestAreShownAndEarlierOnesArriveWithoutLosingYourPlace() {
        val window = ChatWindow()
        val chat = (1..350).toList()
        assertEquals((251..350).toList(), window.of("a", chat))
        assertNull(window.takePlace())
        assertTrue(window.hasEarlier(chat.size))

        window.showEarlier(chat.size)
        assertEquals((51..350).toList(), window.of("a", chat))
        assertEquals("251 is still where you were", 200, window.takePlace())
        assertNull("only once", window.takePlace())

        window.showEarlier(chat.size)
        assertEquals(chat, window.of("a", chat))
        assertEquals(50, window.takePlace())
        assertFalse(window.hasEarlier(chat.size))
    }

    @Test fun shortChatsAreWholeAndEachChatStartsAtTheNewest() {
        val window = ChatWindow()
        assertEquals(listOf(1, 2), window.of("a", listOf(1, 2)))
        assertFalse(window.hasEarlier(2))
        val long = (1..900).toList()
        window.of("b", long)
        window.showEarlier(long.size)
        assertEquals(300, window.of("b", long).size)
        window.of("a", long)
        assertEquals(100, window.of("b", long).size)
        assertNull(window.takePlace())
    }
}
