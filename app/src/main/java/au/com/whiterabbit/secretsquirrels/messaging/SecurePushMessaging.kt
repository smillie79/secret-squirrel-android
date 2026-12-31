package au.com.whiterabbit.secretsquirrels.messaging

import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound
import au.com.whiterabbit.secretsquirrels.calling.Calls
import au.com.whiterabbit.secretsquirrels.calling.setupTrace
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.notifications.NotificationMutePolicy
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.Executors

/**
 * Shared background sync used by both the periodic JobScheduler fallback and
 * the content-free FCM wake path. Only opaque relay envelopes are fetched and
 * decrypted on-device; notifications never show message content.
 */
/** Lets a background wake ask an already-open UI to re-sync/pick up key changes. */
internal object SecureSyncWake {
    @Volatile
    var onWake: (() -> Unit)? = null

    fun notifyUi() {
        runCatching { onWake?.invoke() }
    }
}

internal object SecureBackgroundSync {
    private const val CHANNEL_MESSAGES = "ss_secure_messages"
    private const val NOTIFICATION_MESSAGE = 4102
    private const val NOTIFICATION_MISSED = 4103
    private val lock = Any()

    internal fun syncAndNotify(context: Context) {
        runSync(
            context,
            sync = { appContext, handle, readReceipts, peers ->
                SecureTextBridge.sync(appContext, handle, readReceipts, peers)
            }
        )
        runCatching { SecurePushRegistrar.ensureRegistered(context.applicationContext) }
    }

    /** A push arrived. If it is a call it rings after one request; the rest follows. */
    internal fun syncForWake(context: Context) {
        if (!InternetRoute.light) quickLook(context)
        syncAndNotify(context)
    }

    /**
     * While a call is being set up and seconds matter: one request when there is nothing new.
     * Only something new is worth a full sync.
     */
    internal fun syncForCall(context: Context) {
        if (quickLook(context)) callSync(context)
    }

    /** Sends a call message straight away. If that fails, the full sync tries again. */
    internal fun sendForCall(context: Context, handle: String) {
        if (!SecureTextBridge.sendWaiting(context.applicationContext, handle)) callSync(context)
    }

    private fun quickLook(context: Context): Boolean {
        var more = false
        runSync(
            context,
            sync = { appContext, handle, readReceipts, peers ->
                SecureTextBridge.sync(appContext, handle, readReceipts, peers, quick = true)
                    .also { more = it.unconfirmed }
            },
            syncBlocks = { _, _, _ -> true }
        )
        return more
    }

    private fun callSync(context: Context) = runSync(
        context,
        sync = { appContext, handle, readReceipts, peers ->
            SecureTextBridge.sync(appContext, handle, readReceipts, peers)
        },
        syncBlocks = { _, _, _ -> true }
    )

    /**
     * Passes on anything about a call and returns the rest. A call can ring here with the
     * app closed and locked, so it only uses what the sync settings already hold.
     */
    private fun withoutCalls(
        context: Context,
        config: SecureSyncConfig,
        result: SecureTextSyncResult,
        already: Set<String>
    ): List<SecureTextInbound> {
        val (calls, others) = result.inbound.partition { MessageBody.parse(it.text) is MessageBody.Call }
        val fresh = calls.filter { it.envelopeId !in already }
        if (fresh.isEmpty()) return others
        SecureSyncConfigStore.markNotified(context, fresh.map { it.envelopeId })
        // Read again: a changed key noticed in this very sync must stop the phone ringing.
        val current = SecureSyncConfigStore.load(context) ?: config
        val quiet = (current.blocked + current.muted + current.noRing).mapTo(HashSet()) { it.trim().lowercase() }
        for (message in fresh) {
            val signal = (MessageBody.parse(message.text) as? MessageBody.Call)?.signal ?: continue
            if (message.groupId.isNotBlank()) continue
            Calls.arrived(context, message.fromHandle, signal, message.fromHandle.lowercase() !in quiet)
        }
        return others
    }

