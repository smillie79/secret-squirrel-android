package au.com.whiterabbit.secretsquirrels.ui

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R

internal data class AuroraChoice(
    val title: String,
    val caption: String,
    val icon: Int,
    val character: CharacterStyle? = null,
    val selected: Boolean = false,
    val preview: Boolean = false,
    val action: () -> Unit
)

/** Native controls. Large type and landscape can scroll without hiding an action. */
internal fun MainActivity.showAuroraChoices(title: String, options: List<AuroraChoice>) {
    val body = Ui.column(this).apply {
        setPadding(dp(16), dp(18), dp(16), dp(8))
        setBackgroundColor(Ui.color(context, R.color.ss_background))
    }
    val dialog = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(body) }).create()
    body.addView(Ui.title(this, title, 23f).apply {
        isAccessibilityHeading = true
        setPadding(dp(6), 0, 0, dp(16))
    })
    val accent = Ui.color(this, R.color.ss_outgoing)
    val full = Appearance.current(this) == Appearance.FULL
    for (choice in options) {
        val row = Ui.row(this).apply {
            val fill = Ui.color(context, if (choice.selected) R.color.ss_mint else R.color.ss_surface)
            val shape = Ui.round(context, fill, 20, if (choice.selected) accent else null)
            background = RippleDrawable(ColorStateList.valueOf(0x3374CCBA), shape, null)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(9) }
            isFocusable = true
            isSelected = choice.selected
            contentDescription = choice.title + ". " + choice.caption
            setOnClickListener {
                if (dialog.isShowing) {
                    dialog.dismiss()
                    choice.action()
                }
            }
        }
        if (choice.preview) {
            row.addView(ImageView(this).apply {
                setImageResource(choice.icon)
                scaleType = if (choice.icon == R.drawable.ss_highlands) {
                    ImageView.ScaleType.CENTER_CROP
                } else ImageView.ScaleType.FIT_CENTER
                background = Ui.round(context, Ui.color(context, R.color.ss_incoming), 14)
                clipToOutline = true
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(52), dp(52)))
        } else if (choice.character != null && full) {
            row.addView(choice.character.sticker(this, 52))
        } else {
            row.addView(Ui.icon(this, choice.icon, "", 48, accent).apply {
                background = Ui.round(context, Ui.color(context, R.color.ss_incoming), 16)
                setPadding(dp(11), dp(11), dp(11), dp(11))
            })
        }
        row.addView(Ui.column(this).apply {
            setPaddingRelative(dp(12), 0, dp(4), 0)
            addView(Ui.heading(context, choice.title, 16f))
            addView(Ui.muted(context, choice.caption, 13f))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(Ui.icon(this, if (choice.selected) R.drawable.ss_sent else R.drawable.ss_next, "", 20, accent))
        body.addView(row)
    }
    body.addView(Ui.textButton(this, "Cancel") { dialog.dismiss() }.apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        minimumHeight = dp(48)
    })
    dialog.window?.apply {
        addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setGravity(Gravity.BOTTOM)
    }
    Ui.secureDialog(this, dialog)
}
