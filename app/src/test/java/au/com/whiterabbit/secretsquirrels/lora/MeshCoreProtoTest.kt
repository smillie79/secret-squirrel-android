package au.com.whiterabbit.secretsquirrels.lora

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeshCoreProtoTest {

    @Test
    fun appStartHasSevenReservedZeroBytes() {
        val bytes = MeshCoreProto.appStart("SecretSquirrel")
        assertEquals(0x01, bytes[0].toInt() and 0xFF)
        for (i in 1..7) assertEquals(0, bytes[i].toInt())
        assertEquals("SecretSquirrel", String(bytes.copyOfRange(8, bytes.size), Charsets.UTF_8))
    }

    @Test
    fun deviceQueryAndGetNextMessageBytes() {
        assertArrayEquals(byteArrayOf(0x16, 0x03), MeshCoreProto.deviceQuery())
        assertArrayEquals(byteArrayOf(0x0A), MeshCoreProto.getNextMessage())
    }

    @Test
    fun encodeSendChannelDataIsFloodDevDatagram() {
        val payload = byteArrayOf(1, 2, 3)
        val frame = MeshCoreProto.encodeSendChannelData(payload)
        assertArrayEquals(
            byteArrayOf(0x3E, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 1, 2, 3),
            frame
        )
    }

    @Test
    fun encodeRejectsOversizePayload() {
        try {
            MeshCoreProto.encodeSendChannelData(ByteArray(MeshCoreProto.MAX_CHANNEL_DATA + 1))
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun parseChannelDataRecvExtractsPayload() {
        val payload = byteArrayOf(9, 8, 7)
        val frame = byteArrayOf(
            0x1B, 0x00, 0, 0, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            payload.size.toByte(), 9, 8, 7
        )
        val data = MeshCoreProto.parseChannelDataRecv(frame)
        assertEquals(0, data!!.channelIndex)
        assertEquals(MeshCoreProto.DATA_TYPE_DEV, data.dataType)
        assertArrayEquals(payload, data.payload)
    }

    @Test
    fun parseRejectsShortOrWrongType() {
        assertNull(MeshCoreProto.parseChannelDataRecv(ByteArray(5)))
        val wrong = byteArrayOf(0x00, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 1, 9)
        assertNull(MeshCoreProto.parseChannelDataRecv(wrong))
        val truncated = byteArrayOf(0x1B, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 5, 1, 2)
        assertNull(MeshCoreProto.parseChannelDataRecv(truncated))
    }
}
