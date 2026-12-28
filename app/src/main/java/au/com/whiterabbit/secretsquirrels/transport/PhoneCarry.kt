package au.com.whiterabbit.secretsquirrels.transport

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import au.com.whiterabbit.secretsquirrels.MainActivity

/**
 * Starts phone-to-phone carrying in builds that include it (`-PssCarry=true`). Those builds
 * add the service, its permissions and the Bluetooth code; every other build has none of
 * them and this does nothing.
 */
object PhoneCarry {
    const val SERVICE = "au.com.whiterabbit.secretsquirrels.carry.CarryService"

    @Volatile
    private var found: Boolean? = null

    @Volatile
    private var asked = false

    private fun intent(context: Context) = Intent().setClassName(context.packageName, SERVICE)

    fun included(context: Context): Boolean = found ?: (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.packageManager.resolveService(intent(context), 0) != null
        ).also { found = it }

    fun permitted(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && PERMISSIONS.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    /** Call when the app is on screen and unlocked. Asks for "Nearby devices" once. */
    fun start(activity: MainActivity) {
        if (!included(activity)) return
        if (!permitted(activity)) {
            if (!asked) {
                asked = true
                runCatching { activity.requestPermissions(PERMISSIONS, REQUEST_CODE) }
            }
            return
        }
        runCatching { ContextCompat.startForegroundService(activity, intent(activity)) }
    }

    private const val REQUEST_CODE = 9002
    private val PERMISSIONS = arrayOf(
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.BLUETOOTH_CONNECT"
    )
}
