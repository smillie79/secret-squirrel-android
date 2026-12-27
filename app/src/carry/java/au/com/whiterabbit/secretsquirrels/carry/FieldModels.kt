package au.com.whiterabbit.secretsquirrels.carry

import au.com.whiterabbit.secretsquirrels.lora.LoraProtocol
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import kotlin.math.*

enum class PathKind { RELAY, TOR, BLE, DIRECT, AWARE, LORA, HF, PC5, AUDIO }
data class LinkSample(val kind: PathKind, val ready: Boolean, val capacity: Int,
    val setupMs: Double, val bytesPerSec: Double, val success: Double, val energyCost: Double)

/** Advisory only. Inputs are explicit measurements or labelled simulation assumptions. */
object FieldRoutes {
    fun rank(samples: List<LinkSample>, bytes: Int, internetOnly: Boolean, torOnly: Boolean,
             lowBattery: Boolean, simulated: Boolean = false): List<PathKind> {
        require(bytes > 0)
        return samples.filter {
            it.ready && it.capacity >= bytes && it.success in 0.000001..1.0 &&
                it.bytesPerSec.isFinite() && it.bytesPerSec > 0 && it.setupMs.isFinite() &&
                it.setupMs >= 0 && it.energyCost.isFinite() && it.energyCost >= 0 &&
                (!torOnly || it.kind == PathKind.TOR) &&
                (!internetOnly || it.kind == PathKind.RELAY || it.kind == PathKind.TOR) &&
                (simulated || it.kind !in setOf(PathKind.HF, PathKind.PC5, PathKind.AUDIO, PathKind.LORA))
        }.sortedBy {
            (it.setupMs + 1000.0 * bytes / it.bytesPerSec + it.energyCost * if (lowBattery) 20 else 1) / it.success
        }.map { it.kind }
    }
}

/** Sample-domain binary FSK, no speaker, microphone or RF access. 8 kHz, 500 bit/s. */
object AudioLab {
    private const val N = 16
    fun encode(bytes: ByteArray): ShortArray {
        require(bytes.size in 1..2048)
        return ShortArray(bytes.size * 8 * N) { i ->
            val bit = bytes[i/(8*N)].toInt() ushr (7 - i/N%8) and 1
            (12000 * sin(2 * PI * (2+bit*2) * (i%N) / N)).toInt().toShort()
        }
    }
    fun decode(samples: ShortArray): ByteArray {
        require(samples.size in 128..262144 && samples.size % 128 == 0)
        val out = ByteArray(samples.size/128)
        for (bit in 0 until samples.size/N) {
            fun power(k: Int): Double {
                var x=0.0; var y=0.0
                repeat(N) {
                    val a=2*PI*k*it/N
                    val v=samples[N*bit+it].toDouble()
                    x+=v*cos(a); y+=v*sin(a)
                }
                return x*x+y*y
            }
            val a=power(2); val b=power(4)
            require(max(a,b)>1e6 && max(a,b)>2*min(a,b))
            out[bit/8]=(out[bit/8].toInt()*2 + if (b>a) 1 else 0).toByte()
        }
        return out
    }
}

/** No RF I/O. HF and PC5 use arbitrary test budgets, not physical frame formats. */
class ModelDatagrams(val kind: PathKind) {
    private val chunk = when(kind) {
        PathKind.LORA -> LoraProtocol.MAX_CHUNK
        PathKind.HF -> 48
        PathKind.PC5 -> 128
        PathKind.AUDIO -> 64
        else -> error("No datagram model")
    }
    fun frames(p: CarryParcel): List<ByteArray> =
        LoraProtocol.fragment(p.id.take(8).toLong(16).toInt(), p.bytes, chunk)
    fun transfer(p: CarryParcel, wire: List<ByteArray>): Boolean {
        val receiver=LoraProtocol.Reassembler()
        for ((i,frame) in wire.withIndex()) {
            val bytes=if(kind==PathKind.AUDIO) AudioLab.decode(AudioLab.encode(frame)) else frame
            val result=receiver.accept(bytes,i.toLong()) ?: continue
            return CarryParcel.parse(result)?.id==p.id && result.contentEquals(p.bytes)
        }
        return false
    }
}

/** One-way audible diagnostic. CRC detects corruption, never authenticates a person. */
object ToneProbe {
    private const val SYNC=0x6c529b35
    fun samples(code:Int):ShortArray {
        val b=java.nio.ByteBuffer.allocate(12).putInt(SYNC).putInt(code)
        b.putInt(java.util.zip.CRC32().apply {update(b.array(),0,8)}.value.toInt())
        val signal=AudioLab.encode(b.array())
        val pre=AudioLab.encode(ByteArray(24){0x55})
        return ShortArray((pre.size+signal.size)*6) { i->
            val t=i/6
            ((if(t<pre.size)pre[t] else signal[t-pre.size])/3).toShort()
        }
    }
    fun find(pcm:ShortArray):Int? {
        val y=ShortArray(pcm.size/6){i->(pcm[i*6].toInt()+pcm[i*6+1]+pcm[i*6+2]+pcm[i*6+3]+pcm[i*6+4]+pcm[i*6+5]).div(6).toShort()}
        val waves=Array(4){k->DoubleArray(16){i->
            val angle=2*PI*(2+2*(k/2))*i/16
            if(k%2==0)cos(angle) else sin(angle)
        }}
        for(offset in 0..15){
            var word=0;var nextWord=0
            val data=java.nio.ByteBuffer.allocate(12)
            for(i in offset..y.size-16 step 16){
                fun dot(k:Int):Double {
                    var sum=0.0
                    for(j in 0..15)sum+=y[i+j]*waves[k][j]
                    return sum*sum
                }
                word=(word shl 1) or if(dot(2)+dot(3)>dot(0)+dot(1))1 else 0
                if(data.position()==0){
                    if(word==SYNC){data.putInt(word);nextWord=(i-offset)/16+32}
                }else{
                    val bits=(i-offset)/16
                    if(bits==nextWord){ nextWord+=32
                        data.putInt(word)
                        if(!data.hasRemaining()){
                            val crc=java.util.zip.CRC32().apply {update(data.array(),0,8)}.value.toInt()
                            if(crc==data.getInt(8))return data.getInt(4)
                            data.clear()
                        }
                    }
                }
            }
        }
        return null
    }
}
