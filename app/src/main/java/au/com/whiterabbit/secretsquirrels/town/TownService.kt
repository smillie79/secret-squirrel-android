package au.com.whiterabbit.secretsquirrels.town

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.messaging.SecureBackgroundSync
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncConfigStore
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import java.util.concurrent.ConcurrentHashMap

/**
 * Stays connected to the joined town box so messages and calls arrive with no internet and
 * no Google. It asks the box "anything new?" and the box holds the question until there is.
 */
class TownService : Service() {
    @Volatile
    private var stopped = false
    private val changed = Object()
    private val reached = ConcurrentHashMap<String, Boolean>()
    private val listening = HashMap<Town, Thread>()

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = lookAgain()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching { getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, networks) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION, notification(), type)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!wanted(this)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        synchronized(listening) {
            for (town in Towns.usable()) {
                if (listening[town]?.isAlive != true) {
                    listening[town] = Thread({ listen(town) }, "town-${town.id}").apply { start() }
                }
            }
        }
        lookAgain()
        return START_STICKY
    }

    private fun listen(town: Town) {
        var mark = 0L
        var missed = 0
        while (!stopped && town in Towns.usable()) {
            val handle = SecureSyncConfigStore.load(this)?.handle.orEmpty()
            val answer = if (handle.isBlank()) null else SecureTextBridge.waitAtTown(town, handle, mark)
            if (reached.put(town.key, answer != null) != (answer != null)) refresh()
            missed = if (answer == null) missed + 1 else 0
            if (answer == null) {
                // Ask often at first, then less, so a phone away from town is not kept busy.
                pause(if (missed < 10) RETRY_MS else 4 * RETRY_MS)
            } else if (answer != mark) {
                mark = answer
                awake { SecureBackgroundSync.syncAndNotify(this) }
            }
        }
        reached.remove(town.key)
    }

    /** Until the phone joins a Wi-Fi network, or [ms] at most. */
    private fun pause(ms: Long) = synchronized(changed) {
        if (!stopped) changed.wait(ms)
    }

    private fun lookAgain() = synchronized(changed) { changed.notifyAll() }

    /** Otherwise the phone may doze off again between hearing about a call and ringing. */
    private fun awake(work: () -> Unit) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SecretSquirrel:town")
        lock.acquire(AWAKE_MS)
        try {
            work()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun refresh() {
        if (stopped) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification()) }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Town box connection", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Secret Squirrel stays connected to your town's box."
                setShowBadge(false)
            }
        )
        val near = Towns.usable().filter { reached[it.key] == true }.joinToString { it.name }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ss_notification)
            .setContentTitle(if (near.isEmpty()) "Ready for your town box" else "Connected to $near")
            .setContentText(
                if (near.isEmpty()) "Connects by itself on your town's Wi-Fi" else "Messages and calls work here without internet"
            )
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        stopped = true
        lookAgain()
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networks) }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "ss_town"
        private const val NOTIFICATION = 4120
        private const val RETRY_MS = 30_000L
        private const val AWAKE_MS = 60_000L

        private fun wanted(context: Context): Boolean =
            Towns.staysConnected && Towns.usable().isNotEmpty() && SecureTextBridge.available &&
                !SecureSyncConfigStore.load(context)?.handle.isNullOrBlank()

        /** Starts or stops it to suit what is joined and switched on now. */
        fun update(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, TownService::class.java)
            try {
                if (wanted(app)) ContextCompat.startForegroundService(app, intent) else app.stopService(intent)
            } catch (_: Exception) {
                // Android will not allow it from the background. Opening the app starts it.
            }
        }
    }
}

/** Goes back to the town box after the phone restarts or the app is updated. */
class TownStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            TownService.update(context)
        }
    }
}
