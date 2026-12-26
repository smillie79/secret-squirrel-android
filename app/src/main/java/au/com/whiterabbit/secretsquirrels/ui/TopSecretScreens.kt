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
            "Top Secret is the planned Tor route, with Tor built into the app — no Orbot to install or start. " +
                "This build starts the embedded Tor client and shows its status, but onion-gateway routing is not connected yet: " +
                "messages still use the standard internet route and your IP is not hidden yet.",
            14f
        ))
        col.addView(Ui.muted(
            this,
            "Once onion-gateway routing is connected, what it will not hide: Tor sees circuit metadata, and the onion gateway still sees " +
                "timing, message size and the access token. There are no push notifications in Top Secret — the app must be open to receive.",
            12f
        ).apply { setPadding(0, dp(6), 0, dp(10)) })

        if (!available) {
            col.addView(Ui.muted(this, "Top Secret is not available in this build.", 13f))
            return@screenScaffold
        }

        val consent = Ui.card(this, 8)
        consent.addView(settingSwitchRow(
            "Top Secret (embedded Tor)",
            "Off by default. Turning it on starts the embedded Tor client only; message routing over Tor is not connected yet.",
            enabled
        ) { checked ->
            TopSecretBridge.setEnabled(this, checked)
            render()
        })
        col.addView(consent)

        val status = Ui.card(this, 14)
        status.addView(Ui.heading(this, "Status", 16f))
        status.addView(Ui.body(this, TopSecretBridge.status(this), 14f).apply { setPadding(0, dp(4), 0, 0) })
        if (enabled) {
            status.addView(Ui.muted(
                this,
                "Not routing yet: messages still use the standard internet route, so your IP is not hidden from the relay.",
                12f
            ).apply { setPadding(0, dp(4), 0, 0) })
        }
        col.addView(status)

        col.addView(Ui.muted(
            this,
            "Testing slice: this build starts the embedded Tor client and shows its status. " +
                "Routing Top Secret conversations through the onion gateway is not connected yet.",
            12f
        ).apply { setPadding(0, dp(12), 0, 0) })
    }
}

/** Label used on the Settings row that opens the Top Secret screen. */
internal fun MainActivity.topSecretSettingsValue(): String = when {
    !TopSecretBridge.available -> "Unavailable"
    !TopSecretBridge.isEnabled(this) -> "Off"
    else -> TopSecretBridge.phase(this).lowercase().replaceFirstChar { it.uppercase() } +
        " (not routing yet)"
}
