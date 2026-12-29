package au.com.whiterabbit.secretsquirrels.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.widget.EditText
import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.messaging.scheduleSecureSync
import au.com.whiterabbit.secretsquirrels.transport.TopSecretBridge
import au.com.whiterabbit.secretsquirrels.town.Town
import au.com.whiterabbit.secretsquirrels.town.TownService
import au.com.whiterabbit.secretsquirrels.town.Towns

/** Settings > Town box: a community's own relay, for when there is no internet. */
internal fun MainActivity.renderTown(): LinearLayout = screenScaffold("Town box") { col ->
    val joined = Towns.joined()
    col.addView(Ui.body(
        this,
        "A town box is a small relay your community runs on its own Wi-Fi. While your phone is on that Wi-Fi, " +
            "messages, photos, files and calls work between people in town, even with no internet.",
        14f
    ))
    col.addView(Ui.muted(
        this,
        "Secret Squirrel uses the box and the internet together and picks what works. There is nothing to switch.",
        12f
    ).apply { setPadding(0, dp(6), 0, dp(10)) })
    if (joined.isNotEmpty() && TopSecretBridge.isEnabled(this)) {
        col.addView(Ui.card(this, 12).apply {
            addView(Ui.body(this@renderTown, "Top Secret is on, so the town box is not being used.", 14f))
        })
    }
    for (town in joined) {
        val card = Ui.card(this, 14)
        card.addView(Ui.heading(this, town.name, 17f))
        card.addView(Ui.muted(this, town.address, 12f))
        card.addView(qrView(town.link(), "Code to join ${town.name}"))
        card.addView(Ui.muted(this, "Others in town can scan this to join too.", 12f))
        card.addView(settingRow("Leave ${town.name}", "", null) { confirmLeave(town) })
        col.addView(card)
    }
    val join = Ui.card(this, 8)
    join.addView(settingRow("Scan the box's code", "", null) { startCodeScan() })
    join.addView(settingRow("Type or paste the join link", "", null) { askForTownLink() })
    col.addView(join)
    if (joined.isNotEmpty()) {
        val ringing = Ui.card(this, 8)
        ringing.addView(settingSwitchRow(
            "Ring without the internet",
            "Stays connected to the box so calls and messages arrive straight away. Android shows a small notice while it is on.",
            Towns.staysConnected
        ) { checked ->
            Towns.staysConnected = checked
            TownService.update(this)
        })
        val power = getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(packageName)) {
            ringing.addView(settingRow("Let it ring while the phone sleeps", "Find Secret Squirrel and choose Don't optimise", null) {
                suppressLockOnce = true
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                    suppressLockOnce = false
                    Ui.toast(this, "Look for Battery in your phone's settings.")
                }
            })
        }
        col.addView(ringing)
    }
}

internal fun MainActivity.townSettingsValue(): String =
    Towns.joined().joinToString { it.name }.ifBlank { "Not joined" }

private fun MainActivity.askForTownLink() {
    val field = EditText(this).apply { hint = "ss://town?…" }
    val wrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    AlertDialog.Builder(this)
        .setTitle("Join a town box")
        .setView(wrap)
        .setPositiveButton("Next") { _, _ -> offerTown(field.text.toString()) }
        .setNegativeButton("Cancel", null)
        .show()
}

/** Asks before joining whatever box [link] describes. */
internal fun MainActivity.offerTown(link: String) {
    val town = Town.parse(link)
    if (town == null) {
        Ui.alert(this, "That code did not work", "It is not a complete town box code. Try scanning it again.")
        return
    }
    AlertDialog.Builder(this)
        .setTitle("Join ${town.name}?")
        .setMessage(
            "When you are on its Wi-Fi, your messages and calls also go through this box. They stay encrypted.\n\n" +
                "Whoever runs the box can see your # name, who you message and when. They cannot read or hear anything."
        )
        .setPositiveButton("Join") { _, _ ->
            if (Towns.join(town)) {
                scheduleSecureSync()
                TownService.update(this)
                if (current != Dest.Town) navigate(Dest.Town) else render()
            } else {
                Ui.toast(this, "You can join up to ${Towns.MOST} boxes. Leave one first.")
            }
        }
        .setNegativeButton("Cancel", null)
        .show()
}

private fun MainActivity.confirmLeave(town: Town) {
    AlertDialog.Builder(this)
        .setTitle("Leave ${town.name}?")
        .setMessage("Your chats stay on this phone. You can join again by scanning the code.")
        .setPositiveButton("Leave") { _, _ ->
            Towns.leave(town)
            TownService.update(this)
            render()
        }
        .setNegativeButton("Cancel", null)
        .show()
}
