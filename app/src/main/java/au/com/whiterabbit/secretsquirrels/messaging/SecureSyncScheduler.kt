package au.com.whiterabbit.secretsquirrels.messaging

import au.com.whiterabbit.secretsquirrels.calling.Calls
import au.com.whiterabbit.secretsquirrels.contacts.ContactPolicy
import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.notifications.NotificationMutePolicy
import au.com.whiterabbit.secretsquirrels.transport.NetworkWatch
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import java.util.concurrent.Executors

/**
 * Periodic fallback sync for encrypted internet messaging using Android's
 * JobScheduler (no foreground-service permission or persistent notification).
 * Android schedules the network-constrained job approximately every 15 minutes
 * and may defer it in Doze. Instant background delivery uses content-free FCM
 * wakes via [SecurePushService]; foreground sync remains immediate via
 * [scheduleSecureSync]. Notifications are content-free.
 */
class SecureSyncJobService : JobService() {
    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters): Boolean {
        val appContext = applicationContext
        executor.execute {
            try {
                SecureBackgroundSync.syncAndNotify(appContext)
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
}

object SecureSyncScheduler {
    const val JOB_ID = 4103
    const val NEARBY_FALLBACK_JOB_ID = 4104

    /** Scheduled by versions before 0.5.0, which would not run on a satellite connection. */
    private const val OLD_JOB_ID = 4101
    private const val PERIOD_MS = 15 * 60 * 1000L

    fun schedule(context: Context) {
        val manager = context.getSystemService(JobScheduler::class.java) ?: return
        runCatching { manager.cancel(OLD_JOB_ID) }
        if (manager.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(
            JOB_ID,
            ComponentName(context.applicationContext, SecureSyncJobService::class.java)
        )
            .setRequiredNetwork(anyNetwork())
            .setPeriodic(PERIOD_MS)
            .setPersisted(true)
            .build()
        runCatching { manager.schedule(job) }
    }

    /** The same as "any network", plus satellite. */
    private fun anyNetwork(): NetworkRequest = NetworkWatch.allowSatellite(
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    ).build()

    /**
     * One short wake after the nearby-first grace period, so a message that was not
     * delivered phone-to-phone falls back to the internet relay without waiting for
     * the 15-minute periodic sync.
     */
    fun scheduleNearbyFallback(context: Context, delayMs: Long) {
        val manager = context.getSystemService(JobScheduler::class.java) ?: return
        val appContext = context.applicationContext
        val delay = delayMs.coerceIn(1_000L, 60_000L)
        runCatching { manager.cancel(NEARBY_FALLBACK_JOB_ID) }
        val job = JobInfo.Builder(
            NEARBY_FALLBACK_JOB_ID,
            ComponentName(appContext, SecureSyncJobService::class.java)
        )
            .setRequiredNetwork(anyNetwork())
            .setMinimumLatency(delay)
            .setOverrideDeadline(delay + 30_000L)
            .build()
        runCatching { manager.schedule(job) }
    }

    fun cancel(context: Context) {
        runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(OLD_JOB_ID) }
        runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
        runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(NEARBY_FALLBACK_JOB_ID) }
    }
}

internal fun MainActivity.updateSecureSync() {
    if (!SecureTextBridge.available || cleanupBlocked != null || !hasIdentity ||
        !data.settings.onboardingDone || !sessionUnlocked
    ) {
        return
    }
    if (Calls.available) data.contacts.forEach { if (it.handle.isNotBlank()) Calls.remember(it.handle, it.label()) }
    val peers = securePeers().map { it.handle to it.fingerprint }
    val blocked = data.contacts
        .filter { it.blocked && it.handle.isNotBlank() }
        .map { it.handle.trim().lowercase() }
        .filter { Regex("^#[a-z0-9]{4,32}$").matches(it) }
        .distinct()
    val muted = data.chats
        .filter { it.muted }
        .mapNotNull { chat ->
            if (chat.kind == "group") {
                chat.groupId.takeIf { it.isNotBlank() }
                    ?.let { NotificationMutePolicy.groupKey(it) }
            } else {
                data.contactById(chat.contactId)?.handle
                    ?.takeIf { it.isNotBlank() }
                    ?.let { NotificationMutePolicy.directKey(it) }
            }
        }
        .distinct()
    val config = SecureSyncConfig(
        data.identity.handle,
        data.settings.readReceipts,
        peers,
        blocked,
        NotificationMutePolicy.normalise(muted),
        noRing = data.contacts
            .filter { it.handle.isNotBlank() && (ContactPolicy.askBeforeSending(it) || !isConnectionAllowed(it)) }
            .map { it.handle.trim().lowercase() },
        hideCallAddress = data.settings.hideCallAddress
    )
    if (!SecureSyncConfigStore.save(applicationContext, config)) return
    SecureSyncScheduler.schedule(applicationContext)
    SecurePushRegistrar.ensureRegistered(applicationContext)
}

internal fun MainActivity.stopSecureSync(clearConfig: Boolean = true) {
    SecureSyncScheduler.cancel(applicationContext)
    if (clearConfig) {
        SecureSyncConfigStore.deleteAll(applicationContext)
        SecurePushRegistrar.clearRegistrationState(applicationContext)
    }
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
