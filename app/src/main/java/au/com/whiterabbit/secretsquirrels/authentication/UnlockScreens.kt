package au.com.whiterabbit.secretsquirrels.authentication
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.ui.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*
import au.com.whiterabbit.secretsquirrels.*
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.R

import android.Manifest
import au.com.whiterabbit.secretsquirrels.deletion.CleanupBlockState
import au.com.whiterabbit.secretsquirrels.deletion.DeletionCoordinator
import au.com.whiterabbit.secretsquirrels.deletion.DeletionRunOutcome
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionMessages
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionOutcome
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream


internal fun MainActivity.lockoutMessage(waitMs: Long): String =
        "Too many incorrect PINs. Try again in ${PinAttempts.describe(waitMs)}."

    /**
     * Copies text marked as sensitive (hidden from clipboard previews on Android 13+)
     * and clears it after 30 seconds, but only if the clipboard still holds our text,
     * so a later copy by the user is never wiped. Android only lets a focused app read
     * the clipboard, so if we are in the background at the deadline, the check runs the
     * next time the app regains focus.
     */
internal fun MainActivity.copySensitive(label: String, value: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply {
            val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ClipDescription.EXTRA_IS_SENSITIVE
            } else {
                "android.content.extra.IS_SENSITIVE"
            }
            putBoolean(key, true)
        }
        clipboard.setPrimaryClip(clip)
        pendingClipValue = value
        pendingClipDeadline = System.currentTimeMillis() + MainActivity.CLIPBOARD_CLEAR_MS
        uiHandler.removeCallbacks(clipboardClearer)
        uiHandler.postDelayed(clipboardClearer, MainActivity.CLIPBOARD_CLEAR_MS)
        Ui.toast(this, "Copied — clears in 30 seconds.")
    }

internal fun MainActivity.clearSensitiveClipIfDue() {
        val expected = pendingClipValue ?: return
        if (System.currentTimeMillis() < pendingClipDeadline) return
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            val clip = clipboard.primaryClip ?: return // Not readable now; retry on focus.
            val current = if (clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
            if (current == expected) clipboard.clearPrimaryClip()
            pendingClipValue = null
        } catch (e: Exception) {
            // Clipboard unavailable; retry on focus.
        }
    }

internal fun MainActivity.showAppLockDialog() {
        if (!data.settings.appLockEnabled) {
            pinStage = 0
            navigate(Dest.SetPin(Dest.Settings))
            return
        }
        val options = arrayOf("Change PIN", "Turn off app lock")
        val dialog = AlertDialog.Builder(this)
            .setTitle("App lock")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> promptCurrentPin("Change PIN", "Continue") {
                        pinStage = 0
                        navigate(Dest.SetPin(Dest.Settings))
                    }
                    1 -> promptCurrentPin("Turn off app lock", "Turn off") {
                        store.clearPin()
                        data.settings.appLockEnabled = false
                        save()
                        render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    /**
     * Asks for the current PIN before a lock setting changes. Wrong PINs count toward
     * the same lockout as the unlock screen (but never trigger the erase option, since
     * the app is already unlocked here).
     */
internal fun MainActivity.promptCurrentPin(title: String, actionLabel: String, onVerified: () -> Unit) {
        val pinField = Ui.editText(this, "Current PIN", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6)
        pinField.gravity = Gravity.CENTER
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(pinField)
        }
        val confirm = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton(actionLabel) { _, _ ->
                if (pinBusy) return@setPositiveButton
                val pin = pinField.text.toString().trim()
                val now = System.currentTimeMillis()
                val wait = PinAttempts.remaining(store.pinLockState(now).lockedUntil, now)
                if (wait > 0L) {
                    Ui.toast(this, lockoutMessage(wait))
                    return@setPositiveButton
                }
                pinBusy = true
                io.execute {
                    val ok = try {
                        store.checkPin(pin)
                    } catch (e: Exception) {
                        false
                    }
                    runOnUiThread {
                        pinBusy = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (ok) {
                            store.recordPinSuccess()
                            onVerified()
                        } else {
                            val failedAt = System.currentTimeMillis()
                            val state = store.recordPinFailure(failedAt)
                            val nextWait = PinAttempts.remaining(state.lockedUntil, failedAt)
                            Ui.toast(this, if (nextWait > 0L) lockoutMessage(nextWait) else "Incorrect PIN.")
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, confirm)
    }
