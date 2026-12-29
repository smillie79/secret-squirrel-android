package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.town.Towns
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import android.app.Application
import au.com.whiterabbit.secretsquirrels.messaging.SecureBackgroundSync
import au.com.whiterabbit.secretsquirrels.messaging.SecureSyncWake
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import au.com.whiterabbit.secretsquirrels.transport.NetworkWatch
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge

/**
 * Runs before any screen, push or background job, so the Top Secret choice is in force
 * before the first internet connection of every process.
 */
class SquirrelApp : Application() {
    override fun onCreate() {
        super.onCreate()
        InternetRoute.torPort = {
            if (TopSecretBridge.isEnabled(this)) TopSecretBridge.tunnelPort() else null
        }
        if (TopSecretBridge.isEnabled(this)) TopSecretBridge.start(this)
        Towns.init(this)
        SecureTextBridge.start(this)
        NetworkWatch.start(this) {
            // An open screen does its own sync, which also updates "Queued" to "Sent".
            if (SecureSyncWake.onWake != null) SecureSyncWake.notifyUi()
            else SecureBackgroundSync.syncAndNotify(this)
        }
    }
}
