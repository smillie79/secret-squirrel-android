package au.com.whiterabbit.secretsquirrels

import android.app.Application
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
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
    }
}
