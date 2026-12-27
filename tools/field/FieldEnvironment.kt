package au.com.whiterabbit.secretsquirrels.carry

import android.content.Context
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*

internal class FieldEnvironment(context: Context) {
    val bridge = CarryBridge(synthetic=true)
    fun picker(a:android.app.Activity,v:android.widget.LinearLayout) {}
    fun pairing():(java.net.Socket,Boolean)->Unit=error("No MLS in synthetic lab")
    val synthetic = true
    fun received() {}
}
