package au.com.whiterabbit.secretsquirrels.carry

import android.media.*
import java.nio.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** 48 kHz mono, 20 ms input blocks. Encoded packets never go to disk. */
internal class TalkAudio(private val onError:(String)->Unit){
    private val input=AtomicBoolean()
    private val busy=AtomicBoolean()
    private val play=ArrayBlockingQueue<List<ByteArray>>(20)
    @Volatile private var closed=false
    @Volatile private var playing=false
    private val worker=Thread {
        while(!closed)try{
            val frames=play.take()
            if(input.get())continue
            playing=true
            try{decode(frames)}finally{playing=false}
        }catch(_:InterruptedException){break}
        catch(_:Exception){play.clear();onError("Playback unavailable")}
    }.apply{start()}
    fun receive(frames:List<ByteArray>){
        if(!closed && !input.get() && !play.offer(frames))onError("Audio backlog • frame dropped")
    }
    fun stop(){input.set(false)}
    fun close(){closed=true;stop();play.clear();worker.interrupt()}
    @android.annotation.SuppressLint("MissingPermission")
    fun capture(note:Boolean,send:(Int,ByteArray)->Unit){
        if(closed || playing || !busy.compareAndSet(false,true))return
        input.set(true)
        Thread {
            val packets=mutableListOf<ByteArray>()
            var recorder:AudioRecord?=null
            var enc:MediaCodec?=null
            try{
                val format=MediaFormat.createAudioFormat("audio/opus",48000,1)
                format.setInteger(MediaFormat.KEY_BIT_RATE,12000)
                val encoder=MediaCodec.createEncoderByType("audio/opus")
                enc=encoder
                encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
                val mic=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,48000,AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,maxOf(19200,AudioRecord.getMinBufferSize(48000,16,2)))
                recorder=mic
                if(closed || !input.get())return@Thread
                mic.startRecording()
                val pcm=ByteArray(1920)
                val info=MediaCodec.BufferInfo()
                var index=0
                var ended=false
                var idle=0
                while(!closed && idle<30){
                    if(!ended){
                        val pos=encoder.dequeueInputBuffer(20000)
                        if(pos>=0){
                            val done=!input.get() || index>=if(note)490 else 1500
                            if(!done){
                                check(mic.read(pcm,0,pcm.size)==pcm.size)
                                encoder.getInputBuffer(pos)!!.apply{clear();put(pcm)}
                            }else {mic.stop();ended=true}
                            encoder.queueInputBuffer(pos,0,if(done)0 else pcm.size,index*20000L,
                                if(done)MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            index++
                        }else if(!input.get())idle++
                    }
                    val out=encoder.dequeueOutputBuffer(info,if(ended)10000 else 0)
                    if(out<0){if(ended)idle++;continue}
                    if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                        val packet=ByteArray(info.size)
                        encoder.getOutputBuffer(out)!!.apply{position(info.offset);get(packet)}
                        if(note)packets.add(packet) else send(TalkWire.LIVE,packet)
                    }
                    encoder.releaseOutputBuffer(out,false)
                    if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
                }
                if(!closed && index>1){
                    if(note)send(TalkWire.NOTE,TalkWire.pack(packets)) else send(TalkWire.END,byteArrayOf())
                }
            }catch(_:Exception){if(!closed)onError("Recording stopped • check microphone, Opus support or link capacity")}
            finally{
                runCatching{recorder?.release()};runCatching{enc?.release()}
                input.set(false);busy.set(false)
            }
        }.start()
    }
    private fun decode(first:List<ByteArray>){
        val fmt=MediaFormat.createAudioFormat("audio/opus",48000,1)
        val head=ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        head.put("OpusHead".toByteArray()).put(1).put(1).putShort(0).putInt(48000).putShort(0).put(0)
        head.flip()
        fmt.setByteBuffer("csd-0",head)
        fmt.setByteBuffer("csd-1",ByteBuffer.allocate(8))
        fmt.setByteBuffer("csd-2",ByteBuffer.allocate(8))
        val codec=MediaCodec.createDecoderByType("audio/opus")
        var track:AudioTrack?=null
        try{
            codec.configure(fmt,null,null,0);codec.start()
            val speaker=AudioTrack.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(9600,AudioTrack.getMinBufferSize(48000,4,2))).build()
            track=speaker;speaker.play()
            val info=MediaCodec.BufferInfo()
            var batch:List<ByteArray>?=first
            var t=0L
            while(!closed && batch!=null){
                for(packet in batch){
                    if(closed)return
                    val inPos=codec.dequeueInputBuffer(100000)
                    check(inPos>=0)
                    codec.getInputBuffer(inPos)!!.apply{clear();put(packet)}
                    codec.queueInputBuffer(inPos,0,packet.size,t,0);t+=20000
                    while(!closed){
                        val out=codec.dequeueOutputBuffer(info,50000)
                        if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)continue
                        if(out<0)break
                        if(info.size>0){
                            val data=codec.getOutputBuffer(out)!!
                            data.position(info.offset)
                            check(speaker.write(data,info.size,AudioTrack.WRITE_BLOCKING)==info.size)
                        }
                        codec.releaseOutputBuffer(out,false);break
                    }
                }
                batch=play.poll(180,java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            speaker.stop()
        }finally{track?.release();codec.release()}
    }
}
