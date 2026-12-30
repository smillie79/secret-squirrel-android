package au.com.whiterabbit.secretsquirrels.calling

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * The tone a caller hears while the other phone is ringing: the Australian ringback
 * cadence of 400 Hz for 0.4 s and a 0.2 s gap, made here so no audio file is needed.
 * It stops the moment the call is answered, declined, ended or given up.
 */
internal class DialTone {
    private var track: AudioTrack? = null

    fun start() {
        if (track != null) return
        val cycle = samples()
        val made = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(cycle.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return
        made.write(cycle, 0, cycle.size)
        made.setLoopPoints(0, cycle.size, -1)
        made.setVolume(0.6f)
        made.play()
        track = made
    }

    fun stop() {
        val made = track ?: return
        track = null
        runCatching { made.stop() }
        made.release()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FREQUENCY_HZ = 400.0
        const val ON_MS = 400
        const val OFF_MS = 200

        /** The tone belongs to a call we placed and are waiting to be answered. */
        fun playsFor(phase: CallPhase?): Boolean = phase == CallPhase.CALLING

        /** One cycle: 0.4 s of 400 Hz and 0.2 s of silence, with short fades to avoid clicks. */
        fun samples(): ShortArray {
            val on = SAMPLE_RATE * ON_MS / 1000
            val off = SAMPLE_RATE * OFF_MS / 1000
            val fade = SAMPLE_RATE * 5 / 1000
            val peak = 0.30 * Short.MAX_VALUE
            val out = ShortArray(on + off)
            for (i in 0 until on) {
                val edge = minOf(i, on - 1 - i)
                val fadeIn = if (edge < fade) edge.toDouble() / fade else 1.0
                out[i] = (peak * fadeIn * sin(2.0 * PI * FREQUENCY_HZ * i / SAMPLE_RATE)).toInt().toShort()
            }
            return out
        }
    }
}
