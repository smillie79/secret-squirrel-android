package au.com.whiterabbit.secretsquirrels.calling

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * The tone a caller hears while the other phone is ringing: the Australian ringback
 * tone, ring-ring and a two second pause, made here so no audio file is needed.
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
        // A phone that cannot play the tone must still make the call.
        val playing = runCatching {
            check(made.write(cycle, 0, cycle.size) == cycle.size)
            made.setLoopPoints(0, cycle.size, -1)
            made.setVolume(0.6f)
            made.play()
        }.isSuccess
        if (playing) track = made else made.release()
    }

    fun stop() {
        val made = track ?: return
        track = null
        runCatching { made.stop() }
        made.release()
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        /** Two notes 50 Hz apart make the warble, as on Australian phone networks (ITU-T E.180). */
        const val LOW_HZ = 400.0
        const val HIGH_HZ = 450.0
        const val ON_MS = 400
        const val GAP_MS = 200
        const val PAUSE_MS = 2_000

        /** Only once the other phone has said it is ringing. Until then the screen says "Calling". */
        fun playsFor(info: CallInfo?): Boolean = info?.phase == CallPhase.CALLING && info.ringing

        /** One cycle: ring, gap, ring, pause, with short fades to avoid clicks. */
        fun samples(): ShortArray {
            val on = SAMPLE_RATE * ON_MS / 1000
            val gap = SAMPLE_RATE * GAP_MS / 1000
            val pause = SAMPLE_RATE * PAUSE_MS / 1000
            val fade = SAMPLE_RATE * 5 / 1000
            val peak = 0.15 * Short.MAX_VALUE
            val out = ShortArray(on + gap + on + pause)
            for (i in 0 until on) {
                val edge = minOf(i, on - 1 - i)
                val shape = if (edge < fade) edge.toDouble() / fade else 1.0
                val turn = 2.0 * PI * i / SAMPLE_RATE
                val value = (peak * shape * (sin(LOW_HZ * turn) + sin(HIGH_HZ * turn))).toInt().toShort()
                out[i] = value
                out[on + gap + i] = value
            }
            return out
        }
    }
}
