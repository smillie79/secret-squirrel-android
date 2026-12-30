package au.com.whiterabbit.secretsquirrels.ui

import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge

/**
 * Top Secret: sends relay and directory traffic through the built-in Tor client
 * (Guardian Project tor-android, no Orbot). Off by default. While it is on, nothing falls
 * back to a direct connection.
 */
internal fun MainActivity.renderTopSecret(): LinearLayout {
    val available = TopSecretBridge.available
    val enabled = TopSecretBridge.isEnabled(this)
    if (available && enabled && !TopSecretBridge.saveFailed) TopSecretBridge.start(this)
    TopSecretBridge.onChanged = { if (current == Dest.TopSecret) render() }
    return screenScaffold("Top Secret") { col ->
        col.characterBanner(CharacterStyle.SHADOW)
        col.addView(Ui.body(
            this,
            "Sends your messages and contact lookups through Tor, so the Secret Squirrel servers do not see " +
                "your internet address. Tor is built in. Messages wait on this phone until Tor connects.",
            14f
        ))
        col.addView(Ui.muted(
            this,
            "What it does not hide: the servers still see your # name, who a message is for, its size and the time. " +
                "Your network can see that you are using Tor. Notifications come through Google, not Tor, and may be " +
                "slower or missing. LoRa radio does not use Tor. Calls are disabled while Top Secret is on.",
            12f
        ).apply { setPadding(0, dp(6), 0, dp(10)) })

        if (!available) {
            col.addView(Ui.muted(this, if (TopSecretBridge.missingRequiredClient)
                "Tor could not load. Relay and directory connections are blocked. Update the app and restart it."
            else "Top Secret is not available in this build.", 13f))
            return@screenScaffold
        }

        if (TopSecretBridge.saveFailed) {
            col.addView(Ui.body(this, "Could not save your choice. New relay connections are paused. Retry before closing the app.", 14f))
            col.addView(Ui.primaryButton(this, "Retry with Tor on") {
                TopSecretBridge.setEnabled(this, true)
                render()
            })
        }
        val consent = Ui.card(this, 8)
        consent.addView(settingSwitchRow(
            "Top Secret (embedded Tor)",
            "Off by default. Slower, but hides your internet address from our servers.",
            enabled
        ) { checked ->
            TopSecretBridge.setEnabled(this, checked)
            render()
        })
        col.addView(consent)

        if (TopSecretBridge.saveFailed) return@screenScaffold
        val status = Ui.card(this, 14)
        status.addView(Ui.heading(this, "Status", 16f))
        status.addView(Ui.body(this, TopSecretBridge.status(this), 14f).apply { setPadding(0, dp(4), 0, 0) })
        col.addView(status)
    }
}

/** Label used on the Settings row that opens the Top Secret screen. */
internal fun MainActivity.topSecretSettingsValue(): String = when {
    TopSecretBridge.missingRequiredClient || TopSecretBridge.saveFailed -> "Blocked"
    !TopSecretBridge.available -> "Unavailable"
    !TopSecretBridge.isEnabled(this) -> "Off"
    else -> TopSecretBridge.phase(this).lowercase().replaceFirstChar { it.uppercase() }
}
