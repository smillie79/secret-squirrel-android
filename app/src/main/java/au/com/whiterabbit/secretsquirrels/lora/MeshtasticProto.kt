package au.com.whiterabbit.secretsquirrels.lora

import java.io.ByteArrayOutputStream

/**
 * Minimal Meshtastic wire codec for the Secret Squirrel LoRa slice (0.3.3).
 *
 * The phone talks to a Meshtastic-compatible radio (Heltec V4 portable / D5L fixed) over BLE:
 *  - write one ToRadio protobuf per GATT write to the toRadio characteristic
 *  - read one FromRadio protobuf per GATT read from the fromRadio characteristic
 *
 * Only the fields needed to carry an opaque payload are encoded and decoded; every other
 * FromRadio field (config, node info, logs, ...) is skipped by wire type, which keeps us
 * compatible with newer firmware.
 *
 * Field numbers are the published meshtastic mesh.proto interface:
 *   FromRadio: id=1, packet=2, my_info=3, node_info=4, config=5, log_record=6,
 *              config_complete_id=7, rebooted=8, moduleConfig=9, channel=10, ...
 *   ToRadio:   packet=1, peer_info=2, want_config_id=3, disconnect=4, ...
 *   MeshPacket: from=1 (fixed32), to=2 (fixed32), channel=3 (uint32), decoded=4 (Data),
 *               encrypted=5, id=6 (fixed32), hop_limit=9 (uint32), want_ack=10 (bool), ...
 *   Data:      portnum=1 (enum), payload=2 (bytes), ...
 *
 * Nothing in this file touches Android: it is unit tested on the host.
 */
object MeshtasticProto {
    /** PortNum.PRIVATE_APP — opaque application payload. */
    const val PORT_PRIVATE_APP: Int = 256
    const val BROADCAST: Int = -1 // 0xFFFFFFFF: channel broadcast
    const val DEFAULT_HOP_LIMIT: Int = 3

    data class InboundPacket(
        val from: Int,
        val portnum: Int,
        val payload: ByteArray
    )

    /** Builds a ToRadio carrying one MeshPacket with decoded Data{portnum, payload}. */
    fun encodeToRadioPacket(
        payload: ByteArray,
        packetId: Int,
        to: Int = BROADCAST,
        channel: Int = 0,
        portnum: Int = PORT_PRIVATE_APP,
        hopLimit: Int = DEFAULT_HOP_LIMIT,
        wantAck: Boolean = false
    ): ByteArray {
        require(payload.size <= 237) { "Meshtastic payload limit is 237 bytes" }
        val data = ByteArrayOutputStream()
        putVarint(data, 1, portnum.toLong())
        putBytes(data, 2, payload)

        val mesh = ByteArrayOutputStream()
        putFixed32(mesh, 2, to)
        if (channel != 0) putVarint(mesh, 3, channel.toLong())
        putBytes(mesh, 4, data.toByteArray())
        putFixed32(mesh, 6, packetId)
        if (hopLimit > 0) putVarint(mesh, 9, hopLimit.toLong())
        if (wantAck) putVarint(mesh, 10, 1L)

        val toRadio = ByteArrayOutputStream()
        putBytes(toRadio, 1, mesh.toByteArray())
        return toRadio.toByteArray()
    }

    /** ToRadio{want_config_id = nonce}: asks the radio to start its config dump / stream. */
    fun encodeWantConfig(nonce: Int): ByteArray {
        val out = ByteArrayOutputStream()
        putVarint(out, 3, (nonce.toLong() and 0xFFFFFFFFL))
        return out.toByteArray()
    }

