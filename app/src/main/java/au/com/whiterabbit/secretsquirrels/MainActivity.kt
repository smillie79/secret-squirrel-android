package au.com.whiterabbit.secretsquirrels

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : AppCompatActivity() {

    private sealed class Dest {
        object Welcome : Dest()
        object CreateIdentity : Dest()
        object LockSetup : Dest()
        object LocalOnlyNotice : Dest()
        object Unlock : Dest()
        data class SetPin(val returnTo: Dest) : Dest()
        object Chats : Dest()
        object Calls : Dest()
        object Settings : Dest()
        data class ChatScreen(val chatId: String) : Dest()
        object Search : Dest()
        object Invite : Dest()
        data class FirstContact(val contactId: String) : Dest()
        data class ContactSettings(val contactId: String) : Dest()
        data class Verify(val contactId: String) : Dest()
        object EditProfile : Dest()
        object Contacts : Dest()
        object Blocked : Dest()
        data class ContactEdit(val contactId: String?) : Dest()
        object SaveCopy : Dest()
        object DeleteIdentity : Dest()
        object SecurityExplainer : Dest()
        data class Report(val contactId: String) : Dest()
        data class CallScreen(val contactId: String, val video: Boolean) : Dest()
        data class VoiceRecorder(val chatId: String) : Dest()
    }

    private lateinit var store: VaultStore
    private var data = VaultData()
    private var hasIdentity = false
    private var current: Dest = Dest.Welcome
    private val backStack = ArrayDeque<Dest>()
    private var sessionUnlocked = true
    private var suppressLockOnce = false
    private var securityPosture: SecurityPosture? = null
    private val io = Executors.newSingleThreadExecutor()
    private val nearbyIo = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())

    /** Tracks privacy-state generation and identity epoch across threads. */
    private val directorySync = DirectorySyncCoordinator()
    private var directorySyncRetryScheduled = false
    private var directoryHandleRetryCount = 0
    private var identityDeletionInProgress = false
    /** Non-null while failed/interrupted deletion blocks all onboarding until retried. */
    private var cleanupBlocked: CleanupBlockState? = null
    @Volatile
    private var nearbyRevealInFlight = false
    private var nearbyFlowGeneration = 0

    private var draftHandle = ""
    private var draftName = ""
    private var draftAvatar = "ss_shadow"
    private var draftAvatarMediaId = ""
    private var pendingInvite: String? = null
    private var pendingAvatarTarget: String? = null
    private val avatarBitmapCache = HashMap<String, Bitmap>()

    private var pinStage = 0
    private var pinFirst = ""
    private var pinError = ""
    private var pinOnboarding = true
    private var pinBusy = false

    private var pendingChatId: String? = null
    private var pendingVoiceChatId: String? = null
    private var cameraFile: File? = null
    private var cameraChatId: String? = null

    private var recorder: MediaRecorder? = null
    /** Voice notes are recorded into memory through a pipe; nothing plaintext touches disk. */
    private var recordPipeWrite: ParcelFileDescriptor? = null
    private var recordBuffer: ByteArrayOutputStream? = null
    private var recordReader: Thread? = null
    private var recordChatId: String? = null
    private var recordStartedAt = 0L
    private var recordDurationView: TextView? = null
    private val recordTicker = object : Runnable {
        override fun run() {
            val started = recordStartedAt
            if (started <= 0L || recorder == null) return
            val elapsed = ((System.currentTimeMillis() - started) / 1000L).toInt().coerceAtMost(300)
            recordDurationView?.text = Formatting.duration(elapsed)
            uiHandler.postDelayed(this, 250L)
        }
    }

    private var expiryRenderPending = false
    private var pendingClipValue: String? = null
    private var pendingClipDeadline = 0L
    private val expiryTicker = object : Runnable {
        override fun run() {
            val purge = purgeExpiredMessages()
            if (purge != null && purge.removed > 0 && expiryAffectsScreen(purge)) expiryRenderPending = true
            // Redrawing rebuilds the screen, so wait while the user has text typed.
            if (expiryRenderPending && !isFinishing && !isDestroyed && !userIsTyping()) {
                expiryRenderPending = false
                render()
            }
            uiHandler.postDelayed(this, EXPIRY_CHECK_MS)
        }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var playingMessageId: String? = null

    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        suppressLockOnce = false
        if (uri != null) handlePickedUri(uri, preferPhoto = true)
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        suppressLockOnce = false
        if (uri != null) handlePickedUri(uri, preferPhoto = false)
    }

    private val pickAvatar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        suppressLockOnce = false
        val target = pendingAvatarTarget
        pendingAvatarTarget = null
        if (uri == null || target == null) return@registerForActivityResult
        io.execute {
            val processed = prepareAvatarPhoto(uri)
            val mediaId = processed?.let {
                try {
                    store.saveMedia(it)
                } catch (e: Exception) {
                    null
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (mediaId != null) {
                    setAvatarPhoto(target, mediaId)
                    Ui.toast(this, "Photo updated.")
                } else {
                    Ui.toast(this, "Could not use that photo. Try a smaller image.")
                }
            }
        }
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        suppressLockOnce = false
        val file = cameraFile
        val chatId = cameraChatId
        cameraFile = null
        cameraChatId = null
        if (ok && file != null && file.exists() && chatId != null) {
            try {
                val bytes = file.readBytes()
                if (bytes.isNotEmpty() && bytes.size <= MAX_MEDIA_BYTES) {
                    val mediaId = store.saveMedia(bytes)
                    addMediaMessage(chatId, MsgKind.PHOTO, mediaId, "Photo", "image/jpeg", "")
                }
            } catch (e: Exception) {
                Ui.toast(this, "Could not keep that photo.")
            }
        }
        file?.delete()
        pendingChatId = null
        if (current is Dest.ChatScreen) render()
    }

    private val exportChats = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        suppressLockOnce = false
        finishExport("chats", uri)
    }

    private val exportContacts = registerForActivityResult(ActivityResultContracts.CreateDocument("text/x-vcard")) { uri ->
        suppressLockOnce = false
        finishExport("contacts", uri)
    }

    private val exportMedia = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        suppressLockOnce = false
        finishExport("media", uri)
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val chatId = pendingVoiceChatId
        pendingVoiceChatId = null
        if (granted && chatId != null) {
            startRecording(chatId)
        } else if (!granted) {
            Ui.toast(this, "Microphone permission is needed for voice notes.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        store = VaultStore(this)
        var showUnreadableNotice = false
        val pendingCleanup = store.hasPendingCleanup()
        if (pendingCleanup) {
            // A previous deletion was interrupted or incomplete. Do not open the old
            // vault; finish verified cleanup before allowing normal app startup.
            data = VaultData()
            hasIdentity = false
            sessionUnlocked = true
            current = Dest.Welcome
        } else {
            when (val opened = store.open()) {
                is VaultStore.OpenResult.Ready -> {
                    data = opened.data
                    hasIdentity = data.identity.handle.isNotBlank()
                    sessionUnlocked = true
                    current = when {
                        !data.settings.onboardingDone -> if (hasIdentity) Dest.LocalOnlyNotice else Dest.Welcome
                        else -> Dest.Chats
                    }
                    if (opened.needsSave) save()
                    startLegacyMediaMigration()
                    if (data.settings.onboardingDone && hasIdentity) syncDirectoryProfile()
                }
                VaultStore.OpenResult.Locked -> {
                    // Nothing is decrypted until the PIN is entered. This placeholder only
                    // drives the lock screen; save() refuses to write while the store is locked.
                    data = VaultData(settings = SettingsState(onboardingDone = true, appLockEnabled = true))
                    hasIdentity = false
                    sessionUnlocked = false
                    current = Dest.Unlock
                }
                VaultStore.OpenResult.Empty, VaultStore.OpenResult.Unreadable -> {
                    showUnreadableNotice = opened == VaultStore.OpenResult.Unreadable
                    data = VaultData()
                    hasIdentity = false
                    sessionUnlocked = true
                    current = Dest.Welcome
                    if (opened == VaultStore.OpenResult.Empty) startLegacyMediaMigration()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })
        io.execute {
            if (!pendingCleanup) store.cleanupTemp()
            val posture = SecurityGuard.evaluate(applicationContext)
            runOnUiThread {
                securityPosture = posture
                if (!isFinishing && !isDestroyed && current == Dest.Settings) render()
            }
        }
        render()
        if (pendingCleanup) {
            resumePendingCleanup()
        } else if (showUnreadableNotice) {
            Ui.alert(
                this,
                "Starting fresh",
                "Secret Squirrel couldn't open the chats saved on this phone, so it is starting as a new identity. The unreadable data was set aside rather than overwritten."
            )
        }
    }

    private fun startLegacyMediaMigration() {
        val keep = referencedMediaIds()
        io.execute {
            try {
                store.migrateLegacyMedia()
            } catch (e: Exception) {
                // Legacy media stays readable; migration retries on the next launch.
            }
            try {
                // Remove encrypted media left behind by an abandoned onboarding photo.
                store.sweepOrphanMedia(keep)
            } catch (e: Exception) {
                // Never risk data loss on a cleanup error; retry on the next launch.
            }
        }
    }

    private fun referencedMediaIds(): Set<String> {
        val keep = mutableSetOf<String>()
        if (data.identity.avatarMediaId.isNotBlank()) keep.add(data.identity.avatarMediaId)
        data.contacts.forEach { if (it.avatarMediaId.isNotBlank()) keep.add(it.avatarMediaId) }
        data.chats.forEach { chat ->
            chat.messages.forEach { message ->
                if (message.mediaId.isNotBlank()) keep.add(message.mediaId)
            }
        }
        return keep
    }

    private fun discardDraftAvatarPhoto() {
        if (draftAvatarMediaId.isNotBlank()) {
            store.deleteMedia(draftAvatarMediaId)
            draftAvatarMediaId = ""
        }
    }

    override fun onStart() {
        super.onStart()
        uiHandler.removeCallbacks(expiryTicker)
        uiHandler.post(expiryTicker)
        if (cleanupBlocked == null && data.settings.onboardingDone && data.settings.appLockEnabled && !sessionUnlocked &&
            current != Dest.Unlock && current !is Dest.SetPin && current != Dest.LockSetup
        ) {
            backStack.clear()
            current = Dest.Unlock
            render()
        }
        updateNearbyDiscovery()
        if (cleanupBlocked == null && data.settings.onboardingDone && hasIdentity && sessionUnlocked && data.settings.directorySyncPending) {
            syncDirectoryProfile()
        }
    }

    override fun onStop() {
        super.onStop()
        uiHandler.removeCallbacks(expiryTicker)
        if (!suppressLockOnce && !isChangingConfigurations && data.settings.appLockEnabled && data.settings.onboardingDone) {
            sessionUnlocked = false
        }
        suppressLockOnce = false
        nearbyFlowGeneration++
        NearbyDiscovery.stopResponder()
        NearbyDiscovery.onRevealRequested = null
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacksAndMessages(null)
        stopPlayback()
        abortRecordingSilently()
        nearbyFlowGeneration++
        NearbyDiscovery.stopResponder()
        NearbyDiscovery.onRevealRequested = null
        io.shutdownNow()
        nearbyIo.shutdownNow()
    }

    // ---------------------------------------------------------------- rendering

    private fun dp(value: Int): Int = Ui.dp(this, value)

    private fun applySecureFlag() {
        if (data.settings.screenCaptureProtection) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun render() {
        purgeExpiredMessages()
        applySecureFlag()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.color(this@MainActivity, R.color.ss_background))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(0, bars.top, 0, maxOf(bars.bottom, ime.bottom))
            insets
        }
        val blocked = cleanupBlocked
        val view: View = if (blocked != null) {
            renderCleanupBlocked(blocked)
        } else when (val dest = current) {
            Dest.Welcome -> renderWelcome()
            Dest.CreateIdentity -> renderCreateIdentity()
            Dest.LockSetup -> renderPinSetup(onboarding = true, returnTo = Dest.LocalOnlyNotice)
            Dest.LocalOnlyNotice -> renderLocalOnlyNotice()
            Dest.Unlock -> renderUnlock()
            is Dest.SetPin -> renderPinSetup(onboarding = false, returnTo = dest.returnTo)
            Dest.Chats -> renderChats()
            Dest.Calls -> renderCalls()
            Dest.Settings -> renderSettings()
            is Dest.ChatScreen -> renderChat(dest.chatId)
            Dest.Search -> renderSearch()
            Dest.Invite -> renderInvite()
            is Dest.FirstContact -> renderFirstContact(dest.contactId)
            is Dest.ContactSettings -> renderContactSettings(dest.contactId)
            is Dest.Verify -> renderVerify(dest.contactId)
            Dest.EditProfile -> renderEditProfile()
            Dest.Contacts -> renderContacts()
            Dest.Blocked -> renderBlocked()
            is Dest.ContactEdit -> renderContactEdit(dest.contactId)
            Dest.SaveCopy -> renderSaveCopy()
            Dest.DeleteIdentity -> renderDeleteIdentity()
            Dest.SecurityExplainer -> renderSecurityExplainer()
            is Dest.Report -> renderReport(dest.contactId)
            is Dest.CallScreen -> renderCallScreen(dest.contactId, dest.video)
            is Dest.VoiceRecorder -> renderVoiceRecorder(dest.chatId)
        }
        root.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        updateNearbyDiscovery()
        ViewCompat.requestApplyInsets(root)
    }

    private fun navigate(dest: Dest) {
        if (current != dest) backStack.addLast(current)
        current = dest
        render()
    }

    private fun navigateRoot(dest: Dest) {
        backStack.clear()
        current = dest
        render()
    }

    private fun handleBack() {
        if (cleanupBlocked != null) {
            moveTaskToBack(true)
            return
        }
        when (current) {
            is Dest.VoiceRecorder -> {
                stopRecording(send = false)
                return
            }
            is Dest.CallScreen -> {
                goBack()
                return
            }
            else -> {}
        }
        if (current == Dest.CreateIdentity && !hasIdentity) discardDraftAvatarPhoto()
        if (backStack.isNotEmpty()) {
            current = backStack.removeLast()
            render()
        } else if (current == Dest.Welcome || current == Dest.CreateIdentity) {
            finish()
        } else if (current == Dest.Unlock || current == Dest.Chats || current == Dest.Calls || current == Dest.Settings) {
            moveTaskToBack(true)
        } else {
            moveTaskToBack(true)
        }
    }

    private fun goBack() {
        if (current == Dest.CreateIdentity && !hasIdentity) discardDraftAvatarPhoto()
        if (backStack.isNotEmpty()) {
            current = backStack.removeLast()
            render()
        } else if (current == Dest.Welcome || current == Dest.CreateIdentity) {
            finish()
        } else {
            moveTaskToBack(true)
        }
    }

    private fun screenScaffold(title: String, showBack: Boolean = true, build: (LinearLayout) -> Unit): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        if (showBack) {
            bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Back") { goBack() })
        } else {
            bar.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        }
        bar.addView(Ui.text(this, title, 21f, Ui.color(this, R.color.ss_text), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        root.addView(bar)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(28))
        }
        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        build(col)
        return root
    }

    private fun centeredScroll(build: (LinearLayout) -> Unit): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(28))
        }
        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        build(col)
        return root
    }

    private fun addBottomNav(root: LinearLayout, active: String) {
        val line = View(this).apply {
            setBackgroundColor(Ui.color(this@MainActivity, R.color.ss_secondary))
            alpha = 0.2f
        }
        root.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val items = listOf(
            Triple("chats", "Chats", R.drawable.ss_chats),
            Triple("calls", "Calls", R.drawable.ss_call),
            Triple("settings", "Settings", R.drawable.ss_settings)
        )
        for ((key, label, iconRes) in items) {
            val selected = key == active
            val tint = if (selected) Ui.color(this, R.color.ss_outgoing) else Ui.color(this, R.color.ss_secondary)
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                contentDescription = label
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    when (key) {
                        "chats" -> navigateRoot(Dest.Chats)
                        "calls" -> navigateRoot(Dest.Calls)
                        else -> navigateRoot(Dest.Settings)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f)
            }
            val icon = Ui.icon(this, iconRes, label, 24, tint)
            icon.layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            item.addView(icon)
            item.addView(Ui.text(this, label, 12f, tint, bold = selected).apply { gravity = Gravity.CENTER_HORIZONTAL })
            nav.addView(item)
        }
        root.addView(nav, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    // ------------------------------------------------------------------ onboarding

    private fun renderWelcome(): LinearLayout {
        return centeredScroll { col ->
            val mark = ImageView(this).apply {
                setImageResource(R.drawable.ss_shadow)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(190), dp(190)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(mark)
            col.addView(Ui.text(this, "Secret Squirrel", 30f, Ui.color(this, R.color.ss_text), bold = true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 8))
            col.addView(Ui.text(this, "Private chats, calls and voice notes.", 19f, Ui.color(this, R.color.ss_text), bold = true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 16))
            val proof = Ui.card(this)
            proof.addView(proofRow(R.drawable.ss_lock, "No phone or email needed. No contact upload."))
            proof.addView(proofRow(R.drawable.ss_person, "Just a unique #handle like #pinkelephant."))
            proof.addView(proofRow(R.drawable.ss_shield, "Encrypted on this phone. No server copy or account."))
            col.addView(proof)
            col.addView(Ui.primaryButton(this, "Get started") {
                draftHandle = Handles.generate()
                draftName = ""
                draftAvatar = "ss_shadow"
                discardDraftAvatarPhoto()
                navigate(Dest.CreateIdentity)
            })
            col.addView(Ui.secondaryButton(this, "I have an invite") {
                showInviteEntryDialog()
            })
            col.addView(Ui.textButton(this, "How it works") { navigate(Dest.SecurityExplainer) })
            col.addView(Ui.spacer(this, 12))
            col.addView(Ui.muted(this, "No account recovery or cloud backup. If you lose this phone, your chats are gone. Secret Squirrel is free of ads and trackers.", 12f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
    }

    private fun proofRow(iconRes: Int, text: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
            addView(Ui.icon(this@MainActivity, iconRes, "", 20, Ui.color(this@MainActivity, R.color.ss_outgoing)))
            addView(Ui.body(this@MainActivity, text, 14f).apply {
                setPadding(dp(10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
    }

    private fun showInviteEntryDialog() {
        val input = Ui.editText(this, "ss://invite?... or #handle")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("I have an invite")
            .setMessage("Paste an invite link or a #handle. You will create your own identity first.")
            .setView(wrap)
            .setPositiveButton("Continue") { _, _ ->
                val raw = input.text.toString().trim()
                if (Invites.parse(raw) == null) {
                    Ui.toast(this, "That invite does not look right.")
                } else {
                    pendingInvite = raw
                    draftHandle = Handles.generate()
                    draftName = ""
                    draftAvatar = "ss_shadow"
                    discardDraftAvatarPhoto()
                    navigate(Dest.CreateIdentity)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun renderCreateIdentity(): LinearLayout {
        if (draftHandle.isBlank()) draftHandle = Handles.generate()
        return centeredScroll { col ->
            col.addView(Ui.muted(this, "Step 1 of 2", 12f))
            col.addView(Ui.heading(this, "Choose your Secret Squirrel identity", 24f).apply { setPadding(0, dp(4), 0, dp(12)) })
            val avatar = avatarView(draftAvatar, draftAvatarMediaId, 104, if (draftAvatarMediaId.isNotBlank()) "Selected avatar: your photo" else "Selected avatar: ${Ui.avatarLabel(draftAvatar)}")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(104), dp(104)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(avatar)
            col.addView(Ui.textButton(this, "Choose avatar or photo") {
                showAvatarPicker(draftAvatar, draftAvatarMediaId, "draft")
            })
            col.addView(Ui.muted(this, "Display name (optional)", 12f))
            val nameField = Ui.editText(this, "Name or nickname", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40, draftName)
            nameField.addTextChangedListener(simpleWatcher { draftName = it })
            col.addView(nameField)
            col.addView(Ui.muted(this, "People you message will see this. It does not have to be your real name, and you can change it later.", 12f))
            col.addView(Ui.spacer(this, 12))
            val handleCard = Ui.card(this)
            handleCard.addView(Ui.sectionLabel(this, "Your handle"))
            handleCard.addView(Ui.text(this, draftHandle, 26f, Ui.color(this, R.color.ss_outgoing), bold = true))
            handleCard.addView(Ui.muted(this, "This is how people find and add you. Handles are unique; your display name can be anything.", 13f))
            handleCard.addView(Ui.compactButton(this, "Give me another") {
                draftHandle = Handles.generate()
                render()
            }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) } })
            col.addView(handleCard)
            val reminder = Ui.card(this)
            reminder.addView(Ui.body(this, "This phone is your account. There is no recovery if you lose it — you can save a copy of anything you want to keep later.", 13f))
            col.addView(reminder)
            col.addView(Ui.primaryButton(this, "Continue") { createIdentityAndContinue(draftName) })
            col.addView(Ui.textButton(this, "Skip name for now") { createIdentityAndContinue("") })
        }
    }

    private fun createIdentityAndContinue(name: String) {
        val error = Handles.validateDisplayName(name)
        if (error != null) {
            Ui.alert(this, "Check that name", error)
            return
        }
        val handle = Handles.canonical(draftHandle)
        if (handle == null) {
            Ui.alert(this, "Check that handle", "Handles use lowercase letters and numbers.")
            return
        }
        val fingerprint = try {
            IdentityKeyStore.createFresh()
        } catch (e: Exception) {
            Ui.alert(this, "Identity key unavailable", "Secret Squirrel could not create a local identity key on this device.")
            return
        }
        data.identity = Identity(
            handle = handle,
            displayName = name.trim(),
            avatar = Handles.validAvatar(draftAvatar),
            fingerprint = fingerprint,
            phone = "",
            email = "",
            createdAt = System.currentTimeMillis(),
            avatarMediaId = draftAvatarMediaId
        )
        draftAvatarMediaId = ""
        hasIdentity = true
        save()
        pinStage = 0
        pinFirst = ""
        pinError = ""
        navigate(Dest.LockSetup)
    }

    private fun renderPinSetup(onboarding: Boolean, returnTo: Dest): LinearLayout {
        pinOnboarding = onboarding
        return centeredScroll { col ->
            if (onboarding) col.addView(Ui.muted(this, "Step 2 of 2", 12f))
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_professor)
                contentDescription = "Professor the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(130), dp(130)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            if (pinStage == 0) {
                col.addView(Ui.heading(this, "Lock Secret Squirrel", 24f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.body(this, "Use a 6-digit PIN so nobody else can open your chats.", 15f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.primaryButton(this, "Set a 6-digit PIN") {
                    pinStage = 1
                    pinFirst = ""
                    pinError = ""
                    render()
                })
                col.addView(Ui.secondaryButton(this, "Not now") {
                    if (onboarding) {
                        data.settings.appLockEnabled = false
                        store.clearPin()
                        save()
                        navigate(Dest.LocalOnlyNotice)
                    } else {
                        pinStage = 0
                        goBack()
                    }
                })
                col.addView(Ui.muted(this, "You can turn this on later in Settings. Messages on this phone are still encrypted at rest.", 12f).apply {
                    setPadding(0, dp(12), 0, 0)
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            } else {
                col.addView(Ui.heading(this, if (pinStage == 1) "Choose a 6-digit PIN" else "Confirm your PIN", 24f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.spacer(this, 8))
                val pinField = Ui.editText(this, "6 digits", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6)
                pinField.gravity = Gravity.CENTER
                col.addView(pinField)
                if (pinError.isNotBlank()) {
                    col.addView(Ui.text(this, pinError, 13f, Color.rgb(184, 59, 50)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                }
                col.addView(Ui.muted(this, "No PIN hint and no recovery question. If you forget your PIN you must reset the app and lose local history.", 12f).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
                col.addView(Ui.primaryButton(this, "Continue") {
                    val pin = pinField.text.toString().trim()
                    if (!Regex("^\\d{6}$").matches(pin)) {
                        pinError = "Use exactly 6 digits."
                        render()
                    } else if (pinStage == 1) {
                        pinFirst = pin
                        pinStage = 2
                        pinError = ""
                        render()
                    } else if (pin != pinFirst) {
                        pinError = "PINs did not match. Try again."
                        pinStage = 1
                        pinFirst = ""
                        render()
                    } else {
                        if (pinBusy) return@primaryButton
                        pinBusy = true
                        // Deriving the PIN key is deliberately slow; keep it off the main thread.
                        io.execute {
                            val ok = try {
                                store.setPin(pin)
                                true
                            } catch (e: Exception) {
                                false
                            }
                            runOnUiThread {
                                pinBusy = false
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (!ok) {
                                    pinError = "Could not set the PIN. Try again."
                                    pinStage = 1
                                    pinFirst = ""
                                    render()
                                    return@runOnUiThread
                                }
                                data.settings.appLockEnabled = true
                                save()
                                store.recordPinSuccess()
                                pinStage = 0
                                pinFirst = ""
                                pinError = ""
                                if (onboarding) navigate(Dest.LocalOnlyNotice) else navigateRoot(returnTo)
                            }
                        }
                    }
                })
                col.addView(Ui.secondaryButton(this, "Back") {
                    pinStage = 0
                    pinFirst = ""
                    pinError = ""
                    render()
                })
            }
        }
    }

    private fun renderLocalOnlyNotice(): LinearLayout {
        return centeredScroll { col ->
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_shadow)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(160), dp(160)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            col.addView(Ui.heading(this, "This phone is your account.", 25f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "Secret Squirrel caches your messages, media and identity on this phone only. There is no account recovery, cloud backup or restore. If you clear Secret Squirrel's storage in Android settings, uninstall the app, or lose/reset this phone, your #handle and chat history are gone.", 15f))
            val card = Ui.card(this)
            card.addView(Ui.body(this, "Want to keep something? You can save a copy of chats, photos, voice notes or contacts from Settings whenever you choose.", 14f))
            col.addView(card)
            col.addView(Ui.primaryButton(this, "Start chatting") {
                data.settings.onboardingDone = true
                save()
                syncDirectoryProfile()
                consumePendingInviteOrChats()
            })
            col.addView(Ui.textButton(this, "How saving a copy works") {
                Ui.alert(
                    this,
                    "Save a copy",
                    "Go to Settings, then Save a copy. You can export your chats, media and contacts to files you choose. Saved files are not protected by Secret Squirrel's encryption, and there is no restore or import."
                )
            })
        }
    }

    private fun consumePendingInviteOrChats() {
        val raw = pendingInvite
        pendingInvite = null
        if (raw != null) {
            val invite = Invites.parse(raw)
            if (invite != null && !(invite.token.isNotBlank() && invite.isExpired())) {
                openInviteContact(invite) { contact ->
                    backStack.clear()
                    backStack.addLast(Dest.Chats)
                    current = Dest.FirstContact(contact.id)
                    render()
                }
                return
            }
        }
        navigateRoot(Dest.Chats)
    }

    private fun renderUnlock(): LinearLayout {
        return centeredScroll { col ->
            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ss_lock)
                imageTintList = android.content.res.ColorStateList.valueOf(Ui.color(this@MainActivity, R.color.ss_outgoing))
                contentDescription = "Locked"
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(icon)
            col.addView(Ui.heading(this, "Secret Squirrel", 26f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "Enter your 6-digit PIN", 15f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            val pinField = Ui.editText(this, "PIN", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6)
            pinField.gravity = Gravity.CENTER
            col.addView(pinField)
            val error = Ui.text(this, "", 13f, Color.rgb(184, 59, 50)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(error)
            val initialWait = PinAttempts.remaining(store.pinLockState(System.currentTimeMillis()).lockedUntil, System.currentTimeMillis())
            if (initialWait > 0L) error.text = lockoutMessage(initialWait)
            col.addView(Ui.primaryButton(this, "Unlock") {
                if (pinBusy) return@primaryButton
                val now = System.currentTimeMillis()
                val wait = PinAttempts.remaining(store.pinLockState(now).lockedUntil, now)
                if (wait > 0L) {
                    error.text = lockoutMessage(wait)
                    pinField.setText("")
                    return@primaryButton
                }
                val pin = pinField.text.toString().trim()
                pinField.setText("")
                if (!Regex("^\\d{6}$").matches(pin)) {
                    error.text = this@MainActivity.getString(R.string.pin_enter_six)
                    return@primaryButton
                }
                pinBusy = true
                error.text = this@MainActivity.getString(R.string.pin_checking)
                // PIN key derivation is deliberately slow; keep it off the main thread.
                io.execute {
                    val outcome = try {
                        store.unlock(pin)
                    } catch (e: Exception) {
                        VaultStore.UnlockOutcome(false)
                    }
                    runOnUiThread {
                        pinBusy = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (outcome.ok) {
                            store.recordPinSuccess()
                            val unlocked = outcome.data
                            if (unlocked != null) {
                                data = unlocked
                                hasIdentity = data.identity.handle.isNotBlank()
                                if (outcome.needsSave) save()
                                startLegacyMediaMigration()
                            }
                            sessionUnlocked = true
                            backStack.clear()
                            current = when {
                                !data.settings.onboardingDone && hasIdentity -> Dest.LocalOnlyNotice
                                !data.settings.onboardingDone -> Dest.Welcome
                                else -> Dest.Chats
                            }
                            render()
                            if (data.settings.onboardingDone && hasIdentity) syncDirectoryProfile()
                        } else {
                            val failedAt = System.currentTimeMillis()
                            val state = store.recordPinFailure(failedAt)
                            val limit = store.wipeAfterFailures()
                            if (limit > 0 && state.failures >= limit) {
                                beginIdentityDeletion { outcome ->
                                    Ui.alert(
                                        this@MainActivity,
                                        "Secret Squirrel erasure",
                                        "There were $limit incorrect PINs in a row, so Secret Squirrel started erasing your identity and all chats on this phone, as set in Settings.\n\n" +
                                            LocalDeletionMessages.complete(outcome)
                                    )
                                }
                                return@runOnUiThread
                            }
                            val nextWait = PinAttempts.remaining(state.lockedUntil, failedAt)
                            val base = if (nextWait > 0L) lockoutMessage(nextWait) else "Incorrect PIN. Try again."
                            val left = limit - state.failures
                            error.text = if (limit > 0 && left <= 3) {
                                "$base $left attempt${if (left == 1) "" else "s"} left before everything on this phone is erased."
                            } else {
                                base
                            }
                        }
                    }
                }
            })
            col.addView(Ui.textButton(this, "Forgot PIN?") {
                Ui.confirm(
                    this,
                    "No PIN recovery",
                    "There is no recovery. Resetting the app deletes your identity, keys and all chats on this phone.",
                    "Reset app"
                ) {
                    beginIdentityDeletion { outcome ->
                        Ui.alert(this@MainActivity, "App reset", LocalDeletionMessages.complete(outcome))
                    }
                }
            })
        }
    }

    private fun showDeletionPendingDialog(
        title: String = "Deleting identity…",
        message: String = "Removing your directory entry before erasing this phone's data…",
    ): AlertDialog {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), 0)
            addView(ProgressBar(this@MainActivity).apply {
                isIndeterminate = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })
            addView(Ui.muted(this@MainActivity, message, 13f).apply {
                setPadding(0, dp(10), 0, 0)
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setCancelable(false)
            .create()
        Ui.secureDialog(this, dialog)
        return dialog
    }

    /**
     * Lifecycle-aware deletion: attempt directory removal asynchronously with a bounded
     * timeout, then destroy local data and keys on an IO dispatcher only after that
     * attempt completes or times out. UI state changes stay on the main thread.
     */
    internal fun beginIdentityDeletion(onComplete: (LocalDeletionOutcome) -> Unit) {
        if (identityDeletionInProgress) return
        identityDeletionInProgress = true
        cleanupBlocked = null
        val unlockedSnapshot = sessionUnlocked
        val hadIdentitySnapshot = hasIdentity
        val handleSnapshot = data.identity.handle
        val fingerprintSnapshot = data.identity.fingerprint
        // Invalidate any queued/in-flight directory sync for the identity being deleted.
        directorySync.invalidateIdentity()
        directorySyncRetryScheduled = false
        nearbyRevealInFlight = false
        nearbyFlowGeneration++
        NearbyDiscovery.stopResponder()
        NearbyDiscovery.onRevealRequested = null
        NearbyDiscovery.localProfile = null
        stopPlayback()
        abortRecordingSilently()
        val pending = showDeletionPendingDialog()
        lifecycleScope.launch {
            var removal = DirectoryRemovalStatus.UNCONFIRMED
            var wipe: LocalWipeResult? = null
            var cleanupPendingSaved = false
            var markerSaved = false
            var markerFailure = false
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val resolved = IdentityDeletion.targetFor(
                        sessionUnlocked = unlockedSnapshot,
                        hasIdentity = hadIdentitySnapshot,
                        handle = handleSnapshot,
                        fingerprint = fingerprintSnapshot,
                        keystoreFingerprint = IdentityKeyStore.publicFingerprint(),
                        keystoreHasKey = IdentityKeyStore.hasKey(),
                    )
                    // Persist deletion intent before touching network, files or keys. If the
                    // marker cannot be saved, abort before any deletion so a later startup
                    // cannot erase an identity created while cleanup was pending.
                    val marked = store.markCleanupPending(DirectoryRemovalStatus.UNCONFIRMED.name)
                    resolved to marked
                }
                val target = prepared.first
                markerSaved = prepared.second
                if (!markerSaved) {
                    markerFailure = true
                } else {
                    removal = when (target) {
                        DeletionDirectoryTarget.NeverRegistered -> DirectoryRemovalStatus.NOT_APPLICABLE
                        DeletionDirectoryTarget.CannotConfirm -> DirectoryRemovalStatus.UNCONFIRMED
                        is DeletionDirectoryTarget.Remove -> withTimeoutOrNull(DELETION_TIMEOUT_MS) {
                            suspendCancellableCoroutine { cont ->
                                // Queue on the single-thread io executor so any in-flight
                                // registration and its stale-row cleanup finish first.
                                io.execute {
                                    val result = try {
                                        DirectoryClient.unregister(target.handle, target.fingerprint)
                                    } catch (_: Exception) {
                                        DirectoryUnregisterResult.UNAVAILABLE
                                    }
                                    if (cont.isActive) cont.resume(result)
                                }
                            }
                        }?.toRemovalStatus() ?: DirectoryRemovalStatus.UNAVAILABLE
                    }
                    val local = withContext(Dispatchers.IO) {
                        store.updatePendingCleanup(removal.name)
                        val result = store.wipe()
                        val saved = if (!result.success) {
                            store.markCleanupPending(removal.name) || store.hasPendingCleanup()
                        } else {
                            false
                        }
                        result to saved
                    }
                    wipe = local.first
                    cleanupPendingSaved = local.second
                }
            } finally {
                var completedWipe: LocalWipeResult? = wipe
                if (completedWipe == null && !markerFailure) {
                    // Cancellation or an unexpected error before the marker/wipe completed:
                    // finish cleanup off the UI thread. If the marker cannot be saved, do
                    // not touch local data; keep onboarding blocked in the live process.
                    val fallback = withContext(NonCancellable + Dispatchers.IO) {
                        val marked = if (markerSaved || store.hasPendingCleanup()) {
                            true
                        } else {
                            store.markCleanupPending(removal.name)
                        }
                        if (!marked) {
                            false to null
                        } else {
                            markerSaved = true
                            val result = store.wipe()
                            cleanupPendingSaved = if (!result.success) {
                                store.markCleanupPending(removal.name) || store.hasPendingCleanup()
                            } else {
                                false
                            }
                            true to result
                        }
                    }
                    if (!fallback.first) {
                        markerFailure = true
                    } else {
                        completedWipe = fallback.second
                    }
                }
                withContext(NonCancellable) {
                    uiHandler.removeCallbacksAndMessages(null)
                    try {
                        pending.dismiss()
                    } catch (_: Exception) {
                    }
                    identityDeletionInProgress = false
                    val finalWipe = completedWipe
                    if (markerFailure || finalWipe == null) {
                        val block = CleanupBlockState(removal, wipe = null, markerSaved = false)
                        cleanupBlocked = block
                        if (!isFinishing && !isDestroyed) {
                            render()
                            Ui.alert(this@MainActivity, "Deletion could not start", LocalDeletionMessages.blocked(block))
                        }
                    } else if (finalWipe.success) {
                        cleanupBlocked = null
                        finalizeLocalWipeUi()
                        if (!isFinishing && !isDestroyed) {
                            onComplete(LocalDeletionOutcome(removal, finalWipe, cleanupPendingSaved))
                        }
                    } else {
                        cleanupBlocked = CleanupBlockState(removal, finalWipe, cleanupPendingSaved)
                        finalizeLocalWipeUi()
                        if (!isFinishing && !isDestroyed) {
                            onComplete(LocalDeletionOutcome(removal, finalWipe, cleanupPendingSaved))
                        }
                    }
                }
            }
        }
    }

    /**
     * Startup recovery for an interrupted or previously failed local wipe. The marker is
     * checked before store.open(), so residual vault data is never opened. A failed
     * recovery stays on the blocking retry screen and never releases onboarding.
     */
    private fun resumePendingCleanup() {
        if (identityDeletionInProgress) return
        identityDeletionInProgress = true
        val pending = showDeletionPendingDialog(
            title = "Finishing deletion…",
            message = "Completing local cleanup from an interrupted deletion before continuing."
        )
        lifecycleScope.launch {
            var record: CleanupPendingRecord? = null
            var wipe: LocalWipeResult? = null
            var cleanupPendingSaved = true
            var markerFailure = false
            try {
                val recovered = withContext(Dispatchers.IO) {
                    val found = store.readPendingCleanup()
                    val status = found?.directoryStatus ?: DirectoryRemovalStatus.UNCONFIRMED.name
                    val result = store.wipe()
                    val saved = if (!result.success) {
                        store.markCleanupPending(status) || store.hasPendingCleanup()
                    } else {
                        false
                    }
                    Triple(found, result, saved)
                }
                record = recovered.first
                wipe = recovered.second
                cleanupPendingSaved = recovered.third
            } finally {
                val completedWipe = wipe ?: withContext(NonCancellable + Dispatchers.IO) {
                    val found = record ?: store.readPendingCleanup().also { record = it }
                    val status = found?.directoryStatus ?: DirectoryRemovalStatus.UNCONFIRMED.name
                    val marked = store.hasPendingCleanup() || store.markCleanupPending(status)
                    if (!marked) {
                        markerFailure = true
                        null
                    } else {
                        val result = store.wipe()
                        cleanupPendingSaved = if (!result.success) {
                            store.markCleanupPending(status) || store.hasPendingCleanup()
                        } else {
                            false
                        }
                        result
                    }
                }
                val finalRecord = record ?: withContext(NonCancellable + Dispatchers.IO) {
                    store.readPendingCleanup()
                }
                val status = LocalDeletionMessages.parseDirectoryStatus(finalRecord?.directoryStatus)
                withContext(NonCancellable) {
                    uiHandler.removeCallbacksAndMessages(null)
                    try {
                        pending.dismiss()
                    } catch (_: Exception) {
                    }
                    identityDeletionInProgress = false
                    val finalWipe = completedWipe
                    if (markerFailure || finalWipe == null) {
                        val block = CleanupBlockState(status, wipe = null, markerSaved = false)
                        cleanupBlocked = block
                        finalizeLocalWipeUi()
                        if (!isFinishing && !isDestroyed) {
                            Ui.alert(this@MainActivity, "Deletion incomplete", LocalDeletionMessages.blocked(block))
                        }
                    } else if (finalWipe.success) {
                        cleanupBlocked = null
                        finalizeLocalWipeUi()
                        if (!isFinishing && !isDestroyed) {
                            Ui.alert(
                                this@MainActivity,
                                "Deletion completed",
                                LocalDeletionMessages.recovered(
                                    LocalDeletionOutcome(status, finalWipe, cleanupPendingSaved)
                                )
                            )
                        }
                    } else {
                        val block = CleanupBlockState(status, finalWipe, cleanupPendingSaved)
                        cleanupBlocked = block
                        finalizeLocalWipeUi()
                        if (!isFinishing && !isDestroyed) {
                            Ui.alert(this@MainActivity, "Deletion incomplete", LocalDeletionMessages.blocked(block))
                        }
                    }
                }
            }
        }
    }

    private fun retryCleanup() {
        if (identityDeletionInProgress) return
        val block = cleanupBlocked
        if (block?.wipe != null || store.hasPendingCleanup()) {
            resumePendingCleanup()
        } else {
            beginIdentityDeletion { outcome ->
                Ui.alert(
                    this@MainActivity,
                    if (outcome.wipe.success) "Identity deleted" else "Deletion incomplete",
                    LocalDeletionMessages.complete(outcome)
                )
            }
        }
    }

    private fun renderCleanupBlocked(state: CleanupBlockState): LinearLayout {
        return centeredScroll { col ->
            val mark = ImageView(this).apply {
                setImageResource(R.drawable.ss_shield)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(mark)
            col.addView(
                Ui.text(
                    this,
                    if (state.wipe == null) "Deletion could not start" else "Deletion incomplete",
                    26f,
                    Ui.color(this, R.color.ss_text),
                    bold = true
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            )
            col.addView(Ui.spacer(this, 12))
            col.addView(Ui.body(this, LocalDeletionMessages.blocked(state), 15f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 16))
            col.addView(Ui.primaryButton(this, "Retry cleanup") { retryCleanup() })
            col.addView(Ui.spacer(this, 8))
            col.addView(
                Ui.muted(
                    this,
                    "Onboarding is blocked until local cleanup completes successfully.",
                    12f
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            )
        }
    }

    private fun DirectoryUnregisterResult.toRemovalStatus(): DirectoryRemovalStatus = when (this) {
        DirectoryUnregisterResult.REMOVED -> DirectoryRemovalStatus.REMOVED
        DirectoryUnregisterResult.ALREADY_ABSENT -> DirectoryRemovalStatus.ALREADY_ABSENT
        DirectoryUnregisterResult.UNCONFIRMED -> DirectoryRemovalStatus.UNCONFIRMED
        DirectoryUnregisterResult.UNAVAILABLE -> DirectoryRemovalStatus.UNAVAILABLE
    }

    /** Main-thread state reset after storage/Keystore deletion has completed off-thread. */
    private fun finalizeLocalWipeUi() {
        data = VaultData()
        hasIdentity = false
        sessionUnlocked = true
        pinBusy = false
        directoryHandleRetryCount = 0
        directorySyncRetryScheduled = false
        draftHandle = ""
        draftName = ""
        draftAvatar = "ss_shadow"
        draftAvatarMediaId = ""
        pendingInvite = null
        pendingAvatarTarget = null
        avatarBitmapCache.clear()
        pinStage = 0
        pinFirst = ""
        pinError = ""
        backStack.clear()
        current = Dest.Welcome
        updateNearbyDiscovery()
        if (!isFinishing && !isDestroyed) render()
    }

    // --------------------------------------------------------------------- tabs

    private fun renderChats(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(10), dp(6))
        }
        bar.addView(Ui.title(this, "Chats", 28f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        bar.addView(Ui.iconButton(this, R.drawable.ss_search, "Search people") { navigate(Dest.Search) })
        bar.addView(Ui.iconButton(this, R.drawable.ss_compose, "New chat", Ui.color(this, R.color.ss_action)) {
            showComposeMenu()
        })
        root.addView(bar)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        if (data.chats.isEmpty()) {
            content.addView(emptyChatsView())
        } else {
            val scroll = ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
            }
            val list = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(20))
            }
            val mode = Ui.card(this, 10).apply { addView(Ui.muted(this@MainActivity, "Local mode — the relay is not connected yet. Chats stay encrypted on this phone.", 12f)) }
            list.addView(mode)
            for (chat in data.chats.sortedByDescending { it.updatedAt }) {
                val contact = data.contactById(chat.contactId) ?: continue
                list.addView(chatRow(chat, contact))
            }
            scroll.addView(list)
            content.addView(scroll)
        }
        root.addView(content)
        addBottomNav(root, "chats")
        return root
    }

    private fun emptyChatsView(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val image = ImageView(this).apply {
            setImageResource(R.drawable.ss_pip)
            contentDescription = "Pip the Secret Squirrel"
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        col.addView(image)
        col.addView(Ui.heading(this, "Quiet in here.", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(Ui.body(this, "Find someone by #handle, name, phone or email, or share your code. Phone, email and contacts are optional; Secret Squirrel never uploads your contact list.", 14f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(Ui.primaryButton(this, "Find someone") { navigate(Dest.Search) })
        col.addView(Ui.secondaryButton(this, "Share my code") { navigate(Dest.Invite) })
        col.addView(Ui.textButton(this, "Scan a code") { Ui.toast(this, "QR scanning will arrive with the camera integration.") })
        col.addView(Ui.muted(this, "Local mode: messages are stored encrypted on this phone. The Secret Squirrel directory is connected for people search; the message relay and calls are not connected yet.", 12f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        })
        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return scroll
    }

    private fun chatRow(chat: Chat, contact: Contact): LinearLayout {
        val row = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openChat(chat.id) }
            setOnLongClickListener {
                showChatListMenu(chat, contact)
                true
            }
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line.addView(avatarView(contact.avatar, contact.avatarMediaId, 48, "${contact.label()} avatar"))
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(Ui.text(this, contact.label(), 16f, Ui.color(this, R.color.ss_text), bold = true))
        if (contact.verified && !contact.keyChanged) {
            nameRow.addView(Ui.icon(this, R.drawable.ss_shield, "Verified contact", 15, Ui.color(this, R.color.ss_outgoing)).apply {
                setPadding(dp(6), 0, 0, 0)
            })
        }
        middle.addView(nameRow)
        if (contact.isComsend()) {
            middle.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        } else {
            middle.addView(Ui.text(this, contactTrustLabel(contact), 11f, contactTrustColor(contact), bold = contact.verified || contact.keyChanged).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        val preview = if (contact.blocked) "Blocked · " + lastMessagePreview(chat) else lastMessagePreview(chat)
        middle.addView(Ui.muted(this, preview, 13f).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        line.addView(middle)
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        side.addView(Ui.muted(this, Formatting.timestamp(chat.updatedAt), 12f))
        if (chat.unread > 0) {
            side.addView(Ui.text(this, chat.unread.toString(), 11f, Ui.color(this, R.color.ss_on_outgoing), bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.round(this@MainActivity, Ui.color(this@MainActivity, R.color.ss_outgoing), 10)
                setPadding(dp(6), dp(1), dp(6), dp(1))
            })
        } else if (chat.muted) {
            side.addView(Ui.icon(this, R.drawable.ss_bell, "Muted", 14, Ui.color(this, R.color.ss_secondary)))
        }
        line.addView(side)
        row.addView(line)
        return row
    }

    private fun lastMessagePreview(chat: Chat): String {
        val m = chat.messages.lastOrNull() ?: return "No messages yet"
        return when (m.kind) {
            MsgKind.PHOTO -> if (m.text.isBlank()) "Photo" else "Photo · ${m.text}"
            MsgKind.FILE -> "File · ${m.fileName.ifBlank { "file" }}"
            MsgKind.VOICE -> "Voice note · ${Formatting.duration(m.durationSeconds)}"
            MsgKind.CALL -> "Call · ${m.text}"
            MsgKind.SYSTEM -> m.text
            else -> m.text
        }
    }

    private fun showComposeMenu() {
        val options = arrayOf("Share my code", "Find someone", "Scan a code", "Contacts", "New local contact", "New Comsend contact")
        val dialog = AlertDialog.Builder(this)
            .setTitle("New chat")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> navigate(Dest.Invite)
                    1 -> navigate(Dest.Search)
                    2 -> Ui.toast(this, "QR scanning will arrive with the camera integration.")
                    3 -> navigate(Dest.Contacts)
                    4 -> navigate(Dest.ContactEdit(null))
                    5 -> showComsendContactDialog()
                }
            }
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun openPolicyUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (e: Exception) {
            Ui.toast(this, url)
        }
    }

    private fun showPolicyDialog(title: String, message: String, url: String) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message + "\n\n" + url)
            .setPositiveButton("Open on comsend.com.au") { _, _ -> openPolicyUrl(url) }
            .setNegativeButton("Close", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun confirmComsendMixedChat(onCancel: (() -> Unit)? = null, onContinue: () -> Unit) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(ComsendDisclosure.TITLE)
            .setMessage(ComsendDisclosure.WARNING + "\n\n" + ComsendDisclosure.WITHHELD)
            .setPositiveButton("I understand — continue") { _, _ -> onContinue() }
            .setNegativeButton("Cancel") { _, _ -> onCancel?.invoke() }
            .setOnCancelListener { onCancel?.invoke() }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        Ui.secureDialog(this, dialog)
    }

    private fun isConnectionAllowed(contact: Contact): Boolean =
        ConnectionPolicy.canConnect(
            friendsOnly = data.settings.friendsOnly,
            isFriend = contact.isFriend,
            invited = contact.invited,
            blocked = contact.blocked
        )

    private fun promptFriendsOnly(contact: Contact, onAdded: (() -> Unit)? = null) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Friends only")
            .setMessage("${contact.label()} is not a friend and did not come through your invite, so they cannot start a chat or call with you while Friends only is on.\n\nAdd them as a friend to allow it.")
            .setPositiveButton("Add friend") { _, _ ->
                contact.isFriend = true
                save()
                if (onAdded != null) onAdded() else render()
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun activeInviteGrant(): InviteGrant {
        val now = System.currentTimeMillis()
        data.invites.lastOrNull { it.isActive(now) }?.let { return it }
        val grant = InviteGrant(
            token = Invites.newToken(),
            createdAt = now,
            expiresAt = now + INVITE_TTL_MS
        )
        data.invites.add(grant)
        save()
        return grant
    }

    private fun inviteLinkFor(grant: InviteGrant): String =
        Invites.encode(data.identity.handle, data.identity.fingerprint, grant.token, grant.expiresAt)

    private fun revokeAndReplaceInvite() {
        val now = System.currentTimeMillis()
        data.invites.forEach { it.revoked = true }
        data.invites.add(InviteGrant(Invites.newToken(), now, now + INVITE_TTL_MS))
        save()
        Ui.toast(this, "Old invite revoked. A new 7-day invite is ready.")
        render()
    }

    private fun showComsendContactDialog() {
        val input = Ui.editText(this, "Comsend email or phone")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Add Comsend contact")
            .setMessage("Enter the email address or phone number a Comsend user has shared with you. Nothing is sent until the Comsend bridge is connected.")
            .setView(wrap)
            .setPositiveButton("Continue") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    Ui.toast(this, "Enter an email address or phone number.")
                    return@setPositiveButton
                }
                val email = if (raw.contains("@")) raw else ""
                val phone = if (email.isBlank()) raw else ""
                if (email.isNotBlank() && !Handles.isValidEmail(email)) {
                    Ui.toast(this, "That email address does not look right.")
                    return@setPositiveButton
                }
                if (phone.isNotBlank() && !Handles.isValidPhone(phone)) {
                    Ui.toast(this, "That phone number does not look right.")
                    return@setPositiveButton
                }
                confirmComsendMixedChat {
                    val contact = Contact(
                        displayName = raw,
                        handle = "",
                        phone = phone,
                        email = email,
                        avatar = "ss_pip",
                        discoveredVia = "comsend",
                        localOnly = true,
                        platform = "comsend",
                        comsendWarningAcknowledged = true
                    )
                    data.contacts.add(contact)
                    save()
                    navigate(Dest.FirstContact(contact.id))
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun showChatListMenu(chat: Chat, contact: Contact) {
        val options = arrayOf(
            "Mark as read",
            if (chat.muted) "Unmute notifications" else "Mute notifications",
            "Delete conversation"
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle(contact.label())
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        chat.unread = 0
                        save()
                        render()
                    }
                    1 -> {
                        chat.muted = !chat.muted
                        save()
                        render()
                    }
                    2 -> Ui.confirm(this, "Delete conversation?", "This deletes the local copy of this conversation on this phone. Nothing is deleted on the other person's phone, if they have one.", "Delete") {
                        deleteChat(chat.id)
                    }
                }
            }
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun deleteChat(chatId: String) {
        val chat = data.chatById(chatId) ?: return
        for (m in chat.messages) if (m.mediaId.isNotBlank()) store.deleteMedia(m.mediaId)
        data.chats.remove(chat)
        save()
        navigateRoot(Dest.Chats)
    }

    private fun renderCalls(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(12), dp(6))
        }
        bar.addView(Ui.title(this, "Calls", 28f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(20), dp(22), dp(24))
        }
        if (data.calls.isEmpty()) {
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_dash)
                contentDescription = "Dash the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            col.addView(Ui.heading(this, "No calls yet", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "Calling is planned for a future release and is never recorded. The peer-to-peer relay is not connected in this build, so calls cannot connect yet.", 14f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.primaryButton(this, "Start a call") { pickContactForCall(video = false) })
        } else {
            col.addView(Ui.muted(this, "Call history stays on this phone only. Calls are never recorded.", 13f))
            for (call in data.calls.sortedByDescending { it.timestamp }) {
                val contact = data.contactById(call.contactId)
                val card = Ui.card(this, 12)
                val row = Ui.row(this)
                row.addView(avatarView(contact?.avatar ?: "ss_dash", contact?.avatarMediaId ?: "", 42, "Call avatar"))
                val info = Ui.column(this).apply {
                    setPadding(dp(12), 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                info.addView(Ui.text(this, contact?.label() ?: "Unknown", 15f, Ui.color(this, R.color.ss_text), bold = true))
                info.addView(Ui.muted(this, (if (call.outgoing) "Outgoing" else "Incoming") + " · " + Formatting.duration(call.durationSeconds), 12f))
                row.addView(info)
                row.addView(Ui.muted(this, Formatting.timestamp(call.timestamp), 12f))
                card.addView(row)
                col.addView(card)
            }
            col.addView(Ui.primaryButton(this, "Start a call") { pickContactForCall(video = false) })
        }
        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll)
        addBottomNav(root, "calls")
        return root
    }

    private fun pickContactForCall(video: Boolean) {
        if (data.contacts.isEmpty()) {
            Ui.alert(this, "No contacts yet", "Find someone or add a local contact first.")
            return
        }
        val contacts = data.contacts.filter { !it.blocked }
        if (contacts.isEmpty()) {
            Ui.alert(this, "No one to call", "All saved contacts are blocked.")
            return
        }
        val labels = contacts.map { it.label() }.toTypedArray()
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (video) "Video call" else "Voice call")
            .setItems(labels) { _, which -> navigate(Dest.CallScreen(contacts[which].id, video)) }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun renderSettings(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(12), dp(6))
        }
        bar.addView(Ui.title(this, "Settings", 28f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(28))
        }

        val profile = Ui.card(this, 14).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { navigate(Dest.EditProfile) }
        }
        val profileRow = Ui.row(this)
        profileRow.addView(avatarView(data.identity.avatar, data.identity.avatarMediaId, 56, "Your avatar"))
        val profInfo = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        profInfo.addView(Ui.text(this, data.identity.displayName.ifBlank { data.identity.handle }, 17f, Ui.color(this, R.color.ss_text), bold = true))
        if (data.identity.displayName.isNotBlank()) {
            profInfo.addView(Ui.muted(this, data.identity.handle, 14f))
        }
        profileRow.addView(profInfo)
        profileRow.addView(Ui.text(this, "Edit", 14f, Ui.color(this, R.color.ss_outgoing), bold = true))
        profile.addView(profileRow)
        col.addView(profile)

        val posture = securityPosture
        if (posture != null && posture.hasWarnings()) {
            val warn = Ui.card(this, 12).apply {
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val details = buildString {
                        append("Root indicators: ${if (posture.rooted) "yes" else "no"}\n")
                        append("Hooking/tracing indicators: ${if (posture.hooked) "yes" else "no"}\n")
                        append("Debugger attached: ${if (posture.debugger) "yes" else "no"}\n")
                        append("Emulator indicators: ${if (posture.emulator) "yes" else "no"}\n")
                        append("Release signature verified: ${if (posture.signatureValid) "yes" else "no"}\n")
                        append("Hardware-backed key attestation: ${posture.hardwareBackedKey?.let { if (it) "yes" else "no" } ?: "not available"}\n\n")
                        append("These checks are advisory. A compromised device can read anything shown in the app.")
                    }
                    Ui.alert(this@MainActivity, "Device security notice", details)
                }
            }
            warn.addView(Ui.text(this, "Device security notice", 15f, Ui.color(this, R.color.ss_text), bold = true))
            warn.addView(Ui.muted(this, posture.summary() + " Tap for details.", 12f))
            col.addView(warn)
        }

        col.addView(Ui.sectionLabel(this, "Privacy & security"))
        val privacy = Ui.card(this, 8)
        privacy.addView(settingRow("App lock", if (data.settings.appLockEnabled) "On · PIN" else "Off", null) {
            showAppLockDialog()
        })
        if (data.settings.appLockEnabled) {
            privacy.addView(settingSwitchRow(
                "Erase after $WIPE_AFTER_FAILED_PINS wrong PINs",
                "Deletes your identity and every chat on this phone after $WIPE_AFTER_FAILED_PINS incorrect PINs in a row at the lock screen. There is no undo.",
                store.wipeAfterFailures() > 0
            ) { checked ->
                store.setWipeAfterFailures(if (checked) WIPE_AFTER_FAILED_PINS else 0)
                render()
            })
        }
        privacy.addView(settingSwitchRow(
            "Screen capture protection",
            "Blocks screenshots, screen recording and the recent-apps preview.",
            data.settings.screenCaptureProtection
        ) { checked ->
            data.settings.screenCaptureProtection = checked
            save()
            applySecureFlag()
            if (!checked) Ui.toast(this, "Screenshots and recent-app previews may now expose content.")
            render()
        })
        privacy.addView(settingSwitchRow(
            "Friends only",
            "Only people you've added as friends or invited can start a chat or call with you. Discovery only makes you findable; it does not let strangers connect. On by default.",
            data.settings.friendsOnly
        ) { checked ->
            data.settings.friendsOnly = checked
            save()
            Ui.toast(
                this,
                if (checked) "Only friends and invited people can connect."
                else "Anyone who finds your #handle can connect when the message relay is connected."
            )
            render()
        })
        privacy.addView(settingSwitchRow(
            "Discoverable by name",
            "Let people find you by searching your display name in the Secret Squirrel directory. Off by default.",
            data.settings.discoverName
        ) { checked ->
            data.settings.discoverName = checked
            save()
            syncDirectoryProfile()
        })
        if (data.identity.phone.isNotBlank()) {
            privacy.addView(settingSwitchRow(
                "Discoverable by phone",
                "Exact phone number lookup only. The directory stores a keyed hash, never the raw number. Off by default.",
                data.settings.discoverPhone
            ) { checked ->
                data.settings.discoverPhone = checked
                save()
                syncDirectoryProfile()
            })
        }
        if (data.identity.email.isNotBlank()) {
            privacy.addView(settingSwitchRow(
                "Discoverable by email",
                "Exact email lookup only. The directory stores a keyed hash, never the raw address. Off by default.",
                data.settings.discoverEmail
            ) { checked ->
                data.settings.discoverEmail = checked
                save()
                syncDirectoryProfile()
            })
        }
        privacy.addView(settingSwitchRow(
            "Discoverable nearby",
            "Answer nearby searches with a one-time random ID while the app is open. Your #handle, display name and key fingerprint are shared only after you approve a specific request. Off by default.",
            data.settings.discoverNearby
        ) { checked ->
            data.settings.discoverNearby = checked
            save()
            updateNearbyDiscovery()
            if (checked) Ui.toast(this, "Nearby discovery is on while Secret Squirrel is open.")
        })
        privacy.addView(settingSwitchRow(
            "Discoverable to Comsend users",
            ComsendDisclosure.WARNING + " Off by default. Lets opt-in Comsend users find your #handle for mixed chats when the Comsend bridge is connected.",
            data.settings.discoverComsend
        ) { checked ->
            if (checked) {
                confirmComsendMixedChat(onCancel = { render() }) {
                    data.settings.discoverComsend = true
                    save()
                    render()
                }
            } else {
                data.settings.discoverComsend = false
                save()
            }
        })
        privacy.addView(settingRow("Default disappearing messages", Formatting.disappearingLabel(data.settings.defaultDisappearing), null) {
            chooseDisappearing(data.settings.defaultDisappearing) { seconds ->
                data.settings.defaultDisappearing = seconds
                save()
                render()
            }
        })
        privacy.addView(settingRow("Notification previews", Formatting.previewLabel(data.settings.previews), null) {
            choosePreview(data.settings.previews) { value ->
                data.settings.previews = value
                save()
                render()
            }
        })
        privacy.addView(settingRow("Blocked contacts", data.contacts.count { it.blocked }.toString(), null) {
            navigate(Dest.Blocked)
        })
        privacy.addView(settingSwitchRow(
            "Read receipts",
            "Off by default. Turning on lets contacts know when you read their messages.",
            data.settings.readReceipts
        ) { checked ->
            data.settings.readReceipts = checked
            save()
        })
        col.addView(privacy)
        col.addView(Ui.muted(this, "Discovery switches are saved on this phone and synced to the Secret Squirrel directory. Only the fields you turn on are shared; searches are not logged. Discoverable nearby also answers same-Wi-Fi searches while the app is open.", 12f).apply {
            setPadding(dp(4), 0, dp(4), dp(8))
        })

        col.addView(Ui.sectionLabel(this, "Chats & media"))
        val chatsMedia = Ui.card(this, 8)
        chatsMedia.addView(settingRow("Auto-download media", Formatting.autoDownloadLabel(data.settings.autoDownload), null) {
            chooseAutoDownload(data.settings.autoDownload) { value ->
                data.settings.autoDownload = value
                save()
                render()
            }
        })
        chatsMedia.addView(settingRow("Voice note length", "Up to 5 minutes per note", null) {
            Ui.alert(this, "Voice notes", "Voice notes can be up to 5 minutes long. They are encrypted on this phone before they are stored, and there is no transcription or archive.")
        })
        chatsMedia.addView(settingRow("Contacts", data.contacts.size.toString(), null) { navigate(Dest.Contacts) })
        chatsMedia.addView(settingRow("Save a copy", "Export chats, media or contacts yourself", null) { navigate(Dest.SaveCopy) })
        chatsMedia.addView(settingRow("Storage", formatSize(store.sizeBytes()), null) {
            Ui.alert(
                this,
                "Local storage",
                "Messages and media are cached encrypted on this phone only.\n\nClearing Secret Squirrel's storage in Android settings, uninstalling the app, or wiping the phone deletes your chat history and identity. There is no server copy and no recovery."
            )
        })
        col.addView(chatsMedia)

        col.addView(Ui.sectionLabel(this, "About"))
        val about = Ui.card(this, 8)
        about.addView(settingRow("How Secret Squirrel protects you", "", null) { navigate(Dest.SecurityExplainer) })
        about.addView(settingRow("All policies on comsend.com.au", "Terms, privacy, security, threat model and Comsend mixed-chat notice", null) {
            openPolicyUrl(ComsendDisclosure.POLICY_HUB)
        })
        about.addView(settingRow("Privacy policy", "", null) {
            showPolicyDialog(
                "Privacy policy",
                "Secret Squirrel keeps your identity, messages, media and contacts encrypted on this phone. No phone number, email or contact upload is required. Optional profile phone/email and local contacts stay on the phone. If you turn on a discovery switch, the Secret Squirrel directory stores your handle, public key fingerprint and only that opted-in field (display name, or a keyed hash for phone/email); no raw phone or email is stored. Nearby discovery answers same-Wi-Fi probes with only a one-time random ID; your handle, display name, public key and key fingerprint are shared only after you approve a reveal request, encrypted and signed in v3.\n\nFriends only is on by default: only contacts you add as friends or people who accept your active invite link can start a chat or call with you. Invite links carry a random token, expire after 7 days and can be revoked and replaced. Discovery switches only make you findable and do not override Friends only.\n\nThere is no account recovery or app cloud backup. Directory searches are not logged; operational directory snapshots are root-only, kept at most 30 days, and expired rows are purged on restore. Report transmission is not connected in this preview, so reports stay on this phone.\n\nMixed Comsend chats: ${ComsendDisclosure.WARNING} ${ComsendDisclosure.WITHHELD} What you send can identify you, your #handle is the same across chats, and the bridge sees network details needed to deliver messages.",
                ComsendDisclosure.PRIVACY_URL
            )
        })
        about.addView(settingRow("Terms & conditions", "", null) {
            showPolicyDialog(
                "Terms & conditions",
                "Secret Squirrel is for private conversations. Do not use it for unlawful threats, harassment or illegal content. You are responsible for files you save or share outside the app. This build has the Secret Squirrel directory connected for people search; the message relay, Comsend bridge and calls are not connected.\n\nFriends only is on by default: only friends or people you invite can start a chat or call with you. Invite links expire after 7 days and can be revoked and replaced. Discovery switches make you findable in directory search only when you turn them on; you can turn them off at any time.\n\nEnd-to-end encrypted messaging is designed for the future 0.3.0 transport; in this 0.2.8 preview messages stay on this phone and the relay is not connected, so do not treat it as operational E2EE or Signal-equivalent security. ${ComsendDisclosure.WARNING} ${ComsendDisclosure.WITHHELD} What you send can identify you, your #handle is the same across chats, and the Comsend bridge sees network details needed to deliver messages. Mixed Comsend chats are opt-in, and the app warns you before you add a Comsend contact, accept a mixed chat or turn on Comsend discovery. By opting in you accept that Comsend records the mixed chat.",
                ComsendDisclosure.TERMS_URL
            )
        })
        about.addView(settingRow("Open-source licences / security policy", "", null) {
            showPolicyDialog(
                "Open-source licences and security policy",
                "Built with AndroidX Core, AppCompat, Material Components and ConstraintLayout under the Apache License 2.0.\n\nReport security issues privately to ian@white-rabbit.com.au. Do not include live secrets or production data.\n\nSecurity policy, threat model and the Comsend mixed-chat notice are published on comsend.com.au.\n\nDirectory lookups use HTTPS to comsend.com.au with certificate pinning. The message relay and calls are not connected yet.",
                ComsendDisclosure.SECURITY_URL
            )
        })
        about.addView(settingRow("Comsend mixed chats notice", "Not end-to-end encrypted · recorded by Comsend", null) {
            showPolicyDialog(
                "Comsend mixed chats",
                ComsendDisclosure.WARNING + "\n\n" + ComsendDisclosure.WITHHELD + "\n\nWhat you send can identify you. Your #handle is the same across chats, and the Comsend bridge sees network details needed to deliver messages. Comsend and Secret Squirrel are operated by White Rabbit Project (trading as Comsend).",
                ComsendDisclosure.MIXED_CHAT_URL
            )
        })
        about.addView(settingRow(
            "Directory sync",
            if (data.settings.directorySyncPending) "Pending — retrying automatically" else "Confirmed",
            null
        ) {
            if (data.settings.directorySyncPending) {
                Ui.toast(this, "Retrying directory sync…")
                syncDirectoryProfile()
            }
        })
        about.addView(settingRow("App version", "0.2.8 (10) · local preview", null) {
            Ui.alert(this, "Secret Squirrel", "Version 0.2.8 (10)\nPackage au.com.whiterabbit.secretsquirrels\n\nLocal-first preview. The Secret Squirrel directory is connected for people search; the message relay, Comsend bridge and calls are not connected yet.")
        })
        col.addView(about)

        col.addView(Ui.sectionLabel(this, "Danger zone"))
        val danger = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { navigate(Dest.DeleteIdentity) }
        }
        danger.addView(Ui.text(this, "Delete identity and local history", 15f, Color.rgb(184, 59, 50), bold = true))
        danger.addView(Ui.muted(this, "Erase this phone's identity, keys, messages and media. No server copy exists.", 12f))
        col.addView(danger)

        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll)
        addBottomNav(root, "settings")
        return root
    }

    private fun settingRow(title: String, value: String, trailingIcon: Int?, onClick: (() -> Unit)?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(Ui.body(this, title, 15f))
        // Long values belong under the title as a subtitle. A long single-line
        // value on the right squeezes the title column until the title runs
        // vertically. Short values stay right-aligned with a width cap.
        val longValue = value.length > 30
        if (value.isNotBlank() && longValue) {
            texts.addView(Ui.muted(this, value, 13f).apply { setPadding(0, dp(2), 0, 0) })
        }
        row.addView(texts)
        if (value.isNotBlank() && !longValue) {
            row.addView(Ui.muted(this, value, 13f).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = dp(160)
                setPadding(dp(8), 0, dp(6), 0)
            })
        }
        if (onClick != null) {
            row.addView(Ui.icon(this, trailingIcon ?: R.drawable.ss_next, "", 18, Ui.color(this, R.color.ss_secondary)))
        }
        return row
    }

    private fun settingSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(Ui.body(this, title, 15f))
        if (subtitle.isNotBlank()) texts.addView(Ui.muted(this, subtitle, 12f))
        row.addView(texts)
        val sw = Ui.switch(this, checked) { value -> onChange(value) }
        sw.contentDescription = title
        row.addView(sw)
        return row
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    // ---------------------------------------------------------------------- chat

    private fun renderChat(chatId: String): LinearLayout {
        val chat = data.chatById(chatId)
        val contact = chat?.let { data.contactById(it.contactId) }
        if (chat == null || contact == null) {
            return screenScaffold("Chat") { col -> col.addView(Ui.body(this, "This conversation is no longer available.")) }
        }
        if (chat.unread != 0) {
            chat.unread = 0
            save()
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(4), dp(6))
        }
        bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Back") { goBack() })
        bar.addView(avatarView(contact.avatar, contact.avatarMediaId, 36, "${contact.label()} avatar"))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(Ui.text(this, contact.label(), 15f, Ui.color(this, R.color.ss_text), bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (contact.verified && !contact.keyChanged) {
            nameRow.addView(Ui.icon(this, R.drawable.ss_shield, "Verified contact", 14, Ui.color(this, R.color.ss_outgoing)).apply {
                setPadding(dp(5), 0, 0, 0)
            })
        }
        info.addView(nameRow)
        if (contact.isComsend()) {
            info.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true).apply {
                maxLines = 2
            })
        } else {
            info.addView(Ui.text(this, contactTrustLabel(contact), 11f, contactTrustColor(contact), bold = contact.verified || contact.keyChanged))
            info.addView(Ui.muted(this, "Local preview · relay not connected", 11f))
        }
        bar.addView(info)
        bar.addView(Ui.iconButton(this, R.drawable.ss_call, "Voice call") {
            startCall(contact, video = false)
        })
        bar.addView(Ui.iconButton(this, R.drawable.ss_video, "Video call") {
            startCall(contact, video = true)
        })
        bar.addView(Ui.iconButton(this, R.drawable.ss_next, "More options") {
            showChatMenu(chat, contact)
        })
        root.addView(bar)

        val mode = Ui.card(this, 8).apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        mode.addView(Ui.muted(this, "Local mode — relay not connected. Messages are saved encrypted on this phone only.", 11f))
        root.addView(mode, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), 0, dp(12), dp(4))
        })

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        if (chat.messages.isEmpty()) {
            messages.addView(Ui.muted(this, "No messages yet. Say hello — messages stay encrypted on this phone.", 13f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(20), 0, 0)
            })
        } else {
            for (m in chat.messages) {
                messages.addView(messageView(m))
            }
        }
        scroll.addView(messages)
        root.addView(scroll)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        if (contact.blocked) {
            val blockedCard = Ui.card(this, 12).apply {
                addView(Ui.body(this@MainActivity, "You blocked this contact.", 14f))
                addView(Ui.muted(this@MainActivity, "They cannot message or call you. Only a report is sent for review.", 12f))
                addView(Ui.compactButton(this@MainActivity, "Unblock") {
                    contact.blocked = false
                    contact.firstContactDone = true
                    save()
                    render()
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
            }
            root.addView(blockedCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(12))
            })
        } else if (!isConnectionAllowed(contact)) {
            val friendsOnlyCard = Ui.card(this, 12).apply {
                addView(Ui.body(this@MainActivity, "Friends only is on.", 14f))
                addView(Ui.muted(this@MainActivity, "${contact.label()} can't start a chat or call with you unless they're a friend or invited. Existing messages stay readable on this phone.", 12f))
                addView(Ui.compactButton(this@MainActivity, "Add friend") {
                    contact.isFriend = true
                    save()
                    render()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
            root.addView(friendsOnlyCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(12))
            })
        } else {
            val composer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(4), dp(6), dp(8))
            }
            composer.addView(Ui.iconButton(this, R.drawable.ss_attach, "Attach") { showAttachMenu(chat.id) })
            composer.addView(Ui.iconButton(this, R.drawable.ss_mic, "Record voice note") { startVoiceFlow(chat.id) })
            val input = Ui.editText(this, "Message")
            input.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            composer.addView(input)
            composer.addView(Ui.iconButton(this, R.drawable.ss_send, "Send message", Ui.color(this, R.color.ss_action)) {
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@iconButton
                if (contact.blocked) {
                    Ui.toast(this, "You blocked this contact.")
                    return@iconButton
                }
                if (!isConnectionAllowed(contact)) {
                    Ui.toast(this, "Friends only is on. Add this person as a friend first.")
                    return@iconButton
                }
                val msg = Message(
                    kind = MsgKind.TEXT,
                    text = text,
                    outgoing = true,
                    timestamp = System.currentTimeMillis(),
                    state = "local"
                )
                chat.messages.add(msg)
                chat.updatedAt = msg.timestamp
                save()
                render()
            })
            root.addView(composer)
        }
        return root
    }

    private fun messageView(m: Message): View {
        if (m.kind == MsgKind.SYSTEM || m.kind == MsgKind.CALL) {
            val label = if (m.kind == MsgKind.CALL) "Call · ${m.text}" else m.text
            return Ui.muted(this, label, 12f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(4)
                }
            }
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (m.outgoing) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        val bubbleColor = if (m.outgoing) Ui.color(this, R.color.ss_outgoing) else Ui.color(this, R.color.ss_incoming)
        val textColor = if (m.outgoing) Ui.color(this, R.color.ss_on_outgoing) else Ui.color(this, R.color.ss_text)
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(this@MainActivity, bubbleColor, 18)
            setPadding(dp(12), dp(8), dp(12), dp(6))
        }
        when (m.kind) {
            MsgKind.PHOTO -> {
                val bytes = store.readMedia(m.mediaId)
                val bmp = bytes?.let { decodeThumbnail(it, 720) }
                if (bmp != null) {
                    val width = dp(210)
                    val height = (width * bmp.height / bmp.width.coerceAtLeast(1)).coerceIn(dp(100), dp(280))
                    bubble.addView(ImageView(this).apply {
                        setImageBitmap(bmp)
                        contentDescription = "Photo"
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(width, height)
                    })
                } else {
                    bubble.addView(Ui.text(this, "[Photo]", 15f, textColor))
                }
                if (m.text.isNotBlank()) bubble.addView(Ui.text(this, m.text, 15f, textColor))
            }
            MsgKind.FILE -> {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(Ui.icon(this, R.drawable.ss_archive, "", 22, textColor))
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), 0, 0, 0)
                }
                col.addView(Ui.text(this, m.fileName.ifBlank { "File" }, 15f, textColor, bold = true))
                if (m.text.isNotBlank()) col.addView(Ui.text(this, m.text, 13f, textColor))
                row.addView(col)
                bubble.addView(row)
            }
            MsgKind.VOICE -> {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val playing = playingMessageId == m.id
                val play = Ui.iconButton(
                    this,
                    if (playing) R.drawable.ss_timer else R.drawable.ss_play,
                    if (playing) "Playing voice note" else "Play voice note",
                    textColor
                ) { playVoice(m) }
                row.addView(play)
                row.addView(Ui.text(this, "Voice note · ${Formatting.duration(m.durationSeconds)}", 15f, textColor).apply {
                    setPadding(dp(2), 0, dp(4), 0)
                })
                row.addView(Ui.icon(this, R.drawable.ss_mic, "", 16, textColor))
                bubble.addView(row)
            }
            else -> {
                val tv = Ui.text(this, m.text, 16f, textColor)
                tv.maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
                bubble.addView(tv)
            }
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), 0)
        }
        footer.addView(Ui.muted(this, Formatting.timestamp(m.timestamp), 11f))
        if (m.outgoing) {
            footer.addView(Ui.icon(this, if (m.state == "local") R.drawable.ss_timer else R.drawable.ss_read, "Saved on this phone", 12, Ui.color(this, R.color.ss_secondary)).apply {
                setPadding(dp(4), 0, 0, 0)
            })
        }
        wrap.addView(bubble)
        wrap.addView(footer)
        return wrap
    }

    private fun decodeThumbnail(bytes: ByteArray, maxPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: Exception) {
            null
        }
    }

    private fun addMediaMessage(chatId: String, kind: String, mediaId: String, fileName: String, mime: String, caption: String) {
        val chat = data.chatById(chatId) ?: return
        val msg = Message(
            kind = kind,
            text = caption,
            mediaId = mediaId,
            fileName = fileName,
            mime = mime,
            outgoing = true,
            timestamp = System.currentTimeMillis(),
            state = "local"
        )
        chat.messages.add(msg)
        chat.updatedAt = msg.timestamp
        save()
        if (current is Dest.ChatScreen) render()
    }

    private fun showAttachMenu(chatId: String) {
        val options = arrayOf("Photo from phone", "Take photo", "File", "Voice note")
        val dialog = AlertDialog.Builder(this)
            .setTitle("Attach")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> launchPicker(chatId, imagesOnly = true)
                    1 -> launchCamera(chatId)
                    2 -> launchPicker(chatId, imagesOnly = false)
                    3 -> startVoiceFlow(chatId)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun launchPicker(chatId: String, imagesOnly: Boolean) {
        pendingChatId = chatId
        suppressLockOnce = true
        if (imagesOnly) pickImage.launch(arrayOf("image/*")) else pickFile.launch(arrayOf("*/*"))
    }

    private fun launchCamera(chatId: String) {
        try {
            // The camera app can only write to a file, so this is the one place plaintext
            // touches disk: a dedicated folder, deleted as soon as the photo is encrypted
            // and swept on every launch.
            val dir = VaultStore.captureDir(this).apply { mkdirs() }
            val file = File(dir, "ss_tmp_cam_${System.currentTimeMillis()}.jpg")
            cameraFile = file
            cameraChatId = chatId
            pendingChatId = chatId
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            suppressLockOnce = true
            takePicture.launch(uri)
        } catch (e: Exception) {
            cameraFile = null
            cameraChatId = null
            Ui.toast(this, "Could not open the camera.")
        }
    }

    private fun handlePickedUri(uri: Uri, preferPhoto: Boolean) {
        val chatId = pendingChatId
        pendingChatId = null
        if (chatId == null) return
        try {
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            val name = queryDisplayName(uri) ?: if (mime.startsWith("image/")) "Photo" else "File"
            val bytes = readLimited(uri, MAX_MEDIA_BYTES)
            val isPhoto = mime.startsWith("image/") || preferPhoto && mime == "application/octet-stream"
            val mediaId = store.saveMedia(bytes)
            if (isPhoto) {
                addMediaMessage(chatId, MsgKind.PHOTO, mediaId, name, mime, "")
            } else {
                addMediaMessage(chatId, MsgKind.FILE, mediaId, name, mime, "")
            }
        } catch (e: IOException) {
            Ui.toast(this, "That file is too large or could not be read.")
        } catch (e: Exception) {
            Ui.toast(this, "That file could not be attached.")
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (e: Exception) {
            null
        }
    }

    @Throws(IOException::class)
    private fun readLimited(uri: Uri, maxBytes: Int): ByteArray {
        val input = contentResolver.openInputStream(uri) ?: throw IOException("no stream")
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw IOException("too large")
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun startVoiceFlow(chatId: String) {
        val contact = data.chatById(chatId)?.let { data.contactById(it.contactId) }
        if (contact?.blocked == true) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRecording(chatId)
        } else {
            pendingVoiceChatId = chatId
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startRecording(chatId: String) {
        abortRecordingSilently()
        try {
            // AAC in an ADTS stream can be written to a pipe (MP4 needs a seekable file),
            // so the recording goes straight into memory and is encrypted on stop.
            val pipe = ParcelFileDescriptor.createPipe()
            val readSide = pipe[0]
            val writeSide = pipe[1]
            val buffer = ByteArrayOutputStream()
            val reader = Thread({
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(readSide).use { input ->
                        val chunk = ByteArray(8192)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            synchronized(buffer) {
                                if (buffer.size() + n <= MAX_MEDIA_BYTES) buffer.write(chunk, 0, n)
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Pipe closed early (recording aborted).
                }
            }, "ss-voice-reader")
            reader.isDaemon = true
            reader.start()
            recordPipeWrite = writeSide
            recordBuffer = buffer
            recordReader = reader
            @Suppress("DEPRECATION")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioChannels(1)
            rec.setAudioSamplingRate(44_100)
            rec.setAudioEncodingBitRate(64_000)
            rec.setMaxDuration(300_000)
            rec.setOutputFile(writeSide.fileDescriptor)
            rec.prepare()
            rec.start()
            recorder = rec
            recordChatId = chatId
            recordStartedAt = System.currentTimeMillis()
            uiHandler.post(recordTicker)
            navigate(Dest.VoiceRecorder(chatId))
        } catch (e: Exception) {
            abortRecordingSilently()
            Ui.toast(this, "Could not start recording on this device.")
        }
    }

    private fun stopRecording(send: Boolean) {
        val rec = recorder
        val chatId = recordChatId
        val duration = ((System.currentTimeMillis() - recordStartedAt) / 1000L).toInt().coerceIn(0, 300)
        recorder = null
        recordChatId = null
        recordStartedAt = 0L
        uiHandler.removeCallbacks(recordTicker)
        try {
            rec?.stop()
        } catch (e: Exception) {
            // Stopping too early can throw; the file is still checked below.
        }
        try {
            rec?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        val recorded = finishRecordingPipe()
        if (send && recorded != null) {
            try {
                val bytes = recorded
                if (bytes.isNotEmpty() && chatId != null) {
                    val mediaId = store.saveMedia(bytes)
                    val chat = data.chatById(chatId)
                    if (chat != null) {
                        val msg = Message(
                            kind = MsgKind.VOICE,
                            mediaId = mediaId,
                            mime = VOICE_MIME,
                            durationSeconds = duration,
                            outgoing = true,
                            timestamp = System.currentTimeMillis(),
                            state = "local"
                        )
                        chat.messages.add(msg)
                        chat.updatedAt = msg.timestamp
                        save()
                    }
                }
            } catch (e: Exception) {
                Ui.toast(this, "Could not save that voice note.")
            }
        }
        if (current is Dest.VoiceRecorder) {
            if (backStack.isNotEmpty() && backStack.last() is Dest.ChatScreen) {
                current = backStack.removeLast()
            } else if (chatId != null) {
                current = Dest.ChatScreen(chatId)
            } else {
                current = Dest.Chats
            }
            render()
        } else if (send == false) {
            // Cancelled from lifecycle without navigation.
        }
    }

    private fun abortRecordingSilently() {
        uiHandler.removeCallbacks(recordTicker)
        val rec = recorder
        recorder = null
        try {
            rec?.stop()
        } catch (e: Exception) {
            // Ignore.
        }
        try {
            rec?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        finishRecordingPipe()
        recordChatId = null
        recordStartedAt = 0L
    }

    /**
     * Closes our end of the recording pipe (the recorder must already be released),
     * waits for the reader to drain it, and returns what was recorded.
     */
    private fun finishRecordingPipe(): ByteArray? {
        val writeSide = recordPipeWrite
        val buffer = recordBuffer
        val reader = recordReader
        recordPipeWrite = null
        recordBuffer = null
        recordReader = null
        try {
            writeSide?.close()
        } catch (e: Exception) {
            // Ignore.
        }
        try {
            reader?.join(2_000L)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (buffer == null) return null
        return synchronized(buffer) { buffer.toByteArray() }
    }

    private fun renderVoiceRecorder(chatId: String): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Cancel recording") { stopRecording(send = false) })
        bar.addView(Ui.text(this, "Voice note", 21f, Ui.color(this, R.color.ss_text), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(30), dp(24), dp(24))
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ss_mic)
            imageTintList = android.content.res.ColorStateList.valueOf(Ui.color(this@MainActivity, R.color.ss_outgoing))
            contentDescription = "Recording"
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        col.addView(icon)
        col.addView(Ui.heading(this, "Recording voice note", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val timer = Ui.text(this, "0:00", 32f, Ui.color(this, R.color.ss_text), bold = true).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        recordDurationView = timer
        col.addView(timer)
        col.addView(Ui.muted(this, "Up to 5 minutes. Encrypted on this phone. Secret Squirrel never records calls or keeps a server copy.", 13f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(Ui.primaryButton(this, "Stop and send") { stopRecording(send = true) })
        col.addView(Ui.secondaryButton(this, "Cancel") { stopRecording(send = false) })
        root.addView(col)
        return root
    }

    private fun playVoice(m: Message) {
        if (playingMessageId == m.id) {
            stopPlayback()
            render()
            return
        }
        stopPlayback()
        val bytes = store.readMedia(m.mediaId)
        if (bytes == null) {
            Ui.toast(this, "That voice note is no longer on this phone.")
            return
        }
        try {
            // Play straight from the decrypted bytes in memory; no temporary file.
            val player = MediaPlayer()
            player.setDataSource(ByteArrayMediaSource(bytes))
            player.prepare()
            player.start()
            mediaPlayer = player
            playingMessageId = m.id
            player.setOnCompletionListener {
                stopPlayback()
                if (!isFinishing && !isDestroyed) render()
            }
            render()
        } catch (e: Exception) {
            stopPlayback()
            Ui.toast(this, "Could not play that voice note.")
        }
    }

    private fun stopPlayback() {
        try {
            mediaPlayer?.stop()
        } catch (e: Exception) {
            // Ignore stop errors.
        }
        try {
            mediaPlayer?.release()
        } catch (e: Exception) {
            // Ignore release errors.
        }
        mediaPlayer = null
        playingMessageId = null
    }

    private fun showChatMenu(chat: Chat, contact: Contact) {
        val options = arrayOf(
            if (contact.isComsend()) "Comsend details" else "Verify safety number",
            "Disappearing messages",
            if (chat.muted) "Unmute notifications" else "Mute notifications",
            "Report abuse",
            "Delete conversation",
            "Block and delete",
            "Contact settings"
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle("Conversation")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> navigate(Dest.Verify(contact.id))
                    1 -> chooseDisappearing(chat.disappearingSeconds) { seconds ->
                        chat.disappearingSeconds = seconds
                        chat.messages.add(Message(kind = MsgKind.SYSTEM, text = "Disappearing messages set to ${Formatting.disappearingLabel(seconds).lowercase()}.", outgoing = false, timestamp = System.currentTimeMillis()))
                        chat.updatedAt = System.currentTimeMillis()
                        save()
                        render()
                    }
                    2 -> {
                        chat.muted = !chat.muted
                        save()
                        render()
                    }
                    3 -> navigate(Dest.Report(contact.id))
                    4 -> Ui.confirm(this, "Delete conversation?", "This deletes the local copy on this phone only. Nothing is deleted on the other person's phone, if they have one.", "Delete") {
                        deleteChat(chat.id)
                    }
                    5 -> Ui.confirm(this, "Block and delete?", "They will not be able to message or call you again on this phone, and the local conversation will be deleted.", "Block and delete") {
                        contact.blocked = true
                        deleteChat(chat.id)
                    }
                    6 -> navigate(Dest.ContactSettings(contact.id))
                }
            }
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun chooseDisappearing(currentSeconds: Int, onPick: (Int) -> Unit) {
        val values = intArrayOf(0, 3600, 86400, 604800)
        val labels = values.map { Formatting.disappearingLabel(it) }.toTypedArray()
        val checked = values.indexOf(currentSeconds).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Disappearing messages")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(values[which])
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun choosePreview(currentValue: String, onPick: (String) -> Unit) {
        val values = arrayOf("sender", "full", "hidden")
        val labels = arrayOf("Sender only", "Full preview", "Hidden")
        val checked = values.indexOf(currentValue).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Notification previews")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(values[which])
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun chooseAutoDownload(currentValue: String, onPick: (String) -> Unit) {
        val values = arrayOf("wifi", "always", "never")
        val labels = arrayOf("Wi-Fi only", "Always", "Never")
        val checked = values.indexOf(currentValue).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Auto-download media")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(values[which])
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun startCall(contact: Contact, video: Boolean) {
        if (contact.blocked) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (!isConnectionAllowed(contact)) {
            promptFriendsOnly(contact) { startCall(contact, video) }
            return
        }
        navigate(Dest.CallScreen(contact.id, video))
    }

    private fun renderCallScreen(contactId: String, video: Boolean): LinearLayout {
        val contact = data.contactById(contactId)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Back") { goBack() })
        bar.addView(Ui.text(this, if (video) "Video call" else "Voice call", 21f, Ui.color(this, R.color.ss_text), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(36), dp(24), dp(24))
        }
        if (contact != null) {
            val avatar = avatarView(contact.avatar, contact.avatarMediaId, 120, "${contact.label()} avatar")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(avatar)
            col.addView(Ui.heading(this, contact.label(), 23f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                col.addView(Ui.muted(this, contact.handle, 14f))
            }
        } else {
            col.addView(Ui.body(this, "Unknown contact", 16f))
        }
        val status = Ui.body(this, "Calling…", 15f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(8))
        }
        col.addView(status)
        val strip = Ui.row(this).apply {
            gravity = Gravity.CENTER
            addView(Ui.icon(this@MainActivity, R.drawable.ss_lock, "", 16, Ui.color(this@MainActivity, R.color.ss_outgoing)))
            addView(Ui.muted(this@MainActivity, "  Local preview · calls not connected", 12f))
        }
        col.addView(strip)
        col.addView(Ui.spacer(this, 18))
        val card = Ui.card(this, 14)
        card.addView(Ui.body(this, "Calls are planned as app-to-app, end-to-end encrypted and never recorded by Secret Squirrel. The relay and peer-to-peer calling are not connected yet, so this call cannot connect.", 14f))
        col.addView(card)
        col.addView(Ui.primaryButton(this, "End call") { goBack() })
        root.addView(col)
        uiHandler.postDelayed({
            if (!isFinishing && !isDestroyed && current is Dest.CallScreen) {
                status.text = this@MainActivity.getString(R.string.call_relay_not_configured)
            }
        }, 2200L)
        return root
    }

    // --------------------------------------------------------------- search/invite

    private fun syncDirectoryProfile() {
        if (!data.settings.onboardingDone || data.identity.handle.isBlank() || data.identity.fingerprint.isBlank()) return
        val identity = data.identity.copy()
        val settings = data.settings.copy()
        val request = directorySync.begin()
        directorySyncRetryScheduled = false
        if (!data.settings.directorySyncPending) {
            data.settings.directorySyncPending = true
            save()
        }
        io.execute {
            if (!directorySync.isCurrent(request)) return@execute
            val result = try {
                DirectoryClient.register(identity, settings)
            } catch (_: Exception) {
                DirectoryRegisterResult.FAILED
            }
            if (!directorySync.isIdentityCurrent(request)) {
                // The identity was deleted while this request was in flight; remove the
                // stale directory row it may just have created.
                if (result == DirectoryRegisterResult.REGISTERED) {
                    try {
                        DirectoryClient.unregister(identity.handle, identity.fingerprint)
                    } catch (_: Exception) {
                    }
                }
                return@execute
            }
            if (!directorySync.isCurrent(request)) {
                // A newer profile/discovery state is already queued on this executor.
                return@execute
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // Revalidate epoch + generation on the UI thread immediately before touching
                // pending state: a privacy change may have happened while this callback was queued.
                if (!directorySync.isCurrent(request)) return@runOnUiThread
                when (result) {
                    DirectoryRegisterResult.REGISTERED -> {
                        directoryHandleRetryCount = 0
                        if (directorySync.shouldClearPending(request, data.settings.directorySyncPending)) {
                            data.settings.directorySyncPending = false
                            save()
                        }
                    }
                    DirectoryRegisterResult.HANDLE_TAKEN -> handleDirectoryHandleClash()
                    DirectoryRegisterResult.FAILED -> if (!directorySyncRetryScheduled) {
                        directorySyncRetryScheduled = true
                        uiHandler.postDelayed({
                            directorySyncRetryScheduled = false
                            if (directorySync.isCurrent(request) &&
                                data.settings.directorySyncPending &&
                                data.settings.onboardingDone &&
                                hasIdentity && sessionUnlocked
                            ) {
                                syncDirectoryProfile()
                            }
                        }, DIRECTORY_SYNC_RETRY_MS)
                    }
                }
            }
        }
    }

    private fun handleDirectoryHandleClash() {
        if (!hasIdentity || !sessionUnlocked || data.identity.handle.isBlank()) return
        val previous = data.identity.handle
        val candidate = HandleClaimPolicy.nextHandle(previous, directoryHandleRetryCount)
        if (candidate == null) {
            directorySyncRetryScheduled = false
            Ui.alert(
                this,
                "Handle unavailable",
                "Secret Squirrel could not claim $previous in the directory after several attempts. Choose another handle when you next edit your profile, or try again later."
            )
            return
        }
        directoryHandleRetryCount++
        data.identity.handle = candidate
        save()
        updateNearbyDiscovery()
        Ui.toast(this, "That handle was already taken. Your new handle is $candidate")
        syncDirectoryProfile()
    }

    private fun updateNearbyDiscovery() {
        if (cleanupBlocked != null) {
            NearbyDiscovery.localProfile = null
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.onRevealRequested = null
            return
        }
        val peer = if (hasIdentity && data.identity.handle.isNotBlank() && data.identity.fingerprint.isNotBlank()) {
            val showName = data.settings.discoverName && data.identity.displayName.isNotBlank()
            NearbyPeer(
                handle = data.identity.handle,
                displayName = if (showName) data.identity.displayName.trim() else "",
                fingerprint = data.identity.fingerprint.lowercase(),
                avatar = if (data.identity.avatarMediaId.isBlank()) data.identity.avatar else "",
                publicKey = IdentityKeyStore.publicKeyBase64().orEmpty(),
            )
        } else {
            null
        }
        NearbyDiscovery.localProfile = peer
        val active = data.settings.onboardingDone && sessionUnlocked && hasIdentity &&
            data.settings.discoverNearby && peer != null
        if (active) {
            NearbyDiscovery.onRevealRequested = { request -> handleNearbyRevealRequest(request) }
            NearbyDiscovery.startResponder(this)
        } else {
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.onRevealRequested = null
        }
    }

    private fun handleNearbyRevealRequest(request: NearbyRevealRequest) {
        uiHandler.post {
            if (isFinishing || isDestroyed || !sessionUnlocked || !hasIdentity || !data.settings.discoverNearby) {
                NearbyDiscovery.denyReveal(request.requestId)
                return@post
            }
            Ui.confirm(
                this,
                "Share your identity nearby?",
                "Someone on this Wi-Fi asked to see your #handle, display name and key fingerprint. Allow only if you are willing to be identified on this network. The request expires automatically.",
                "Allow",
                onCancel = { NearbyDiscovery.denyReveal(request.requestId) }
            ) {
                NearbyDiscovery.approveReveal(request.requestId)
            }
        }
    }

    private fun renderSearch(): LinearLayout {
        return screenScaffold("Find someone") { col ->
            val input = Ui.editText(this, "Name, #handle, phone or email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            col.addView(input)
            col.addView(Ui.muted(this, "Search saved contacts and the Secret Squirrel directory. Name, phone and email results only include people who turned on that discovery switch.", 12f))
            val results = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, dp(4))
            }
            col.addView(results)
            input.addTextChangedListener(simpleWatcher { updateSearchResults(results, it) })
            updateSearchResults(results, "")
            col.addView(Ui.muted(this, "Searches are not saved or logged by the directory.", 12f).apply { setPadding(0, dp(14), 0, 0) })

            col.addView(Ui.sectionLabel(this, "Nearby"))
            col.addView(Ui.muted(this, "Find nearby devices without sharing your identity. Each person confirms before their profile is revealed.", 12f))
            val nearbyResults = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            col.addView(nearbyResults)
            col.addView(Ui.secondaryButton(this, "Search nearby") {
                val generation = ++nearbyFlowGeneration
                nearbyResults.removeAllViews()
                nearbyResults.addView(Ui.muted(this, "Searching nearby…", 13f))
                nearbyIo.execute {
                    val advertisers = NearbyDiscovery.discover()
                    runOnUiThread {
                        if (generation != nearbyFlowGeneration || isFinishing || isDestroyed || current != Dest.Search) return@runOnUiThread
                        nearbyResults.removeAllViews()
                        if (advertisers.isEmpty()) {
                            nearbyResults.addView(Ui.muted(this, "No discoverable devices found. Ask them to turn on Discoverable nearby and join the same Wi-Fi.", 13f))
                        } else {
                            nearbyResults.addView(Ui.sectionLabel(this, "Nearby devices"))
                            for (advertiser in advertisers) {
                                nearbyResults.addView(nearbyAdvertiserRow(advertiser, nearbyResults))
                            }
                            nearbyResults.addView(Ui.muted(this, "Identity stays hidden until they approve your request.", 12f).apply { setPadding(0, dp(6), 0, 0) })
                        }
                    }
                }
            })
            syncDirectoryProfile()
        }
    }

    private var directorySearchGeneration = 0

    private fun updateSearchResults(container: LinearLayout, query: String) {
        val generation = ++directorySearchGeneration
        container.removeAllViews()
        val q = query.trim()
        if (q.isEmpty()) {
            if (data.contacts.isNotEmpty()) {
                container.addView(Ui.sectionLabel(this, "Saved contacts"))
                for (c in data.contacts.sortedBy { it.label().lowercase() }) container.addView(contactRow(c))
            } else {
                container.addView(Ui.muted(this, "Try a name, #handle, phone or email. You can also share your code and ask someone to send theirs.", 13f))
            }
            return
        }
        val qLower = q.lowercase()
        val matched = data.contacts.filter { c ->
            c.displayName.contains(q, ignoreCase = true) ||
                c.handle.contains(qLower, ignoreCase = true) ||
                (c.handle.isNotBlank() && c.handle.removePrefix("#") == qLower.removePrefix("#")) ||
                (c.phone.isNotBlank() && PhoneNumbers.matchesSaved(c.phone, q)) ||
                (c.email.isNotBlank() && c.email.equals(q, ignoreCase = true))
        }.sortedBy { it.label().lowercase() }
        if (matched.isNotEmpty()) {
            container.addView(Ui.sectionLabel(this, "Saved contacts"))
            for (c in matched) container.addView(contactRow(c))
        }
        if (q.length < 2) {
            container.addView(Ui.muted(this, "Type at least two characters to search the directory.", 13f).apply { setPadding(0, dp(8), 0, 0) })
            return
        }
        val status = Ui.muted(this, "Searching the directory…", 13f).apply { setPadding(0, dp(8), 0, 0) }
        container.addView(status)
        val handle = Handles.canonical(q)
        uiHandler.postDelayed({
            if (generation != directorySearchGeneration) return@postDelayed
            io.execute {
                val results: Result<List<DirectoryResult>> = try {
                    Result.success(DirectoryClient.search(q))
                } catch (e: Exception) {
                    Result.failure(e)
                }
                runOnUiThread {
                    if (generation != directorySearchGeneration || isFinishing || isDestroyed) return@runOnUiThread
                    container.removeView(status)
                    val remote = results.getOrNull()
                    if (remote == null) {
                        container.addView(Ui.muted(this, "Could not reach the directory. Check your connection and try again.", 13f).apply { setPadding(0, dp(6), 0, 0) })
                        return@runOnUiThread
                    }
                    val fresh = remote.filterNot { r -> data.contacts.any { it.handle.equals(r.handle, ignoreCase = true) && !it.blocked } }
                    if (fresh.isNotEmpty()) {
                        container.addView(Ui.sectionLabel(this, if (q.startsWith("#")) "Directory result" else "People on Secret Squirrel"))
                        for (r in fresh) container.addView(directoryResultRow(r))
                        container.addView(Ui.muted(this, "Check the #handle and verify the safety number before sharing anything private.", 12f).apply { setPadding(0, dp(6), 0, 0) })
                        return@runOnUiThread
                    }
                    if (matched.isNotEmpty()) return@runOnUiThread
                    if (handle != null) {
                        val card = Ui.card(this, 14)
                        card.addView(Ui.heading(this, handle, 20f))
                        card.addView(Ui.muted(this, "That #handle is not in the directory. You can still add it as a local contact and start a local conversation.", 13f).apply { setPadding(0, dp(6), 0, dp(8)) })
                        card.addView(Ui.compactButton(this, "Add as local contact") {
                            val contact = ContactPolicy.newDiscoveredContact(
                                handle = handle,
                                displayName = "",
                                avatar = "ss_pip",
                                fingerprint = "",
                                discoveredVia = "handle"
                            )
                            data.contacts.add(contact)
                            save()
                            navigate(Dest.FirstContact(contact.id))
                        })
                        container.addView(card)
                    } else {
                        container.addView(Ui.muted(this, "No discoverable person matched. They may have discovery off — search their exact #handle instead.", 13f).apply { setPadding(0, dp(6), 0, 0) })
                    }
                }
            }
        }, 350L)
    }

    private fun directoryResultRow(result: DirectoryResult): LinearLayout {
        val card = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openDirectoryResult(result) }
        }
        val row = Ui.row(this)
        row.addView(avatarView(result.safeAvatar(), "", 42, "${result.label()} avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(Ui.text(this, result.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
        if (result.handle != result.label()) info.addView(Ui.muted(this, result.handle, 12f))
        val via = when (result.match) {
            "handle" -> "Exact #handle"
            "phone" -> "Phone match"
            "email" -> "Email match"
            else -> "Discoverable name"
        }
        val trust = if (result.cardVerified) "Signed profile" else "Unverified identity"
        info.addView(Ui.muted(this, "Directory · $via · $trust", 11f))
        row.addView(info)
        row.addView(Ui.icon(this, R.drawable.ss_next, "", 18, Ui.color(this, R.color.ss_secondary)))
        card.addView(row)
        return card
    }

    private fun openDirectoryResult(result: DirectoryResult) {
        val existing = data.contacts.firstOrNull { it.handle.equals(result.handle, ignoreCase = true) }
        if (existing != null && ContactPolicy.changesSavedKey(existing, result.fingerprint)) {
            Ui.confirm(
                this,
                "Identity changed — verification required",
                "The directory now lists a different identity key for ${result.handle}. Only continue if they reinstalled or replaced their phone. The contact will be marked as needing safety-number verification.",
                "Replace key and continue"
            ) {
                saveDirectoryContact(existing, result)
            }
            return
        }
        val contact = existing ?: ContactPolicy.newDiscoveredContact(
            handle = result.handle,
            displayName = result.displayName,
            avatar = result.safeAvatar(),
            fingerprint = result.fingerprint,
            discoveredVia = "directory"
        ).also { data.contacts.add(it) }
        saveDirectoryContact(contact, result)
    }

    private fun saveDirectoryContact(contact: Contact, result: DirectoryResult) {
        if (result.displayName.isNotBlank()) contact.displayName = result.displayName
        if (result.fingerprint.isNotBlank()) {
            ContactPolicy.applyFingerprint(contact, result.fingerprint, profileSigned = result.cardVerified)
        } else {
            contact.profileSigned = result.cardVerified
        }
        save()
        navigate(Dest.FirstContact(contact.id))
    }

    private fun nearbyAdvertiserRow(advertiser: NearbyAdvertiser, container: LinearLayout): LinearLayout {
        val card = Ui.card(this, 12)
        val row = Ui.row(this)
        row.addView(avatarView("ss_pip", "", 42, "Nearby device avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(Ui.text(this, "Nearby device", 15f, Ui.color(this, R.color.ss_text), bold = true))
        info.addView(Ui.muted(this, "ID ${advertiser.shortId()} · identity hidden", 12f))
        info.addView(Ui.muted(this, "Same Wi-Fi", 11f))
        row.addView(info)
        card.addView(row)
        card.addView(Ui.compactButton(this, "Ask to reveal") {
            if (nearbyRevealInFlight) {
                Ui.toast(this, "Wait for the current nearby request to finish.")
                return@compactButton
            }
            val generation = nearbyFlowGeneration
            nearbyRevealInFlight = true
            (card.parent as? LinearLayout)?.removeView(card)
            val waiting = Ui.muted(this, "Waiting for their confirmation…", 13f)
            container.addView(waiting)
            nearbyIo.execute {
                val outcome = NearbyDiscovery.requestReveal(advertiser)
                runOnUiThread {
                    nearbyRevealInFlight = false
                    if (generation != nearbyFlowGeneration || isFinishing || isDestroyed || current != Dest.Search) return@runOnUiThread
                    container.removeView(waiting)
                    when (outcome) {
                        is NearbyRevealOutcome.Revealed -> {
                            if (outcome.peer.fingerprint.equals(data.identity.fingerprint, ignoreCase = true)) {
                                container.addView(Ui.muted(this, "That is this device.", 13f))
                            } else {
                                container.addView(Ui.sectionLabel(this, "Signed profile revealed"))
                                container.addView(nearbyResultRow(outcome.peer))
                                container.addView(Ui.muted(this, "Ask them to confirm the safety number before sharing anything private.", 12f).apply {
                                    setPadding(0, dp(6), 0, 0)
                                })
                            }
                        }
                        NearbyRevealOutcome.Declined ->
                            container.addView(Ui.muted(this, "They declined to share their identity.", 13f))
                        NearbyRevealOutcome.TimedOut ->
                            container.addView(Ui.muted(this, "No response — the request expired.", 13f))
                        NearbyRevealOutcome.AuthenticationFailed ->
                            container.addView(Ui.muted(this, "The nearby response could not be authenticated.", 13f))
                    }
                }
            }
        })
        return card
    }

    private fun nearbyResultRow(peer: NearbyPeer): LinearLayout {
        val card = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openNearbyResult(peer) }
        }
        val row = Ui.row(this)
        row.addView(avatarView(peer.safeAvatar(), "", 42, "${peer.label()} avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(Ui.text(this, peer.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
        if (peer.handle != peer.label()) info.addView(Ui.muted(this, peer.handle, 12f))
        info.addView(Ui.muted(this, "Nearby · Signed profile · confirm safety number", 11f))
        row.addView(info)
        row.addView(Ui.icon(this, R.drawable.ss_next, "", 18, Ui.color(this, R.color.ss_secondary)))
        card.addView(row)
        return card
    }

    private fun openNearbyResult(peer: NearbyPeer) {
        val existing = data.contacts.firstOrNull { it.handle.equals(peer.handle, ignoreCase = true) }
        if (existing != null && ContactPolicy.changesSavedKey(existing, peer.fingerprint)) {
            Ui.confirm(
                this,
                "Identity changed — verification required",
                "The nearby device now presents a different identity key for ${peer.handle}. Only continue if they reinstalled or replaced their phone. The contact will be marked as needing safety-number verification.",
                "Replace key and continue"
            ) {
                saveNearbyContact(existing, peer)
            }
            return
        }
        val contact = existing ?: ContactPolicy.newDiscoveredContact(
            handle = peer.handle,
            displayName = peer.displayName,
            avatar = peer.safeAvatar(),
            fingerprint = peer.fingerprint,
            discoveredVia = "nearby"
        ).also { data.contacts.add(it) }
        saveNearbyContact(contact, peer)
    }

    private fun saveNearbyContact(contact: Contact, peer: NearbyPeer) {
        if (peer.displayName.isNotBlank()) contact.displayName = peer.displayName
        if (peer.fingerprint.isNotBlank()) {
            ContactPolicy.applyFingerprint(contact, peer.fingerprint, profileSigned = peer.publicKey.isNotBlank())
        } else {
            contact.profileSigned = peer.publicKey.isNotBlank()
        }
        save()
        navigate(Dest.FirstContact(contact.id))
    }

    /** Trust terminology kept distinct across every contact/messaging screen. */
    private fun contactTrustLabel(c: Contact): String = when {
        c.isComsend() -> ComsendDisclosure.TITLE
        c.keyChanged -> "Identity changed — verification required"
        c.verified -> "Verified contact"
        c.profileSigned -> "Signed profile"
        else -> "Unverified identity"
    }

    private fun contactTrustColor(c: Contact): Int = when {
        c.isComsend() || c.keyChanged -> Ui.color(this, R.color.ss_warning)
        c.verified -> Ui.color(this, R.color.ss_outgoing)
        else -> Ui.color(this, R.color.ss_secondary)
    }

    private fun contactRow(c: Contact): LinearLayout {
        val card = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openContactDestination(c) }
        }
        val row = Ui.row(this)
        row.addView(avatarView(c.avatar, c.avatarMediaId, 42, "${c.label()} avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(Ui.text(this, c.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
        if (c.verified && !c.keyChanged) {
            nameRow.addView(Ui.icon(this, R.drawable.ss_shield, "Verified contact", 14, Ui.color(this, R.color.ss_outgoing)).apply {
                setPadding(dp(5), 0, 0, 0)
            })
        }
        info.addView(nameRow)
        if (c.isComsend()) {
            info.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true))
        } else {
            if (c.handle.isNotBlank() && c.handle != c.label()) {
                info.addView(Ui.muted(this, c.handle, 12f))
            }
            info.addView(Ui.text(this, contactTrustLabel(c), 11f, contactTrustColor(c), bold = c.verified || c.keyChanged))
        }
        when {
            c.invited -> info.addView(Ui.text(this, "Invited", 11f, Ui.color(this, R.color.ss_outgoing), bold = true))
            c.isFriend -> info.addView(Ui.muted(this, "Friend", 11f))
            data.settings.friendsOnly && !c.blocked ->
                info.addView(Ui.text(this, "Friends only · can't connect", 11f, Ui.color(this, R.color.ss_warning), bold = true))
        }
        row.addView(info)
        if (c.blocked) row.addView(Ui.muted(this, "Blocked", 12f))
        card.addView(row)
        return card
    }

    private fun openChat(chatId: String) {
        val chat = data.chatById(chatId) ?: return
        val contact = data.contactById(chat.contactId)
        if (contact != null && contact.isComsend() && !contact.comsendWarningAcknowledged) {
            confirmComsendMixedChat {
                contact.comsendWarningAcknowledged = true
                save()
                openChat(chatId)
            }
            return
        }
        backStack.clear()
        backStack.addLast(Dest.Chats)
        current = Dest.ChatScreen(chatId)
        render()
    }

    private fun openContactDestination(contact: Contact) {
        if (contact.blocked) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (!isConnectionAllowed(contact)) {
            promptFriendsOnly(contact) { openContactDestination(contact) }
            return
        }
        val chat = data.chatForContact(contact.id)
        if (chat != null && contact.firstContactDone) {
            openChat(chat.id)
        } else {
            navigate(Dest.FirstContact(contact.id))
        }
    }

    private fun renderInvite(): LinearLayout {
        val grant = activeInviteGrant()
        val link = inviteLinkFor(grant)
        val expiry = java.text.SimpleDateFormat("d MMM yyyy, h:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(grant.expiresAt))
        return screenScaffold("Invite") { col ->
            val shareCard = Ui.card(this, 16)
            shareCard.addView(Ui.sectionLabel(this, "Share your invite"))
            shareCard.addView(Ui.text(this, data.identity.handle, 26f, Ui.color(this, R.color.ss_outgoing), bold = true))
            shareCard.addView(Ui.muted(this, "Fingerprint: " + (data.identity.fingerprint.take(24).ifBlank { "not available" }), 12f).apply {
                setPadding(0, dp(6), 0, dp(4))
            })
            shareCard.addView(Ui.muted(this, "This invite link works until $expiry. Anyone who accepts it can connect with you even while Friends only is on. Revoke it any time to cancel the link.", 12f))
            shareCard.addView(Ui.primaryButton(this, "Share invite") { shareInvite() })
            shareCard.addView(Ui.secondaryButton(this, "Copy invite link") { copySensitive("Secret Squirrel invite", link) })
            shareCard.addView(Ui.textButton(this, "Copy #handle") { copySensitive("Secret Squirrel handle", data.identity.handle) })
            shareCard.addView(Ui.textButton(this, "Revoke & create new invite") { revokeAndReplaceInvite() })
            col.addView(shareCard)

            val addCard = Ui.card(this, 16)
            addCard.addView(Ui.heading(this, "Find someone", 18f))
            addCard.addView(Ui.body(this, "Search by exact #handle, phone or email; try a name if they turned on name discovery; or paste an invite link.", 14f))
            addCard.addView(Ui.primaryButton(this, "Find someone") { navigate(Dest.Search) })
            addCard.addView(Ui.secondaryButton(this, "Paste invite link") { showPasteInviteDialog() })
            addCard.addView(Ui.secondaryButton(this, "Scan a code") { Ui.toast(this, "QR scanning will arrive with the camera integration.") })
            col.addView(addCard)

            col.addView(Ui.muted(this, "Your #handle is unique and permanent in v1. There is no account recovery. Your display name can be anything; people should verify your safety number before sharing anything private.", 12f))
        }
    }

    private fun shareInvite() {
        val link = inviteLinkFor(activeInviteGrant())
        val text = buildString {
            append("Chat with me on Secret Squirrel.\n")
            append("My handle: ${data.identity.handle}\n")
            if (data.identity.displayName.isNotBlank()) append("Name: ${data.identity.displayName}\n")
            append("Invite: $link")
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, "Secret Squirrel invite")
        }
        suppressLockOnce = true
        startActivity(Intent.createChooser(send, "Share invite"))
    }

    private fun showPasteInviteDialog() {
        val input = Ui.editText(this, "ss://invite?... or #handle")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Paste invite link")
            .setView(wrap)
            .setPositiveButton("Open") { _, _ ->
                val invite = Invites.parse(input.text.toString())
                if (invite == null) {
                    Ui.toast(this, "That invite does not look right.")
                } else if (invite.token.isNotBlank() && invite.isExpired()) {
                    Ui.toast(this, "That invite has expired. Ask for a new invite link.")
                } else {
                    openInviteContact(invite) { contact ->
                        navigate(Dest.FirstContact(contact.id))
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    /**
     * Open an invite contact. If the invite names a known handle with a different key,
     * require explicit confirmation before replacing the saved fingerprint; never
     * silently upgrade an attacker-supplied key.
     */
    private fun openInviteContact(invite: Invite, onOpen: (Contact) -> Unit) {
        val existing = data.contacts.firstOrNull { it.handle.equals(invite.handle, ignoreCase = true) }
        if (existing != null && ContactPolicy.changesSavedKey(existing, invite.fingerprint)) {
            Ui.confirm(
                this,
                "Identity changed — verification required",
                "This invite presents a different identity key for ${invite.handle}. Only continue if they reinstalled or replaced their phone. The contact will be marked as needing safety-number verification.",
                "Replace key and continue"
            ) {
                onOpen(findOrCreateContact(invite))
            }
            return
        }
        onOpen(findOrCreateContact(invite))
    }

    private fun findOrCreateContact(invite: Invite): Contact {
        val existing = data.contacts.firstOrNull { it.handle.equals(invite.handle, ignoreCase = true) }
        if (existing != null) {
            if (invite.fingerprint.isNotBlank()) {
                val same = existing.fingerprint.equals(invite.fingerprint, ignoreCase = true)
                ContactPolicy.applyFingerprint(
                    existing,
                    invite.fingerprint,
                    profileSigned = if (same) existing.profileSigned else false
                )
            }
            if (!existing.isFriend) existing.invited = true
            save()
            return existing
        }
        val contact = ContactPolicy.newDiscoveredContact(
            handle = invite.handle,
            displayName = "",
            avatar = "ss_pip",
            fingerprint = invite.fingerprint,
            discoveredVia = "invite",
            invited = true
        )
        data.contacts.add(contact)
        save()
        return contact
    }

    private fun renderFirstContact(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("New contact") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        return screenScaffold("New contact") { col ->
            val avatar = avatarView(contact.avatar, contact.avatarMediaId, 120, "${contact.label()} avatar")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
            col.addView(avatar)
            col.addView(Ui.heading(this, contact.label(), 23f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(12), 0, 0)
            })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                col.addView(Ui.text(this, contact.handle, 17f, Ui.color(this, R.color.ss_outgoing), bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(4), 0, dp(8))
                })
            } else {
                col.addView(Ui.spacer(this, 6))
            }
            val pillText = contactTrustLabel(contact)
            val pillColor = contactTrustColor(contact)
            col.addView(Ui.text(this, pillText, 12f, pillColor, bold = true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = Ui.round(this@MainActivity, Ui.color(this@MainActivity, R.color.ss_incoming), 12)
            })
            col.addView(Ui.spacer(this, 14))
            val idCard = Ui.card(this, 14)
            val firstContactSafety = safetyNumberFor(contact)
            if (contact.isComsend()) {
                idCard.addView(Ui.sectionLabel(this, "Comsend mixed chat"))
                idCard.addView(Ui.body(this, ComsendDisclosure.WARNING, 15f))
                idCard.addView(Ui.muted(this, ComsendDisclosure.WITHHELD, 12f))
                idCard.addView(Ui.muted(this, "What you send can identify you. Your #handle is the same across chats, and the Comsend bridge sees network details needed to deliver messages.", 12f))
                col.addView(idCard)
            } else {
                idCard.addView(Ui.sectionLabel(this, "Identity"))
                if (firstContactSafety != null) {
                    idCard.addView(Ui.body(this, SafetyNumbers.grouped(firstContactSafety), 16f))
                    idCard.addView(Ui.muted(this, "Safety number — compare it with ${contact.label()} in person or on a call you already trust.", 12f))
                } else {
                    idCard.addView(Ui.body(this, "No key fingerprint yet", 15f))
                    idCard.addView(Ui.muted(this, "No key fingerprint was shared for this contact. Ask them for their invite link or QR code, or verify the safety number once the relay is connected.", 12f))
                }
                col.addView(idCard)
                val warn = Ui.card(this, 14)
                warn.addView(Ui.body(this, "Anyone can use any name. Check the #handle and verify the safety number before sharing anything private.", 14f))
                col.addView(warn)
            }
            if (data.settings.friendsOnly && !contact.isFriend && !contact.invited) {
                val friendsCard = Ui.card(this, 14)
                friendsCard.addView(Ui.heading(this, "Friends only", 17f))
                friendsCard.addView(Ui.body(this, "${contact.label()} cannot start a chat or call with you until you add them as a friend or they come through your invite.", 14f))
                col.addView(friendsCard)
                col.addView(Ui.primaryButton(this, "Add friend") {
                    contact.isFriend = true
                    save()
                    render()
                })
            } else {
                col.addView(Ui.primaryButton(this, if (contact.isComsend()) "Accept recorded Comsend chat" else "Start chat") {
                    openChatForContact(contact)
                })
                if (!contact.isComsend()) {
                    col.addView(Ui.secondaryButton(this, "Verify safety number") { navigate(Dest.Verify(contact.id)) })
                    if (contact.fingerprint.isBlank()) {
                        col.addView(Ui.secondaryButton(this, "Scan their code") { Ui.toast(this, "QR scanning will arrive with the camera integration.") })
                    }
                }
            }
            col.addView(Ui.textButton(this, "Friend settings") { navigate(Dest.ContactSettings(contact.id)) })
            col.addView(Ui.textButton(this, "Cancel") { goBack() })
        }
    }

    private fun openChatForContact(contact: Contact) {
        if (contact.blocked) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (!isConnectionAllowed(contact)) {
            promptFriendsOnly(contact) { openChatForContact(contact) }
            return
        }
        if (contact.isComsend() && !contact.comsendWarningAcknowledged) {
            confirmComsendMixedChat {
                contact.comsendWarningAcknowledged = true
                save()
                openChatForContact(contact)
            }
            return
        }
        val chat = data.chatForContact(contact.id) ?: Chat(
            contactId = contact.id,
            disappearingSeconds = data.settings.defaultDisappearing
        ).also { data.chats.add(it) }
        contact.firstContactDone = true
        chat.updatedAt = System.currentTimeMillis()
        save()
        backStack.clear()
        backStack.addLast(Dest.Chats)
        current = Dest.ChatScreen(chat.id)
        render()
    }

    // ------------------------------------------------------- contact settings etc.

    private fun renderContactSettings(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("Contact") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        val chat = data.chatForContact(contactId)
        return screenScaffold("Contact") { col ->
            val header = Ui.card(this, 16)
            header.addView(avatarView(contact.avatar, contact.avatarMediaId, 72, "${contact.label()} avatar").apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            })
            header.addView(Ui.heading(this, contact.label(), 21f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                header.addView(Ui.text(this, contact.handle, 15f, Ui.color(this, R.color.ss_outgoing), bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            }
            if (contact.isComsend()) {
                header.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(4), 0, 0)
                })
            }
            col.addView(header)
            val actions = Ui.row(this).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            }
            actions.addView(Ui.compactButton(this, "Voice call") { startCall(contact, false) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            })
            actions.addView(Ui.compactButton(this, "Video call") { startCall(contact, true) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4); marginEnd = dp(4) }
            })
            actions.addView(Ui.compactButton(this, if (contact.isComsend()) "Comsend" else "Verify") { navigate(Dest.Verify(contact.id)) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) }
            })
            col.addView(actions)
            val list = Ui.card(this, 8)
            list.addView(settingSwitchRow(
                "Friend",
                "Friends can always start a chat or call with you when Friends only is on.",
                contact.isFriend
            ) { checked ->
                contact.isFriend = checked
                save()
                render()
            })
            list.addView(settingRow("Disappearing messages", Formatting.disappearingLabel(chat?.disappearingSeconds ?: 0), null) {
                if (chat != null) {
                    chooseDisappearing(chat.disappearingSeconds) { seconds ->
                        chat.disappearingSeconds = seconds
                        chat.messages.add(Message(kind = MsgKind.SYSTEM, text = "Disappearing messages set to ${Formatting.disappearingLabel(seconds).lowercase()}.", outgoing = false, timestamp = System.currentTimeMillis()))
                        chat.updatedAt = System.currentTimeMillis()
                        save()
                        render()
                    }
                }
            })
            list.addView(settingSwitchRow("Mute notifications", "", chat?.muted == true) { checked ->
                chat?.muted = checked
                save()
            })
            list.addView(settingRow("Message notifications preview", Formatting.previewLabel(data.settings.previews), null) {
                choosePreview(data.settings.previews) { value ->
                    data.settings.previews = value
                    save()
                    render()
                }
            })
            list.addView(settingRow("Report abuse", "", null) { navigate(Dest.Report(contact.id)) })
            list.addView(settingRow(if (contact.blocked) "Unblock contact" else "Block contact", "", null) {
                if (contact.blocked) {
                    contact.blocked = false
                    save()
                    render()
                } else {
                    Ui.confirm(
                        this,
                        "Block ${contact.label()}?",
                        "They cannot message or call you on this phone. Blocking stays on this phone only; nothing is sent to Secret Squirrel. Use Report abuse if you want the conversation reviewed and a server-side block.",
                        "Block"
                    ) {
                        contact.blocked = true
                        save()
                        render()
                    }
                }
            })
            list.addView(settingRow("Delete conversation", "", null) {
                if (chat != null) Ui.confirm(this, "Delete conversation?", "This deletes the local copy on this phone only.", "Delete") {
                    deleteChat(chat.id)
                }
            })
            col.addView(list)
            col.addView(Ui.muted(this, "Blocking stays on your phone. Only a report sends your conversation for review and triggers a server-side block and IP restriction. Your local contact list never leaves this phone.", 12f))
        }
    }

    private fun renderVerify(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("Verify contact") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        return screenScaffold("Verify contact") { col ->
            val header = Ui.card(this, 16)
            header.addView(avatarView(contact.avatar, contact.avatarMediaId, 64, "${contact.label()} avatar").apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            })
            header.addView(Ui.heading(this, contact.label(), 20f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                header.addView(Ui.muted(this, contact.handle, 14f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            }
            col.addView(header)
            val safety = safetyNumberFor(contact)
            if (safety == null) {
                val card = Ui.card(this, 16)
                if (contact.isComsend()) {
                    card.addView(Ui.heading(this, ComsendDisclosure.TITLE, 17f))
                    card.addView(Ui.body(this, ComsendDisclosure.WARNING, 15f))
                    card.addView(Ui.muted(this, ComsendDisclosure.WITHHELD, 13f))
                } else {
                    card.addView(Ui.heading(this, "No safety number yet", 17f))
                    card.addView(Ui.body(this, "Key exchange is not connected in this local build, so there is no fingerprint to compare. Verify the safety number once the relay is connected.", 14f))
                }
                col.addView(card)
            } else {
                val card = Ui.card(this, 16)
                card.addView(Ui.sectionLabel(this, "Safety number"))
                card.addView(Ui.text(this, SafetyNumbers.grouped(safety), 19f, Ui.color(this, R.color.ss_text), bold = true))
                card.addView(Ui.muted(this, "Compare this number with ${contact.label()} in person or over a channel you already trust. A display name alone is not proof of who someone is.", 12f).apply {
                    setPadding(0, dp(8), 0, 0)
                })
                col.addView(card)
                val status = Ui.card(this, 14)
                val verifyState = when {
                    contact.keyChanged -> "Identity changed — verification required"
                    contact.verified -> "Verified contact"
                    contact.profileSigned -> "Signed profile · safety number not verified yet"
                    else -> "Unverified identity"
                }
                status.addView(Ui.body(this, verifyState, 15f))
                if (contact.keyChanged) {
                    status.addView(Ui.muted(this, "This key differs from the one previously saved. Compare the safety number in person or over a channel you already trust before marking it verified.", 12f))
                }
                if (contact.verified && !contact.keyChanged) {
                    status.addView(Ui.muted(this, "Independently verified contacts show a shield beside their name.", 12f))
                    status.addView(Ui.secondaryButton(this, "Remove verification") {
                        contact.verified = false
                        save()
                        render()
                    })
                } else {
                    status.addView(Ui.primaryButton(this, "Mark as verified") {
                        contact.verified = true
                        contact.keyChanged = false
                        save()
                        render()
                    })
                }
                col.addView(status)
            }
            col.addView(Ui.secondaryButton(this, "Scan their code") { Ui.toast(this, "QR scanning will arrive with the camera integration.") })
        }
    }

    private fun renderEditProfile(): LinearLayout {
        return screenScaffold("Edit profile") { col ->
            val avatar = avatarView(data.identity.avatar, data.identity.avatarMediaId, 96, "Your avatar")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(avatar)
            col.addView(Ui.textButton(this, "Change avatar") {
                showAvatarPicker(data.identity.avatar, data.identity.avatarMediaId, "identity")
            })
            col.addView(Ui.muted(this, "Display name (optional)", 12f))
            val nameField = Ui.editText(this, "Name or nickname", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40, data.identity.displayName)
            col.addView(nameField)
            col.addView(Ui.muted(this, "People you message see this. It does not have to be your real name and you can change it at any time. Display names are not unique.", 12f))
            val handleCard = Ui.card(this, 14)
            handleCard.addView(Ui.sectionLabel(this, "Your handle"))
            handleCard.addView(Ui.text(this, data.identity.handle, 22f, Ui.color(this, R.color.ss_outgoing), bold = true))
            handleCard.addView(Ui.muted(this, "Your handle is your permanent account address in v1. Share it or your QR code so people can find you.", 12f))
            handleCard.addView(Ui.compactButton(this, "Copy handle") { copySensitive("Secret Squirrel handle", data.identity.handle) }.apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            })
            col.addView(handleCard)
            col.addView(Ui.muted(this, "Phone number (optional)", 12f))
            val phoneField = Ui.editText(this, "+61 400 000 000", InputType.TYPE_CLASS_PHONE, 24, data.identity.phone)
            col.addView(phoneField)
            col.addView(Ui.muted(this, "Not used for login or recovery. Searchable only if you turn on Discoverable by phone in Settings. Remove it any time.", 12f))
            col.addView(Ui.muted(this, "Email address (optional)", 12f))
            val emailField = Ui.editText(this, "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254, data.identity.email)
            col.addView(emailField)
            col.addView(Ui.muted(this, "Used when you share an invite, or as a reply address for an abuse report. Searchable only if you turn on Discoverable by email in Settings. Never used for login or recovery.", 12f))
            col.addView(Ui.muted(this, "These details stay encrypted on this phone; other people cannot see them unless you turn on the matching discovery switch.", 12f).apply {
                setPadding(0, dp(6), 0, dp(6))
            })
            col.addView(Ui.primaryButton(this, "Save") {
                val name = nameField.text.toString().trim()
                val phone = phoneField.text.toString().trim()
                val email = emailField.text.toString().trim()
                val nameError = Handles.validateDisplayName(name)
                if (nameError != null) {
                    Ui.alert(this, "Check your display name", nameError)
                    return@primaryButton
                }
                if (!Handles.isValidPhone(phone)) {
                    Ui.alert(this, "Check your phone number", "Use digits, spaces, brackets or a leading plus sign (6 to 15 digits).")
                    return@primaryButton
                }
                if (!Handles.isValidEmail(email)) {
                    Ui.alert(this, "Check your email", "That email address does not look right.")
                    return@primaryButton
                }
                data.identity.displayName = name
                data.identity.phone = phone
                data.identity.email = email
                if (phone.isBlank()) data.settings.discoverPhone = false
                if (email.isBlank()) data.settings.discoverEmail = false
                save()
                syncDirectoryProfile()
                Ui.toast(this, "Profile saved.")
                goBack()
            })
            col.addView(Ui.secondaryButton(this, "Share my handle") { shareInvite() })
        }
    }

    private fun showAvatarPicker(currentKey: String, currentMediaId: String, target: String) {
        val keys = Ui.AVATAR_KEYS
        val labels = (keys.map { Ui.avatarLabel(it) } +
            listOf("Upload a photo") +
            if (currentMediaId.isNotBlank()) listOf("Remove photo") else emptyList()).toTypedArray()
        val checked = if (currentMediaId.isNotBlank()) keys.size else keys.indexOf(currentKey).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Choose avatar")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                when {
                    which < keys.size -> setMascotAvatar(target, keys[which])
                    which == keys.size -> launchAvatarPhotoPicker(target)
                    else -> removeAvatarPhoto(target)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun renderContacts(): LinearLayout {
        return screenScaffold("Contacts") { col ->
            val info = Ui.card(this, 14)
            info.addView(Ui.body(this, "Saved only on this phone and encrypted. Secret Squirrel never uploads your contact list. Add someone by #handle, phone number or email.", 13f))
            if (data.settings.friendsOnly) {
                info.addView(Ui.muted(this, "Friends only is on: only friends and people you've invited can connect with you.", 12f).apply {
                    setPadding(0, dp(6), 0, 0)
                })
            }
            col.addView(info)
            if (data.contacts.isEmpty()) {
                col.addView(Ui.spacer(this, 16))
                col.addView(Ui.heading(this, "No saved contacts yet", 19f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.body(this, "This is your private address book — nobody else can see it.", 14f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            } else {
                col.addView(Ui.sectionLabel(this, "Saved contacts"))
                for (c in data.contacts.sortedBy { it.label().lowercase() }) {
                    val card = contactRow(c)
                    card.setOnLongClickListener {
                        showContactMenu(c)
                        true
                    }
                    col.addView(card)
                }
            }
            col.addView(Ui.primaryButton(this, "Add contact") { navigate(Dest.ContactEdit(null)) })
            col.addView(Ui.textButton(this, "Find someone") { navigate(Dest.Search) })
        }
    }

    private fun showContactMenu(contact: Contact) {
        val options = arrayOf("Contact settings", "Edit contact", "Delete saved contact")
        val dialog = AlertDialog.Builder(this)
            .setTitle(contact.label())
            .setItems(options) { _, which ->
                when (which) {
                    0 -> navigate(Dest.ContactSettings(contact.id))
                    1 -> navigate(Dest.ContactEdit(contact.id))
                    2 -> Ui.confirm(this, "Delete saved contact?", "This removes the contact from this phone. If a conversation exists, it will be deleted too.", "Delete") {
                        val chat = data.chatForContact(contact.id)
                        if (chat != null) {
                            for (m in chat.messages) if (m.mediaId.isNotBlank()) store.deleteMedia(m.mediaId)
                            data.chats.remove(chat)
                        }
                        if (contact.avatarMediaId.isNotBlank()) store.deleteMedia(contact.avatarMediaId)
                        data.contacts.remove(contact)
                        save()
                        render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    private fun renderContactEdit(contactId: String?): LinearLayout {
        val existing = contactId?.let { data.contactById(it) }
        return screenScaffold(if (existing == null) "New contact" else "Edit contact") { col ->
            if (existing != null) {
                val avatar = avatarView(existing.avatar, existing.avatarMediaId, 88, "${existing.label()} avatar")
                avatar.layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)).apply { gravity = Gravity.CENTER_HORIZONTAL }
                col.addView(avatar)
                col.addView(Ui.textButton(this, "Change contact photo") {
                    showAvatarPicker(existing.avatar, existing.avatarMediaId, "contact:${existing.id}")
                })
            }
            col.addView(Ui.muted(this, "Name or nickname (optional)", 12f))
            val nameField = Ui.editText(this, "Name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40, existing?.displayName ?: "")
            col.addView(nameField)
            col.addView(Ui.muted(this, "#handle (optional)", 12f))
            val handleField = Ui.editText(this, "#pinkelephant", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 33, existing?.handle ?: "")
            col.addView(handleField)
            col.addView(Ui.muted(this, "At least one of #handle, phone or email is needed.", 12f))
            col.addView(Ui.muted(this, "Phone number (optional)", 12f))
            val phoneField = Ui.editText(this, "+61 400 000 000", InputType.TYPE_CLASS_PHONE, 24, existing?.phone ?: "")
            col.addView(phoneField)
            col.addView(Ui.muted(this, "Email address (optional)", 12f))
            val emailField = Ui.editText(this, "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254, existing?.email ?: "")
            col.addView(emailField)
            col.addView(Ui.primaryButton(this, "Save") {
                val name = nameField.text.toString().trim()
                val rawHandle = handleField.text.toString().trim()
                val phone = phoneField.text.toString().trim()
                val email = emailField.text.toString().trim()
                val nameError = Handles.validateDisplayName(name)
                if (nameError != null) {
                    Ui.alert(this, "Check that name", nameError)
                    return@primaryButton
                }
                val handle = if (rawHandle.isBlank()) "" else Handles.canonical(rawHandle)
                if (rawHandle.isNotBlank() && handle == null) {
                    Ui.alert(this, "Check that handle", "Handles use lowercase letters and numbers.")
                    return@primaryButton
                }
                if (!Handles.isValidPhone(phone)) {
                    Ui.alert(this, "Check that phone number", "Use digits, spaces, brackets or a leading plus sign (6 to 15 digits).")
                    return@primaryButton
                }
                if (!Handles.isValidEmail(email)) {
                    Ui.alert(this, "Check that email", "That email address does not look right.")
                    return@primaryButton
                }
                if (handle.isNullOrBlank() && phone.isBlank() && email.isBlank()) {
                    Ui.alert(this, "Add a way to find them", "Enter a #handle, phone number or email address.")
                    return@primaryButton
                }
                if (existing != null) {
                    existing.displayName = name
                    existing.handle = handle ?: ""
                    existing.phone = phone
                    existing.email = email
                } else {
                    data.contacts.add(
                        Contact(
                            displayName = name,
                            handle = handle ?: "",
                            phone = phone,
                            email = email,
                            avatar = "ss_pip",
                            discoveredVia = "manual",
                            localOnly = true
                        )
                    )
                }
                save()
                Ui.toast(this, "Contact saved.")
                goBack()
            })
        }
    }

    private fun renderBlocked(): LinearLayout {
        val blocked = data.contacts.filter { it.blocked }
        return screenScaffold("Blocked contacts") { col ->
            if (blocked.isEmpty()) {
                col.addView(Ui.spacer(this, 24))
                col.addView(Ui.heading(this, "No blocked contacts", 20f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.body(this, "When you block someone they cannot message or call you on this phone.", 14f).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            } else {
                for (c in blocked) {
                    val card = Ui.card(this, 12)
                    val row = Ui.row(this)
                    row.addView(avatarView(c.avatar, c.avatarMediaId, 42, "${c.label()} avatar"))
                    val info = Ui.column(this).apply {
                        setPadding(dp(12), 0, dp(8), 0)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    info.addView(Ui.text(this, c.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
                    if (c.handle.isNotBlank() && c.handle != c.label()) info.addView(Ui.muted(this, c.handle, 12f))
                    row.addView(info)
                    row.addView(Ui.compactButton(this, "Unblock") {
                        c.blocked = false
                        save()
                        render()
                    })
                    card.addView(row)
                    col.addView(card)
                }
            }
            col.addView(Ui.muted(this, "Blocking is local to this phone. To report abuse and trigger a server-side block and IP restriction, use Report abuse in the conversation before unblocking.", 12f).apply {
                setPadding(0, dp(14), 0, 0)
            })
        }
    }

    private fun renderReport(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("Report abuse") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        val chat = data.chatForContact(contactId)
        return screenScaffold("Report abuse") { col ->
            val summary = Ui.card(this, 14)
            val row = Ui.row(this)
            row.addView(avatarView(contact.avatar, contact.avatarMediaId, 48, "${contact.label()} avatar"))
            val info = Ui.column(this).apply {
                setPadding(dp(12), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(Ui.text(this, contact.label(), 16f, Ui.color(this, R.color.ss_text), bold = true))
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                info.addView(Ui.muted(this, contact.handle, 13f))
            }
            row.addView(info)
            summary.addView(row)
            col.addView(summary)

            col.addView(Ui.sectionLabel(this, "Reason"))
            val reasons = listOf("Spam or scam", "Harassment or threats", "Impersonation", "Illegal content", "Other")
            val radioGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
            for ((idx, reason) in reasons.withIndex()) {
                val rb = RadioButton(this).apply {
                    id = 1000 + idx
                    text = reason
                    textSize = 15f
                    setTextColor(Ui.color(this@MainActivity, R.color.ss_text))
                    minimumHeight = dp(44)
                }
                radioGroup.addView(rb)
            }
            val radioCard = Ui.card(this, 10).apply { addView(radioGroup) }
            col.addView(radioCard)

            col.addView(Ui.sectionLabel(this, "Description (optional)"))
            val description = Ui.editText(this, "Tell us what happened")
            description.setSingleLine(false)
            description.minLines = 3
            description.gravity = Gravity.TOP
            col.addView(description)

            val messages = chat?.messages ?: emptyList()
            val photoCount = messages.count { it.kind == MsgKind.PHOTO }
            val voiceCount = messages.count { it.kind == MsgKind.VOICE }
            val fileCount = messages.count { it.kind == MsgKind.FILE }
            val callCount = messages.count { it.kind == MsgKind.CALL }
            val snapshotCard = Ui.card(this, 14)
            snapshotCard.addView(Ui.sectionLabel(this, "Conversation snapshot"))
            snapshotCard.addView(Ui.body(this, "The conversation you have with ${contact.label()} on this phone will be collected and sent for review.", 14f))
            snapshotCard.addView(Ui.muted(this, "${messages.size} message(s) · $photoCount photo(s) · $voiceCount voice note(s) · $fileCount file(s) · $callCount call event(s)", 12f).apply {
                setPadding(0, dp(6), 0, dp(4))
            })
            snapshotCard.addView(Ui.muted(this, "Anything you have deleted or that has disappeared is not included — Secret Squirrel has no server copy.", 12f))
            snapshotCard.addView(Ui.muted(this, "In this build the snapshot is text only: photos, voice notes and files appear as placeholders like [Photo] and are not attached.", 12f).apply {
                setPadding(0, dp(4), 0, 0)
            })
            snapshotCard.addView(Ui.textButton(this, "Preview what will be sent") {
                purgeExpiredMessages()
                val body = if (chat != null) Exports.chatTranscript(contact, chat) else "No conversation is stored with this contact."
                Ui.alert(this, "Conversation preview", body)
            })
            snapshotCard.addView(Ui.text(this, "A submitted snapshot leaves Secret Squirrel's encrypted vault and will be seen by moderators. It may include your own messages and personal details too. Report transmission is not connected in this preview, so reports stay on this phone.", 12f, Color.rgb(154, 98, 22)))
            col.addView(snapshotCard)

            val blockCard = Ui.card(this, 14)
            blockCard.addView(Ui.body(this, "Submitting this report blocks ${contact.handle} locally on this phone. Report transmission is not connected in this preview, so no data leaves the phone yet; once the report channel is connected, the relay will record and restrict their IP address as part of the report.", 14f))
            col.addView(blockCard)

            col.addView(Ui.muted(this, "Reply email (optional)", 12f))
            val replyField = Ui.editText(this, "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254, data.identity.email)
            col.addView(replyField)
            col.addView(Ui.muted(this, "Only if you want an update on this report. Not used for login.", 12f))

            val ack = CheckBox(this).apply {
                text = this@MainActivity.getString(R.string.report_ack)
                textSize = 13f
                setTextColor(Ui.color(this@MainActivity, R.color.ss_text))
                minimumHeight = dp(48)
                setPadding(0, dp(6), 0, dp(6))
            }
            col.addView(ack)

            col.addView(Ui.primaryButton(this, "Send report and block") {
                val checkedId = radioGroup.checkedRadioButtonId
                if (checkedId < 1000) {
                    Ui.toast(this, "Choose a reason first.")
                    return@primaryButton
                }
                if (!ack.isChecked) {
                    Ui.toast(this, "Tick the acknowledgement first.")
                    return@primaryButton
                }
                val reply = replyField.text.toString().trim()
                if (!Handles.isValidEmail(reply)) {
                    Ui.alert(this, "Check that email", "That email address does not look right.")
                    return@primaryButton
                }
                val reason = reasons[checkedId - 1000]
                purgeExpiredMessages()
                val snapshot = if (chat != null) Exports.chatTranscript(contact, chat) else "No conversation stored on this phone with ${contact.handle}."
                contact.blocked = true
                data.reports.add(
                    ReportEntry(
                        contactId = contact.id,
                        handle = contact.handle,
                        reason = reason,
                        description = description.text.toString().trim(),
                        replyEmail = reply,
                        snapshot = snapshot,
                        snapshotMessages = messages.size,
                        status = "pending_relay",
                        createdAt = System.currentTimeMillis()
                    )
                )
                save()
                Ui.alert(
                    this,
                    "Report prepared",
                    "${contact.label()} is blocked on this phone and can no longer message or call you.\n\nThis build has no relay connected, so the report and conversation snapshot were saved on this phone and were not transmitted. When the relay is connected, the service will review the report, record the reported account's IP address and restrict it.",
                    onClose = { if (current is Dest.Report) goBack() }
                )
            })
            col.addView(Ui.secondaryButton(this, "Block without reporting") {
                contact.blocked = true
                save()
                Ui.toast(this, "Blocked on this phone. No conversation was sent.")
                if (current is Dest.Report) goBack()
            })
        }
    }

    private fun renderSaveCopy(): LinearLayout {
        return screenScaffold("Save a copy") { col ->
            val intro = Ui.card(this, 14)
            intro.addView(Ui.body(this, "Secret Squirrel has no cloud backup and no account recovery. Your messages are cached on this phone only. If you clear the app's storage, uninstall it, or lose/reset the phone, your chats are gone. You can save your own copy to a file whenever you like.", 14f))
            col.addView(intro)
            col.addView(Ui.sectionLabel(this, "Export options"))
            col.addView(exportCard("Chat history", "Save text messages as a readable file.") {
                suppressLockOnce = true
                exportChats.launch("secret-squirrel-chats.txt")
            })
            col.addView(exportCard("Photos and voice notes", "Save stored media as a ZIP archive.") {
                suppressLockOnce = true
                exportMedia.launch("secret-squirrel-media.zip")
            })
            col.addView(exportCard("Contacts", "Save your saved contacts as a vCard file.") {
                suppressLockOnce = true
                exportContacts.launch("secret-squirrel-contacts.vcf")
            })
            val warning = Ui.card(this, 14)
            warning.addView(Ui.text(this, "Saved copies are not protected by Secret Squirrel's encrypted vault. Anyone who gets the file can read it. Keep it private.", 13f, Color.rgb(154, 98, 22)))
            col.addView(warning)
            col.addView(Ui.muted(this, "There is no restore or import in v1. Keep this phone if you want to keep your #handle.", 12f))
        }
    }

    private fun exportCard(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        val card = Ui.card(this, 14).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        card.addView(Ui.body(this, title, 16f))
        card.addView(Ui.muted(this, subtitle, 12f))
        return card
    }

    private fun finishExport(kind: String, uri: Uri?) {
        if (uri == null) return
        purgeExpiredMessages()
        val snapshot = data
        io.execute {
            val ok = try {
                when (kind) {
                    "chats" -> writeTextToUri(uri, Exports.allChatsTranscript(snapshot))
                    "contacts" -> writeTextToUri(uri, Exports.contactsVCard(snapshot.contacts))
                    else -> writeMediaZip(uri, snapshot)
                }
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Ui.toast(this, if (ok) "Saved. Keep it private." else "Could not save that copy.")
                }
            }
        }
    }

    private fun writeTextToUri(uri: Uri, text: String) {
        val out = contentResolver.openOutputStream(uri) ?: throw IOException("no output stream")
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    private fun writeMediaZip(uri: Uri, snapshot: VaultData) {
        val out = contentResolver.openOutputStream(uri) ?: throw IOException("no output stream")
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(
                ("Secret Squirrel media export\n" +
                    "Saved: ${Formatting.fullTimestamp(System.currentTimeMillis())}\n" +
                    "These files are not protected by Secret Squirrel's encryption.\n").toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()
            val index = StringBuilder()
            index.append("Secret Squirrel media index\n\n")
            var count = 0
            for (chat in snapshot.chats) {
                val contact = snapshot.contactById(chat.contactId)
                for (m in chat.messages) {
                    if (m.mediaId.isBlank()) continue
                    val bytes = store.readMedia(m.mediaId) ?: continue
                    val ext = when {
                        m.fileName.contains('.') -> m.fileName.substringAfterLast('.').take(8).filter { it.isLetterOrDigit() }
                        m.kind == MsgKind.VOICE && m.mime == VOICE_MIME -> "aac"
                        m.kind == MsgKind.VOICE -> "m4a"
                        m.kind == MsgKind.PHOTO -> "jpg"
                        else -> "bin"
                    }.ifBlank { "bin" }
                    val safeContact = (contact?.handle ?: "unknown").removePrefix("#").replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    val entryName = "media/${safeContact}_${m.timestamp}_${m.id.take(8)}.$ext"
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(bytes)
                    zip.closeEntry()
                    index.append("$entryName | ${m.kind} | ${contact?.label() ?: "Unknown"} | ${Formatting.fullTimestamp(m.timestamp)}\n")
                    count++
                }
            }
            zip.putNextEntry(ZipEntry("media-index.txt"))
            zip.write(index.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (count == 0) {
                zip.putNextEntry(ZipEntry("media/EMPTY.txt"))
                zip.write("No stored media found on this phone.\n".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    private fun renderDeleteIdentity(): LinearLayout {
        return screenScaffold("Delete identity") { col ->
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_shadow)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(130), dp(130)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            col.addView(Ui.heading(this, "Delete everything on this phone?", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "This erases your identity, keys, messages, photos, voice notes, files and settings from this phone. Secret Squirrel has no backup, no recovery and no server copy. Your contacts will not be able to reach this identity again, and the #handle cannot be reclaimed. Directory removal is attempted immediately; if the phone is offline or the directory cannot be reached, the profile expires automatically within 90 days.", 14f))
            val ack = CheckBox(this).apply {
                text = this@MainActivity.getString(R.string.delete_ack)
                textSize = 14f
                setTextColor(Ui.color(this@MainActivity, R.color.ss_text))
                minimumHeight = dp(48)
            }
            col.addView(ack)
            val button = MaterialButton(this).apply {
                text = this@MainActivity.getString(R.string.delete_identity_button)
                isAllCaps = false
                textSize = 16f
                typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(184, 59, 50))
                cornerRadius = dp(24)
                minimumHeight = dp(48)
                insetTop = 0
                insetBottom = 0
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                setOnClickListener {
                    if (!ack.isChecked) {
                        Ui.toast(this@MainActivity, "Tick the acknowledgement first.")
                        return@setOnClickListener
                    }
                    Ui.confirm(
                        this@MainActivity,
                        "Delete identity?",
                        "This permanently deletes your identity, keys and all chats on this phone. It cannot be undone.",
                        "Delete everything"
                    ) {
                        beginIdentityDeletion { outcome ->
                            Ui.alert(
                                this@MainActivity,
                                if (outcome.wipe.success) "Identity deleted" else "Deletion incomplete",
                                LocalDeletionMessages.complete(outcome)
                            )
                        }
                    }
                }
            }
            col.addView(button)
            col.addView(Ui.secondaryButton(this, "Cancel") { goBack() })
            col.addView(Ui.muted(this, "Any files you saved or exported separately are not touched.", 12f).apply {
                setPadding(0, dp(10), 0, 0)
            })
        }
    }

    private fun renderSecurityExplainer(): LinearLayout {
        return screenScaffold("How Secret Squirrel protects you") { col ->
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_vix)
                contentDescription = "Vix the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            val sections = listOf(
                "Locked on your phone" to "Your messages, photos and voice notes are encrypted on your device before they are stored on this phone. Your local history is encrypted at rest with keys held in Android Keystore.",
                "Only you can read your local vault" to "Your vault keys stay in Android Keystore on this phone. End-to-end encrypted messaging is planned for the future 0.3.0 transport; the message relay is not connected in 0.2.8, so do not treat this preview as an operational E2EE messenger or Signal-equivalent security.",
                "We do not keep a copy" to "The message relay is not connected in this preview. When it is added, it will hold an encrypted message only until delivery or its short expiry passes, then delete it. There is no server-side chat history, no contact upload and no advertising profile.",
                "No recovery or cloud backup" to "Your identity and messages are cached encrypted on this phone only. If you clear Secret Squirrel's storage in Android settings, uninstall the app, or lose or reset the phone, your chats are gone; we cannot reset or restore them. You can save your own copy of chats, media or contacts from Settings — saved files are no longer protected by Secret Squirrel.",
                "Optional phone and email" to "No phone number or email is needed. If you add them in Edit profile they stay encrypted on this phone; the directory stores only a keyed lookup hash and only when you turn on that discovery switch, which is off by default.",
                "People search" to "The Secret Squirrel directory lets you find people by exact #handle, or by display name, phone or email only when they turned that discovery switch on. Registration stores your handle, public key fingerprint and only the fields you chose to share; searches and raw phone or email values are not logged or stored by the directory, and inactive profiles expire automatically. Results carry a self-signed identity card that your phone verifies, with distinct labels: Unverified identity, Signed profile, Verified contact, and Identity changed — verification required. Discoverable nearby returns only a one-time random ID until you approve a reveal request; the approved reveal is encrypted and signed in v3 and stays on the local network.",
                "Reporting abuse" to "We do not record chats. If you report someone, your app collects the conversation you have with them on this phone — messages, media and call events still stored — and stores a local report. Report transmission is not connected in this preview, so nothing is sent yet and no IP is recorded. Blocking without a report stays on your phone. We do not scan chats.",
                "Calls and voice notes" to "Voice notes are encrypted on this phone like messages. App-to-app end-to-end encrypted calls are planned for a future release and are never recorded by Secret Squirrel; the relay and peer-to-peer calling are not connected yet.",
                "What encryption does not hide" to "When the encrypted transport is connected, encrypted content will not hide basic connection metadata such as when you are online or the IP address used to connect. The only server-side collection now is people-search directory data described above; the relay is not connected. A reported account's IP will be recorded only with a report and used for the block restriction.",
                "Verify who you are talking to" to "Compare the safety number or QR code out of band before sharing anything private. A display name alone is not proof of who someone is.",
                "Certificate pinning" to "Directory lookups use HTTPS to ${CertificatePinner.RELAY_PIN_SET.domains.joinToString(" and ")} and enforce the built-in SPKI pins (${CertificatePinner.RELAY_PIN_SET.pins.size} pins: ${CertificatePinner.RELAY_PIN_SET.pins.joinToString("; ") { it.label }}) fail-closed: a mismatch, or any connection after 31 December 2027 until the pin set is rotated, is refused. This is CA-root pinning until a dedicated relay endpoint exists. The message relay and calls are not connected yet."
            )
            for ((title, body) in sections) {
                val card = Ui.card(this, 14)
                card.addView(Ui.heading(this, title, 17f))
                card.addView(Ui.body(this, body, 14f).apply { setPadding(0, dp(5), 0, 0) })
                col.addView(card)
            }
            col.addView(Ui.muted(this, "This build is a local-first preview. The Secret Squirrel directory is connected for people search; the message relay and peer-to-peer calls are not connected yet.", 12f))
        }
    }

    // -------------------------------------------------------------------- helpers

    /**
     * Removes expired disappearing messages in every chat and deletes their media.
     * Runs on every render, on a timer while the app is open, and before any export
     * or report snapshot, so expired messages never show up in previews or copies.
     */
    private fun purgeExpiredMessages(): Disappearing.Purge? {
        if (store.isLocked()) return null
        val purge = Disappearing.purgeExpired(data, System.currentTimeMillis())
        if (purge.removed == 0) return purge
        purge.mediaIds.forEach { store.deleteMedia(it) }
        val playing = playingMessageId
        if (playing != null && data.chats.none { c -> c.messages.any { it.id == playing } }) stopPlayback()
        save()
        return purge
    }

    private fun expiryAffectsScreen(purge: Disappearing.Purge): Boolean = when (val dest = current) {
        Dest.Chats, Dest.Search -> true
        is Dest.ChatScreen -> dest.chatId in purge.chatIds
        is Dest.Report -> data.chatForContact(dest.contactId)?.let { it.id in purge.chatIds } == true
        else -> false
    }

    private fun userIsTyping(): Boolean = (currentFocus as? EditText)?.text?.isNotEmpty() == true

    /** Both people's fingerprints combined; null until both full fingerprints are known. */
    private fun safetyNumberFor(contact: Contact): String? =
        SafetyNumbers.digits(data.identity.fingerprint, data.identity.handle, contact.fingerprint, contact.handle)

    // -------------------------------------------------------------- avatars

    /** Draws the encrypted uploaded photo if present, otherwise the selected mascot. */
    private fun avatarView(avatarKey: String, avatarMediaId: String, sizeDp: Int, description: String): ImageView {
        if (avatarMediaId.isNotBlank()) {
            val bmp = if (avatarBitmapCache.containsKey(avatarMediaId)) {
                avatarBitmapCache[avatarMediaId]
            } else {
                val decoded = try {
                    store.readMedia(avatarMediaId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                } catch (e: Exception) {
                    null
                }
                if (decoded != null) avatarBitmapCache[avatarMediaId] = decoded
                decoded
            }
            if (bmp != null) return Ui.avatarPhoto(this, bmp, sizeDp, description)
        }
        return Ui.avatar(this, avatarKey, sizeDp, description)
    }

    /** Decodes, orients, centre-crops to a square 512 px and re-encodes as JPEG, stripping metadata. */
    private fun prepareAvatarPhoto(uri: Uri): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (bounds.outWidth.toLong() * bounds.outHeight.toLong() > 100_000_000L) return null
            var sample = 1
            while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
            val decoded = contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val orientation = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (e: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }
            val oriented = if (orientation == ExifInterface.ORIENTATION_NORMAL) decoded
            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            val side = minOf(oriented.width, oriented.height)
            if (side <= 0) return null
            val cropped = Bitmap.createBitmap(oriented, (oriented.width - side) / 2, (oriented.height - side) / 2, side, side)
            val scaled = cropped.scale(512, 512)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    private fun launchAvatarPhotoPicker(target: String) {
        pendingAvatarTarget = target
        suppressLockOnce = true
        pickAvatar.launch(arrayOf("image/*"))
    }

    private fun setAvatarPhoto(target: String, mediaId: String) {
        when {
            target == "draft" -> {
                val old = draftAvatarMediaId
                draftAvatarMediaId = mediaId
                if (old.isNotBlank() && old != mediaId) store.deleteMedia(old)
                render()
            }
            target == "identity" -> {
                val old = data.identity.avatarMediaId
                data.identity.avatarMediaId = mediaId
                save()
                if (old.isNotBlank() && old != mediaId) store.deleteMedia(old)
                render()
            }
            target.startsWith("contact:") -> {
                val contact = data.contactById(target.removePrefix("contact:")) ?: return
                val old = contact.avatarMediaId
                contact.avatarMediaId = mediaId
                save()
                if (old.isNotBlank() && old != mediaId) store.deleteMedia(old)
                render()
            }
        }
    }

    private fun setMascotAvatar(target: String, key: String) {
        when {
            target == "draft" -> {
                val old = draftAvatarMediaId
                draftAvatar = key
                draftAvatarMediaId = ""
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target == "identity" -> {
                val old = data.identity.avatarMediaId
                data.identity.avatar = key
                data.identity.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target.startsWith("contact:") -> {
                val contact = data.contactById(target.removePrefix("contact:")) ?: return
                val old = contact.avatarMediaId
                contact.avatar = key
                contact.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
        }
    }

    private fun removeAvatarPhoto(target: String) {
        when {
            target == "draft" -> {
                val old = draftAvatarMediaId
                draftAvatarMediaId = ""
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target == "identity" -> {
                val old = data.identity.avatarMediaId
                data.identity.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target.startsWith("contact:") -> {
                val contact = data.contactById(target.removePrefix("contact:")) ?: return
                val old = contact.avatarMediaId
                contact.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
        }
    }

    private fun lockoutMessage(waitMs: Long): String =
        "Too many incorrect PINs. Try again in ${PinAttempts.describe(waitMs)}."

    private fun save() {
        // Never overwrite a PIN-locked vault with the lock-screen placeholder.
        if (store.isLocked()) return
        try {
            store.save(data)
        } catch (e: Exception) {
            Ui.toast(this, "Could not save local data.")
        }
    }

    /**
     * Copies text marked as sensitive (hidden from clipboard previews on Android 13+)
     * and clears it after 30 seconds, but only if the clipboard still holds our text,
     * so a later copy by the user is never wiped. Android only lets a focused app read
     * the clipboard, so if we are in the background at the deadline, the check runs the
     * next time the app regains focus.
     */
    private fun copySensitive(label: String, value: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply {
            val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ClipDescription.EXTRA_IS_SENSITIVE
            } else {
                "android.content.extra.IS_SENSITIVE"
            }
            putBoolean(key, true)
        }
        clipboard.setPrimaryClip(clip)
        pendingClipValue = value
        pendingClipDeadline = System.currentTimeMillis() + CLIPBOARD_CLEAR_MS
        uiHandler.removeCallbacks(clipboardClearer)
        uiHandler.postDelayed(clipboardClearer, CLIPBOARD_CLEAR_MS)
        Ui.toast(this, "Copied — clears in 30 seconds.")
    }

    private val clipboardClearer = Runnable { clearSensitiveClipIfDue() }

    private fun clearSensitiveClipIfDue() {
        val expected = pendingClipValue ?: return
        if (System.currentTimeMillis() < pendingClipDeadline) return
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            val clip = clipboard.primaryClip ?: return // Not readable now; retry on focus.
            val current = if (clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
            if (current == expected) clipboard.clearPrimaryClip()
            pendingClipValue = null
        } catch (e: Exception) {
            // Clipboard unavailable; retry on focus.
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) clearSensitiveClipIfDue()
    }

    private fun simpleWatcher(onChange: (String) -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            onChange(s?.toString() ?: "")
        }
    }

    private fun showAppLockDialog() {
        if (!data.settings.appLockEnabled) {
            pinStage = 0
            navigate(Dest.SetPin(Dest.Settings))
            return
        }
        val options = arrayOf("Change PIN", "Turn off app lock")
        val dialog = AlertDialog.Builder(this)
            .setTitle("App lock")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> promptCurrentPin("Change PIN", "Continue") {
                        pinStage = 0
                        navigate(Dest.SetPin(Dest.Settings))
                    }
                    1 -> promptCurrentPin("Turn off app lock", "Turn off") {
                        store.clearPin()
                        data.settings.appLockEnabled = false
                        save()
                        render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    /**
     * Asks for the current PIN before a lock setting changes. Wrong PINs count toward
     * the same lockout as the unlock screen (but never trigger the erase option, since
     * the app is already unlocked here).
     */
    private fun promptCurrentPin(title: String, actionLabel: String, onVerified: () -> Unit) {
        val pinField = Ui.editText(this, "Current PIN", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6)
        pinField.gravity = Gravity.CENTER
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(pinField)
        }
        val confirm = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton(actionLabel) { _, _ ->
                if (pinBusy) return@setPositiveButton
                val pin = pinField.text.toString().trim()
                val now = System.currentTimeMillis()
                val wait = PinAttempts.remaining(store.pinLockState(now).lockedUntil, now)
                if (wait > 0L) {
                    Ui.toast(this, lockoutMessage(wait))
                    return@setPositiveButton
                }
                pinBusy = true
                io.execute {
                    val ok = try {
                        store.checkPin(pin)
                    } catch (e: Exception) {
                        false
                    }
                    runOnUiThread {
                        pinBusy = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (ok) {
                            store.recordPinSuccess()
                            onVerified()
                        } else {
                            val failedAt = System.currentTimeMillis()
                            val state = store.recordPinFailure(failedAt)
                            val nextWait = PinAttempts.remaining(state.lockedUntil, failedAt)
                            Ui.toast(this, if (nextWait > 0L) lockoutMessage(nextWait) else "Incorrect PIN.")
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, confirm)
    }

    companion object {
        private const val MAX_MEDIA_BYTES = 8 * 1024 * 1024
        private const val EXPIRY_CHECK_MS = 15_000L
        private const val VOICE_MIME = "audio/aac"
        private const val CLIPBOARD_CLEAR_MS = 30_000L
        private const val WIPE_AFTER_FAILED_PINS = 10
        private const val INVITE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val DIRECTORY_SYNC_RETRY_MS = 30_000L
        private const val DELETION_TIMEOUT_MS = 6_000L
    }
}

/** Feeds decrypted media to MediaPlayer from memory. */
private class ByteArrayMediaSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(size.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)
        return n
    }

    override fun getSize(): Long = bytes.size.toLong()

    override fun close() {}
}
