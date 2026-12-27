package au.com.whiterabbit.secretsquirrels.carry

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.messaging.SecureBackgroundSync
import au.com.whiterabbit.secretsquirrels.transport.PhoneCarry
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryBridge
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryHub
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryLink
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarrySession
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps carrying going with the screen off. Android requires the small notification; it
 * shows only counts, never names or messages.
 */
class CarryService : Service() {
    private val prefs by lazy {
        getSharedPreferences(au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore.PREFS_NAME, MODE_PRIVATE)
    }
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        links.forEach { it.refresh() }
        show()
    }
    private var links: List<CarryLink> = emptyList()
    private var bridge: CarryBridge? = null
    private var meetings = 0
    private val main = Handler(Looper.getMainLooper())
    private val opener = Executors.newSingleThreadExecutor()
    private val opening = AtomicBoolean()

    private val bluetoothChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) {
                links.forEach { it.refresh() }
            }
            show()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Phone-to-phone messages", NotificationManager.IMPORTANCE_LOW)
        )
        ContextCompat.registerReceiver(
            this, bluetoothChanged, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android ends the app if a started service does not show this straight away, and
        // refuses it when permission is missing or the start was not allowed.
        val allowed = runCatching {
            startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }.isSuccess
        val bag = if (allowed && PhoneCarry.permitted(this)) CarryHub.bridge(this) else null
        if (bag == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (links.isEmpty()) {
            bridge = bag
            bag.onCleared = { stopSelf() }
            links = listOf(BluetoothLink(applicationContext, bag, ::onMeeting))
            links.forEach { it.start() }
            openParcels() // anything that arrived just before the app last closed
        } else if (intent?.action == ACTION_REFRESH) {
            links.forEach { it.refresh() }
        }
        scheduleRefresh()
        show()
        return START_STICKY
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        runCatching { unregisterReceiver(bluetoothChanged) }
        getSystemService(AlarmManager::class.java).cancel(refreshIntent())
        bridge?.onCleared = null
        links.forEach { it.stop() }
        links = emptyList()
        opener.shutdown()
        super.onDestroy()
    }

    private fun onMeeting(outcome: CarrySession.Outcome) {
        main.post {
            meetings++
            show()
        }
        if (outcome.received > 0) openParcels()
    }

    /** Runs the normal sync, which opens anything addressed to this phone and notifies. */
    private fun openParcels() {
        if (!opening.compareAndSet(false, true)) return
        runCatching {
            opener.execute {
                opening.set(false)
                SecureBackgroundSync.syncAndNotify(applicationContext)
            }
        }.onFailure { opening.set(false) }
    }

    /** An alarm, because ordinary timers stop while the phone sleeps in a pocket. */
    private fun scheduleRefresh() {
        getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + REFRESH_MS,
            refreshIntent()
        )
    }

    private fun refreshIntent(): PendingIntent = PendingIntent.getForegroundService(
        this, 1, Intent(this, CarryService::class.java).setAction(ACTION_REFRESH),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun show() {
        getSystemService(NotificationManager::class.java).notify(NOTE, note())
    }

    private fun note(): Notification {
        val on = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
        val text = if (bridge?.allowed() == false) "Paused • Internet only" else if (on) {
            "Swapped with nearby phones $meetings times. Carrying ${bridge?.bag?.size() ?: 0}."
        } else {
            "Turn Bluetooth on to pass messages without signal."
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ss_notification)
            .setContentTitle("Passing messages phone to phone")
            .setContentText(text)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private companion object {
        const val CHANNEL = "ss_phone_carry"
        const val NOTE = 4110
        const val ACTION_REFRESH = "refresh"
        const val REFRESH_MS = 9 * 60_000L
    }
}

/** Starts carrying again after the phone restarts or the app updates. */
class CarryBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!PhoneCarry.included(context) || !PhoneCarry.permitted(context)) return
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, CarryService::class.java))
        }
    }
}
