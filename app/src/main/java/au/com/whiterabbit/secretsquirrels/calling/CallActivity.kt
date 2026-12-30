package au.com.whiterabbit.secretsquirrels.calling

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import au.com.whiterabbit.secretsquirrels.Formatting
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.ui.Ui
import au.com.whiterabbit.secretsquirrels.ui.Appearance
import au.com.whiterabbit.secretsquirrels.ui.CharacterStyle

/** The call screen. Separate from the main app, so answering never needs the app PIN. */
class CallActivity : AppCompatActivity() {
    private lateinit var theirs: FrameLayout
    private var backdrop: FrameLayout? = null
    private var artwork: CharacterStyle? = null

    private fun updateArt(video: Boolean, hidden: Boolean) {
        val panel = backdrop ?: return
        panel.visibility = if (hidden) View.GONE else View.VISIBLE
        val style = CharacterStyle.call(video)
        if (hidden || style == artwork) return
        artwork = style
        panel.removeAllViews()
        val picture = android.widget.ImageView(this).apply {
            setImageResource(style.mascot)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        panel.addView(android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ss_aurora)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(match, match))
        panel.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xDF06181F.toInt(), 0x2506181F, 0xF906181F.toInt())
            )
        }, FrameLayout.LayoutParams(match, match))
        for (diameter in listOf(230, 194, 162)) {
            panel.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (diameter == 162) 0xBC0B303B.toInt() else 0x1286EBCD)
                    setStroke(dp(1), 0x4486EBCD)
                }
            }, FrameLayout.LayoutParams(dp(diameter), dp(diameter), Gravity.CENTER))
        }
        panel.addView(picture, FrameLayout.LayoutParams(dp(138), dp(138), Gravity.CENTER))
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            picture.alpha = 0f
            picture.animate().alpha(1f).setDuration(320L).start()
        }
    }
    private lateinit var ours: FrameLayout
    private lateinit var name: TextView
    private lateinit var status: TextView
    private lateinit var tools: LinearLayout
    private lateinit var buttons: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var ear: PowerManager.WakeLock? = null
    private var shownFor = ""
    private var leaving = false

    private var answering: String? = null
    private var enablingCamera: String? = null
    private var sharing: String? = null

    private val askToAnswer = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val valid = Calls.actions.accepts(answering)
        answering = null
        if (!valid) return@registerForActivityResult
        if (has(Manifest.permission.RECORD_AUDIO)) {
            Calls.answer()
        } else {
            Ui.toast(this, "The microphone is needed to answer.")
        }
    }

    private val askForCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val valid = Calls.actions.accepts(enablingCamera)
        enablingCamera = null
        if (!valid) return@registerForActivityResult
        if (granted) Calls.toggleCamera() else Ui.toast(this, "Camera permission is needed for video.")
    }

    private val askForScreen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val valid = Calls.actions.accepts(sharing)
        sharing = null
        if (!valid) return@registerForActivityResult
        val permission = result.data
        if (result.resultCode == RESULT_OK && permission != null && Calls.current != null) {
            Calls.startScreen(permission)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            Calls.current?.let { status.text = statusOf(it) }
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        ear = getSystemService(PowerManager::class.java)
            ?.takeIf { it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) }
            ?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "SecretSquirrel:call")
        setContentView(build())
        answering = savedInstanceState?.getString("answering")
        enablingCamera = savedInstanceState?.getString("enablingCamera")
        sharing = savedInstanceState?.getString("sharing")
        if (savedInstanceState == null) handle(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("answering", answering)
        outState.putString("enablingCamera", enablingCamera)
        outState.putString("sharing", sharing)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (!Calls.actions.accepts(intent.identifier)) return
        if (intent.getBooleanExtra(EXTRA_ANSWER, false) && Calls.current?.phase == CallPhase.RINGING) answer()
    }

    override fun onStart() {
        super.onStart()
        Calls.onScreenChange = { refresh() }
        handler.post(tick)
        refresh()
    }

    override fun onStop() {
        super.onStop()
        Calls.onScreenChange = null
        handler.removeCallbacks(tick)
        hidePictures()
        holdToEar(false)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------- the screen

    private fun dp(value: Int) = Ui.dp(this, value)

    private fun build(): View {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = FrameLayout(this).apply { setBackgroundColor(BACKGROUND) }
        if (Appearance.current(this) == Appearance.FULL) {
            backdrop = FrameLayout(this).also { root.addView(it, FrameLayout.LayoutParams(match, match)) }
        }
        theirs = FrameLayout(this)
        root.addView(theirs, FrameLayout.LayoutParams(match, match))
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(column) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(dp(16), bars.top + dp(16), dp(16), bars.bottom + dp(20))
            insets
        }
        name = Ui.text(this, "", 26f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER_HORIZONTAL }
        status = Ui.text(this, "", 16f, Color.WHITE).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(6), 0, dp(12))
        }
        column.addView(name, LinearLayout.LayoutParams(match, wrap))
        column.addView(status, LinearLayout.LayoutParams(match, wrap))
        ours = FrameLayout(this)
        column.addView(ours, LinearLayout.LayoutParams(dp(104), dp(148)).apply { gravity = Gravity.END })
        column.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        tools = LinearLayout(this).apply { gravity = Gravity.CENTER }
        buttons = LinearLayout(this).apply { gravity = Gravity.CENTER }
        column.addView(tools, LinearLayout.LayoutParams(match, wrap))
        column.addView(buttons, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(14) })
        root.addView(column, FrameLayout.LayoutParams(match, match))
        return root
    }

    private fun refresh() {
        val info = Calls.current
        if (info == null) {
            leave()
            return
        }
        leaving = false
        name.text = Calls.nameFor(info.peer)
        status.text = statusOf(info)
        val controls = Calls.controls
        val ringing = info.phase == CallPhase.RINGING
        if (!ringing) showPictures(info.id)
        val pictures = info.theirVideo || controls.camera
        updateArt(info.video || controls.camera, pictures || info.theirScreen || controls.screen ||
            resources.configuration.screenHeightDp < 600)
        theirs.visibility = if (info.theirVideo) View.VISIBLE else View.INVISIBLE
        ours.visibility = if (!ringing && controls.camera && !controls.screen) View.VISIBLE else View.GONE
        holdToEar(!ringing && !pictures && !controls.screen && !Calls.speaker)

        tools.removeAllViews()
        buttons.removeAllViews()
        if (ringing) {
            buttons.addView(button("Decline", R.drawable.ss_call, HANG_UP) { Calls.hangUp() })
            buttons.addView(button("Answer", if (info.video) R.drawable.ss_video else R.drawable.ss_call, ANSWER) { answer() })
            return
        }
        tools.addView(button(if (controls.muted) "Unmute" else "Mute", R.drawable.ss_mic, shade(controls.muted)) { Calls.toggleMute() })
        tools.addView(button("Speaker", R.drawable.ss_speaker, shade(Calls.speaker)) { Calls.toggleSpeaker() })
        tools.addView(button("Video", R.drawable.ss_video, shade(controls.camera)) { camera() })
        if (controls.camera) tools.addView(button("Flip", R.drawable.ss_camera, shade(false)) { Calls.flipCamera() })
        tools.addView(button(if (controls.screen) "Stop" else "Screen", R.drawable.ss_share_display, shade(controls.screen)) { screen() })
        buttons.addView(button("Hang up", R.drawable.ss_call, HANG_UP) { Calls.hangUp() })
    }

    private fun statusOf(info: CallInfo): String = when (info.phase) {
        CallPhase.RINGING -> if (info.video) "Incoming video call" else "Incoming call"
        CallPhase.CALLING -> if (info.ringing) "Ringing…" else "Calling…"
        CallPhase.CONNECTING -> "Connecting…"
        CallPhase.RECONNECTING -> "Lost them for a moment. Reconnecting…"
        CallPhase.CONNECTED -> listOfNotNull(
            Formatting.duration(Calls.secondsConnected().toInt()),
            "you are sharing your screen".takeIf { Calls.controls.screen },
            "they are sharing their screen".takeIf { info.theirScreen },
            "they are muted".takeIf { info.theyAreMuted }
        ).joinToString(" · ")
    }

    private fun shade(on: Boolean) = if (on) ON else OFF

    private fun button(label: String, icon: Int, colour: Int, onTap: () -> Unit): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            contentDescription = label
            isClickable = true
            isFocusable = true
            setOnClickListener { onTap() }
            // Let five controls share the available width on compact phones.
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, dp(4), 0, dp(4))
        }
        column.addView(Ui.icon(this, icon, "", 26, Color.WHITE).apply {
            background = Ui.round(this@CallActivity, colour, 34)
            val endCall = colour == HANG_UP
            if (endCall) rotation = 135f
            val side = if (endCall || colour == ANSWER) 66 else if (resources.configuration.screenWidthDp < 350) 48 else 56
            val inset = dp((side - 26) / 2)
            setPadding(inset, inset, inset, inset)
            layoutParams = LinearLayout.LayoutParams(dp(side), dp(side))
        })
        column.addView(Ui.text(this, label, 12f, Color.WHITE).apply { gravity = Gravity.CENTER_HORIZONTAL })
        return column
    }

    // ------------------------------------------------------------- the buttons

    private fun answer() {
        val wanted = listOfNotNull(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA.takeIf { Calls.current?.video == true }
        ).filterNot(::has)
        if (wanted.isEmpty()) Calls.answer() else if (answering == null) {
            answering = Calls.actions.token
            askToAnswer.launch(wanted.toTypedArray())
        }
    }

    private fun camera() {
        if (Calls.controls.camera || has(Manifest.permission.CAMERA)) {
            Calls.toggleCamera()
        } else {
            if (enablingCamera != null) return
            enablingCamera = Calls.actions.token
            askForCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun screen() {
        if (Calls.controls.screen) {
            Calls.stopScreen()
            return
        }
        val target = Calls.actions.token ?: return
        Ui.confirm(
            this,
            "Share your screen?",
            "${Calls.nameFor(Calls.current?.peer.orEmpty())} will see everything on it, including messages and notifications that pop up. Secret Squirrel's own chats stay hidden.",
            "Choose what to share"
        ) {
            if (!Calls.actions.accepts(target) || sharing != null) return@confirm
            sharing = target
            val manager = getSystemService(MediaProjectionManager::class.java)
            askForScreen.launch(manager.createScreenCaptureIntent())
        }
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------- odds and ends

    private fun showPictures(callId: String) {
        // When both people ring at once, one call quietly takes the other's place.
        if (shownFor == callId) return
        shownFor = callId
        Calls.showIn(theirs, ours)
    }

    private fun hidePictures() {
        if (shownFor.isEmpty()) return
        shownFor = ""
        Calls.stopShowing()
    }

    /** Turns the screen off against an ear, on voice calls only. */
    @SuppressLint("WakelockTimeout")
    private fun holdToEar(on: Boolean) {
        val lock = ear ?: return
        if (on && !lock.isHeld) lock.acquire() else if (!on && lock.isHeld) lock.release()
    }

    private fun leave() {
        if (leaving) return
        leaving = true
        holdToEar(false)
        tools.removeAllViews()
        buttons.removeAllViews()
        shownFor = ""
        backdrop?.visibility = View.GONE
        theirs.visibility = View.INVISIBLE
        ours.visibility = View.INVISIBLE
        status.text = Calls.problem.ifBlank {
            when (Calls.lastEnd) {
                CallEnd.BUSY -> "They are on another call"
                CallEnd.NO_ANSWER -> "No answer"
                CallEnd.DECLINED -> "Call declined"
                CallEnd.FAILED -> "Could not connect"
                else -> "Call ended"
            }
        }
        handler.postDelayed({ if (Calls.current == null) finish() else refresh() }, if (Calls.problem.isBlank()) 1_500L else 4_000L)
    }

    companion object {
        private const val EXTRA_ANSWER = "answer"
        private val BACKGROUND = Color.rgb(16, 20, 27)
        private val HANG_UP = Color.rgb(209, 52, 70)
        private val ANSWER = Color.rgb(34, 139, 74)
        private val ON = Color.rgb(0, 116, 103)
        private val OFF = Color.argb(235, 32, 66, 75)

        fun intent(context: Context, answer: Boolean): Intent = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setIdentifier(Calls.actions.token)
            .putExtra(EXTRA_ANSWER, answer)
    }
}
