package au.com.whiterabbit.secretsquirrels.ui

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
                    else -> writeMediaZip(uri, snapshot)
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
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

internal fun MainActivity.writeMediaZip(uri: Uri, snapshot: VaultData) {
        val out = contentResolver.openOutputStream(uri) ?: throw IOException("no output stream")
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(
                ("Secret Squirrel media export\n" +
                    "Saved: ${Formatting.fullTimestamp(System.currentTimeMillis())}\n" +
                    "These files are not protected by Secret Squirrel's encryption.\n").toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()
            val index = StringBuilder()
            index.append("Secret Squirrel media index\n\n")
            var count = 0
            for (chat in snapshot.chats) {
                val contact = snapshot.contactById(chat.contactId)
                for (m in chat.messages) {
                    if (m.mediaId.isBlank()) continue
                    val bytes = store.readMedia(m.mediaId) ?: continue
                    val ext = when {
                        m.fileName.contains('.') -> m.fileName.substringAfterLast('.').take(8).filter { it.isLetterOrDigit() }
                        m.kind == MsgKind.VOICE && m.mime == MainActivity.VOICE_MIME -> "aac"
                        m.kind == MsgKind.VOICE -> "m4a"
                        m.kind == MsgKind.PHOTO -> "jpg"
                        else -> "bin"
                    }.ifBlank { "bin" }
                    val safeContact = (contact?.handle ?: "unknown").removePrefix("#").replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    val entryName = "media/${safeContact}_${m.timestamp}_${m.id.take(8)}.$ext"
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(bytes)
                    zip.closeEntry()
                    index.append("$entryName | ${m.kind} | ${contact?.label() ?: "Unknown"} | ${Formatting.fullTimestamp(m.timestamp)}\n")
                    count++
                }
            }
            zip.putNextEntry(ZipEntry("media-index.txt"))
            zip.write(index.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (count == 0) {
                zip.putNextEntry(ZipEntry("media/EMPTY.txt"))
                zip.write("No stored media found on this phone.\n".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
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
                "Only you can read your local vault" to "Your vault keys stay in Android Keystore on this phone. End-to-end encrypted messaging is planned for the future 0.3.0 transport; the message relay is not connected in 0.2.8, so do not treat this preview as an operational E2EE messenger or Signal-equivalent security.",
                "We do not keep a copy" to "The message relay is not connected in this preview. When it is added, it will hold an encrypted message only until delivery or its short expiry passes, then delete it. There is no server-side chat history, no contact upload and no advertising profile.",
                "No recovery or cloud backup" to "Your identity and messages are cached encrypted on this phone only. If you clear Secret Squirrel's storage in Android settings, uninstall the app, or lose or reset the phone, your chats are gone; we cannot reset or restore them. You can save your own copy of chats, media or contacts from Settings — saved files are no longer protected by Secret Squirrel.",
                "Optional phone and email" to "No phone number or email is needed. If you add them in Edit profile they stay encrypted on this phone; the directory stores only a keyed lookup hash and only when you turn on that discovery switch, which is off by default.",
                "People search" to "The Secret Squirrel directory lets you find people by exact #handle, or by display name, phone or email only when they turned that discovery switch on. Registration stores your handle, public key fingerprint and only the fields you chose to share; searches and raw phone or email values are not logged or stored by the directory, and inactive profiles expire automatically. Results carry a self-signed identity card that your phone verifies, with distinct labels: Unverified identity, Signed profile, Verified contact, and Identity changed — verification required. Discoverable nearby returns only a one-time random ID until you approve a reveal request; the approved reveal is encrypted and signed in v3 and stays on the local network.",
                "Reporting abuse" to "We do not record chats. If you report someone, your app collects the conversation you have with them on this phone — messages, media and call events still stored — and stores a local report. Report transmission is not connected in this preview, so nothing is sent yet and no IP is recorded. Blocking without a report stays on your phone. We do not scan chats.",
                "Calls and voice notes" to "Voice notes are encrypted on this phone like messages. App-to-app end-to-end encrypted calls are planned for a future release and are never recorded by Secret Squirrel; the relay and peer-to-peer calling are not connected yet.",
                "What encryption does not hide" to "When the encrypted transport is connected, encrypted content will not hide basic connection metadata such as when you are online or the IP address used to connect. The only server-side collection now is people-search directory data described above; the relay is not connected. A reported account's IP will be recorded only with a report and used for the block restriction.",
                "Verify who you are talking to" to "Compare the safety number or QR code out of band before sharing anything private. A display name alone is not proof of who someone is.",
                "Certificate pinning" to "Directory lookups use HTTPS to ${CertificatePinner.RELAY_PIN_SET.domains.joinToString(" and ")} and enforce the built-in SPKI pins (${CertificatePinner.RELAY_PIN_SET.pins.size} pins: ${CertificatePinner.RELAY_PIN_SET.pins.joinToString("; ") { it.label }}) fail-closed: a mismatch, or any connection after 31 December 2027 until the pin set is rotated, is refused. This is CA-root pinning until a dedicated relay endpoint exists. The message relay and calls are not connected yet."
            )
            for ((title, body) in sections) {
                val card = Ui.card(this, 14)
                card.addView(Ui.heading(this, title, 17f))
                card.addView(Ui.body(this, body, 14f).apply { setPadding(0, dp(5), 0, 0) })
                col.addView(card)
            }
            col.addView(Ui.muted(this, "This build is a local-first preview. The Secret Squirrel directory is connected for people search; the message relay and peer-to-peer calls are not connected yet.", 12f))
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

    /** Decodes, orients, centre-crops to a square 512 px and re-encodes as JPEG, stripping metadata. */
internal fun MainActivity.prepareAvatarPhoto(uri: Uri): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (bounds.outWidth.toLong() * bounds.outHeight.toLong() > 100_000_000L) return null
            var sample = 1
            while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
            val decoded = contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val orientation = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (e: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }
            val oriented = if (orientation == ExifInterface.ORIENTATION_NORMAL) decoded
            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            val side = minOf(oriented.width, oriented.height)
            if (side <= 0) return null
            val cropped = Bitmap.createBitmap(oriented, (oriented.width - side) / 2, (oriented.height - side) / 2, side, side)
            val scaled = cropped.scale(512, 512)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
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
