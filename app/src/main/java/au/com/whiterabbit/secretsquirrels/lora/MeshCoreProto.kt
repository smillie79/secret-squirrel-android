package au.com.whiterabbit.secretsquirrels.lora

import java.io.ByteArrayOutputStream

/**
 * MeshCore companion-protocol codec — second LoRa radio backend for the Secret Squirrel LoRa slice.
 *
 * MeshCore (MIT, meshcore-dev/MeshCore) is a multi-hop LoRa mesh with dedicated repeaters. The
 * phone talks to a MeshCore companion radio over a NUS-style BLE service (see MeshCoreBle):
 *  - commands  app -> device: one byte type + data (little-endian integers)
 *  - responses device -> app: one byte type + data
 *
 * Binary payloads ride in "Send Channel Data Datagram" (0x3E) on a channel; payload max 165
 * bytes. Our Secret Squirrel frames (LoraProtocol) are split to fit (chunk <= 150 -> frame 162).
 *
 * Bytes documented in MeshCore docs/companion_protocol.md (v1.12.0+). Pure Kotlin: unit tested.
 */
object MeshCoreProto {
    // Commands (app -> device)
    const val CMD_APP_START: Int = 0x01
    const val CMD_GET_MESSAGE: Int = 0x0A
    const val CMD_DEVICE_QUERY: Int = 0x16
    const val CMD_GET_CHANNEL: Int = 0x1F
    const val CMD_SET_CHANNEL: Int = 0x20
    const val CMD_SEND_CHANNEL_DATA: Int = 0x3E

    // Packet types (device -> app)
    const val PACKET_OK: Int = 0x00
    const val PACKET_NO_MORE_MSGS: Int = 0x0A
    const val PACKET_CHANNEL_DATA_RECV: Int = 0x1B
    const val PACKET_MESSAGES_WAITING: Int = 0x83

    /** Developer namespace for channel data datagrams. */
    const val DATA_TYPE_DEV: Int = 0xFFFF
    const val MAX_CHANNEL_DATA: Int = 165
    const val DEFAULT_CHANNEL: Int = 0

    /** Chunk size for Secret Squirrel frames over MeshCore: 12-byte header + 150 = 162 <= 165. */
    const val MAX_CHUNK: Int = 150

    /** App Start: [0x01][7 reserved zero bytes][app name UTF-8]. */
    fun appStart(appName: String = "SecretSquirrel"): ByteArray {
        val name = appName.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(CMD_APP_START)
        repeat(7) { out.write(0) }
        out.write(name)
        return out.toByteArray()
    }

    /** Device Query: [0x16][0x03]. */
    fun deviceQuery(): ByteArray = byteArrayOf(0x16, 0x03)

    /** Get Message (sync next queued message): [0x0A]. */
    fun getNextMessage(): ByteArray = byteArrayOf(CMD_GET_MESSAGE.toByte())

    /**
     * Send Channel Data Datagram (flood): [0x3E][channel][0xFF][dataType LE 2][payload...].
     * Payload max 165 bytes.
     */
    fun encodeSendChannelData(
        payload: ByteArray,
        channelIndex: Int = DEFAULT_CHANNEL,
        dataType: Int = DATA_TYPE_DEV
    ): ByteArray {
        require(payload.isNotEmpty()) { "payload must not be empty" }
        require(payload.size <= MAX_CHANNEL_DATA) { "MeshCore channel data payload max is 165 bytes" }
        require(channelIndex in 0..255) { "invalid channel index" }
        val out = ByteArrayOutputStream(5 + payload.size)
        out.write(CMD_SEND_CHANNEL_DATA)
        out.write(channelIndex and 0xFF)
        out.write(0xFF) // flood
        out.write(dataType and 0xFF)
        out.write((dataType ushr 8) and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    /** Inbound Channel Data Datagram (0x1B): SNR, reserved x2, channel, pathLen, dataType LE, len, payload. */
    data class ChannelData(
        val channelIndex: Int,
        val dataType: Int,
        val payload: ByteArray
    )

    fun packetType(frame: ByteArray): Int = if (frame.isEmpty()) -1 else (frame[0].toInt() and 0xFF)

    fun parseChannelDataRecv(frame: ByteArray): ChannelData? {
        if (frame.size < 9) return null
        if ((frame[0].toInt() and 0xFF) != PACKET_CHANNEL_DATA_RECV) return null
        val channelIndex = frame[4].toInt() and 0xFF
        val dataType = (frame[6].toInt() and 0xFF) or ((frame[7].toInt() and 0xFF) shl 8)
        val dataLen = frame[8].toInt() and 0xFF
        if (dataLen < 1 || 9 + dataLen > frame.size) return null
        return ChannelData(channelIndex, dataType, frame.copyOfRange(9, 9 + dataLen))
    }
}
