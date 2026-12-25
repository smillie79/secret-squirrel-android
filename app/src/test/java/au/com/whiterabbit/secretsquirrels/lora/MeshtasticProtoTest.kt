package au.com.whiterabbit.secretsquirrels.lora

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MeshtasticProtoTest {

    @Test
    fun parseFromRadioExtractsPrivateAppPayloadAndSkipsOtherFields() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        // FromRadio { id = 1, packet = MeshPacket{ from, decoded=Data{portnum=256, payload}, id }, my_info = junk }
        val data = vField(1, 256) + bField(2, payload)
        val mesh = f32Field(1, 0x12345678) + bField(4, data) + f32Field(6, 42)
        val fromRadio = vField(1, 1) + bField(2, mesh) + bField(3, byteArrayOf(9, 9, 9))
        val out = MeshtasticProto.parseFromRadio(fromRadio)
        assertEquals(1, out.size)
        assertEquals(0x12345678, out[0].from)
        assertEquals(256, out[0].portnum)
        assertArrayEquals(payload, out[0].payload)
    }

    @Test
    fun parseFromRadioIgnoresMessagesWithoutDecodedPacket() {
        // A config_complete_id FromRadio (field 7) and a node_info (field 4) must not crash.
        val fromRadio = vField(7, 99) + bField(4, byteArrayOf(0x10, 0x05))
        assertTrue(MeshtasticProto.parseFromRadio(fromRadio).isEmpty())
    }

    @Test
    fun encodeToRadioPacketMatchesExpectedWireBytes() {
        val payload = byteArrayOf(7, 8)
        val bytes = MeshtasticProto.encodeToRadioPacket(
            payload = payload,
            packetId = 0x01020304,
            to = MeshtasticProto.BROADCAST,
            channel = 0,
            portnum = MeshtasticProto.PORT_PRIVATE_APP,
            hopLimit = 3,
            wantAck = false
        )
        val data = vField(1, 256) + bField(2, payload)
        val mesh = f32Field(2, -1) + bField(4, data) + f32Field(6, 0x01020304) + vField(9, 3)
        val expected = bField(1, mesh)
        assertArrayEquals(expected, bytes)
    }

    @Test
    fun encodeWantConfigUsesFieldThree() {
        assertArrayEquals(byteArrayOf(0x18, 0x05), MeshtasticProto.encodeWantConfig(5))
    }

    // ---- minimal protobuf writers for building test vectors ---------------------------

    private fun varint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value.toLong() and 0xFFFFFFFFL
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return out.toByteArray()
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun tag(field: Int, wire: Int): ByteArray = varint((field shl 3) or wire)

    private fun vField(field: Int, value: Int): ByteArray = tag(field, 0) + varint(value)

    private fun bField(field: Int, value: ByteArray): ByteArray =
        tag(field, 2) + varint(value.size) + value

    private fun f32Field(field: Int, value: Int): ByteArray =
        tag(field, 5) + byteArrayOf(
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 24) and 0xFF).toByte()
        )
}
