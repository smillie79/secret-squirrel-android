package au.com.whiterabbit.secretsquirrels.ui
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*
import au.com.whiterabbit.secretsquirrels.R
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

object Ui {
    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun color(context: Context, resId: Int): Int = ContextCompat.getColor(context, resId)

    fun round(context: Context, fill: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = dp(context, radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(context, 1).coerceAtLeast(1), strokeColor)
        }

    fun text(context: Context, value: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = sizeSp
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            setLineSpacing(0f, 1.10f)
            includeFontPadding = true
        }

    fun title(context: Context, value: String, sizeSp: Float = 28f): TextView =
        text(context, value, sizeSp, color(context, R.color.ss_text), bold = true).apply { letterSpacing = -0.025f }

    fun heading(context: Context, value: String, sizeSp: Float = 19f): TextView =
        text(context, value, sizeSp, color(context, R.color.ss_text), bold = true)

    fun body(context: Context, value: String, sizeSp: Float = 15f): TextView =
        text(context, value, sizeSp, color(context, R.color.ss_text))

    fun muted(context: Context, value: String, sizeSp: Float = 13f): TextView =
        text(context, value, sizeSp, color(context, R.color.ss_secondary))

    fun sectionLabel(context: Context, value: String): TextView =
        text(context, value.uppercase(), 12f, color(context, R.color.ss_outgoing), bold = true).apply {
            letterSpacing = 0.12f
            setPadding(0, dp(context, 18), 0, dp(context, 6))
        }

