package au.com.whiterabbit.secretsquirrels.ui
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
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


internal fun MainActivity.renderSaveCopy(): LinearLayout {
        return screenScaffold("Save a copy") { col ->
            val intro = Ui.card(this, 14)
            intro.addView(Ui.body(this, "Secret Squirrel has no cloud backup and no account recovery. Your messages are cached on this phone only. If you clear the app's storage, uninstall it, or lose/reset the phone, your chats are gone. You can save your own copy to a file whenever you like.", 14f))
            col.addView(intro)
            col.addView(Ui.sectionLabel(this, "Export options"))
            col.addView(exportCard("Chat history", "Save text messages as a readable file.") {
                suppressLockOnce = true
                exportChats.launch("secret-squirrel-chats.txt")
            })
            col.addView(exportCard("Photos and voice notes", "Save stored media as a ZIP archive.") {
                suppressLockOnce = true
                exportMedia.launch("secret-squirrel-media.zip")
            })
            col.addView(exportCard("Contacts", "Save your saved contacts as a vCard file.") {
                suppressLockOnce = true
                exportContacts.launch("secret-squirrel-contacts.vcf")
            })
            val warning = Ui.card(this, 14)
            warning.addView(Ui.text(this, "Saved copies are not protected by Secret Squirrel's encrypted vault. Anyone who gets the file can read it. Keep it private.", 13f, Color.rgb(154, 98, 22)))
            col.addView(warning)
            col.addView(Ui.muted(this, "There is no restore or import in v1. Keep this phone if you want to keep your #handle.", 12f))
        }
    }

internal fun MainActivity.exportCard(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        val card = Ui.card(this, 14).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        card.addView(Ui.body(this, title, 16f))
        card.addView(Ui.muted(this, subtitle, 12f))
        return card
    }

internal fun MainActivity.finishExport(kind: String, uri: Uri?) {
        if (uri == null) return
        purgeExpiredMessages()
        val snapshot = data
        io.execute {
            val ok = try {
                when (kind) {
                    "chats" -> writeTextToUri(uri, Exports.allChatsTranscript(snapshot))
                    "contacts" -> writeTextToUri(uri, Exports.contactsVCard(snapshot.contacts))
                    else -> MediaFiles.writeMediaZip(this, uri, snapshot) { store.readMedia(it) }
                }
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Ui.toast(this, if (ok) "Saved. Keep it private." else "Could not save that copy.")
                }
            }
        }
    }

internal fun MainActivity.writeTextToUri(uri: Uri, text: String) {
        val out = contentResolver.openOutputStream(uri) ?: throw IOException("no output stream")
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
        } finally {
            out.close()
        }
    }

internal fun MainActivity.renderDeleteIdentity(): LinearLayout {
        return screenScaffold("Delete identity") { col ->
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_shadow)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(130), dp(130)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            col.addView(Ui.heading(this, "Delete everything on this phone?", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "This erases your identity, keys, messages, photos, voice notes, files and settings from this phone. Secret Squirrel has no backup, no recovery and no server copy. Your contacts will not be able to reach this identity again, and the #handle cannot be reclaimed. Directory removal is attempted immediately; if the phone is offline or the directory cannot be reached, the profile expires automatically within 90 days.", 14f))
            val ack = CheckBox(this).apply {
                text = self.getString(R.string.delete_ack)
                textSize = 14f
                setTextColor(Ui.color(self, R.color.ss_text))
                minimumHeight = dp(48)
            }
            col.addView(ack)
            val button = MaterialButton(this).apply {
                text = self.getString(R.string.delete_identity_button)
                isAllCaps = false
                textSize = 16f
                typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(184, 59, 50))
                cornerRadius = dp(24)
                minimumHeight = dp(48)
                insetTop = 0
                insetBottom = 0
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                setOnClickListener {
                    if (!ack.isChecked) {
                        Ui.toast(self, "Tick the acknowledgement first.")
                        return@setOnClickListener
                    }
                    Ui.confirm(
                        self,
                        "Delete identity?",
                        "This permanently deletes your identity, keys and all chats on this phone. It cannot be undone.",
                        "Delete everything"
                    ) {
                        beginIdentityDeletion { outcome ->
                            Ui.alert(
                                self,
                                if (outcome.wipe.success) "Identity deleted" else "Deletion incomplete",
                                LocalDeletionMessages.complete(outcome)
                            )
                        }
                    }
                }
            }
            col.addView(button)
            col.addView(Ui.secondaryButton(this, "Cancel") { goBack() })
            col.addView(Ui.muted(this, "Any files you saved or exported separately are not touched.", 12f).apply {
                setPadding(0, dp(10), 0, 0)
            })
        }
    }

