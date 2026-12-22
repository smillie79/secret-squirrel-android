package au.com.whiterabbit.secretsquirrels.calling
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


internal fun MainActivity.renderCalls(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(12), dp(6))
        }
        bar.addView(Ui.title(this, "Calls", 28f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(20), dp(22), dp(24))
        }
        if (data.calls.isEmpty()) {
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_dash)
                contentDescription = "Dash the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            col.addView(Ui.heading(this, "No calls yet", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "Calling is planned for a future release and is never recorded. The peer-to-peer relay is not connected in this build, so calls cannot connect yet.", 14f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.primaryButton(this, "Start a call") { pickContactForCall(video = false) })
        } else {
            col.addView(Ui.muted(this, "Call history stays on this phone only. Calls are never recorded.", 13f))
            for (call in data.calls.sortedByDescending { it.timestamp }) {
                val contact = data.contactById(call.contactId)
                val card = Ui.card(this, 12)
                val row = Ui.row(this)
                row.addView(avatarView(contact?.avatar ?: "ss_dash", contact?.avatarMediaId ?: "", 42, "Call avatar"))
                val info = Ui.column(this).apply {
                    setPadding(dp(12), 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                info.addView(Ui.text(this, contact?.label() ?: "Unknown", 15f, Ui.color(this, R.color.ss_text), bold = true))
                info.addView(Ui.muted(this, (if (call.outgoing) "Outgoing" else "Incoming") + " · " + Formatting.duration(call.durationSeconds), 12f))
                row.addView(info)
                row.addView(Ui.muted(this, Formatting.timestamp(call.timestamp), 12f))
                card.addView(row)
                col.addView(card)
            }
            col.addView(Ui.primaryButton(this, "Start a call") { pickContactForCall(video = false) })
        }
        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll)
        addBottomNav(root, "calls")
        return root
    }

internal fun MainActivity.pickContactForCall(video: Boolean) {
        if (data.contacts.isEmpty()) {
            Ui.alert(this, "No contacts yet", "Find someone or add a local contact first.")
            return
        }
        val contacts = data.contacts.filter { !it.blocked }
        if (contacts.isEmpty()) {
            Ui.alert(this, "No one to call", "All saved contacts are blocked.")
            return
        }
        val labels = contacts.map { it.label() }.toTypedArray()
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (video) "Video call" else "Voice call")
            .setItems(labels) { _, which -> navigate(Dest.CallScreen(contacts[which].id, video)) }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.startCall(contact: Contact, video: Boolean) {
        if (contact.blocked) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (!isConnectionAllowed(contact)) {
            promptFriendsOnly(contact) { startCall(contact, video) }
            return
        }
        navigate(Dest.CallScreen(contact.id, video))
    }

internal fun MainActivity.renderCallScreen(contactId: String, video: Boolean): LinearLayout {
        val contact = data.contactById(contactId)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Back") { goBack() })
        bar.addView(Ui.text(this, if (video) "Video call" else "Voice call", 21f, Ui.color(this, R.color.ss_text), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(36), dp(24), dp(24))
        }
        if (contact != null) {
            val avatar = avatarView(contact.avatar, contact.avatarMediaId, 120, "${contact.label()} avatar")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(avatar)
            col.addView(Ui.heading(this, contact.label(), 23f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                col.addView(Ui.muted(this, contact.handle, 14f))
            }
        } else {
            col.addView(Ui.body(this, "Unknown contact", 16f))
        }
        val status = Ui.body(this, "Calling…", 15f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(8))
        }
        col.addView(status)
        val strip = Ui.row(this).apply {
            gravity = Gravity.CENTER
            addView(Ui.icon(self, R.drawable.ss_lock, "", 16, Ui.color(self, R.color.ss_outgoing)))
            addView(Ui.muted(self, "  Local preview · calls not connected", 12f))
        }
        col.addView(strip)
        col.addView(Ui.spacer(this, 18))
        val card = Ui.card(this, 14)
        card.addView(Ui.body(this, "Calls are planned as app-to-app, end-to-end encrypted and never recorded by Secret Squirrel. The relay and peer-to-peer calling are not connected yet, so this call cannot connect.", 14f))
        col.addView(card)
        col.addView(Ui.primaryButton(this, "End call") { goBack() })
        root.addView(col)
        uiHandler.postDelayed({
            if (!isFinishing && !isDestroyed && current is Dest.CallScreen) {
                status.text = self.getString(R.string.call_relay_not_configured)
            }
        }, 2200L)
        return root
    }
