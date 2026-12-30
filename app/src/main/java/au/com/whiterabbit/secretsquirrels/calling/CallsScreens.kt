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
import au.com.whiterabbit.secretsquirrels.ui.Appearance
import au.com.whiterabbit.secretsquirrels.ui.CharacterStyle
import au.com.whiterabbit.secretsquirrels.ui.sticker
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
        bar.addView(Ui.title(this, "Calls", 34f).apply {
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
            val full = Appearance.current(this) == Appearance.FULL
            val image = ImageView(this).apply {
                setImageResource(if (full) R.drawable.ss_chatter else R.drawable.ss_dash)
                contentDescription = if (full) "Chatter" else "Dash the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(Ui.landscape(this, image, 190, if (full) R.drawable.ss_surf else R.drawable.ss_highlands))
            col.addView(Ui.heading(this, "No calls yet", 25f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(14), 0, dp(6))
            })
            col.addView(Ui.body(this, "Voice, video and screen sharing, encrypted from phone to phone. Secret Squirrel never records calls.", 14f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 10))
            col.addView(Ui.primaryButton(this, "Start a call") { pickContactForCall(video = false) })
        } else {
            col.addView(Ui.muted(this, "Call history stays on this phone only. Calls are never recorded.", 13f))
            val outcomes = data.chats.asSequence().flatMap { chat ->
                chat.messages.asSequence().filter { it.kind == MsgKind.CALL }
                    .map { (chat.contactId to it.id) to it.text }
            }.toMap()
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
                val direction = if (call.outgoing) "Outgoing" else "Incoming"
                val detail = if (call.durationSeconds > 0) {
                    callName(call.kind == "video") + " · " + Formatting.duration(call.durationSeconds)
                } else {
                    // Missing duration alone never proves a missed call.
                    outcomes[call.contactId to call.id]?.takeIf { it.isNotBlank() } ?: callName(call.kind == "video")
                }
                info.addView(Ui.muted(this, "$direction · $detail", 13f))
                row.addView(info)
                if (Appearance.current(this) == Appearance.FULL) {
                    row.addView(CharacterStyle.call(call.kind == "video").sticker(this, 32))
                }
                row.addView(Ui.muted(this, Formatting.timestamp(call.timestamp), 12f))
                card.addView(row)
                col.addView(card)
            }
            col.addView(Ui.spacer(this, 10))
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
        val contacts = data.contacts.filter { !it.blocked && !it.isComsend() && it.handle.isNotBlank() }
        if (contacts.isEmpty()) {
            Ui.alert(this, "No one to call", "All saved contacts are blocked.")
            return
        }
        val labels = contacts.map { it.label() }.toTypedArray()
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (video) "Video call" else "Voice call")
            .setItems(labels) { _, which -> startCall(contacts[which], video) }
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
        Calls.blockedReason(this)?.let { reason ->
            Ui.alert(this, "Can't call right now", reason)
            return
        }
        if (ContactPolicy.askBeforeSending(contact)) {
            askIfStillThem(contact) { startCall(contact, video) }
            return
        }
        val wanted = listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA.takeIf { video })
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) {
            pendingCall = contact.id to video
            suppressLockOnce = true
            callPermissions.launch(wanted.toTypedArray())
            return
        }
        placeCall(contact, video)
    }

/** The user has answered Android's questions about the microphone and camera. */
internal fun MainActivity.callPermissionsAnswered() {
        val (contactId, video) = pendingCall ?: return
        pendingCall = null
        val contact = data.contactById(contactId) ?: return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Ui.toast(this, "The microphone is needed for calls.")
            return
        }
        // Without the camera it is still a perfectly good voice call.
        val camera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        placeCall(contact, video && camera)
    }

private fun MainActivity.placeCall(contact: Contact, video: Boolean) {
        updateSecureSync()
        if (Calls.start(this, contact.handle, contact.label(), video)) {
            startActivity(CallActivity.intent(this, answer = false))
        }
    }

// ---------------------------------------------------------------- the history

/** A step of a call reached the open app. Returns true if the chat changed. */
internal fun MainActivity.callArrived(contact: Contact, chat: Chat, signal: CallSignal): Boolean {
        Calls.remember(contact.handle, contact.label())
        val mayRing = !contact.blocked && !chat.muted && isConnectionAllowed(contact) &&
            !ContactPolicy.askBeforeSending(contact)
        Calls.arrived(this, contact.handle, signal, mayRing)
        if (signal.step != CallSignal.Step.OFFER) return false
        if (chat.messages.any { it.kind == MsgKind.CALL && it.id == signal.callId }) return false
        // Written down as missed until the call itself says otherwise.
        addCall(chat, contact, signal.callId, signal.video, outgoing = false, "Missed ${callName(signal.video)}", signal.at)
        return true
    }

internal fun MainActivity.recordFinishedCalls() {
        if (!sessionUnlocked || !hasIdentity) return
        val results = Calls.takeResults()
        if (results.isEmpty()) return
        for (result in results) {
            val contact = data.contacts.firstOrNull { it.handle.equals(result.info.peer, ignoreCase = true) } ?: continue
            val chat = data.chatForContact(contact.id) ?: continue
            val words = describe(result)
            val known = chat.messages.firstOrNull { it.kind == MsgKind.CALL && it.id == result.info.id }
            if (known != null) {
                known.text = words
            } else {
                addCall(chat, contact, result.info.id, result.info.video, result.info.outgoing, words, System.currentTimeMillis())
            }
            data.calls.firstOrNull { it.id == result.info.id }?.durationSeconds = result.seconds
        }
        save()
        if ((current is Dest.ChatScreen || current is Dest.Chats || current is Dest.Calls) && !userIsTyping()) render()
    }

private fun MainActivity.addCall(
    chat: Chat,
    contact: Contact,
    callId: String,
    video: Boolean,
    outgoing: Boolean,
    words: String,
    at: Long
) {
        chat.messages.add(Message(id = callId, kind = MsgKind.CALL, text = words, outgoing = outgoing, timestamp = at, state = "local"))
        chat.updatedAt = System.currentTimeMillis()
        if (data.calls.none { it.id == callId }) {
            data.calls.add(CallEntry(callId, contact.id, if (video) "video" else "voice", outgoing, 0, at))
        }
    }

private fun callName(video: Boolean) = if (video) "video call" else "voice call"

private fun describe(result: FinishedCall): String {
        val name = callName(result.info.video)
        return when {
            result.seconds > 0 || result.info.connectedAt > 0 ->
                "${name.replaceFirstChar(Char::uppercase)}, ${Formatting.duration(result.seconds)}"
            result.end == CallEnd.MISSED -> "Missed $name"
            result.end == CallEnd.DECLINED && !result.info.outgoing -> "You declined a $name"
            result.end == CallEnd.DECLINED -> "Declined $name"
            result.end == CallEnd.BUSY -> "They were on another call"
            result.end == CallEnd.NO_ANSWER -> "No answer to your $name"
            result.end == CallEnd.FAILED -> "The $name could not connect"
            else -> "Cancelled $name"
        }
    }