internal fun MainActivity.renderSecurityExplainer(): LinearLayout {
        return screenScaffold("How Secret Squirrel protects you") { col ->
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_vix)
                contentDescription = "Vix the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            val sections = listOf(
                "Locked on your phone" to "Your messages, photos and voice notes are encrypted on your device before they are stored on this phone. Your local history is encrypted at rest with keys held in Android Keystore.",
                "Only you can read your local vault" to "Your vault keys stay in Android Keystore on this phone. Encrypted text messages are protected end-to-end with OpenMLS between Secret Squirrel users. This is an early 0.3.x build with one encrypted contact per identity; no independent security review has been completed, so do not treat it as equivalent to an audited messenger.",
                "We do not keep a copy" to "The relay holds an encrypted envelope only until acknowledged or its 7-day expiry, then deletes it. There is no server-side chat history, no contact upload and no advertising profile. In 0.3.2+ an opaque Google Firebase Cloud Messaging push token is mapped to your handle for content-free wake delivery only.",
                "No recovery or cloud backup" to "Your identity and messages are cached encrypted on this phone only. If you clear Secret Squirrel's storage in Android settings, uninstall the app, or lose or reset the phone, your chats are gone; we cannot reset or restore them. You can save your own copy of chats, media or contacts from Settings — saved files are no longer protected by Secret Squirrel.",
                "Optional phone and email" to "No phone number or email is needed. If you add them in Edit profile they stay encrypted on this phone; the directory stores only a keyed lookup hash and only when you turn on that discovery switch, which is off by default.",
                "People search" to "The Secret Squirrel directory lets you find people by exact #handle, or by display name, phone or email only when they turned that discovery switch on. Registration stores your handle, public key fingerprint and only the fields you chose to share; searches and raw phone or email values are not logged or stored by the directory, and inactive profiles expire automatically. Results carry a self-signed identity card that your phone verifies, with distinct labels: Unverified identity, Signed profile, Verified contact, and Identity changed — verification required. Discoverable nearby returns only a one-time random ID until you approve a reveal request; the approved reveal is encrypted and signed in v3 and stays on the local network.",
                "Reporting abuse" to "We do not record chats. If you report someone, your app saves the report and a one-sided conversation snapshot on this phone and blocks the contact locally. In 0.3.2+ the block list is synced to the relay so blocked accounts cannot send new encrypted envelopes to you after the next sync. Report transmission, server-side reports and IP restrictions are not connected in this build, so the report and snapshot stay on this phone. We do not scan chats.",
                "Calls and voice notes" to "Voice notes are encrypted on this phone like messages. App-to-app end-to-end encrypted calls are planned for a future release and are never recorded by Secret Squirrel; the relay and peer-to-peer calling are not connected yet.",
                "What encryption does not hide" to "Encrypted content does not hide basic connection metadata such as when you are online, ciphertext size and timing, or the IP address used to reach the relay; the relay processes IPs in memory for rate limiting only and does not write request logs. In 0.3.2+ Google Firebase Cloud Messaging receives your opaque push token and push delivery metadata to wake the app; push payloads contain only a generic wake signal.",
                "Verify who you are talking to" to "Compare the safety number or QR code out of band before sharing anything private. A display name alone is not proof of who someone is.",
                "Certificate pinning" to "Directory and relay connections use HTTPS to ${CertificatePinner.RELAY_PIN_SET.domains.joinToString(" and ")} (including secret.comsend.com.au) and enforce the built-in SPKI pins (${CertificatePinner.RELAY_PIN_SET.pins.size} pins: ${CertificatePinner.RELAY_PIN_SET.pins.joinToString("; ") { it.label }}) fail-closed: a mismatch, or any connection after 31 December 2027 until the pin set is rotated, is refused. Calls, encrypted attachments and report transmission are not connected yet.",
            )
            for ((title, body) in sections) {
                val card = Ui.card(this, 14)
                card.addView(Ui.heading(this, title, 17f))
                card.addView(Ui.body(this, body, 14f).apply { setPadding(0, dp(5), 0, 0) })
                col.addView(card)
            }
            col.addView(Ui.muted(this, "This 0.3.x build connects the Secret Squirrel directory and encrypted one-to-one text relay. Blocks are synced to the relay in 0.3.2; calls, encrypted attachments, report transmission, server-side reports/IP restrictions and multiple encrypted contacts are not connected yet.", 12f))
        }
    }

    /** Draws the encrypted uploaded photo if present, otherwise the selected mascot. */
