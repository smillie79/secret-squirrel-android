package au.com.whiterabbit.secretsquirrels.calling

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.R

/**
 * Keeps a call alive while the app is not on screen, and rings the phone. Android asks a
 * service to say what it uses (microphone, camera, screen) and only while it uses it.
 */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        // Android insists on this even when the call ended before the service got going.
        display()
        if (Calls.current == null) finish()
        return START_NOT_STICKY
    }

    private fun display() {
        val info = Calls.current
        val notification = info?.let { notificationFor(this, it) } ?: quietNotification(this)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification, typesFor(info))
        } catch (_: Exception) {
            // Not allowed from the background just now. The notification still rings.
            notify(this, notification)
        }
    }

    private fun typesFor(info: CallInfo?): Int {
        if (info == null || info.phase == CallPhase.RINGING) {
            // The microphone is not used until the call is answered.
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            } else {
                0
            }
        }
        var types = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (has(Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (Calls.controls.camera && has(Manifest.permission.CAMERA)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        }
        if (Calls.controls.screen) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        return types
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun finish() {
        running = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android allows a ringing-only service about three minutes; ours rings for one. */
    override fun onTimeout(startId: Int) {
        if (Calls.current?.phase == CallPhase.RINGING) Calls.hangUp() else finish()
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_RING = "ss_calls_ringing"
        private const val CHANNEL_ONGOING = "ss_calls_ongoing"
        private const val NOTIFICATION = 4110

        // Cleared in onDestroy.
        @SuppressLint("StaticFieldLeak")
        private var running: CallService? = null

        internal fun show(context: Context, info: CallInfo) {
            createChannels(context)
            val service = running
            if (service != null) {
                service.display()
                return
            }
            try {
                ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
            } catch (_: Exception) {
                notify(context, notificationFor(context, info))
            }
        }

        /** The camera or screen went on or off. */
        internal fun refresh() {
            running?.display()
        }

        internal fun stop(context: Context) {
            running?.finish()
            NotificationManagerCompat.from(context).cancel(NOTIFICATION)
        }

        private fun notify(context: Context, notification: Notification) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION, notification) }
        }

        private fun createChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Rings for Secret Squirrel calls. Names are never shown here."
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 900, 700, 900, 700)
                }
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ONGOING, "Calls in progress", NotificationManager.IMPORTANCE_LOW)
            )
        }

        private fun screenIntent(context: Context, answer: Boolean): PendingIntent = PendingIntent.getActivity(
            context,
            if (answer) 1 else 0,
            CallActivity.intent(context, answer),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        private fun hangUpIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            2,
            Intent(context, HangUpReceiver::class.java).setIdentifier(Calls.actions.token),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        private fun quietNotification(context: Context): Notification {
            createChannels(context)
            return NotificationCompat.Builder(context, CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ss_notification)
                .setContentTitle("Secret Squirrel call")
                .setSilent(true)
                .build()
        }

        /** Like every Secret Squirrel notification, it does not say who it is about. */
        private fun notificationFor(context: Context, info: CallInfo): Notification {
            val somebody = Person.Builder().setName("Secret Squirrel").setImportant(true).build()
            val ringing = info.phase == CallPhase.RINGING
            val builder = NotificationCompat.Builder(context, if (ringing) CHANNEL_RING else CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ss_notification)
                .setContentIntent(screenIntent(context, answer = false))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
            if (ringing) {
                builder.setContentText(if (info.video) "Incoming video call" else "Incoming call")
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setFullScreenIntent(screenIntent(context, answer = false), true)
                    .setTimeoutAfter(CallEngine.RING_MS)
                    .setStyle(
                        NotificationCompat.CallStyle.forIncomingCall(
                            somebody, hangUpIntent(context), screenIntent(context, answer = true)
                        ).setIsVideo(info.video)
                    )
            } else {
                builder.setContentText(if (Calls.controls.screen) "Sharing your screen" else "Call in progress")
                    .setOnlyAlertOnce(true)
                    .setStyle(NotificationCompat.CallStyle.forOngoingCall(somebody, hangUpIntent(context)))
                if (info.connectedAt > 0) builder.setWhen(info.connectedAt).setUsesChronometer(true)
            }
            return builder.build().apply {
                // Keep ringing until it is answered, declined or gives up.
                if (ringing) flags = flags or Notification.FLAG_INSISTENT
            }
        }
    }
}

/** The Decline and Hang up buttons on the notification. */
class HangUpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Calls.actions.accepts(intent.identifier)) Calls.hangUp()
    }
}
