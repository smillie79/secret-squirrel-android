package au.com.whiterabbit.secretsquirrels.carry

import java.io.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/** Bounded frames on an already authenticated, ordered stream. ACK means received in RAM. */
internal object TalkWire {
    const val TEXT=1
    const val LIVE=2
    const val NOTE=3
    const val DATA=4
    const val ACK=5
    const val END=6
    const val READY=7
    const val MAX=65536
    data class Frame(val kind:Int,val id:Long,val data:ByteArray=byteArrayOf())
    private fun valid(k:Int,id:Long,n:Int){
        val valid=when(k){
            TEXT->n in 1..2048
            LIVE->n in 1..512
            DATA,NOTE->n in 1..MAX
            ACK,END,READY->n==0
            else->false
        }
        if(!valid || id<1)throw IOException("Invalid field frame")
    }
    fun write(out:DataOutputStream,f:Frame){
        valid(f.kind,f.id,f.data.size)
        out.writeInt(0x53535434);out.writeByte(f.kind);out.writeLong(f.id)
        out.writeInt(f.data.size);out.write(f.data);out.flush()
    }
    fun read(input:DataInputStream):Frame{
        if(input.readInt()!=0x53535434)throw IOException("Wrong protocol")
        val k=input.readUnsignedByte();val id=input.readLong();val size=input.readInt()
        valid(k,id,size)
        return Frame(k,id,ByteArray(size).also {input.readFully(it)})
    }
    fun pack(frames:List<ByteArray>):ByteArray{
        require(frames.size in 1..500)
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use {out->
            frames.forEach {require(it.size in 1..512);out.writeShort(it.size);out.write(it)}
        }
        require(bytes.size()<=MAX)
        return bytes.toByteArray()
    }
    fun unpack(data:ByteArray):List<ByteArray>{
        require(data.size in 1..MAX)
        val frames=mutableListOf<ByteArray>()
        val input=DataInputStream(data.inputStream())
        while(input.available()>0){
            val n=input.readUnsignedShort()
            require(n in 1..512 && frames.size<500)
            frames.add(ByteArray(n).also {input.readFully(it)})
        }
        return frames
    }
    class Queue {
        private val frames=ArrayBlockingQueue<Frame>(24)
        private val ids=AtomicLong(1)
        private val pending=linkedSetOf<Long>()
        @Synchronized fun send(k:Int,data:ByteArray):Long{
            val id=ids.incrementAndGet()
            valid(k,id,data.size)
            val confirm=k==TEXT || k==NOTE || k==DATA || k==END
            if(k==READY || k==ACK || (confirm && pending.size>=8) ||
                !frames.offer(Frame(k,id,data.copyOf())))throw IOException("Send queue full")
            if(confirm)pending.add(id)
            return id
        }
        @Synchronized fun confirmed(id:Long)=pending.remove(id)
        fun ack(id:Long){if(!frames.offer(Frame(ACK,id)))throw IOException("Ack queue full")}
        fun next():Frame=frames.take()
    }
}
