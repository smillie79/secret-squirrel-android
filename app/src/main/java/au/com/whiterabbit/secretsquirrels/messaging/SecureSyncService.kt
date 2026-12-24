package au.com.whiterabbit.secretsquirrels.messaging

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import java.util.concurrent.Executors

/**
 * Foreground sync companion for encrypted internet messaging.
 *
 * It polls the opaque relay periodically while the phone is online and keeps
 * the MLS state/ledger updated, including when the app is in the background.
 * Notifications are content-free: no sender, handle or message text is ever
 * placed in a notification.
 */
class SecureSyncService : Service() {
    companion object {
        const val ACTION_STOP = "au.com.whiterabbit.secretsquirrels.action.STOP_SYNC"
        const val POLL_INTERVAL_MS = 20_000L
        private const val CHANNEL_ONGOING = "ss_secure_sync"
        private const val CHANNEL_MESSAGES = "ss_secure_messages"
        private const val NOTIFICATION_ONGOING = 4101
        private const val NOTIFICATION_MESSAGE = 4102
    }

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile
    private var running = false
    private val notifiedInboundIds = HashSet<String>()

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = ongoingNotification()
        startForeground(
            NOTIFICATION_ONGOING,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        if (!running) {
            running = true
            executor.execute { pollLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun pollLoop() {
        while (running) {
            try {
                val config = SecureSyncConfigStore.load(applicationContext)
                if (config != null && config.handle.isNotBlank() && SecureTextBridge.available) {
                    val peers = config.peers.map { SecureTextPeer(it.first, it.second) }
                    val result = SecureTextBridge.sync(
                        applicationContext,
                        config.handle,
                        config.readReceipts,
                        peers
                    )
                    val fresh = result.inbound.filter { notifiedInboundIds.add(it.envelopeId) }
                    if (fresh.isNotEmpty()) {
                        notifyNewMessages(fresh.size)
                    }
                }
            } catch (_: Exception) {
                // Transient network/storage failures leave queued state intact; retry next poll.
            }
            if (!running) break
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ONGOING,
                "Encrypted messaging connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps encrypted messages syncing while Secret Squirrel is in the background."
                setShowBadge(false)
            }
        )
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

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun ongoingNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ss_notification)
            .setContentTitle("Secret Squirrel")
            .setContentText("Encrypted messaging active")
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private fun notifyNewMessages(count: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val title = if (count == 1) {
            "New encrypted message"
        } else {
            "$count new encrypted messages"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ss_notification)
            .setContentTitle(title)
            .setContentText("Tap to open Secret Squirrel")
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_MESSAGE, notification) }
    }
}

internal fun MainActivity.updateSecureSyncService() {
    if (!SecureTextBridge.available || cleanupBlocked != null || !hasIdentity ||
        !data.settings.onboardingDone || !sessionUnlocked
    ) {
        return
    }
    val peers = securePeers().map { it.handle to it.fingerprint }
    val config = SecureSyncConfig(data.identity.handle, data.settings.readReceipts, peers)
    if (!SecureSyncConfigStore.save(applicationContext, config)) return
    val intent = Intent(this, SecureSyncService::class.java)
    runCatching { startForegroundService(intent) }
}

internal fun MainActivity.stopSecureSyncService(clearConfig: Boolean = true) {
    val serviceIntent = Intent(this, SecureSyncService::class.java)
    runCatching { stopService(serviceIntent) }
    if (clearConfig) SecureSyncConfigStore.deleteAll(applicationContext)
}

internal fun MainActivity.requestSecureNotificationPermissionIfNeeded() {
    if (!SecureTextBridge.available) return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    ) {
        return
    }
    if (!notificationPermissionRequested) {
        notificationPermissionRequested = true
        runCatching {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9001)
        }
    }
}