    /**
     * Parses one FromRadio message. Returns every decoded mesh packet in the message
     * (normally zero or one); unknown fields are skipped.
     */
    fun parseFromRadio(bytes: ByteArray): List<InboundPacket> {
        val result = ArrayList<InboundPacket>()
        var i = 0
        while (i < bytes.size) {
            val tag = readVarint(bytes, i) ?: break
            i = tag.second
            val field = (tag.first ushr 3).toInt()
            val wire = (tag.first and 7L).toInt()
            when (wire) {
                0 -> {
                    val v = readVarint(bytes, i) ?: break
                    i = v.second
                }
                1 -> {
                    if (i + 8 > bytes.size) break
                    i += 8
                }
                2 -> {
                    val len = readVarint(bytes, i) ?: break
                    val start = len.second
                    val length = len.first.toInt()
                    if (length < 0 || start + length > bytes.size) break
                    val end = start + length
                    if (field == 2) {
                        parseMeshPacket(bytes, start, end)?.let { result.add(it) }
                    }
                    i = end
                }
                5 -> {
                    if (i + 4 > bytes.size) break
                    i += 4
                }
                else -> break
            }
        }
        return result
    }

    private fun parseMeshPacket(bytes: ByteArray, start: Int, end: Int): InboundPacket? {
        var from = 0
        var portnum = -1
        var payload: ByteArray? = null
        var i = start
        while (i < end) {
            val tag = readVarint(bytes, i) ?: return null
            i = tag.second
            val field = (tag.first ushr 3).toInt()
            val wire = (tag.first and 7L).toInt()
            when (wire) {
                0 -> {
                    val v = readVarint(bytes, i) ?: return null
                    i = v.second
                }
                1 -> {
                    if (i + 8 > end) return null
                    i += 8
                }
                2 -> {
                    val len = readVarint(bytes, i) ?: return null
                    val length = len.first.toInt()
                    val s = len.second
                    if (length < 0 || s + length > end) return null
                    val e = s + length
                    if (field == 4) {
                        val decoded = parseData(bytes, s, e)
                        if (decoded != null) {
                            portnum = decoded.first
                            payload = decoded.second
                        }
                    }
                    i = e
                }
                5 -> {
                    if (i + 4 > end) return null
                    if (field == 1) from = readFixed32(bytes, i)
                    i += 4
                }
                else -> return null
            }
        }
        val p = payload ?: return null
        if (portnum < 0) return null
        return InboundPacket(from, portnum, p)
    }

    private fun parseData(bytes: ByteArray, start: Int, end: Int): Pair<Int, ByteArray>? {
        var portnum = 0
        var payload: ByteArray? = null
        var i = start
        while (i < end) {
            val tag = readVarint(bytes, i) ?: return null
            i = tag.second
            val field = (tag.first ushr 3).toInt()
            val wire = (tag.first and 7L).toInt()
            when (wire) {
                0 -> {
                    val v = readVarint(bytes, i) ?: return null
                    if (field == 1) portnum = v.first.toInt()
                    i = v.second
                }
                1 -> {
                    if (i + 8 > end) return null
                    i += 8
                }
                2 -> {
                    val len = readVarint(bytes, i) ?: return null
                    val length = len.first.toInt()
                    val s = len.second
                    if (length < 0 || s + length > end) return null
                    if (field == 2) payload = bytes.copyOfRange(s, s + length)
                    i = s + length
                }
                5 -> {
                    if (i + 4 > end) return null
                    i += 4
                }
                else -> return null
            }
        }
        val p = payload ?: return null
        return portnum to p
    }

    // ---- protobuf wire helpers --------------------------------------------------------

    private fun putTag(out: ByteArrayOutputStream, field: Int, wire: Int) {
        writeVarint(out, ((field shl 3) or wire).toLong())
    }

    private fun putVarint(out: ByteArrayOutputStream, field: Int, value: Long) {
        putTag(out, field, 0)
        writeVarint(out, value)
    }

    private fun putBytes(out: ByteArrayOutputStream, field: Int, value: ByteArray) {
        putTag(out, field, 2)
        writeVarint(out, value.size.toLong())
        out.write(value)
    }

    private fun putFixed32(out: ByteArrayOutputStream, field: Int, value: Int) {
        putTag(out, field, 5)
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var i = start
        while (i < bytes.size && shift <= 63) {
            val b = bytes[i].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            i++
            if ((b and 0x80) == 0) return result to i
            shift += 7
        }
        return null
    }

    private fun readFixed32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
