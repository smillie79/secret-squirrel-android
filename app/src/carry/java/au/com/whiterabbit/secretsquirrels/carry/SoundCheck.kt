package au.com.whiterabbit.secretsquirrels.carry

import android.annotation.SuppressLint
import android.media.*

/** Foreground-only. No files, speech processing or upload. */
internal class SoundCheck {
    @Volatile private var cancelled=false
    fun cancel(){cancelled=true}
    fun play(code:Int){
        val data=ToneProbe.samples(code)
        val track=AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.size*2).build()
        try {
            check(track.write(data,0,data.size)==data.size)
            if(cancelled)return
            track.play()
            for(i in 0..100){
                if(cancelled || track.playbackHeadPosition>=data.size)return
                Thread.sleep(10)
            }
            error("Playback timed out")
        } finally {track.release()}
    }
    @SuppressLint("MissingPermission")
    fun listen():Int? {
        val recorder=AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(48000).build()
        val data=ShortArray(48000*6)
        try {
            if(cancelled)return null
            recorder.startRecording()
            var n=0
            while(n<data.size && !cancelled){
                val count=recorder.read(data,n,minOf(data.size-n,2400))
                check(count>0)
                n+=count
            }
            recorder.stop()
            return if(cancelled)null else ToneProbe.find(data)
        } finally {recorder.release();data.fill(0)}
    }
}
