package au.com.whiterabbit.secretsquirrels.carry

import java.io.*

/** Only used inside the Aware PSK data path, after in-person code exchange.
 * The sender of the MLS Welcome is the Aware publisher. No automatic verification. */
internal object PairWire {
    data class Packet(val sender:String,val recipient:String,val fingerprint:String,val body:ByteArray)
    private const val MAGIC=0x53535035
    private val handle=Regex("#[a-z0-9]{4,32}")
    private val fingerprint=Regex("[0-9a-f]{64}")
    private fun valid(p:Packet) {
        require(handle.matches(p.sender) && handle.matches(p.recipient) && p.sender!=p.recipient)
        require(fingerprint.matches(p.fingerprint) && p.body.size in 1..65536)
    }
    fun write(out:DataOutputStream,p:Packet) {
        valid(p)
        out.writeInt(MAGIC)
        out.writeUTF(p.sender);out.writeUTF(p.recipient);out.writeUTF(p.fingerprint)
        out.writeInt(p.body.size);out.write(p.body);out.flush()
    }
    fun read(input:DataInputStream,me:String,peer:String,pin:String):Packet {
        require(input.readInt()==MAGIC)
        val sender=input.readUTF()
        val recipient=input.readUTF()
        val fp=input.readUTF()
        require(peer==sender && me==recipient && (pin.isEmpty() || pin==fp))
        val size=input.readInt()
        require(size in 1..65536)
        return Packet(sender,recipient,fp,ByteArray(size).also {input.readFully(it)}).also(::valid)
    }
}
