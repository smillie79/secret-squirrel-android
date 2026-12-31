package au.com.whiterabbit.secretsquirrels.ui

import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.lora.LoraRadio
import au.com.whiterabbit.secretsquirrels.lora.LoraRoutingGuide
import au.com.whiterabbit.secretsquirrels.lora.LoraRadio.Phase
import au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore
import au.com.whiterabbit.secretsquirrels.R

/**
 * LoRa radio screen (0.3.3 first slice, testing).
 *
 * Enable (consent, off by default), scan for a Meshtastic-compatible LoRa radio, connect,
 * then send and receive short test payloads over LoRa. Nothing here is presented as encrypted
 * messaging: this slice proves the radio link; the MLS envelope path over LoRa is next.
 */
internal fun MainActivity.renderLora(): LinearLayout {
    LoraRadio.refresh(this)
    LoraRadio.onChanged = { if (current == Dest.Lora) render() }
    val enabled = LoraRadio.isEnabled(this)
    val handle = data.identity.handle
    return screenScaffold("LoRa radio") { col ->
        col.characterBanner(CharacterStyle.RANGER)
        col.addView(Ui.body(
            this,
            "Connect a LoRa radio over Bluetooth — Meshtastic or MeshCore firmware (hybrid) — the Heltec V4 portable kit ($150) or the D5L solar node ($250). " +
                "Short encrypted texts to a paired contact can use the connected radio as a backup when there is no internet. The lab test messages below check the radio link itself.",
            14f
        ))
        col.addView(Ui.muted(
            this,
            "Testing feature. Lab test payloads sent on this screen are not encrypted and are broadcast on the radio's channel — do not send anything sensitive. " +
                "Encrypted messages from Chats use MLS ciphertext when the route selects LoRa.",
            12f
        ).apply { setPadding(0, dp(6), 0, dp(10)) })

        if (au.com.whiterabbit.secretsquirrels.transport.PhoneCarry.included(this) &&
            android.os.Build.VERSION.SDK_INT >= 33) {
            col.addView(settingRow("Offline field tests", "Wi-Fi Direct / Aware", null) {
                val candidates = data.contacts.filter { !it.isComsend() && !it.blocked &&
                    !it.keyChanged && (it.isFriend || it.invited) && it.handle.isNotBlank() }.take(200)
                startActivity(android.content.Intent().setClassName(packageName,
                    "au.com.whiterabbit.secretsquirrels.carry.FieldActivity")
                    .putExtra("me", handle)
                    .putExtra("peers", candidates.map { it.handle }.toTypedArray())
                    .putExtra("pins", candidates.map { it.secureTextFingerprint }.toTypedArray()))
            })
        }
        val consent = Ui.card(this, 8)
        consent.addView(settingSwitchRow(
            "LoRa radio (testing)",
            "Off by default. Android will ask for Bluetooth permission when you first scan.",
            enabled
        ) { checked ->
            LoraRadio.setEnabled(this, checked)
        })
        col.addView(consent)

        val policy = SecureRouteStore.get(this)
        val routing = Ui.card(this, 8)
        routing.addView(settingRow("Encrypted text route", policy.label, null) {
            SecureRouteStore.set(this, SecureRouteStore.next(this))
            render()
        })
        col.addView(routing)
        col.addView(Ui.muted(
            this,
            policy.description + " HF channel hopping is beta groundwork only; no HF radio stack is connected yet.",
            12f
        ).apply { setPadding(0, dp(4), 0, dp(10)) })

        if (!enabled) {
            col.addView(Ui.muted(this, "LoRa radio is off.", 13f).apply { setPadding(0, dp(10), 0, 0) })
        } else {
            val status = Ui.card(this, 14)
            status.addView(Ui.heading(this, "Status", 16f))
            status.addView(Ui.body(this, LoraRadio.statusLine, 14f).apply { setPadding(0, dp(4), 0, 0) })
            if (LoraRadio.phase == Phase.CONNECTED && LoraRadio.connectedName.isNotBlank()) {
                status.addView(Ui.muted(this, "Radio: ${LoraRadio.connectedName}", 12f))
            }
            col.addView(status)

            val guide = LoraRoutingGuide.forKind(
                if (LoraRadio.phase == Phase.CONNECTED) LoraRadio.connectedKind else ""
            )
            val routingGuide = Ui.card(this, 12)
            routingGuide.addView(Ui.heading(this, guide.title, 15f))
            routingGuide.addView(Ui.muted(this, guide.body, 12f).apply { setPadding(0, dp(4), 0, 0) })
            col.addView(routingGuide)

            val controls = Ui.card(this, 12)
            if (LoraRadio.phase == Phase.SCANNING) {
                controls.addView(Ui.secondaryButton(this, "Stop scanning") { LoraRadio.stopScan() })
            } else {
                controls.addView(Ui.primaryButton(this, "Scan for LoRa radio") { beginLoraScan() })
            }
            if (LoraRadio.phase == Phase.CONNECTED || LoraRadio.phase == Phase.CONNECTING) {
                controls.addView(Ui.secondaryButton(this, "Disconnect") { LoraRadio.disconnect() })
            }
            col.addView(controls)

            val found = synchronized(LoraRadio.devices) { LoraRadio.devices.toList() }
            if (found.isNotEmpty()) {
                col.addView(Ui.sectionLabel(this, "LoRa radios found"))
                val list = Ui.card(this, 8)
                for (device in found) {
                    list.addView(settingRow(device.name, device.address + " · " + (if (device.kind == LoraRadio.KIND_MESHCORE) "MeshCore" else "Meshtastic"), null) {
                        if (LoraRadio.phase != Phase.CONNECTED) LoraRadio.connect(this, device)
                    })
                }
                col.addView(list)
            }

            if (LoraRadio.phase == Phase.CONNECTED) {
                col.addView(Ui.sectionLabel(this, "Send a LoRa test message"))
                val input = Ui.editText(this, "Message to send over LoRa", maxLength = 240)
                col.addView(input)
                col.addView(Ui.primaryButton(this, "Send over LoRa") {
                    val result = LoraRadio.sendText(this, input.text.toString(), handle)
                    Ui.toast(this, result)
                    if (result.startsWith("Sent")) input.setText("")
                    render()
                })
            }

            val received = synchronized(LoraRadio.messages) { LoraRadio.messages.toList() }
            if (received.isNotEmpty()) {
                col.addView(Ui.sectionLabel(this, "Received over LoRa"))
                val log = Ui.card(this, 12)
                for (line in received) {
                    log.addView(Ui.body(this, line, 14f).apply { setPadding(0, dp(4), 0, dp(4)) })
                }
                col.addView(log)
            }
        }

        col.addView(Ui.muted(
            this,
            "LoRa hardware is required for the LoRa route. 915 MHz is the default frequency and can be changed; all firmware is customisable and not locked. " +
                "Routing is done by the radio firmware (MeshCore companion/repeater roles or the Meshtastic mesh), not by this app. " +
                "HF hopping is a beta design and needs an HF radio stack before it can transmit.",
            12f
        ).apply { setPadding(0, dp(14), 0, 0) })
    }
}

/**
 * Checks Bluetooth permissions for the current Android version and either starts the scan or
 * asks for the permissions (the activity result handler then starts the scan).
 */
internal fun MainActivity.beginLoraScan() {
    val missing = LoraRadio.missingPermissions(this)
    if (missing.isEmpty()) {
        LoraRadio.startScan(this.applicationContext)
    } else {
        loraPermissions.launch(missing.toTypedArray())
    }
}

/** Label used on the Settings row that opens the LoRa screen. */
internal fun MainActivity.loraSettingsValue(): String = when {
    !LoraRadio.isEnabled(this) -> "Off"
    LoraRadio.phase == Phase.CONNECTED -> "Connected"
    else -> "On"
}
