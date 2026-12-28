package au.com.whiterabbit.secretsquirrels.transport.secure.carry

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One meeting between two phones over any link that gives a stream each way.
 *
 * Each side says what it has already seen, then hands over what the other is missing. The
 * other phone is a stranger, so every count and size is checked before it is used, and
 * nothing it sends is trusted beyond being a well-formed parcel. The link must close the
 * streams if a meeting takes too long.
 */
object CarrySession {
    private const val MAGIC = 0x53534331 // "SSC1"
    private const val MAX_IDS = 1600
    private const val DONE = 1

    data class Outcome(val otherNonce: Int, val received: Int, val given: Int)

    /** [dialled] is true on the phone that made the connection. */
    @Throws(IOException::class)
    fun run(
        input: InputStream,
        output: OutputStream,
        dialled: Boolean,
        nonce: Int,
        bridge: CarryBridge,
        today: Int
    ): Outcome {
        bridge.checkLink()
        val inp = DataInputStream(BufferedInputStream(input))
        val out = DataOutputStream(BufferedOutputStream(output))
        // The two sides take turns, so neither can block the other by writing at once.
        if (dialled) sendHello(out, nonce, bridge)
        val (otherNonce, otherHas) = readHello(inp, bridge)
        if (!dialled) sendHello(out, nonce, bridge)
        val give = bridge.bag.parcelsFor(otherHas, today)
        val received: Int
        if (dialled) {
            received = bridge.received(readParcels(inp, bridge.bag.maxPerMeeting), today)
            sendParcels(out, give, bridge)
            if (inp.read() != DONE) throw IOException("The other phone did not confirm")
        } else {
            sendParcels(out, give, bridge)
            received = bridge.received(readParcels(inp, bridge.bag.maxPerMeeting), today)
            bridge.checkLink()
            out.writeByte(DONE)
            out.flush()
            // Let the dialling side hang up, so the confirmation is not cut off.
            runCatching { inp.read() }
        }
        bridge.checkLink()
        return Outcome(otherNonce, received, give.size)
    }

    private fun sendHello(out: DataOutputStream, nonce: Int, bridge: CarryBridge) {
        bridge.checkLink()
        val ids = bridge.bag.seenIds()
        out.writeInt(if (bridge.synthetic) 0x53535431 else MAGIC)
        out.writeInt(nonce)
        out.writeShort(ids.size)
        for (id in ids) out.writeLong(java.lang.Long.parseUnsignedLong(id, 16))
        out.flush()
    }

    private fun readHello(inp: DataInputStream, bridge: CarryBridge): Pair<Int, Set<String>> {
        if (inp.readInt() != (if (bridge.synthetic) 0x53535431 else MAGIC)) throw IOException("Not a Secret Squirrel phone")
        val nonce = inp.readInt()
        val count = inp.readUnsignedShort()
        if (count > MAX_IDS) throw IOException("Too many ids")
        val ids = HashSet<String>(count * 2)
        repeat(count) { ids.add("%016x".format(inp.readLong())) }
        return nonce to ids
    }

    private fun sendParcels(out: DataOutputStream, parcels: List<CarryParcel>, bridge: CarryBridge) {
        bridge.checkLink()
        out.writeShort(parcels.size)
        for (parcel in parcels) {
            bridge.checkLink()
            out.writeShort(parcel.bytes.size)
            out.write(parcel.bytes)
        }
        out.flush()
    }

    private fun readParcels(inp: DataInputStream, limit: Int): List<CarryParcel> {
        val count = inp.readUnsignedShort()
        if (count > limit) throw IOException("Too many parcels")
        return List(count) {
            val size = inp.readUnsignedShort()
            if (size > CarryParcel.MAX_BYTES) throw IOException("Parcel too big")
            CarryParcel.parse(ByteArray(size).also { inp.readFully(it) })
                ?: throw IOException("Bad parcel")
        }
    }
}
