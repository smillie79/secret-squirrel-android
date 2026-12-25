package au.com.whiterabbit.secretsquirrels.ui

import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge

/**
 * Top Secret — embedded Tor (0.3.4 first slice, testing).
 *
 * One switch: turns on the embedded Tor client (Guardian Project tor-android, no Orbot) and
 * shows its status. Consent is off by default. This slice starts Tor and reports its state;
 * routing Top Secret conversations through the onion gateway is the next step.
 */
internal fun MainActivity.renderTopSecret(): LinearLayout {
    val available = TopSecretBridge.available
    val enabled = TopSecretBridge.isEnabled(this)
    if (available && enabled) TopSecretBridge.start(this)
    TopSecretBridge.onChanged = { if (current == Dest.TopSecret) render() }
    return screenScaffold("Top Secret") { col ->
        col.addView(Ui.body(
            this,
            "Top Secret routes your conversations over Tor — with Tor built into the app, so there is no Orbot to install or start. " +
                "Your IP address is hidden from the relay and the other person.",
            14f
        ))
        col.addView(Ui.muted(
            this,
            "What it does not hide: Tor sees circuit metadata, and the onion gateway still sees timing, message size and the access token. " +
                "There are no push notifications in Top Secret — the app must be open to receive.",
            12f
        ).apply { setPadding(0, dp(6), 0, dp(10)) })

        if (!available) {
            col.addView(Ui.muted(this, "Top Secret is not available in this build.", 13f))
            return@screenScaffold
        }

        val consent = Ui.card(this, 8)
        consent.addView(settingSwitchRow(
            "Top Secret (embedded Tor)",
            "Off by default. Turning it on starts the embedded Tor client.",
            enabled
        ) { checked ->
            if (checked) {
                Ui.confirm(
                    this,
                    "Turn on Top Secret?",
                    "Routes your messages through Tor. Your IP is hidden from the relay.\n\n" +
                        "• Slower than the standard route\n" +
                        "• No push notifications — the app must be open to receive\n" +
                        "• Tor sees circuit metadata; the gateway sees timing, size and the access token\n\n" +
                        "You can turn Top Secret off at any time.",
                    "Turn on Top Secret"
                ) {
                    TopSecretBridge.setEnabled(this, true)
                    render()
                }
            } else {
                TopSecretBridge.setEnabled(this, false)
                render()
            }
        })
        col.addView(consent)

        val status = Ui.card(this, 14)
        status.addView(Ui.heading(this, "Status", 16f))
        status.addView(Ui.body(this, TopSecretBridge.status(this), 14f).apply { setPadding(0, dp(4), 0, 0) })
        col.addView(status)

        col.addView(Ui.muted(
            this,
            "0.3.4 testing slice: this build starts the embedded Tor client and shows its status. " +
                "Routing Top Secret conversations through the onion gateway is the next step.",
            12f
        ).apply { setPadding(0, dp(12), 0, 0) })
    }
}

/** Label used on the Settings row that opens the Top Secret screen. */
internal fun MainActivity.topSecretSettingsValue(): String = when {
    !TopSecretBridge.available -> "Unavailable"
    !TopSecretBridge.isEnabled(this) -> "Off"
    else -> TopSecretBridge.phase(this).lowercase().replaceFirstChar { it.uppercase() }
}
