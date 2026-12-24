package au.com.whiterabbit.secretsquirrels.messaging

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import java.util.concurrent.Executors

/**
 * Periodic background sync for encrypted internet messaging using Android's
 * JobScheduler (no foreground-service permission or persistent notification).
 * Android schedules the network-constrained job approximately every 15 minutes
 * and may defer it in Doze; foreground sync remains immediate via
 * [scheduleSecureSync]. Notifications are content-free.
 */
class SecureSyncJobService : JobService() {
    companion object {
        private const val CHANNEL_MESSAGES = "ss_secure_messages"
        private const val NOTIFICATION_MESSAGE = 4102
    }

    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters): Boolean {
        val appContext = applicationContext
        executor.execute {
            try {
                createChannel(appContext)
                val config = SecureSyncConfigStore.load(appContext)
                if (config != null && config.handle.isNotBlank() && SecureTextBridge.available) {
                    val peers = config.peers.map { SecureTextPeer(it.first, it.second) }
                    val result = SecureTextBridge.sync(
                        appContext,
                        config.handle,
                        config.readReceipts,
                        peers
                    )
                    val already = SecureSyncConfigStore.notifiedIds(appContext)
                    val fresh = result.inbound
                        .map { it.envelopeId }
                        .filter { it !in already }
                        .distinct()
                    if (fresh.isNotEmpty()) {
                        SecureSyncConfigStore.markNotified(appContext, fresh)
                        notifyNewMessages(appContext, fresh.size)
                    }
                }
            } catch (_: Exception) {
                // Transient network/storage failure; the next scheduled job retries.
            } finally {
                runCatching { executor.shutdown() }
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        executor.shutdownNow()
        return true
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

    private fun notifyNewMessages(context: Context, count: Int) {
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
        val title = if (count == 1) "New encrypted message" else "$count new encrypted messages"
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ss_notification)
            .setContentTitle(title)
            .setContentText("Tap to open Secret Squirrel")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_MESSAGE, notification) }
    }
}

object SecureSyncScheduler {
    const val JOB_ID = 4101
    private const val PERIOD_MS = 15 * 60 * 1000L

    fun schedule(context: Context) {
        val manager = context.getSystemService(JobScheduler::class.java) ?: return
        if (manager.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(
            JOB_ID,
            ComponentName(context.applicationContext, SecureSyncJobService::class.java)
        )
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(PERIOD_MS)
            .setPersisted(true)
            .build()
        runCatching { manager.schedule(job) }
    }

    fun cancel(context: Context) {
        runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
    }
}

internal fun MainActivity.updateSecureSync() {
    if (!SecureTextBridge.available || cleanupBlocked != null || !hasIdentity ||
        !data.settings.onboardingDone || !sessionUnlocked
    ) {
        return
    }
    val peers = securePeers().map { it.handle to it.fingerprint }
    val config = SecureSyncConfig(data.identity.handle, data.settings.readReceipts, peers)
    if (!SecureSyncConfigStore.save(applicationContext, config)) return
    SecureSyncScheduler.schedule(applicationContext)
}

internal fun MainActivity.stopSecureSync(clearConfig: Boolean = true) {
    SecureSyncScheduler.cancel(applicationContext)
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
