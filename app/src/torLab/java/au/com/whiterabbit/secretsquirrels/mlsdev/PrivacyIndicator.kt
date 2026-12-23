package au.com.whiterabbit.secretsquirrels.mlsdev

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import au.com.whiterabbit.secretsquirrels.mlsdev.PrivacyState.View as State

/** Use one instance per activity. Capture a Scope on the main thread before dispatch. */
internal class PrivacyIndicator(private val owner: Activity) {
    private val state = PrivacyState()
    private lateinit var bar: TextView
    private var dialog: AlertDialog? = null
    private val expire = Runnable { render() }
    private fun now() = SystemClock.elapsedRealtime()
    private fun dp(n: Int) = (n * owner.resources.displayMetrics.density + .5f).toInt()

    private data class Copy(val color: String, val text: String, val details: String)

    private fun copy(view: State = state.current(now())): Copy {
        val base = baseCopy(view)
        if (!state.directSelected()) return base
        // The IP warning stays up while direct is selected; only green may expire.
        val exposure = "Direct WSS is selected. The relay can see your IP address, including on failed attempts and while a connection sits idle. Switching back to Tor cannot undo earlier exposure."
        return when (view) {
            State.DIRECT -> base.copy(details = exposure + "\n\n" + base.details)
            State.SECURITY -> base.copy(
                text = base.text + " · direct, relay can see your IP",
                details = exposure + "\n\n" + base.details
            )
            else -> Copy(
                "#FFD082",
                "▲  Direct · relay can see your IP · " + when (view) {
                    State.CHECKING -> "connecting"
                    State.OFFLINE -> "no connection confirmed"
                    else -> "last reply not recent"
                },
                exposure + "\n\n" + base.details
            )
        }
    }

    private fun baseCopy(view: State) = when (view) {
        State.TOR -> Copy(
            "#74E5A6",
            "●  Reached via Orbot",
            "The relay answered a recent request sent to its onion address through the Orbot port on this phone, and the reply passed pin, route, role and epoch validation. The app cannot check which app owns that port, so this is not proof that Orbot or the Tor network itself is working as it should. This confirms the last request only and expires after 15 seconds. Other apps and traffic may take different routes. It does not report whether a message was queued, relay accepted, delivered or read — see Message delivery below."
        )
        State.DIRECT -> Copy(
            "#FFD082",
            "▲  Direct · relay can see your IP",
            "The last request used direct WSS. The relay may link this network address to your activity. Switching back cannot undo that exposure. This indicator explains transport only; message delivery is shown separately below."
        )
        State.SECURITY -> Copy(
            "#FF9A94",
            "!  Security verification failed",
            "Certificate or peer verification failed. The request failed and was not treated as verified. Check the relay configuration before retrying. This warning alone does not establish device compromise. No automatic route change."
        )
        State.CHECKING -> Copy(
            "#8ED6FF",
            "…  Connecting",
            "Establishing a verified connection. The selected route alone does not confirm connectivity; Reached via Orbot appears only after an authenticated reply passes pin, route, role and epoch validation."
        )
        State.OFFLINE -> Copy(
            "#DEE7EA",
            "○  Offline · waiting for connectivity",
            "Waiting for connectivity. There is no recent verified relay request. When the network or Orbot is available, Check route or another relay request can establish and verify the path. This indicator explains transport only; message delivery is shown separately below."
        )
        State.UNCONFIRMED -> Copy(
            "#DEE7EA",
            "?  Unconfirmed · previous verification expired",
            "The previous route verification has expired or the last request could not be confirmed. Use Check route or another relay request to obtain a fresh verified result. No automatic route change. Message delivery status is shown separately below."
        )
    }

    fun attach() {
        val root = owner.findViewById<ViewGroup>(android.R.id.content)
        check(root.childCount == 1) { "Expected a single lab content view" }
        val content = root.getChildAt(0)
        root.removeView(content)
        bar = TextView(owner).apply {
            setBackgroundColor(Color.rgb(9, 48, 48))
            setPadding(dp(18), dp(14), dp(18), dp(14))
            minimumHeight = dp(48)
            textSize = 16f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            isFocusable = true
            setOnClickListener {
                val c = copy()
                dialog?.dismiss()
                dialog = AlertDialog.Builder(owner).setTitle(c.text)
                    .setMessage(
                        c.details +
                            "\n\nText lab transport only. This header explains how the last relay request travelled. Contact verification, message encryption and delivery (queued, relay accepted, delivered, read) are separate checks shown below."
                    )
                    .setPositiveButton("Close", null).show()
            }
        }
        val stack = LinearLayout(owner).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(stack, ViewGroup.LayoutParams(-1, -1))
        render()
    }

    private fun render() {
        if (!::bar.isInitialized || owner.isDestroyed || owner.isFinishing) return
        bar.removeCallbacks(expire)
        val view = state.current(now())
        val c = copy(view)
        val label = c.text + "   ⓘ"
        if (bar.text.toString() != label) {
            dialog?.dismiss()
            bar.setTextColor(Color.parseColor(c.color))
            bar.text = label
            bar.contentDescription = c.text + ". Tap for privacy details."
        }
        if (view == State.TOR || view == State.DIRECT) bar.postDelayed(expire, 500L)
    }

    fun clear() {
        state.reset()
        dialog?.dismiss()
        render()
    }

    /** Main thread, on every route selection. Credential edits use [clear] and keep the warning. */
    fun routeSelected(direct: Boolean) {
        state.selectRoute(direct)
        dialog?.dismiss()
        render()
    }

    fun pause() {
        clear()
        if (::bar.isInitialized) bar.removeCallbacks(expire)
    }

    fun scope() = Scope(state.generation())

    inner class Scope(private val generation: Long) {
        fun <T> observe(ticket: Route.Ticket, request: () -> T): T {
            val id = state.begin(generation)
            owner.runOnUiThread { render() }
            try {
                val route = ticket.mode.name
                ticket.check(route)
                val value = request()
                ticket.check(route)
                state.finish(id, route, null, now())
                return value
            } catch (failure: Throwable) {
                state.finish(id, "", failure, now())
                throw failure
            } finally {
                owner.runOnUiThread { render() }
            }
        }
    }
}
