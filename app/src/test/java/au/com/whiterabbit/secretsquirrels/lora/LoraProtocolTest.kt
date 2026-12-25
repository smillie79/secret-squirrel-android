package au.com.whiterabbit.secretsquirrels.lora

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoraProtocolTest {

    @Test
    fun roundTripSingleFragment() {
        val payload = "hello LoRa".toByteArray()
        val frames = LoraProtocol.fragment(0x01020304, payload)
        assertEquals(1, frames.size)
        val reassembler = LoraProtocol.Reassembler()
        val out = reassembler.accept(frames[0], 1000L)
        assertArrayEquals(payload, out)
    }

    @Test
    fun roundTripMultiFragmentOutOfOrderWithDuplicate() {
        val payload = ByteArray(1000) { (it % 251).toByte() }
        val frames = LoraProtocol.fragment(7, payload)
        assertEquals(7, frames.size) // ceil(1000/160)
        val reassembler = LoraProtocol.Reassembler()
        assertNull(reassembler.accept(frames[3], 10L))
        assertNull(reassembler.accept(frames[3], 11L)) // duplicate fragment ignored
        var result: ByteArray? = null
        for (i in listOf(6, 5, 4, 2, 1, 0)) {
            result = reassembler.accept(frames[i], 20L + i)
            if (i != 0) assertNull(result)
        }
        assertNotNull(result)
        assertArrayEquals(payload, result)
        assertEquals(0, reassembler.pendingCount())
    }

    @Test
    fun rejectsFrameWithBadMagic() {
        val frame = LoraProtocol.fragment(1, "abc".toByteArray())[0]
        frame[0] = 0x00
        assertNull(LoraProtocol.parse(frame))
        assertNull(LoraProtocol.Reassembler().accept(frame, 0L))
    }

    @Test
    fun rejectsTruncatedOrOversizedHeader() {
        assertNull(LoraProtocol.parse(ByteArray(3)))
        val frame = LoraProtocol.fragment(1, "abc".toByteArray())[0]
        frame[9] = 0 // count 0 is invalid
        assertNull(LoraProtocol.parse(frame))
    }

    @Test
    fun expiresUnfinishedMessages() {
        val payload = ByteArray(400) { 1 }
        val frames = LoraProtocol.fragment(5, payload)
        assertTrue(frames.size >= 3)
        val reassembler = LoraProtocol.Reassembler(expiryMs = 1000L)
        assertNull(reassembler.accept(frames[0], 0L))
        assertEquals(1, reassembler.pendingCount())
        // After the expiry window the partial message is dropped.
        assertNull(reassembler.accept(frames[1], 5000L))
        assertEquals(1, reassembler.pendingCount()) // frames[1] starts a fresh partial
    }

    @Test
    fun fragmentsRejectEmptyAndOversizedPayloads() {
        try {
            LoraProtocol.fragment(1, ByteArray(0))
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        try {
            LoraProtocol.fragment(1, ByteArray(LoraProtocol.MAX_PAYLOAD + 1))
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }
}
