package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.reports.*
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*
import android.Manifest
import au.com.whiterabbit.secretsquirrels.deletion.CleanupBlockState
import au.com.whiterabbit.secretsquirrels.deletion.DeletionCoordinator
import au.com.whiterabbit.secretsquirrels.deletion.DeletionRunOutcome
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionMessages
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionOutcome
import au.com.whiterabbit.secretsquirrels.ui.*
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
import android.util.LruCache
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
import com.journeyapps.barcodescanner.ScanContract
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : AppCompatActivity() {

    internal sealed class Dest {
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
        data class VoiceRecorder(val chatId: String) : Dest()
        object Lora : Dest()
        object TopSecret : Dest()
        object Town : Dest()
    }

    internal lateinit var store: VaultStore
    internal var data = VaultData()
    internal var hasIdentity = false
    internal var current: Dest = Dest.Welcome
    internal val backStack = ArrayDeque<Dest>()
    internal var sessionUnlocked = true
    internal var suppressLockOnce = false
    internal var securityPosture: SecurityPosture? = null
    internal val io = Executors.newSingleThreadExecutor()
    internal val nearbyIo = Executors.newSingleThreadExecutor()
    internal val deletionCoordinator: DeletionCoordinator by lazy { DeletionCoordinator(store, io) }
    internal val uiHandler = Handler(Looper.getMainLooper())

    /** Tracks privacy-state generation and identity epoch across threads. */
    internal val directorySync = DirectorySyncCoordinator()
    internal var directorySyncRetryScheduled = false
    internal var directoryHandleRetryCount = 0
    internal var identityDeletionInProgress = false
    /** Non-null while failed/interrupted deletion blocks all onboarding until retried. */
    internal var cleanupBlocked: CleanupBlockState? = null
    @Volatile
    internal var secureSyncInFlight = false
    @Volatile
    internal var secureSyncQueued = false
    internal var notificationPermissionRequested = false
    @Volatile
    internal var nearbyRevealInFlight = false
    internal var nearbyFlowGeneration = 0

    internal var draftHandle = ""
    internal var draftName = ""
    internal var draftAvatar = "ss_shadow"
    internal var draftAvatarMediaId = ""
    internal var pendingInvite: String? = null
    internal var pendingAvatarTarget: String? = null
    internal val avatarBitmapCache = HashMap<String, Bitmap>()

    internal var pinStage = 0
    internal var pinFirst = ""
    internal var pinError = ""
    internal var pinOnboarding = true
    internal var pinBusy = false

    internal var pendingChatId: String? = null
    internal val chatWindow = au.com.whiterabbit.secretsquirrels.messaging.ChatWindow()
    internal var pendingVoiceChatId: String? = null
    internal var cameraFile: File? = null
    internal var cameraChatId: String? = null

    internal var recorder: MediaRecorder? = null
    /** Voice notes are recorded into memory through a pipe; nothing plaintext touches disk. */
    internal var recordPipeWrite: ParcelFileDescriptor? = null
    internal var recordBuffer: ByteArrayOutputStream? = null
    internal var recordReader: Thread? = null
    internal var recordChatId: String? = null
    internal var recordStartedAt = 0L
    internal var recordDurationView: TextView? = null
    internal var recordMeter: au.com.whiterabbit.secretsquirrels.ui.VoiceMeter? = null
    internal val recordTicker = object : Runnable {
        override fun run() {
            val started = recordStartedAt
            if (started <= 0L || recorder == null) return
            val elapsed = ((android.os.SystemClock.elapsedRealtime() - started) / 1000L).toInt().coerceIn(0, 300)
            recordMeter?.let { meter ->
                meter.sample(runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0))
            }
            recordDurationView?.text = Formatting.duration(elapsed)
            uiHandler.postDelayed(this, 250L)
        }
    }

    internal var expiryRenderPending = false
    internal var pendingClipValue: String? = null
    internal var pendingClipDeadline = 0L
    internal val expiryTicker = object : Runnable {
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

    internal var mediaPlayer: MediaPlayer? = null
    internal var playingMessageId: String? = null

    internal var pendingCall: Pair<String, Boolean>? = null
    internal val callPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        suppressLockOnce = false
        callPermissionsAnswered()
    }

    internal val filesIo = Executors.newSingleThreadExecutor()
    internal var fileMoveBusy = false
    internal val fileRetryAt = HashMap<String, Long>()
    internal val filesAskedFor = HashSet<String>()
    internal val fileRetry = Runnable { moveFiles() }
    internal val thumbnails = LruCache<String, Bitmap>(12)
    internal var pendingSaveMediaId: String? = null
    internal val saveMedia = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        suppressLockOnce = false
        finishSavingMedia(uri)
    }

    /** The phone's own gallery picker. It hands over only what was chosen; no permission needed. */
    internal val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        suppressLockOnce = false
        if (uri != null) handlePickedUri(uri, preferPhoto = true)
    }

    internal val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        suppressLockOnce = false
        if (uri != null) handlePickedUri(uri, preferPhoto = false)
    }

    internal val pickAvatar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        suppressLockOnce = false
        val target = pendingAvatarTarget
        pendingAvatarTarget = null
        if (uri == null || target == null) return@registerForActivityResult
        io.execute {
            val processed = MediaFiles.prepareAvatarPhoto(this, uri)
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

    internal val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        suppressLockOnce = false
        val file = cameraFile
        val chatId = cameraChatId
        cameraFile = null
        cameraChatId = null
        pendingChatId = null
        if (ok && file != null && chatId != null) keepCameraPhoto(chatId, file) else file?.delete()
    }

    /** Contact whose code the open scanner is for; null accepts anyone's. */
    internal var pendingScanHandle: String? = null
    internal val scanCode = registerForActivityResult(ScanContract()) { result ->
        suppressLockOnce = false
        handleScanResult(result)
    }

    internal var pendingCameraPermissionChatId: String? = null
    internal val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        suppressLockOnce = false
        val chatId = pendingCameraPermissionChatId
        pendingCameraPermissionChatId = null
        if (granted && chatId != null) {
            launchCamera(chatId)
        } else if (!granted) {
            Ui.toast(this, "Camera permission is needed to take a photo.")
        }
    }

    internal val exportChats = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        suppressLockOnce = false
        finishExport("chats", uri)
    }

    internal val exportContacts = registerForActivityResult(ActivityResultContracts.CreateDocument("text/x-vcard")) { uri ->
        suppressLockOnce = false
        finishExport("contacts", uri)
    }

    internal val exportMedia = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        suppressLockOnce = false
        finishExport("media", uri)
    }

    internal val loraPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.isNotEmpty() && grants.values.all { it }) {
            au.com.whiterabbit.secretsquirrels.lora.LoraRadio.startScan(applicationContext)
        } else {
            Ui.toast(this, "Bluetooth permission is needed for the LoRa radio.")
        }
    }

    internal val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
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
            if (!pendingCleanup) {
                store.cleanupUncommittedCleanupMarker()
                store.cleanupTemp()
            }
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

    internal fun startLegacyMediaMigration() {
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

    internal fun referencedMediaIds(): Set<String> {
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

    internal fun discardDraftAvatarPhoto() {
        if (draftAvatarMediaId.isNotBlank()) {
            store.deleteMedia(draftAvatarMediaId)
            draftAvatarMediaId = ""
        }
    }

    override fun onStart() {
        super.onStart()
        SecureSyncWake.onWake = {
            uiHandler.post {
                if (!isFinishing && !isDestroyed && cleanupBlocked == null && hasIdentity &&
                    sessionUnlocked && data.settings.onboardingDone
                ) {
                    scheduleSecureSync()
                }
            }
        }
        Calls.onFinished = { recordFinishedCalls() }
        recordFinishedCalls()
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
        if (cleanupBlocked == null && hasIdentity && sessionUnlocked && data.settings.onboardingDone) {
            (current as? Dest.ChatScreen)?.let { syncOnChatOpen(it.chatId) }
            if (SecureTextBridge.available) {
                scheduleSecureSync()
                updateSecureSync()
                sendWaitingReports()
                requestSecureNotificationPermissionIfNeeded()
            }
        } else if (cleanupBlocked != null || (sessionUnlocked && !hasIdentity)) {
            stopSecureSync(clearConfig = true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (cleanupBlocked == null && hasIdentity && sessionUnlocked && data.settings.onboardingDone) {
            PhoneCarry.start(this)
        }
    }

    override fun onStop() {
        super.onStop()
        SecureSyncWake.onWake = null
        Calls.onFinished = null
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
        filesIo.shutdownNow()
        nearbyIo.shutdownNow()
    }

    // ---------------------------------------------------------------- rendering

    internal fun dp(value: Int): Int = Ui.dp(this, value)

    internal fun applySecureFlag() {
        if (data.settings.screenCaptureProtection) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    internal fun render() {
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
            is Dest.VoiceRecorder -> renderVoiceRecorder(dest.chatId)
            Dest.Lora -> renderLora()
            Dest.TopSecret -> renderTopSecret()
            Dest.Town -> renderTown()
        }
        root.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        updateNearbyDiscovery()
        ViewCompat.requestApplyInsets(root)
    }

    internal fun navigate(dest: Dest) {
        if (current != dest) backStack.addLast(current)
        current = dest
        render()
    }

    internal fun navigateRoot(dest: Dest) {
        backStack.clear()
        current = dest
        render()
    }

    internal fun handleBack() {
        if (cleanupBlocked != null) {
            moveTaskToBack(true)
            return
        }
        when (current) {
            is Dest.VoiceRecorder -> {
                stopRecording(send = false)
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

    internal fun goBack() {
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

    internal fun screenScaffold(title: String, showBack: Boolean = true, build: (LinearLayout) -> Unit): LinearLayout {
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

    internal fun centeredScroll(build: (LinearLayout) -> Unit): LinearLayout {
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

    internal fun addBottomNav(root: LinearLayout, active: String) {
        val line = View(this).apply {
            setBackgroundColor(Ui.color(this@MainActivity, R.color.ss_secondary))
            alpha = 0.2f
        }
        root.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        val nav = LinearLayout(this).apply {
            setBackgroundColor(Ui.color(this@MainActivity, R.color.ss_surface))
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val items = listOfNotNull(
            Triple("chats", "Chats", R.drawable.ss_chats),
            Triple("calls", "Calls", R.drawable.ss_call).takeIf { Calls.available },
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
                isSelected = selected
                minimumHeight = dp(64)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val icon = Ui.icon(this, iconRes, label, 24, tint)
            icon.layoutParams = LinearLayout.LayoutParams(dp(64), dp(34)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            icon.setPadding(dp(20), dp(5), dp(20), dp(5))
            if (selected) icon.background = Ui.round(this, Ui.color(this, R.color.ss_mint), 17)
            item.addView(icon)
            item.addView(Ui.text(this, label, 12f, tint, bold = selected).apply { gravity = Gravity.CENTER_HORIZONTAL })
            nav.addView(item)
        }
        root.addView(nav, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    // ------------------------------------------------------------------ onboarding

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
            val run = deletionCoordinator.deleteIdentity(
                unlockedSnapshot,
                hadIdentitySnapshot,
                handleSnapshot,
                fingerprintSnapshot,
            )
            uiHandler.removeCallbacksAndMessages(null)
            try {
                pending.dismiss()
            } catch (_: Exception) {
            }
            identityDeletionInProgress = false
            when (run) {
                is DeletionRunOutcome.Finished -> {
                    cleanupBlocked = null
                    finalizeLocalWipeUi()
                    if (!isFinishing && !isDestroyed) onComplete(run.outcome)
                }
                is DeletionRunOutcome.Blocked -> {
                    val block = run.block
                    if (block.wipe == null) {
                        // Marker persistence failed: leave the old in-memory view intact
                        // for retry, but block onboarding via the dedicated screen.
                        cleanupBlocked = block
                        if (!isFinishing && !isDestroyed) {
                            render()
                            Ui.alert(
                                this@MainActivity,
                                "Deletion could not start",
                                LocalDeletionMessages.blocked(block)
                            )
                        }
                    } else {
                        cleanupBlocked = block
                        finalizeLocalWipeUi()
                        if (!isFinishing && !isDestroyed) {
                            onComplete(LocalDeletionOutcome(block.directoryStatus, block.wipe, block.markerSaved))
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
    internal fun resumePendingCleanup() {
        if (identityDeletionInProgress) return
        identityDeletionInProgress = true
        val pending = showDeletionPendingDialog(
            title = "Finishing deletion…",
            message = "Completing local cleanup from an interrupted deletion before continuing."
        )
        lifecycleScope.launch {
            val run = deletionCoordinator.recoverPendingCleanup()
            uiHandler.removeCallbacksAndMessages(null)
            try {
                pending.dismiss()
            } catch (_: Exception) {
            }
            identityDeletionInProgress = false
            when (run) {
                is DeletionRunOutcome.Finished -> {
                    cleanupBlocked = null
                    finalizeLocalWipeUi()
                    if (!isFinishing && !isDestroyed) {
                        Ui.alert(
                            this@MainActivity,
                            "Deletion completed",
                            LocalDeletionMessages.recovered(run.outcome)
                        )
                    }
                }
                is DeletionRunOutcome.Blocked -> {
                    cleanupBlocked = run.block
                    finalizeLocalWipeUi()
                    if (!isFinishing && !isDestroyed) {
                        Ui.alert(
                            this@MainActivity,
                            "Deletion incomplete",
                            LocalDeletionMessages.blocked(run.block)
                        )
                    }
                }
            }
        }
    }

    internal fun retryCleanup() {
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

    /** Main-thread state reset after storage/Keystore deletion has completed off-thread. */
    internal fun finalizeLocalWipeUi() {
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
        stopSecureSync(clearConfig = true)
        updateNearbyDiscovery()
        if (!isFinishing && !isDestroyed) render()
    }

    // --------------------------------------------------------------------- tabs

    // ---------------------------------------------------------------------- chat

    // --------------------------------------------------------------- search/invite

    internal var directorySearchGeneration = 0

    // ------------------------------------------------------- contact settings etc.

    // -------------------------------------------------------------------- helpers

    /**
     * Removes expired disappearing messages in every chat and deletes their media.
     * Runs on every render, on a timer while the app is open, and before any export
     * or report snapshot, so expired messages never show up in previews or copies.
     */
    internal fun purgeExpiredMessages(): Disappearing.Purge? {
        if (store.isLocked()) return null
        val purge = Disappearing.purgeExpired(data, System.currentTimeMillis())
        if (purge.removed == 0) return purge
        purge.mediaIds.forEach { store.deleteMedia(it) }
        val playing = playingMessageId
        if (playing != null && data.chats.none { c -> c.messages.any { it.id == playing } }) stopPlayback()
        if (purge.secureRefs.isNotEmpty() && SecureTextBridge.available) {
            val refs = purge.secureRefs.distinct()
            val handle = data.identity.handle
            val appContext = applicationContext
            io.execute { SecureTextBridge.purgeMessages(appContext, handle, refs) }
        }
        save()
        return purge
    }

    internal fun expiryAffectsScreen(purge: Disappearing.Purge): Boolean = when (val dest = current) {
        Dest.Chats, Dest.Search -> true
        is Dest.ChatScreen -> dest.chatId in purge.chatIds
        is Dest.Report -> data.chatForContact(dest.contactId)?.let { it.id in purge.chatIds } == true
        else -> false
    }

    internal fun userIsTyping(): Boolean = (currentFocus as? EditText)?.text?.isNotEmpty() == true

    /** Both people's fingerprints combined; null until both full fingerprints are known. */
    internal fun safetyNumberFor(contact: Contact): String? {
        if (contact.secureTextPaired) {
            val localMls = SecureTextBridge.localFingerprint(this, data.identity.handle)
            if (localMls != null && SafetyNumbers.isFullFingerprint(contact.secureTextFingerprint)) {
                return SafetyNumbers.digits(
                    localMls,
                    data.identity.handle,
                    contact.secureTextFingerprint,
                    contact.handle
                )
            }
        }
        return SafetyNumbers.digits(
            data.identity.fingerprint,
            data.identity.handle,
            contact.fingerprint,
            contact.handle
        )
    }

    // -------------------------------------------------------------- avatars

    internal fun save() {
        // Never overwrite a PIN-locked vault with the lock-screen placeholder.
        if (store.isLocked()) return
        try {
            store.save(data)
        } catch (e: Exception) {
            Ui.toast(this, "Could not save local data.")
        }
    }

    internal val clipboardClearer = Runnable { clearSensitiveClipIfDue() }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) clearSensitiveClipIfDue()
    }

    internal fun simpleWatcher(onChange: (String) -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            onChange(s?.toString() ?: "")
        }
    }

    companion object {
        internal const val MAX_MEDIA_BYTES = SharedFile.MAX_BYTES
        internal const val EXPIRY_CHECK_MS = 15_000L
        internal const val VOICE_MIME = "audio/aac"
        internal const val CLIPBOARD_CLEAR_MS = 30_000L
        internal const val WIPE_AFTER_FAILED_PINS = 10
        internal const val INVITE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        internal const val DIRECTORY_SYNC_RETRY_MS = 30_000L
    }
}

/** Feeds decrypted media to MediaPlayer from memory. */
internal class ByteArrayMediaSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(size.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)
        return n
    }

    override fun getSize(): Long = bytes.size.toLong()

    override fun close() {}
}