    // Keep artwork out of the message history. Text banners have a dark scrim
    // across the readable area. Illustration-only banners centre the existing avatar.
    fun landscape(context: Context, child: View, height: Int = 0, scene: Int = R.drawable.ss_highlands): View =
        android.widget.FrameLayout(context).apply {
            background = round(context, color(context, R.color.ss_surface), 22)
            clipToOutline = true
            // A wrap-content banner must follow its text, even on an mdpi screen
            // where the source image is taller than the whole header.
            addView(object : androidx.appcompat.widget.AppCompatImageView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.EXACTLY) {
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    } else {
                        setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec), 0)
                    }
                }
            }.apply {
                when (Appearance.current(context)) {
                    Appearance.CLASSIC -> Unit
                    Appearance.HIGHLANDS -> setImageResource(scene)
                    Appearance.FULL -> setImageResource(
                        if (scene == R.drawable.ss_highlands && height == 0) R.drawable.ss_aurora else scene
                    )
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, MATCH_PARENT, MATCH_PARENT)
            if (height == 0) {
                addView(View(context).apply {
                    background = if (Appearance.current(context) == Appearance.CLASSIC)
                        round(context, 0xFF234437.toInt(), 22)
                    else GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(0xFA062E27.toInt(), 0xD0062E27.toInt(), 0x98062E27.toInt()))
                }, MATCH_PARENT, MATCH_PARENT)
                addView(child, MATCH_PARENT, WRAP_CONTENT)
            } else {
                addView(child, android.widget.FrameLayout.LayoutParams(dp(context, height - 20),
                    dp(context, height - 20), Gravity.CENTER))
            }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, if (height == 0) WRAP_CONTENT else dp(context, height)).apply {
                bottomMargin = dp(context, 12)
            }
        }

    fun inboxRow(context: Context): LinearLayout = column(context).apply {
        val inset = dp(context, 14)
        setPadding(inset, inset, inset, inset)
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(0x4479BEB0), round(context, color(context, R.color.ss_surface), 18), null
        )
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(context, 3) }
    }

    fun bubble(context: Context, outgoing: Boolean, fill: Int): GradientDrawable {
        val large = dp(context, 20).toFloat()
        val small = dp(context, 5).toFloat()
        val right = outgoing != (context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        val leftRadius = if (right) large else small
        val rightRadius = if (right) small else large
        return round(context, fill, 20).apply {
            cornerRadii = floatArrayOf(large, large, large, large, rightRadius, rightRadius, leftRadius, leftRadius)
        }
    }

    fun card(context: Context, paddingDp: Int = 16): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = round(context, color(context, R.color.ss_surface), 22)
            setPadding(dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10) }
        }

    fun row(context: Context): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

    fun column(context: Context): LinearLayout =
        LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun spacer(context: Context, heightDp: Int): View =
        View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, dp(context, heightDp))
        }

    fun divider(context: Context): View =
        View(context).apply {
            setBackgroundColor(color(context, R.color.ss_secondary))
            alpha = 0.25f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1)
            ).apply { topMargin = dp(context, 10); bottomMargin = dp(context, 10) }
        }

    fun primaryButton(context: Context, label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(color(context, R.color.ss_on_outgoing))
            backgroundTintList = ColorStateList.valueOf(color(context, R.color.ss_outgoing))
            cornerRadius = dp(context, 17)
            minHeight = 0
            minimumHeight = dp(context, 48)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 10) }
            setOnClickListener { onClick() }
        }

    fun secondaryButton(context: Context, label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(color(context, R.color.ss_text))
            backgroundTintList = ColorStateList.valueOf(0x00000000)
            strokeWidth = dp(context, 1).coerceAtLeast(1)
            strokeColor = ColorStateList.valueOf(color(context, R.color.ss_secondary))
            cornerRadius = dp(context, 17)
            minHeight = 0
            minimumHeight = dp(context, 48)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 8) }
            setOnClickListener { onClick() }
        }

    fun compactButton(context: Context, label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(color(context, R.color.ss_on_outgoing))
            backgroundTintList = ColorStateList.valueOf(color(context, R.color.ss_outgoing))
            cornerRadius = dp(context, 18)
            minHeight = 0
            minimumHeight = dp(context, 44)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
            setOnClickListener { onClick() }
        }

    fun textButton(context: Context, label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(color(context, R.color.ss_outgoing))
            minHeight = 0
            minimumHeight = dp(context, 48)
            insetTop = 0
            insetBottom = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    fun iconButton(
        context: Context,
        resId: Int,
        description: String,
        tint: Int = color(context, R.color.ss_text),
        onClick: () -> Unit
    ): ImageButton = ImageButton(context).apply {
        setImageResource(resId)
        imageTintList = ColorStateList.valueOf(tint)
        contentDescription = description
        val action = resId == R.drawable.ss_compose || resId == R.drawable.ss_send
        val fill = if (action) round(context, color(context, R.color.ss_outgoing), 24) else null
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(0x407DABA3), fill, round(context, android.graphics.Color.WHITE, 24)
        )
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
        layoutParams = LinearLayout.LayoutParams(dp(context, 48), dp(context, 48))
        setOnClickListener { onClick() }
    }

    fun icon(
        context: Context,
        resId: Int,
        description: String,
        sizeDp: Int,
        tint: Int = color(context, R.color.ss_text)
    ): ImageView = ImageView(context).apply {
        setImageResource(resId)
        imageTintList = ColorStateList.valueOf(tint)
        contentDescription = description
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp))
    }

    fun avatar(context: Context, key: String, sizeDp: Int, description: String = "Avatar"): ImageView =
        ImageView(context).apply {
            setImageResource(avatarRes(key))
            contentDescription = description
            if (sizeDp <= 64) {
                val tone = when (key) {
                    "ss_dash", "ss_professor" -> R.color.ss_apricot
                    "ss_pip", "ss_vix" -> R.color.ss_incoming
                    else -> R.color.ss_mint
                }
                background = round(context, color(context, tone), sizeDp)
                val inset = dp(context, sizeDp / 12)
                setPadding(inset, inset, inset, inset)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp))
        }

    /** Circular avatar rendered from an uploaded photo (already centre-cropped and scaled). */
    fun avatarPhoto(context: Context, bitmap: Bitmap, sizeDp: Int, description: String = "Avatar"): ImageView =
        ImageView(context).apply {
            setImageBitmap(bitmap)
            contentDescription = description
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(context, R.color.ss_incoming))
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }

    fun avatarRes(key: String): Int = when (key) {
        "ss_shadow" -> R.drawable.ss_shadow
        "ss_pip" -> R.drawable.ss_pip
        "ss_chatter" -> R.drawable.ss_chatter
        "ss_dash" -> R.drawable.ss_dash
        "ss_professor" -> R.drawable.ss_professor
        "ss_vix" -> R.drawable.ss_vix
        "ss_ranger" -> R.drawable.ss_ranger
        "ss_rescue" -> R.drawable.ss_rescue
        else -> R.drawable.ss_pip
    }

    fun avatarLabel(key: String): String = when (key) {
        "ss_shadow" -> "Shadow"
        "ss_pip" -> "Pip"
        "ss_chatter" -> "Chatter"
        "ss_dash" -> "Dash"
        "ss_professor" -> "Professor"
        "ss_vix" -> "Vix"
        "ss_ranger" -> "Ranger"
        "ss_rescue" -> "Rescue"
        else -> "Pip"
    }

    val AVATAR_KEYS = listOf("ss_shadow", "ss_pip", "ss_chatter", "ss_dash", "ss_professor", "ss_vix", "ss_ranger", "ss_rescue")

    fun editText(
        context: Context,
        hint: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        maxLength: Int? = null,
        value: String = ""
    ): EditText = EditText(context).apply {
        this.hint = hint
        this.inputType = inputType
        setText(value)
        setHintTextColor(color(context, R.color.ss_secondary))
        setTextColor(color(context, R.color.ss_text))
        textSize = 16f
        setSingleLine(true)
        setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
        minimumHeight = dp(context, 48)
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused),
                round(context, color(context, R.color.ss_surface), 16, color(context, R.color.ss_outgoing)))
            addState(intArrayOf(), round(context, color(context, R.color.ss_surface), 16, color(context, R.color.ss_line)))
        }
        if (maxLength != null) filters = arrayOf(InputFilter.LengthFilter(maxLength))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, 6); bottomMargin = dp(context, 8) }
    }

    fun switch(context: Context, checked: Boolean, onChange: (Boolean) -> Unit): MaterialSwitch =
        MaterialSwitch(context).apply {
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(color(context, R.color.ss_outgoing), color(context, R.color.ss_secondary))
            )
            thumbTintList = ColorStateList.valueOf(color(context, R.color.ss_on_outgoing))
            isChecked = checked
            contentDescription = "Toggle"
            setOnCheckedChangeListener { _, value -> onChange(value) }
        }

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun secureDialog(activity: Activity, dialog: AlertDialog) {
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnShowListener {
            dialog.window?.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        dialog.show()
    }

    fun alert(activity: AppCompatActivity, title: String, message: String, onClose: (() -> Unit)? = null) {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK") { _, _ -> onClose?.invoke() }
            .create()
        secureDialog(activity, dialog)
    }

    fun confirm(
        activity: AppCompatActivity,
        title: String,
        message: String,
        positiveLabel: String,
        onCancel: (() -> Unit)? = null,
        onPositive: () -> Unit
    ) {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveLabel) { _, _ -> onPositive() }
            .setNegativeButton("Cancel") { _, _ -> onCancel?.invoke() }
            .create()
        secureDialog(activity, dialog)
    }
}