    /**
     * Shared body for FCM wakes and the periodic job. The transport sync itself
     * confirms pending owner group proposals on every pass; this wrapper preserves
     * paired-contact fingerprints across the background boundary and wakes an open
     * UI so a new unchecked key clears the Verified shield without a reply.
     */
    internal fun runSync(
        context: Context,
        sync: (
            Context,
            String,
            Boolean,
            List<SecureTextPeer>
        ) -> SecureTextSyncResult,
        syncBlocks: (Context, String, List<String>) -> Boolean = { appContext, handle, blocked ->
            SecureTextBridge.syncBlocks(appContext, handle, blocked)
        }
    ) {
        synchronized(lock) {
            try {
                val appContext = context.applicationContext
                createChannel(appContext)
                val config = SecureSyncConfigStore.load(appContext) ?: return
                if (config.handle.isBlank() || !SecureTextBridge.available) return
                val peers = config.peers.map { SecureTextPeer(it.first, it.second) }
                val result = setupTrace("SS.sync") {
                    sync(appContext, config.handle, config.readReceipts, peers)
                }
                if (result.pairedPeers.isNotEmpty()) {
                    SecureSyncConfigStore.mergePeers(
                        appContext,
                        result.pairedPeers.map { it.handle to it.fingerprint }
                    )
                }
                val already = SecureSyncConfigStore.notifiedIds(appContext)
                val messages = withoutCalls(appContext, config, result, already)
                // Dispatch locally screened offers before the unrelated network round trip.
                if (!InternetRoute.light) syncBlocks(appContext, config.handle, config.blocked)
                val unseen = messages
                    .map { it.envelopeId }
                    .filter { it !in already }
                    .distinct()
                if (unseen.isNotEmpty()) {
                    SecureSyncConfigStore.markNotified(appContext, unseen)
                    val muted = config.muted.toSet()
                    val audible = messages
                        .filter { it.envelopeId in unseen && !NotificationMutePolicy.isMuted(it, muted) }
                        .map { it.envelopeId }
                        .distinct()
                    if (audible.isNotEmpty()) notifyNewMessages(appContext, audible.size)
                }
                if (result.pairedPeers.isNotEmpty() || result.groupEvents.isNotEmpty() ||
                    unseen.isNotEmpty()
                ) {
                    SecureSyncWake.notifyUi()
                }
            } catch (_: Exception) {
                // Transient network/storage failure; the next wake or job retries.
            }
        }
    }

    private fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MESSAGES,
                "New encrypted messages",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts when a new encrypted message arrives. Message content is never shown."
            }
        )
    }

    internal fun notifyMissedCall(context: Context) {
        createChannel(context)
        notify(context, "Missed Secret Squirrel call", NOTIFICATION_MISSED)
    }

    private fun notifyNewMessages(context: Context, count: Int) {
        val title = if (count == 1) "New encrypted message" else "$count new encrypted messages"
        notify(context, title, NOTIFICATION_MESSAGE)
    }

    private fun notify(context: Context, title: String, id: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ss_notification)
            .setContentTitle(title)
            .setContentText("Tap to open Secret Squirrel")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }
}

/**
 * Registers the app's opaque FCM registration token with the relay using the
 * existing signed relay transport. The token is stored on the device and sent
 * over the pinned HTTPS relay connection; no handle/message content is placed
 * in FCM payloads. If Google Play services or FCM is unavailable, the app
 * silently keeps using the periodic JobScheduler sync.
 */
object SecurePushRegistrar {
    private const val PREFS = "ss_push_state"
    private const val KEY_TOKEN = "fcm_token"
    private const val KEY_REGISTERED_HANDLE = "registered_handle"
    private const val KEY_REGISTERED_TOKEN = "registered_token"
    private const val KEY_LAST_ATTEMPT = "last_attempt_ms"
    private const val KEY_ATTEMPT_HANDLE = "attempt_handle"
    private const val KEY_ATTEMPT_TOKEN = "attempt_token"
    private const val RETRY_FLOOR_MS = 60_000L
    private val TOKEN_RE = Regex("^[A-Za-z0-9_:.-]{20,4096}$")
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()

