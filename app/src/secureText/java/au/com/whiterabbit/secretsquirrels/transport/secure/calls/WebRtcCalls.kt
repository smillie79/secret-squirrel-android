package au.com.whiterabbit.secretsquirrels.transport.secure.calls

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import au.com.whiterabbit.secretsquirrels.calling.CallMedia
import au.com.whiterabbit.secretsquirrels.calling.CallMediaFactory
import au.com.whiterabbit.secretsquirrels.calling.CallSignal
import au.com.whiterabbit.secretsquirrels.calling.DeviceCallMedia
import au.com.whiterabbit.secretsquirrels.calling.PathWait
import au.com.whiterabbit.secretsquirrels.calling.LocalPaths
import au.com.whiterabbit.secretsquirrels.transport.CallServers
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer

/**
 * Sound and pictures through WebRTC. The two phones agree keys directly (DTLS-SRTP), and
 * the fingerprint of those keys travels inside an end-to-end encrypted message. So nobody
 * in between, the call relay included, can listen or take somebody's place.
 */
object WebRtcCalls : CallMediaFactory {
    private var started: Pair<PeerConnectionFactory, EglBase>? = null

    @Synchronized
    private fun engine(context: Context): Pair<PeerConnectionFactory, EglBase> {
        started?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions()
        )
        val egl = EglBase.create()
        val audio = JavaAudioDeviceModule.builder(context).createAudioDeviceModule()
        val factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audio)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, false))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        audio.release()
        return (factory to egl).also { started = it }
    }

    override fun open(
        context: Context,
        camera: Boolean,
        servers: CallServers,
        relayOnly: Boolean,
        events: CallMedia.Events
    ): DeviceCallMedia {
        val appContext = context.applicationContext
        val (factory, egl) = engine(appContext)
        return WebRtcCall(appContext, factory, egl, servers, relayOnly, events).also { if (camera) it.setCamera(true) }
    }
}

