package au.com.whiterabbit.secretsquirrels.calling

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/** Sends the sound to the ear, the speaker or a headset, and puts things back afterwards. */
internal class CallAudio(context: Context) {
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null

    var speaker = false
        private set

    fun begin(video: Boolean) {
        if (focus != null) return
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
            .also(manager::requestAudioFocus)
        useSpeaker(video && !headsetConnected())
    }

    fun useSpeaker(on: Boolean) {
        speaker = on
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wanted = if (on) listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) else HEADSETS + EAR
            val devices = manager.availableCommunicationDevices
            val device = wanted.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
            if (device != null) manager.setCommunicationDevice(device) else manager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = on
        }
    }

    private fun headsetConnected(): Boolean =
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSETS }

    fun end() {
        val request = focus ?: return
        focus = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = false
        }
        manager.abandonAudioFocusRequest(request)
        manager.mode = AudioManager.MODE_NORMAL
    }

    private companion object {
        const val EAR = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

        /** Best first. 26 is a Bluetooth LE headset, which older Androids do not name. */
        val HEADSETS = listOf(
            26,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        )
    }
}
