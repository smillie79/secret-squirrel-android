package au.com.whiterabbit.secretsquirrels.ui
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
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


internal fun MainActivity.showDeletionPendingDialog(
        title: String = "Deleting identity…",
        message: String = "Removing your directory entry before erasing this phone's data…",
    ): AlertDialog {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), 0)
            addView(ProgressBar(self).apply {
                isIndeterminate = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })
            addView(Ui.muted(self, message, 13f).apply {
                setPadding(0, dp(10), 0, 0)
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setCancelable(false)
            .create()
        Ui.secureDialog(this, dialog)
        return dialog
    }

internal fun MainActivity.renderCleanupBlocked(state: CleanupBlockState): LinearLayout {
        return centeredScroll { col ->
            val mark = ImageView(this).apply {
                setImageResource(R.drawable.ss_shield)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(mark)
            col.addView(
                Ui.text(
                    this,
                    if (state.wipe == null) "Deletion could not start" else "Deletion incomplete",
                    26f,
                    Ui.color(this, R.color.ss_text),
                    bold = true
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            )
            col.addView(Ui.spacer(this, 12))
            col.addView(Ui.body(this, LocalDeletionMessages.blocked(state), 15f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 16))
            col.addView(Ui.primaryButton(this, "Retry cleanup") { retryCleanup() })
            col.addView(Ui.spacer(this, 8))
            col.addView(
                Ui.muted(
                    this,
                    "Onboarding is blocked until local cleanup completes successfully.",
                    12f
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            )
        }
    }
