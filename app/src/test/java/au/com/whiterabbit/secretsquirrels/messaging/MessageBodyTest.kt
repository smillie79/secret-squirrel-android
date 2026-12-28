package au.com.whiterabbit.secretsquirrels.messaging

import au.com.whiterabbit.secretsquirrels.attachments.FileTicket
import au.com.whiterabbit.secretsquirrels.attachments.SharedFile
import au.com.whiterabbit.secretsquirrels.calling.CallSignal
import au.com.whiterabbit.secretsquirrels.calling.SdpPack
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageBodyTest {
    private val photo = ByteArray(500_000) { (it * 31 % 251).toByte() }
    private fun lock(name: String = "Creek.jpg") = SharedFile.lock(photo, MsgKind.PHOTO, name, "image/jpeg", 0)

    @Test
    fun ordinaryWordsStayOrdinary() {
        for (text in listOf("Come and get me", "", "{\"t\":\"file\"}", "two\nlines")) {
            assertEquals(MessageBody.Words(text), MessageBody.parse(text))
        }
    }

    @Test
    fun aFileGoesInPartsAndOpensOnlyWithItsTicket() {
        val locked = lock()
        val parts = (0 until locked.ticket.parts).map { SharedFile.part(locked.bytes, it) }
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.size <= SharedFile.PART_BYTES })
        val ticket = (MessageBody.parse(MessageBody.file(locked.ticket)) as MessageBody.File).ticket
        assertEquals(locked.ticket, ticket)
        val joined = parts.reduce { a, b -> a + b }
        assertArrayEquals(photo, SharedFile.unlock(ticket, joined))
        // One changed bit, a missing end, or somebody else's ticket: nothing opens.
        assertNull(SharedFile.unlock(ticket, joined.copyOf().also { it[99] = (it[99].toInt() xor 1).toByte() }))
        assertNull(SharedFile.unlock(ticket, joined.copyOf(joined.size - 1)))
        assertNull(SharedFile.unlock(lock().ticket, joined))
        assertNull(SharedFile.unlock(ticket.copy(id = "0".repeat(32)), joined))
    }

    @Test
    fun theBiggestFileFitsTheServersLimit() {
        assertTrue(SharedFile.partsFor(SharedFile.MAX_BYTES + SharedFile.OVERHEAD) <= 110)
    }

    @Test
    fun ticketsFromAChangedAppAreRefusedAndNamesAreMadeSafe() {
        val good = lock("../../etc/\u202Egpj.exe").ticket
        assertEquals("etcgpj.exe", good.name)
        assertEquals(good, FileTicket.fromJson(good.toJson()))
        for (bad in listOf(
            good.copy(id = "../../secret"), good.copy(size = SharedFile.MAX_BYTES + 1), good.copy(size = 0),
            good.copy(parts = 99), good.copy(key = "AAAA"), good.copy(kind = MsgKind.SYSTEM), good.copy(kind = MsgKind.CALL)
        )) assertNull(bad.toString(), FileTicket.fromJson(bad.toJson()))
        assertEquals("application/octet-stream", FileTicket.fromJson(good.copy(mime = "x\ny").toJson())!!.mime)
    }

    /** The sample came from Chrome, which runs the same call engine as the app. */
    @Test
    fun wholeCallDetailsFitInOneMessage() {
        val sdp = checkNotNull(javaClass.getResource("/call-offer.sdp")).readText()
        val signal = CallSignal(CallSignal.Step.OFFER, "ab".repeat(16), 5L, true, sdp)
        val text = MessageBody.call(signal)
        assertTrue("${text.toByteArray().size} bytes", text.toByteArray().size < 2_600)
        val back = (MessageBody.parse(text) as MessageBody.Call).signal
        assertEquals(signal.copy(sdp = SdpPack.slim(sdp)), back)
        assertEquals("slimming twice changes nothing", back.sdp, SdpPack.slim(back.sdp))
        for (needed in listOf("a=fingerprint:", "a=ice-ufrag:", "a=ice-pwd:", "a=candidate:", "opus/48000/2", "VP8/90000", "a=sctp-port:")) {
            assertTrue(needed, needed in back.sdp)
        }
    }

    @Test
    fun damagedCallDetailsAreIgnored() {
        assertNull(SdpPack.unpack("not base64!"))
        assertNull(SdpPack.unpack("AAAA"))
        assertNull(SdpPack.unpack(SdpPack.pack("v=0\r\n" + "a=x\r\n".repeat(20_000))))
        assertNull(SdpPack.unpack(SdpPack.pack("hello")))
        val end = CallSignal(CallSignal.Step.END, "ab".repeat(16), 5L, reason = "busy")
        assertEquals(end, CallSignal.fromJson(end.toJson()))
        assertNull(CallSignal.fromJson(end.copy(step = CallSignal.Step.OFFER).toJson()))
        assertTrue(MessageBody.parse(MessageBody.call(end).replace("\"end\"", "\"party\"")) is MessageBody.Words)
    }
}
