package au.com.whiterabbit.secretsquirrels.ui

import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.edit
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.Message
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.messaging.MsgKind

internal enum class Appearance(val label: String) {
    CLASSIC("Classic"), HIGHLANDS("Highlands"), FULL("Full Squirrel");

    companion object {
        // The friendly, colourful look is the default for new installs; an existing choice is kept.
        fun parse(key: String?) = entries.firstOrNull { it.name == key } ?: FULL
        private fun prefs(c: Context) = c.getSharedPreferences("squirrel_appearance", Context.MODE_PRIVATE)
        fun current(c: Context) = parse(prefs(c).getString("style", null))
        fun choose(activity: MainActivity) {
            val active = current(activity)
            val choices = entries.map { style ->
                val (caption, icon) = when (style) {
                    CLASSIC -> "Calm and simple" to R.drawable.ss_chats
                    HIGHLANDS -> "Woodland scenes" to R.drawable.ss_highlands
                    FULL -> "Squirrel friends, colour and motion" to R.drawable.ss_chatter
                }
                AuroraChoice(style.label, caption, icon, selected = style == active, preview = style != CLASSIC) {
                    if (style != active) {
                        prefs(activity).edit { putString("style", style.name) }
                        activity.render()
                    }
                }
            }
            activity.showAuroraChoices("Appearance", choices)
        }
    }
}

// The palette is decorative. Delivery and identity labels remain authoritative.
internal enum class CharacterStyle(
    val mascot: Int, val scene: Int, val day: Int, val night: Int, val wash: Int, val shade: Int
) {
    PIP(R.drawable.ss_pip, R.drawable.ss_highlands, 0x006D60, 0x83E3CB, 0xFFFFFF, 0x14272C),
    CHATTER(R.drawable.ss_chatter, R.drawable.ss_surf, 0x00677B, 0x82E3F4, 0xDCF4FA, 0x103440),
    VIX(R.drawable.ss_vix, R.drawable.ss_dawn, 0x92365F, 0xFFB4D3, 0xFDE6F0, 0x402335),
    PROFESSOR(R.drawable.ss_professor, R.drawable.ss_moonlake, 0x35549A, 0xBDD0FF, 0xE5EDFF, 0x212E4B),
    DASH(R.drawable.ss_dash, R.drawable.ss_radiohill, 0x97421E, 0xFFBE86, 0xFFE8D8, 0x432A20),
    SHADOW(R.drawable.ss_shadow, R.drawable.ss_moonlake, 0x503792, 0xCDC0FF, 0xF1EBFF, 0x342954),
    RANGER(R.drawable.ss_ranger, R.drawable.ss_radiohill, 0x385E37, 0xC5EB98, 0xEAF6DA, 0x243A21);

    fun colour(dark: Boolean, outgoing: Boolean): Int = Color.BLACK or when {
        outgoing -> if (dark) night else day
        else -> if (dark) shade else wash
    }

    companion object {
        fun message(kind: String, mime: String, outgoing: Boolean, state: String): CharacterStyle? = when {
            kind == MsgKind.SYSTEM || kind == MsgKind.CALL -> null
            kind == MsgKind.VOICE -> CHATTER
            kind == MsgKind.PHOTO -> VIX
            kind == MsgKind.FILE -> if (mime.startsWith("video/", true) || mime.startsWith("image/", true)) VIX else PROFESSOR
            kind != MsgKind.TEXT -> null
            outgoing && state == "lora_sent" -> RANGER
            else -> PIP
        }
        fun call(video: Boolean) = if (video) VIX else CHATTER
    }
}

internal object SkySignal {
    // Never infer a route from a preference, Wi-Fi connectivity or a previous relay request.
    fun radio(outgoing: Boolean, state: String) = outgoing && state == "lora_sent"
    fun wifi(mode: String, exchanged: Boolean) = exchanged && when (mode) {
        "Direct", "Publish", "Join" -> true
        else -> false
    }

    fun radioBadge(context: Context) = ImageView(context).apply {
        setImageResource(R.drawable.ss_signal_star)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(Ui.dp(context, 38), Ui.dp(context, 24)).apply {
            marginStart = Ui.dp(context, 4)
        }
    }
}

internal fun Message.character(context: Context): CharacterStyle? =
    if (Appearance.current(context) == Appearance.FULL)
        CharacterStyle.message(kind, mime, outgoing, state)
    else null

internal fun CharacterStyle.fill(context: Context, outgoing: Boolean): Int =
    colour(context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES, outgoing)

internal fun CharacterStyle.sticker(c: Context, size: Int = 28) = ImageView(c).apply {
    setImageResource(mascot)
    scaleType = ImageView.ScaleType.FIT_CENTER
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    layoutParams = LinearLayout.LayoutParams(Ui.dp(c, size), Ui.dp(c, size)).apply {
        marginEnd = Ui.dp(c, 4)
        gravity = Gravity.CENTER_VERTICAL
    }
}

internal fun LinearLayout.characterBanner(style: CharacterStyle) {
    if (Appearance.current(context) != Appearance.FULL) return
    addView(Ui.landscape(context, style.sticker(context), 108, style.scene))
}

internal fun MainActivity.signalGuide() {
    val box = Ui.column(this).apply { setPadding(dp(22), dp(10), dp(22), dp(8)) }
    fun add(icon: Int, words: String) {
        val row = Ui.row(this)
        row.addView(ImageView(this).apply { setImageResource(icon) }, dp(56), dp(36))
        row.addView(Ui.body(this, words, 14f).apply {
            setPaddingRelative(dp(12), dp(8), 0, dp(8))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(row)
    }
    add(R.drawable.ss_signal_star, "Starlight · Sent via LoRa. This doesn't confirm delivery.")
    add(R.drawable.ss_signal_cloud, "Wi-Fi cloud · A Direct or Aware field exchange completed. This doesn't confirm delivery of an individual message.")
    Ui.secureDialog(this, AlertDialog.Builder(this).setTitle("Sky signals")
        .setView(box).setPositiveButton("Close", null).create())
}