internal fun MainActivity.avatarView(avatarKey: String, avatarMediaId: String, sizeDp: Int, description: String): ImageView {
        if (avatarMediaId.isNotBlank()) {
            val bmp = if (avatarBitmapCache.containsKey(avatarMediaId)) {
                avatarBitmapCache[avatarMediaId]
            } else {
                val decoded = try {
                    store.readMedia(avatarMediaId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                } catch (e: Exception) {
                    null
                }
                if (decoded != null) avatarBitmapCache[avatarMediaId] = decoded
                decoded
            }
            if (bmp != null) return Ui.avatarPhoto(this, bmp, sizeDp, description)
        }
        return Ui.avatar(this, avatarKey, sizeDp, description)
    }

internal fun MainActivity.launchAvatarPhotoPicker(target: String) {
        pendingAvatarTarget = target
        suppressLockOnce = true
        pickAvatar.launch(arrayOf("image/*"))
    }

internal fun MainActivity.setAvatarPhoto(target: String, mediaId: String) {
        when {
            target == "draft" -> {
                val old = draftAvatarMediaId
                draftAvatarMediaId = mediaId
                if (old.isNotBlank() && old != mediaId) store.deleteMedia(old)
                render()
            }
            target == "identity" -> {
                val old = data.identity.avatarMediaId
                data.identity.avatarMediaId = mediaId
                save()
                if (old.isNotBlank() && old != mediaId) store.deleteMedia(old)
                render()
            }
            target.startsWith("contact:") -> {
                val contact = data.contactById(target.removePrefix("contact:")) ?: return
                val old = contact.avatarMediaId
                contact.avatarMediaId = mediaId
                save()
                if (old.isNotBlank() && old != mediaId) store.deleteMedia(old)
                render()
            }
        }
    }

internal fun MainActivity.setMascotAvatar(target: String, key: String) {
        when {
            target == "draft" -> {
                val old = draftAvatarMediaId
                draftAvatar = key
                draftAvatarMediaId = ""
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target == "identity" -> {
                val old = data.identity.avatarMediaId
                data.identity.avatar = key
                data.identity.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target.startsWith("contact:") -> {
                val contact = data.contactById(target.removePrefix("contact:")) ?: return
                val old = contact.avatarMediaId
                contact.avatar = key
                contact.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
        }
    }

internal fun MainActivity.removeAvatarPhoto(target: String) {
        when {
            target == "draft" -> {
                val old = draftAvatarMediaId
                draftAvatarMediaId = ""
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target == "identity" -> {
                val old = data.identity.avatarMediaId
                data.identity.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
            target.startsWith("contact:") -> {
                val contact = data.contactById(target.removePrefix("contact:")) ?: return
                val old = contact.avatarMediaId
                contact.avatarMediaId = ""
                save()
                if (old.isNotBlank()) store.deleteMedia(old)
                render()
            }
        }
    }