/** Used from the main thread. WebRTC answers on threads of its own, so those are passed back. */
private class WebRtcCall(
    private val context: Context,
    private val factory: PeerConnectionFactory,
    private val egl: EglBase,
    servers: CallServers,
    relayOnly: Boolean,
    private val events: CallMedia.Events
) : DeviceCallMedia {
    private val localOnly = servers.localOnly
    private val main = Handler(Looper.getMainLooper())
    private var closed = false

    private val audioSource = factory.createAudioSource(MediaConstraints())
    private val microphone: AudioTrack = factory.createAudioTrack("sound", audioSource)

    private var videoSender: RtpSender? = null
    private var theirVideo: VideoTrack? = null
    private val theirPicture = Picture()
    private val ourPicture = Picture()

    private var camera: Capture? = null
    private var screen: Capture? = null
    private var muted = false

    /** Set while our half of the details is being put together. */
    private var preparing: CallSignal.Step? = null
    private val stopWaitingForPaths = Runnable { detailsReady() }
    private val pathWait = PathWait(relayExpected = servers.urls.any { it.startsWith("turn") })

    private val connection: PeerConnection
    private val control: DataChannel

    init {
        val ice = if (servers.urls.isEmpty()) emptyList() else listOf(
            PeerConnection.IceServer.builder(servers.urls)
                .setUsername(servers.username)
                .setPassword(servers.credential)
                .createIceServer()
        )
        val settings = PeerConnection.RTCConfiguration(ice).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            // After a hiccup, catch up to the present instead of staying behind.
            audioJitterBufferFastAccelerate = true
            if (relayOnly) iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
        connection = requireNotNull(factory.createPeerConnection(settings, Observer())) { "No connection" }
        control = connection.createDataChannel(
            "control",
            DataChannel.Init().apply {
                negotiated = true
                id = 0
            }
        )
        control.registerObserver(ControlObserver())
    }

    // ------------------------------------------------------------- setting up

    override fun offer() {
        connection.addTransceiver(microphone, bothWays())
        // A picture line from the start, empty until it is wanted, so turning the camera or
        // screen on later needs nothing agreed again.
        val video = connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, bothWays())
        useVideoLine(video)
        connection.createOffer(ours(CallSignal.Step.OFFER), MediaConstraints())
    }

    override fun answer(sdp: String) = theirs(SessionDescription.Type.OFFER, sdp) {
        for (line in connection.transceivers) {
            line.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_RECV)
            if (line.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO) {
                line.sender.setTrack(microphone, false)
            } else {
                useVideoLine(line)
            }
        }
        connection.createAnswer(ours(CallSignal.Step.ANSWER), MediaConstraints())
    }

    override fun acceptAnswer(sdp: String) = theirs(SessionDescription.Type.ANSWER, sdp) {}

    override fun restart() {
        if (closed || preparing != null) return
        // An attempt that never got its reply is put aside first.
        if (connection.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
            val undo = SessionDescription(SessionDescription.Type.ROLLBACK, "")
            connection.setLocalDescription(done { offerNewPath() }, undo)
        } else {
            offerNewPath()
        }
    }

    private fun offerNewPath() {
        val fresh = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        }
        connection.createOffer(ours(CallSignal.Step.RESTART), fresh)
    }

    override fun acceptRestart(sdp: String) = theirs(SessionDescription.Type.OFFER, sdp) {
        connection.createAnswer(ours(CallSignal.Step.RESTARTED), MediaConstraints())
    }

    override fun acceptRestarted(sdp: String) = theirs(SessionDescription.Type.ANSWER, sdp) {}

    private fun bothWays() = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV)

    private fun useVideoLine(line: RtpTransceiver) {
        videoSender = line.sender
        theirVideo = (line.receiver.track() as? VideoTrack)?.also { it.addSink(theirPicture) }
        sendCurrentPicture()
    }

    private fun theirs(type: SessionDescription.Type, sdp: String, next: () -> Unit) {
        if (closed) return
        connection.setRemoteDescription(done(next), SessionDescription(type, paths(sdp)))
    }

    /** Takes our newly made details, starts looking for paths, and sends them when found. */
    private fun ours(step: CallSignal.Step) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = onMain {
            preparing = step
            pathWait.begin()
            connection.setLocalDescription(done {}, description)
            main.removeCallbacks(stopWaitingForPaths)
            main.postDelayed(stopWaitingForPaths, PATHS_MS)
        }

        override fun onCreateFailure(error: String?) = onMain { events.onFailed() }
        override fun onSetSuccess() = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    private fun done(next: () -> Unit) = object : SdpObserver {
        override fun onSetSuccess() = onMain(next)
        override fun onSetFailure(error: String?) = onMain { events.onFailed() }
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onCreateFailure(error: String?) = Unit
    }

    /** One message with every path in it, rather than a stream of small ones. */
    private fun detailsReady() {
        main.removeCallbacks(stopWaitingForPaths)
        if (closed) return
        val step = preparing ?: return
        preparing = null
        events.onReady(step, paths(connection.localDescription.description))
    }

    private fun paths(sdp: String) = if (localOnly) LocalPaths.only(sdp) else sdp

    private fun onMain(action: () -> Unit) {
        main.post { if (!closed) action() }
    }

    private inner class Observer : PeerConnection.Observer {
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) onMain { detailsReady() }
        }

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = onMain {
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> events.onConnected()
                PeerConnection.PeerConnectionState.DISCONNECTED -> events.onInterrupted()
                PeerConnection.PeerConnectionState.FAILED -> events.onFailed()
                else -> Unit
            }
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidate(candidate: IceCandidate) {
            val path = candidate.sdp
            onMain {
                val step = preparing ?: return@onMain
                val mending = step == CallSignal.Step.RESTART || step == CallSignal.Step.RESTARTED
                val wait = pathWait.found(path, mending) ?: return@onMain
                main.removeCallbacks(stopWaitingForPaths)
                main.postDelayed(stopWaitingForPaths, wait)
            }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
    }

    // ------------------------------------------------------------- telling the other phone

    private inner class ControlObserver : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) = Unit

        override fun onStateChange() = onMain {
            if (control.state() == DataChannel.State.OPEN) tellThem()
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
            if (buffer.data.remaining() > 1024) return
            val bytes = ByteArray(buffer.data.remaining()).also(buffer.data::get)
            val note = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return
            onMain {
                if (note.optBoolean("bye")) {
                    events.onPeerHungUp()
                } else {
                    events.onPeer(note.optBoolean("video"), note.optBoolean("screen"), note.optBoolean("muted"))
                }
            }
        }
    }

    private fun tellThem(goodbye: Boolean = false) {
        if (control.state() != DataChannel.State.OPEN) return
        val note = JSONObject()
        if (goodbye) {
            note.put("bye", true)
        } else {
            note.put("video", camera != null || screen != null).put("screen", screen != null).put("muted", muted)
        }
        control.send(DataChannel.Buffer(ByteBuffer.wrap(note.toString().toByteArray()), false))
    }

    // ------------------------------------------------------------- our side

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        microphone.setEnabled(!muted)
        tellThem()
    }

    override fun setCamera(on: Boolean): Boolean {
        if (on == (camera != null)) return true
        if (on) camera = openCamera() else {
            camera?.close()
            camera = null
        }
        sendCurrentPicture()
        return !on || camera != null
    }

    private fun openCamera(): Capture? = try {
        val cameras = Camera2Enumerator(context)
        val names = cameras.deviceNames
        val name = names.firstOrNull(cameras::isFrontFacing) ?: names.firstOrNull()
        name?.let { cameras.createCapturer(it, null) }?.let { Capture(it, false, 1280, 720, 24) }
    } catch (_: Exception) {
        null
    }

    override fun flipCamera() {
        (camera?.capturer as? CameraVideoCapturer)?.switchCamera(null)
    }

    override fun startScreen(permission: Intent, onStopped: () -> Unit): Boolean {
        if (screen != null) return true
        val capturer = ScreenCapturerAndroid(permission, object : MediaProjection.Callback() {
            override fun onStop() = onStopped()
        })
        val size = context.resources.displayMetrics
        val shrink = minOf(1f, SCREEN_PX / maxOf(size.widthPixels, size.heightPixels))
        screen = try {
            // Even numbers, or some phones' video chips refuse.
            Capture(
                capturer, true,
                (size.widthPixels * shrink).toInt() / 2 * 2, (size.heightPixels * shrink).toInt() / 2 * 2, 15
            )
        } catch (_: Exception) {
            null
        }
        sendCurrentPicture()
        return screen != null
    }

    override fun stopScreen() {
        val old = screen ?: return
        screen = null
        sendCurrentPicture()
        old.close()
    }

    /** The screen if it is shared, otherwise the camera, otherwise nothing. */
    private fun sendCurrentPicture() {
        videoSender?.setTrack((screen ?: camera)?.track, false)
        tellThem()
    }

    /** A camera or screen, and the machinery that turns it into a picture to send. */
    private inner class Capture(val capturer: VideoCapturer, isScreen: Boolean, width: Int, height: Int, rate: Int) {
        private val helper = SurfaceTextureHelper.create(if (isScreen) "screen" else "camera", egl.eglBaseContext)
        private val source: VideoSource = factory.createVideoSource(isScreen)
        val track: VideoTrack = factory.createVideoTrack(if (isScreen) "screen" else "camera", source)

        init {
            try {
                capturer.initialize(helper, context, source.capturerObserver)
                capturer.startCapture(width, height, rate)
                // Our own screen is not shown back to us: that would be a hall of mirrors.
                if (!isScreen) track.addSink(ourPicture)
            } catch (error: Exception) {
                close()
                throw error
            }
        }

        fun close() {
            runCatching { capturer.stopCapture() }
            capturer.dispose()
            track.dispose()
            source.dispose()
            helper.dispose()
        }
    }

    // ------------------------------------------------------------- showing it

    /** The call goes on without a screen, so the picture's destination comes and goes. */
    private class Picture : VideoSink {
        @Volatile
        var target: SurfaceViewRenderer? = null

        override fun onFrame(frame: VideoFrame) {
            target?.onFrame(frame)
        }
    }

    override fun showIn(theirs: ViewGroup, ours: ViewGroup) {
        stopShowing()
        theirPicture.target = renderer(theirs, RendererCommon.ScalingType.SCALE_ASPECT_FIT, onTop = false)
        ourPicture.target = renderer(ours, RendererCommon.ScalingType.SCALE_ASPECT_FILL, onTop = true)
    }

    private fun renderer(into: ViewGroup, fit: RendererCommon.ScalingType, onTop: Boolean) =
        SurfaceViewRenderer(into.context).apply {
            init(egl.eglBaseContext, null)
            setScalingType(fit)
            setEnableHardwareScaler(true)
            setZOrderMediaOverlay(onTop)
            into.addView(
                this,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }

    override fun stopShowing() {
        for (picture in listOf(theirPicture, ourPicture)) {
            val old = picture.target ?: continue
            picture.target = null
            (old.parent as? ViewGroup)?.removeView(old)
            old.release()
        }
    }

    // ------------------------------------------------------------- finishing

    override fun close(sayGoodbye: Boolean) {
        if (closed) return
        if (sayGoodbye) runCatching { tellThem(goodbye = true) }
        closed = true
        main.removeCallbacks(stopWaitingForPaths)
        stopShowing()
        // Stop listening and watching at once; let the goodbye out before hanging up.
        microphone.setEnabled(false)
        videoSender?.setTrack(null, false)
        theirVideo?.removeSink(theirPicture)
        screen?.close()
        camera?.close()
        screen = null
        camera = null
        main.postDelayed({
            control.unregisterObserver()
            control.dispose()
            connection.dispose()
            microphone.dispose()
            audioSource.dispose()
        }, GOODBYE_MS)
    }

    private companion object {
        const val PATHS_MS = 3_000L
        const val GOODBYE_MS = 300L
        const val SCREEN_PX = 1600f
    }
}