    /** Current cached FCM token for anonymous queue wake-ups; none under Top Secret. */
    internal fun currentToken(context: Context): String? {
        if (TopSecretBridge.isEnabled(context)) return null
        val token = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TOKEN, "").orEmpty()
        return token.takeIf { TOKEN_RE.matches(it) }
    }

    fun onNewToken(context: Context, token: String) {
        if (!TOKEN_RE.matches(token)) return
        val appContext = context.applicationContext
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) {
            putString(KEY_TOKEN, token)
            remove(KEY_REGISTERED_HANDLE)
            remove(KEY_REGISTERED_TOKEN)
        }
        submitRegistration(appContext, token, force = true)
    }

    // This is a local registration record, never proof of a live wake-up.
    internal fun wakeSummary(context: Context, handle: String): String {
        if (TopSecretBridge.isEnabled(context)) return "Top Secret is on. Calls and push registration are disabled."
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = prefs.getString(KEY_TOKEN, "").orEmpty()
        val known = handle.isNotBlank() && TOKEN_RE.matches(token) &&
            prefs.getString(KEY_REGISTERED_HANDLE, "") == handle &&
            prefs.getString(KEY_REGISTERED_TOKEN, "") == token
        return if (known) {
            "Push registration saved. Backup sync is scheduled about every 15 minutes."
        } else {
            "Push registration unconfirmed. Background calls may be missed. Backup sync can take 15 minutes or longer."
        }
    }

    fun ensureRegistered(context: Context) {
        if (!SecureTextBridge.available) return
        // The push token would tie this phone to the relay account outside Tor.
        if (TopSecretBridge.isEnabled(context)) return
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cached = prefs.getString(KEY_TOKEN, "").orEmpty()
        if (TOKEN_RE.matches(cached)) {
            submitRegistration(appContext, cached, force = false)
            return
        }
        runCatching {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val token = if (task.isSuccessful) task.result.orEmpty() else ""
                if (!TOKEN_RE.matches(token)) return@addOnCompleteListener
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) {
                    putString(KEY_TOKEN, token)
                    remove(KEY_REGISTERED_HANDLE)
                    remove(KEY_REGISTERED_TOKEN)
                }
                submitRegistration(appContext, token, force = true)
            }
        }
    }

    private fun submitRegistration(context: Context, token: String, force: Boolean) {
        if (!SecureTextBridge.available || TopSecretBridge.isEnabled(context)) return
        val config = SecureSyncConfigStore.load(context) ?: return
        val handle = config.handle
        if (handle.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val registeredHandle = prefs.getString(KEY_REGISTERED_HANDLE, "")
            val registeredToken = prefs.getString(KEY_REGISTERED_TOKEN, "")
            if (registeredHandle == handle && registeredToken == token) return
            val lastAttempt = prefs.getLong(KEY_LAST_ATTEMPT, 0L)
            val attemptHandle = prefs.getString(KEY_ATTEMPT_HANDLE, "")
            val attemptToken = prefs.getString(KEY_ATTEMPT_TOKEN, "")
            if (!force && attemptHandle == handle && attemptToken == token &&
                now - lastAttempt < RETRY_FLOOR_MS
            ) {
                return
            }
            prefs.edit(commit = true) {
                putLong(KEY_LAST_ATTEMPT, now)
                putString(KEY_ATTEMPT_HANDLE, handle)
                putString(KEY_ATTEMPT_TOKEN, token)
            }
        }
        executor.execute {
            val ok = runCatching {
                SecureTextBridge.registerPushToken(context.applicationContext, handle, token)
            }.getOrDefault(false)
            if (ok) {
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit(commit = true) {
                        putString(KEY_REGISTERED_HANDLE, handle)
                        putString(KEY_REGISTERED_TOKEN, token)
                    }
            }
        }
    }

    fun clearRegistrationState(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit(commit = true) {
                remove(KEY_REGISTERED_HANDLE)
                remove(KEY_REGISTERED_TOKEN)
                remove(KEY_LAST_ATTEMPT)
                remove(KEY_ATTEMPT_HANDLE)
                remove(KEY_ATTEMPT_TOKEN)
            }
    }
}

/**
 * Content-free FCM wake receiver. A high-priority data message containing only
 * {"wake":"1"} triggers the same encrypted relay sync as the periodic job.
 */
class SecurePushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        SecurePushRegistrar.onNewToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["wake"] != "1") return
        val appContext = applicationContext
        setupTrace("SS.pushReceived") {
            Thread {
                setupTrace("SS.wakeSync") { SecureBackgroundSync.syncForWake(appContext) }
            }.start()
        }
    }
}
