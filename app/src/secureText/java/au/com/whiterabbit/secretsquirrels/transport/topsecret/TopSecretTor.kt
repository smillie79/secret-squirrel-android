package au.com.whiterabbit.secretsquirrels.transport.topsecret

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.transport.TopSecretPhases
import au.com.whiterabbit.secretsquirrels.transport.TopSecretPhases.Phase
import au.com.whiterabbit.secretsquirrels.transport.TopSecretTransport
import org.torproject.jni.TorService

/**
 * Top Secret (embedded Tor) — 0.3.4 first slice.
 *
 * The Tor client is the Guardian Project `tor-android` library (libtor.so + TorService):
 * no Orbot, no second app. Enabling Top Secret binds the embedded TorService; its status
 * broadcasts drive the UI (STARTING -> ON -> CIRCUIT_ESTABLISHED). Relay and directory
 * connections then go through Tor's local HTTPS tunnel (see [InternetRoute]).
 *
 * Consent is opt-in and off by default. Turning Top Secret off unbinds and stops Tor.
 */
object TopSecretTor : TopSecretTransport {
    private const val PREFS = "ss_top_secret_prefs"
    private const val KEY_ENABLED = "top_secret_enabled"

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var phase: Phase = Phase.OFF

    private var appContext: Context? = null
    private var bound = false
    private var receiverRegistered = false
    private var service: TorService? = null

    override var onChanged: (() -> Unit)? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? TorService.LocalBinder)?.service ?: return
            service = svc
            if (phase == Phase.OFF) phase = Phase.STARTING
            notifyChanged()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            if (phase != Phase.OFF) phase = Phase.STARTING
            notifyChanged()
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != TorService.ACTION_STATUS) return
            val next = TopSecretPhases.forStatus(intent.getStringExtra(TorService.EXTRA_STATUS))
            phase = next
            notifyChanged()
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun notifyChanged() {
        val callback = onChanged ?: return
        main.post { callback() }
    }

    private fun registerStatusReceiver(context: Context) {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            context,
            statusReceiver,
            IntentFilter(TorService.ACTION_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    private fun unregisterStatusReceiver(context: Context) {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(statusReceiver) }
        receiverRegistered = false
    }

    override fun isEnabled(context: Context): Boolean =
        try {
            prefs(context).getBoolean(KEY_ENABLED, false)
        } catch (_: Throwable) {
            // A corrupted or wrong-typed preference must not switch Tor off: fail closed.
            true
        }

    override fun setEnabled(context: Context, enabled: Boolean): Boolean {
        val ctx = context.applicationContext
        appContext = ctx
        // A read-back can see the in-memory value even when the disk write failed.
        if (!prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).commit()) {
            // The choice was not saved; report an error instead of pretending it was.
            phase = Phase.ERROR
            notifyChanged()
            return false
        }
        if (enabled) start(ctx) else stop(ctx)
        return true
    }

    override fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!bound) {
            registerStatusReceiver(ctx)
            bound = runCatching {
                ctx.bindService(
                    Intent(ctx, TorService::class.java),
                    connection,
                    Context.BIND_AUTO_CREATE
                )
            }.getOrDefault(false)
        }
        if (!bound) {
            phase = Phase.ERROR
        } else if (phase == Phase.OFF) {
            phase = Phase.STARTING
        }
        notifyChanged()
    }

    override fun stop(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (bound) {
            runCatching { ctx.unbindService(connection) }
            bound = false
        }
        service = null
        val stopIntent = Intent(ctx, TorService::class.java)
        runCatching { ctx.stopService(stopIntent) }
        unregisterStatusReceiver(ctx)
        phase = Phase.OFF
        notifyChanged()
    }

    override fun status(context: Context): String = TopSecretPhases.label(phase)

    override fun phase(context: Context): String = phase.name

    // Read from the service each time: it reports -1 until Tor has opened its listeners.
    override fun tunnelPort(): Int =
        if (phase == Phase.ON || phase == Phase.CIRCUIT) {
            (service?.httpTunnelPort ?: 0).coerceAtLeast(0)
        } else {
            0
        }
}
