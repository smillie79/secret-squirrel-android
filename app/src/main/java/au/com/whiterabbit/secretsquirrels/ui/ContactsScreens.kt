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


    /** Trust terminology kept distinct across every contact/messaging screen. */
internal fun MainActivity.contactTrustLabel(c: Contact): String = when {
        c.isComsend() -> ComsendDisclosure.TITLE
        c.keyChanged -> "Identity changed — verification required"
        c.verified -> "Verified contact"
        c.profileSigned -> "Signed profile"
        else -> "Unverified identity"
    }

internal fun MainActivity.contactTrustColor(c: Contact): Int = when {
        c.isComsend() || c.keyChanged -> Ui.color(this, R.color.ss_warning)
        c.verified -> Ui.color(this, R.color.ss_outgoing)
        else -> Ui.color(this, R.color.ss_secondary)
    }

internal fun MainActivity.contactRow(c: Contact): LinearLayout {
        val card = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openContactDestination(c) }
        }
        val row = Ui.row(this)
        row.addView(avatarView(c.avatar, c.avatarMediaId, 42, "${c.label()} avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(Ui.text(this, c.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
        if (c.verified && !c.keyChanged) {
            nameRow.addView(Ui.icon(this, R.drawable.ss_shield, "Verified contact", 14, Ui.color(this, R.color.ss_outgoing)).apply {
                setPadding(dp(5), 0, 0, 0)
            })
        }
        info.addView(nameRow)
        if (c.isComsend()) {
            info.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true))
        } else {
            if (c.handle.isNotBlank() && c.handle != c.label()) {
                info.addView(Ui.muted(this, c.handle, 12f))
            }
            info.addView(Ui.text(this, contactTrustLabel(c), 11f, contactTrustColor(c), bold = c.verified || c.keyChanged))
        }
        when {
            c.invited -> info.addView(Ui.text(this, "Invited", 11f, Ui.color(this, R.color.ss_outgoing), bold = true))
            c.isFriend -> info.addView(Ui.muted(this, "Friend", 11f))
            data.settings.friendsOnly && !c.blocked ->
                info.addView(Ui.text(this, "Friends only · can't connect", 11f, Ui.color(this, R.color.ss_warning), bold = true))
        }
        row.addView(info)
        if (c.blocked) row.addView(Ui.muted(this, "Blocked", 12f))
        card.addView(row)
        return card
    }

internal fun MainActivity.openChat(chatId: String) {
        val chat = data.chatById(chatId) ?: return
        val contact = data.contactById(chat.contactId)
        if (contact != null && contact.isComsend() && !contact.comsendWarningAcknowledged) {
            confirmComsendMixedChat {
                contact.comsendWarningAcknowledged = true
                save()
                openChat(chatId)
            }
            return
        }
        backStack.clear()
        backStack.addLast(Dest.Chats)
        current = Dest.ChatScreen(chatId)
        render()
        syncOnChatOpen(chatId)
    }

internal fun MainActivity.openContactDestination(contact: Contact) {
        if (contact.blocked) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (!isConnectionAllowed(contact)) {
            promptFriendsOnly(contact) { openContactDestination(contact) }
            return
        }
        val chat = data.chatForContact(contact.id)
        if (chat != null && contact.firstContactDone) {
            openChat(chat.id)
        } else {
            navigate(Dest.FirstContact(contact.id))
        }
    }

internal fun MainActivity.renderInvite(): LinearLayout {
        val grant = activeInviteGrant()
        val link = inviteLinkFor(grant)
        val expiry = java.text.SimpleDateFormat("d MMM yyyy, h:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(grant.expiresAt))
        return screenScaffold("Invite") { col ->
            val shareCard = Ui.card(this, 16)
            shareCard.addView(Ui.sectionLabel(this, "Share your invite"))
            shareCard.addView(Ui.text(this, data.identity.handle, 26f, Ui.color(this, R.color.ss_outgoing), bold = true))
            shareCard.addView(Ui.muted(this, "Fingerprint: " + (data.identity.fingerprint.take(24).ifBlank { "not available" }), 12f).apply {
                setPadding(0, dp(6), 0, dp(4))
            })
            shareCard.addView(Ui.muted(this, "This invite link works until $expiry. Anyone who accepts it can connect with you even while Friends only is on. Revoke it any time to cancel the link.", 12f))
            shareCard.addView(qrView(link, "Your invite code"))
            shareCard.addView(Ui.muted(this, "In person? Let them scan this code from their Invite screen.", 12f))
            shareCard.addView(Ui.primaryButton(this, "Share invite") { shareInvite() })
            shareCard.addView(Ui.secondaryButton(this, "Copy invite link") { copySensitive("Secret Squirrel invite", link) })
            shareCard.addView(Ui.textButton(this, "Copy #handle") { copySensitive("Secret Squirrel handle", data.identity.handle) })
            shareCard.addView(Ui.textButton(this, "Revoke & create new invite") { revokeAndReplaceInvite() })
            col.addView(shareCard)

            val addCard = Ui.card(this, 16)
            addCard.addView(Ui.heading(this, "Find someone", 18f))
            addCard.addView(Ui.body(this, "Search by exact #handle, phone or email; try a name if they turned on name discovery; or paste an invite link.", 14f))
            addCard.addView(Ui.primaryButton(this, "Find someone") { navigate(Dest.Search) })
            addCard.addView(Ui.secondaryButton(this, "Paste invite link") { showPasteInviteDialog() })
            addCard.addView(Ui.secondaryButton(this, "Scan a code") { startCodeScan() })
            col.addView(addCard)

            col.addView(Ui.muted(this, "Your #handle is unique and permanent in v1. There is no account recovery. Your display name can be anything; people should verify your safety number before sharing anything private.", 12f))
        }
    }

internal fun MainActivity.shareInvite() {
        val link = inviteLinkFor(activeInviteGrant())
        val text = buildString {
            append("Chat with me on Secret Squirrel.\n")
            append("My handle: ${data.identity.handle}\n")
            if (data.identity.displayName.isNotBlank()) append("Name: ${data.identity.displayName}\n")
            append("Invite: $link")
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, "Secret Squirrel invite")
        }
        suppressLockOnce = true
        startActivity(Intent.createChooser(send, "Share invite"))
    }

internal fun MainActivity.showPasteInviteDialog() {
        val input = Ui.editText(this, "ss://invite?... or #handle")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Paste invite link")
            .setView(wrap)
            .setPositiveButton("Open") { _, _ ->
                val invite = Invites.parse(input.text.toString())
                if (invite == null) {
                    Ui.toast(this, "That invite does not look right.")
                } else if (invite.token.isNotBlank() && invite.isExpired()) {
                    Ui.toast(this, "That invite has expired. Ask for a new invite link.")
                } else {
                    openInviteContact(invite) { contact ->
                        navigate(Dest.FirstContact(contact.id))
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

    /**
     * Open an invite contact. If the invite names a known handle with a different key,
     * require explicit confirmation before replacing the saved fingerprint; never
     * silently upgrade an attacker-supplied key.
     */
internal fun MainActivity.openInviteContact(invite: Invite, onOpen: (Contact) -> Unit) {
        val existing = data.contacts.firstOrNull { it.handle.equals(invite.handle, ignoreCase = true) }
        if (existing != null && ContactPolicy.changesSavedKey(existing, invite.fingerprint)) {
            Ui.confirm(
                this,
                "Identity changed — verification required",
                "This invite presents a different identity key for ${invite.handle}. Only continue if they reinstalled or replaced their phone. The contact will be marked as needing safety-number verification.",
                "Replace key and continue"
            ) {
                onOpen(findOrCreateContact(invite))
            }
            return
        }
        onOpen(findOrCreateContact(invite))
    }

internal fun MainActivity.findOrCreateContact(invite: Invite): Contact {
        val existing = data.contacts.firstOrNull { it.handle.equals(invite.handle, ignoreCase = true) }
        if (existing != null) {
            if (invite.fingerprint.isNotBlank()) {
                val same = existing.fingerprint.equals(invite.fingerprint, ignoreCase = true)
                ContactPolicy.applyFingerprint(
                    existing,
                    invite.fingerprint,
                    profileSigned = if (same) existing.profileSigned else false
                )
            }
            if (!existing.isFriend) existing.invited = true
            save()
            return existing
        }
        val contact = ContactPolicy.newDiscoveredContact(
            handle = invite.handle,
            displayName = "",
            avatar = "ss_pip",
            fingerprint = invite.fingerprint,
            discoveredVia = "invite",
            invited = true
        )
        data.contacts.add(contact)
        save()
        return contact
    }

internal fun MainActivity.renderFirstContact(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("New contact") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        return screenScaffold("New contact") { col ->
            val avatar = avatarView(contact.avatar, contact.avatarMediaId, 120, "${contact.label()} avatar")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
            col.addView(avatar)
            col.addView(Ui.heading(this, contact.label(), 23f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(12), 0, 0)
            })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                col.addView(Ui.text(this, contact.handle, 17f, Ui.color(this, R.color.ss_outgoing), bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(4), 0, dp(8))
                })
            } else {
                col.addView(Ui.spacer(this, 6))
            }
            val pillText = contactTrustLabel(contact)
            val pillColor = contactTrustColor(contact)
            col.addView(Ui.text(this, pillText, 12f, pillColor, bold = true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = Ui.round(self, Ui.color(self, R.color.ss_incoming), 12)
            })
            col.addView(Ui.spacer(this, 14))
            val idCard = Ui.card(this, 14)
            val firstContactSafety = safetyNumberFor(contact)
            if (contact.isComsend()) {
                idCard.addView(Ui.sectionLabel(this, "Comsend mixed chat"))
                idCard.addView(Ui.body(this, ComsendDisclosure.WARNING, 15f))
                idCard.addView(Ui.muted(this, ComsendDisclosure.WITHHELD, 12f))
                idCard.addView(Ui.muted(this, "What you send can identify you. Your #handle is the same across chats, and the Comsend bridge sees network details needed to deliver messages.", 12f))
                col.addView(idCard)
            } else {
                idCard.addView(Ui.sectionLabel(this, "Identity"))
                if (firstContactSafety != null) {
                    idCard.addView(Ui.body(this, SafetyNumbers.grouped(firstContactSafety), 16f))
                    idCard.addView(Ui.muted(this, "Safety number — compare it with ${contact.label()} in person or on a call you already trust.", 12f))
                } else {
                    idCard.addView(Ui.body(this, "No key fingerprint yet", 15f))
                    idCard.addView(Ui.muted(this, "No key fingerprint was shared for this contact. Ask them for their invite link or QR code, or verify the safety number once the relay is connected.", 12f))
                }
                col.addView(idCard)
                val warn = Ui.card(this, 14)
                warn.addView(Ui.body(this, "Anyone can use any name. Check the #handle and verify the safety number before sharing anything private.", 14f))
                col.addView(warn)
            }
            if (data.settings.friendsOnly && !contact.isFriend && !contact.invited) {
                val friendsCard = Ui.card(this, 14)
                friendsCard.addView(Ui.heading(this, "Friends only", 17f))
                friendsCard.addView(Ui.body(this, "${contact.label()} cannot start a chat or call with you until you add them as a friend or they come through your invite.", 14f))
                col.addView(friendsCard)
                col.addView(Ui.primaryButton(this, "Add friend") {
                    contact.isFriend = true
                    save()
                    render()
                })
            } else {
                col.addView(Ui.primaryButton(this, if (contact.isComsend()) "Accept recorded Comsend chat" else "Start chat") {
                    openChatForContact(contact)
                })
                if (!contact.isComsend()) {
                    col.addView(Ui.secondaryButton(this, "Verify safety number") { navigate(Dest.Verify(contact.id)) })
                    if (contact.fingerprint.isBlank()) {
                        col.addView(Ui.secondaryButton(this, "Scan their code") { startCodeScan(contact.handle) })
                    }
                }
            }
            col.addView(Ui.textButton(this, "Friend settings") { navigate(Dest.ContactSettings(contact.id)) })
            col.addView(Ui.textButton(this, "Cancel") { goBack() })
        }
    }

internal fun MainActivity.openChatForContact(contact: Contact) {
        if (contact.blocked) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (!isConnectionAllowed(contact)) {
            promptFriendsOnly(contact) { openChatForContact(contact) }
            return
        }
        if (contact.isComsend() && !contact.comsendWarningAcknowledged) {
            confirmComsendMixedChat {
                contact.comsendWarningAcknowledged = true
                save()
                openChatForContact(contact)
            }
            return
        }
        val chat = data.chatForContact(contact.id) ?: Chat(
            contactId = contact.id,
            disappearingSeconds = data.settings.defaultDisappearing
        ).also { data.chats.add(it) }
        contact.firstContactDone = true
        chat.updatedAt = System.currentTimeMillis()
        save()
        backStack.clear()
        backStack.addLast(Dest.Chats)
        current = Dest.ChatScreen(chat.id)
        render()
    }

internal fun MainActivity.renderContactSettings(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("Contact") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        val chat = data.chatForContact(contactId)
        return screenScaffold("Contact") { col ->
            val header = Ui.card(this, 16)
            header.addView(avatarView(contact.avatar, contact.avatarMediaId, 72, "${contact.label()} avatar").apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            })
            header.addView(Ui.heading(this, contact.label(), 21f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                header.addView(Ui.text(this, contact.handle, 15f, Ui.color(this, R.color.ss_outgoing), bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            }
            if (contact.isComsend()) {
                header.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(4), 0, 0)
                })
            }
            col.addView(header)
            val actions = Ui.row(this).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            }
            actions.addView(Ui.compactButton(this, "Voice call") { startCall(contact, false) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            })
            actions.addView(Ui.compactButton(this, "Video call") { startCall(contact, true) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4); marginEnd = dp(4) }
            })
            actions.addView(Ui.compactButton(this, if (contact.isComsend()) "Comsend" else "Verify") { navigate(Dest.Verify(contact.id)) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) }
            })
            col.addView(actions)
            val list = Ui.card(this, 8)
            list.addView(settingSwitchRow(
                "Friend",
                "Friends can always start a chat or call with you when Friends only is on.",
                contact.isFriend
            ) { checked ->
                contact.isFriend = checked
                save()
                render()
            })
            list.addView(settingRow("Disappearing messages", Formatting.disappearingLabel(chat?.disappearingSeconds ?: 0), null) {
                if (chat != null) {
                    chooseDisappearing(chat.disappearingSeconds) { seconds ->
                        chat.disappearingSeconds = seconds
                        chat.messages.add(Message(kind = MsgKind.SYSTEM, text = "Disappearing messages set to ${Formatting.disappearingLabel(seconds).lowercase()}.", outgoing = false, timestamp = System.currentTimeMillis()))
                        chat.updatedAt = System.currentTimeMillis()
                        save()
                        render()
                    }
                }
            })
            list.addView(settingSwitchRow("Mute notifications", "", chat?.muted == true) { checked ->
                chat?.muted = checked
                save()
            })
            list.addView(settingRow("Message notifications preview", Formatting.previewLabel(data.settings.previews), null) {
                choosePreview(data.settings.previews) { value ->
                    data.settings.previews = value
                    save()
                    render()
                }
            })
            list.addView(settingRow("Report abuse", "", null) { navigate(Dest.Report(contact.id)) })
            list.addView(settingRow(if (contact.blocked) "Unblock contact" else "Block contact", "", null) {
                if (contact.blocked) {
                    contact.blocked = false
                    save()
                    updateSecureSync()
                    render()
                } else {
                    Ui.confirm(
                        this,
                        "Block ${contact.label()}?",
                        "They cannot message or call you on this phone. The block is saved and synced to the relay so new encrypted envelopes from them are discarded after the next sync. Reports stay on this phone in this build.",
                        "Block"
                    ) {
                        contact.blocked = true
                        save()
                        updateSecureSync()
                        render()
                    }
                }
            })
            list.addView(settingRow("Delete conversation", "", null) {
                if (chat != null) Ui.confirm(this, "Delete conversation?", "This deletes the local copy on this phone only.", "Delete") {
                    deleteChat(chat.id)
                }
            })
            col.addView(list)
            col.addView(Ui.muted(this, "Blocking stays on your phone. Only a report sends your conversation for review and triggers a server-side block and IP restriction. Your local contact list never leaves this phone.", 12f))
        }
    }

internal fun MainActivity.renderVerify(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("Verify contact") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        return screenScaffold("Verify contact") { col ->
            val header = Ui.card(this, 16)
            header.addView(avatarView(contact.avatar, contact.avatarMediaId, 64, "${contact.label()} avatar").apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            })
            header.addView(Ui.heading(this, contact.label(), 20f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            })
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                header.addView(Ui.muted(this, contact.handle, 14f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            }
            col.addView(header)
            val safety = safetyNumberFor(contact)
            if (safety == null) {
                val card = Ui.card(this, 16)
                if (contact.isComsend()) {
                    card.addView(Ui.heading(this, ComsendDisclosure.TITLE, 17f))
                    card.addView(Ui.body(this, ComsendDisclosure.WARNING, 15f))
                    card.addView(Ui.muted(this, ComsendDisclosure.WITHHELD, 13f))
                } else {
                    card.addView(Ui.heading(this, "No safety number yet", 17f))
                    card.addView(Ui.body(this, if (SecureTextBridge.available) "Open Secret Squirrel with internet and send a message or sync to establish encrypted messaging, then compare the 60-digit safety number here before sharing anything private." else "Key exchange is not connected in this local build, so there is no fingerprint to compare. Verify the safety number once the relay is connected.", 14f))
                }
                col.addView(card)
            } else {
                val card = Ui.card(this, 16)
                card.addView(Ui.sectionLabel(this, "Safety number"))
                card.addView(Ui.text(this, SafetyNumbers.grouped(safety), 19f, Ui.color(this, R.color.ss_text), bold = true))
                if (contact.secureTextPaired) {
                    card.addView(Ui.muted(this, "Encrypted messaging · OpenMLS safety number", 12f).apply {
                        setPadding(0, dp(4), 0, 0)
                    })
                }
                card.addView(Ui.muted(this, "Compare this number with ${contact.label()} in person or over a channel you already trust. A display name alone is not proof of who someone is.", 12f).apply {
                    setPadding(0, dp(8), 0, 0)
                })
                val code = SafetyCode(safety, contact.secureTextPaired)
                card.addView(qrView(ScanCodes.encodeVerify(data.identity.handle, code), "Your verification code"))
                card.addView(Ui.muted(this, "Together in person? Both open this screen, then scan each other's code.", 12f))
                col.addView(card)
                val status = Ui.card(this, 14)
                val verifyState = when {
                    contact.keyChanged -> "Identity changed — verification required"
                    contact.verified -> "Verified contact"
                    contact.profileSigned -> "Signed profile · safety number not verified yet"
                    else -> "Unverified identity"
                }
                status.addView(Ui.body(this, verifyState, 15f))
                if (contact.keyChanged) {
                    status.addView(Ui.muted(this, "This key differs from the one previously saved. Compare the safety number in person or over a channel you already trust before marking it verified.", 12f))
                }
                if (contact.verified && !contact.keyChanged) {
                    status.addView(Ui.muted(this, "Independently verified contacts show a shield beside their name.", 12f))
                    status.addView(Ui.secondaryButton(this, "Remove verification") {
                        contact.verified = false
                        save()
                        render()
                    })
                } else {
                    status.addView(Ui.primaryButton(this, "Mark as verified") {
                        contact.verified = true
                        contact.keyChanged = false
                        save()
                        render()
                    })
                }
                col.addView(status)
            }
            if (!contact.isComsend()) {
                col.addView(Ui.secondaryButton(this, "Scan their code") { startCodeScan(contact.handle) })
            }
        }
    }

internal fun MainActivity.renderEditProfile(): LinearLayout {
        return screenScaffold("Edit profile") { col ->
            val avatar = avatarView(data.identity.avatar, data.identity.avatarMediaId, 96, "Your avatar")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(avatar)
            col.addView(Ui.textButton(this, "Change avatar") {
                showAvatarPicker(data.identity.avatar, data.identity.avatarMediaId, "identity")
            })
            col.addView(Ui.muted(this, "Display name (optional)", 12f))
            val nameField = Ui.editText(this, "Name or nickname", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40, data.identity.displayName)
            col.addView(nameField)
            col.addView(Ui.muted(this, "People you message see this. It does not have to be your real name and you can change it at any time. Display names are not unique.", 12f))
            val handleCard = Ui.card(this, 14)
            handleCard.addView(Ui.sectionLabel(this, "Your handle"))
            handleCard.addView(Ui.text(this, data.identity.handle, 22f, Ui.color(this, R.color.ss_outgoing), bold = true))
            handleCard.addView(Ui.muted(this, "Your handle is your permanent account address in v1. Share it or your QR code so people can find you.", 12f))
            handleCard.addView(Ui.compactButton(this, "Copy handle") { copySensitive("Secret Squirrel handle", data.identity.handle) }.apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            })
            col.addView(handleCard)
            col.addView(Ui.muted(this, "Phone number (optional)", 12f))
            val phoneField = Ui.editText(this, "+61 400 000 000", InputType.TYPE_CLASS_PHONE, 24, data.identity.phone)
            col.addView(phoneField)
            col.addView(Ui.muted(this, "Not used for login or recovery. Searchable only if you turn on Discoverable by phone in Settings. Remove it any time.", 12f))
            col.addView(Ui.muted(this, "Email address (optional)", 12f))
            val emailField = Ui.editText(this, "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254, data.identity.email)
            col.addView(emailField)
            col.addView(Ui.muted(this, "Used when you share an invite, or as a reply address for an abuse report. Searchable only if you turn on Discoverable by email in Settings. Never used for login or recovery.", 12f))
            col.addView(Ui.muted(this, "These details stay encrypted on this phone; other people cannot see them unless you turn on the matching discovery switch.", 12f).apply {
                setPadding(0, dp(6), 0, dp(6))
            })
            col.addView(Ui.primaryButton(this, "Save") {
                val name = nameField.text.toString().trim()
                val phone = phoneField.text.toString().trim()
                val email = emailField.text.toString().trim()
                val nameError = Handles.validateDisplayName(name)
                if (nameError != null) {
                    Ui.alert(this, "Check your display name", nameError)
                    return@primaryButton
                }
                if (!Handles.isValidPhone(phone)) {
                    Ui.alert(this, "Check your phone number", "Use digits, spaces, brackets or a leading plus sign (6 to 15 digits).")
                    return@primaryButton
                }
                if (!Handles.isValidEmail(email)) {
                    Ui.alert(this, "Check your email", "That email address does not look right.")
                    return@primaryButton
                }
                data.identity.displayName = name
                data.identity.phone = phone
                data.identity.email = email
                if (phone.isBlank()) data.settings.discoverPhone = false
                if (email.isBlank()) data.settings.discoverEmail = false
                save()
                syncDirectoryProfile()
                Ui.toast(this, "Profile saved.")
                goBack()
            })
            col.addView(Ui.secondaryButton(this, "Share my handle") { shareInvite() })
        }
    }

internal fun MainActivity.showAvatarPicker(currentKey: String, currentMediaId: String, target: String) {
        val keys = Ui.AVATAR_KEYS
        val labels = (keys.map { Ui.avatarLabel(it) } +
            listOf("Upload a photo") +
            if (currentMediaId.isNotBlank()) listOf("Remove photo") else emptyList()).toTypedArray()
        val checked = if (currentMediaId.isNotBlank()) keys.size else keys.indexOf(currentKey).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Choose avatar")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                when {
                    which < keys.size -> setMascotAvatar(target, keys[which])
                    which == keys.size -> launchAvatarPhotoPicker(target)
                    else -> removeAvatarPhoto(target)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.renderContacts(): LinearLayout {
        return screenScaffold("Contacts") { col ->
            val info = Ui.card(this, 14)
            info.addView(Ui.body(this, "Saved only on this phone and encrypted. Secret Squirrel never uploads your contact list. Add someone by #handle, phone number or email.", 13f))
            if (data.settings.friendsOnly) {
                info.addView(Ui.muted(this, "Friends only is on: only friends and people you've invited can connect with you.", 12f).apply {
                    setPadding(0, dp(6), 0, 0)
                })
            }
            col.addView(info)
            if (data.contacts.isEmpty()) {
                col.addView(Ui.spacer(this, 16))
                col.addView(Ui.heading(this, "No saved contacts yet", 19f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.body(this, "This is your private address book — nobody else can see it.", 14f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            } else {
                col.addView(Ui.sectionLabel(this, "Saved contacts"))
                for (c in data.contacts.sortedBy { it.label().lowercase() }) {
                    val card = contactRow(c)
                    card.setOnLongClickListener {
                        showContactMenu(c)
                        true
                    }
                    col.addView(card)
                }
            }
            col.addView(Ui.primaryButton(this, "Add contact") { navigate(Dest.ContactEdit(null)) })
            col.addView(Ui.textButton(this, "Find someone") { navigate(Dest.Search) })
        }
    }

internal fun MainActivity.showContactMenu(contact: Contact) {
        val options = arrayOf("Contact settings", "Edit contact", "Delete saved contact")
        val dialog = AlertDialog.Builder(this)
            .setTitle(contact.label())
            .setItems(options) { _, which ->
                when (which) {
                    0 -> navigate(Dest.ContactSettings(contact.id))
                    1 -> navigate(Dest.ContactEdit(contact.id))
                    2 -> Ui.confirm(this, "Delete saved contact?", "This removes the contact from this phone. If a conversation exists, it will be deleted too.", "Delete") {
                        val handle = data.identity.handle
                        val appContext = applicationContext
                        val peerHandle = contact.handle
                        val chat = data.chatForContact(contact.id)
                        if (chat != null) deleteChat(chat.id, navigate = false)
                        if (contact.avatarMediaId.isNotBlank()) store.deleteMedia(contact.avatarMediaId)
                        data.contacts.remove(contact)
                        save()
                        if (SecureTextBridge.available && handle.isNotBlank() && peerHandle.isNotBlank()) {
                            io.execute {
                                SecureTextBridge.dropConversationKeys(appContext, handle, peerHandle, "")
                            }
                        }
                        updateSecureSync()
                        render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.renderContactEdit(contactId: String?): LinearLayout {
        val existing = contactId?.let { data.contactById(it) }
        return screenScaffold(if (existing == null) "New contact" else "Edit contact") { col ->
            if (existing != null) {
                val avatar = avatarView(existing.avatar, existing.avatarMediaId, 88, "${existing.label()} avatar")
                avatar.layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)).apply { gravity = Gravity.CENTER_HORIZONTAL }
                col.addView(avatar)
                col.addView(Ui.textButton(this, "Change contact photo") {
                    showAvatarPicker(existing.avatar, existing.avatarMediaId, "contact:${existing.id}")
                })
            }
            col.addView(Ui.muted(this, "Name or nickname (optional)", 12f))
            val nameField = Ui.editText(this, "Name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40, existing?.displayName ?: "")
            col.addView(nameField)
            col.addView(Ui.muted(this, "#handle (optional)", 12f))
            val handleField = Ui.editText(this, "#pinkelephant", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 33, existing?.handle ?: "")
            col.addView(handleField)
            col.addView(Ui.muted(this, "At least one of #handle, phone or email is needed.", 12f))
            col.addView(Ui.muted(this, "Phone number (optional)", 12f))
            val phoneField = Ui.editText(this, "+61 400 000 000", InputType.TYPE_CLASS_PHONE, 24, existing?.phone ?: "")
            col.addView(phoneField)
            col.addView(Ui.muted(this, "Email address (optional)", 12f))
            val emailField = Ui.editText(this, "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254, existing?.email ?: "")
            col.addView(emailField)
            col.addView(Ui.primaryButton(this, "Save") {
                val name = nameField.text.toString().trim()
                val rawHandle = handleField.text.toString().trim()
                val phone = phoneField.text.toString().trim()
                val email = emailField.text.toString().trim()
                val nameError = Handles.validateDisplayName(name)
                if (nameError != null) {
                    Ui.alert(this, "Check that name", nameError)
                    return@primaryButton
                }
                val handle = if (rawHandle.isBlank()) "" else Handles.canonical(rawHandle)
                if (rawHandle.isNotBlank() && handle == null) {
                    Ui.alert(this, "Check that handle", "Handles use lowercase letters and numbers.")
                    return@primaryButton
                }
                if (!Handles.isValidPhone(phone)) {
                    Ui.alert(this, "Check that phone number", "Use digits, spaces, brackets or a leading plus sign (6 to 15 digits).")
                    return@primaryButton
                }
                if (!Handles.isValidEmail(email)) {
                    Ui.alert(this, "Check that email", "That email address does not look right.")
                    return@primaryButton
                }
                if (handle.isNullOrBlank() && phone.isBlank() && email.isBlank()) {
                    Ui.alert(this, "Add a way to find them", "Enter a #handle, phone number or email address.")
                    return@primaryButton
                }
                if (existing != null) {
                    existing.displayName = name
                    existing.handle = handle ?: ""
                    existing.phone = phone
                    existing.email = email
                } else {
                    data.contacts.add(
                        Contact(
                            displayName = name,
                            handle = handle ?: "",
                            phone = phone,
                            email = email,
                            avatar = "ss_pip",
                            discoveredVia = "manual",
                            localOnly = true
                        )
                    )
                }
                save()
                Ui.toast(this, "Contact saved.")
                goBack()
            })
        }
    }

internal fun MainActivity.renderBlocked(): LinearLayout {
        val blocked = data.contacts.filter { it.blocked }
        return screenScaffold("Blocked contacts") { col ->
            if (blocked.isEmpty()) {
                col.addView(Ui.spacer(this, 24))
                col.addView(Ui.heading(this, "No blocked contacts", 20f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.body(this, "When you block someone they cannot message or call you on this phone.", 14f).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            } else {
                for (c in blocked) {
                    val card = Ui.card(this, 12)
                    val row = Ui.row(this)
                    row.addView(avatarView(c.avatar, c.avatarMediaId, 42, "${c.label()} avatar"))
                    val info = Ui.column(this).apply {
                        setPadding(dp(12), 0, dp(8), 0)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    info.addView(Ui.text(this, c.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
                    if (c.handle.isNotBlank() && c.handle != c.label()) info.addView(Ui.muted(this, c.handle, 12f))
                    row.addView(info)
                    row.addView(Ui.compactButton(this, "Unblock") {
                        c.blocked = false
                        save()
                        updateSecureSync()
                        render()
                    })
                    card.addView(row)
                    col.addView(card)
                }
            }
            col.addView(Ui.muted(this, "Blocks are saved on this phone and synced to the relay so new encrypted envelopes from blocked accounts are discarded after the next sync. Reports stay on this phone in this build; report transmission and server-side report/IP restrictions are not implemented yet.", 12f).apply {
                setPadding(0, dp(14), 0, 0)
            })
        }
    }

internal fun MainActivity.renderReport(contactId: String): LinearLayout {
        val contact = data.contactById(contactId)
            ?: return screenScaffold("Report abuse") { col -> col.addView(Ui.body(this, "This contact is no longer available.")) }
        val chat = data.chatForContact(contactId)
        return screenScaffold("Report abuse") { col ->
            val summary = Ui.card(this, 14)
            val row = Ui.row(this)
            row.addView(avatarView(contact.avatar, contact.avatarMediaId, 48, "${contact.label()} avatar"))
            val info = Ui.column(this).apply {
                setPadding(dp(12), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(Ui.text(this, contact.label(), 16f, Ui.color(this, R.color.ss_text), bold = true))
            if (contact.handle.isNotBlank() && contact.handle != contact.label()) {
                info.addView(Ui.muted(this, contact.handle, 13f))
            }
            row.addView(info)
            summary.addView(row)
            col.addView(summary)

            col.addView(Ui.sectionLabel(this, "Reason"))
            val reasons = listOf("Spam or scam", "Harassment or threats", "Impersonation", "Illegal content", "Other")
            val radioGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
            for ((idx, reason) in reasons.withIndex()) {
                val rb = RadioButton(this).apply {
                    id = 1000 + idx
                    text = reason
                    textSize = 15f
                    setTextColor(Ui.color(self, R.color.ss_text))
                    minimumHeight = dp(44)
                }
                radioGroup.addView(rb)
            }
            val radioCard = Ui.card(this, 10).apply { addView(radioGroup) }
            col.addView(radioCard)

            col.addView(Ui.sectionLabel(this, "Description (optional)"))
            val description = Ui.editText(this, "Tell us what happened")
            description.setSingleLine(false)
            description.minLines = 3
            description.gravity = Gravity.TOP
            col.addView(description)

            val messages = chat?.messages ?: emptyList()
            val photoCount = messages.count { it.kind == MsgKind.PHOTO }
            val voiceCount = messages.count { it.kind == MsgKind.VOICE }
            val fileCount = messages.count { it.kind == MsgKind.FILE }
            val callCount = messages.count { it.kind == MsgKind.CALL }
            val snapshotCard = Ui.card(this, 14)
            snapshotCard.addView(Ui.sectionLabel(this, "Conversation snapshot"))
            snapshotCard.addView(Ui.body(this, "In this build a report saves a one-sided snapshot of your conversation with ${contact.label()} on this phone only. Nothing is transmitted yet.", 14f))
            snapshotCard.addView(Ui.muted(this, "${messages.size} message(s) · $photoCount photo(s) · $voiceCount voice note(s) · $fileCount file(s) · $callCount call event(s)", 12f).apply {
                setPadding(0, dp(6), 0, dp(4))
            })
            snapshotCard.addView(Ui.muted(this, "Anything you have deleted or that has disappeared is not included — Secret Squirrel has no server copy.", 12f))
            snapshotCard.addView(Ui.muted(this, "In this build the snapshot is text only: photos, voice notes and files appear as placeholders like [Photo] and are not attached.", 12f).apply {
                setPadding(0, dp(4), 0, 0)
            })
            snapshotCard.addView(Ui.textButton(this, "Preview what will be sent") {
                purgeExpiredMessages()
                val body = if (chat != null) Exports.chatTranscript(contact, chat) else "No conversation is stored with this contact."
                Ui.alert(this, "Conversation preview", body)
            })
            snapshotCard.addView(Ui.text(this, "Report transmission is not connected in this build, so nothing leaves this phone. If transmission is added in a future update, the snapshot would leave Secret Squirrel's encrypted vault and may include your own messages and personal details too.", 12f, Color.rgb(154, 98, 22)))
            col.addView(snapshotCard)

            val blockCard = Ui.card(this, 14)
            blockCard.addView(Ui.body(this, "Saving this report blocks ${contact.handle} on this phone. The block is synced to the relay so new encrypted envelopes from them are discarded after the next sync. Report transmission and server-side report/IP restrictions are not implemented yet, so the report and snapshot stay on this phone.", 14f))
            col.addView(blockCard)

            col.addView(Ui.muted(this, "Reply email (optional)", 12f))
            val replyField = Ui.editText(this, "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254, data.identity.email)
            col.addView(replyField)
            col.addView(Ui.muted(this, "Only if you want an update on this report. Not used for login.", 12f))

            val ack = CheckBox(this).apply {
                text = self.getString(R.string.report_ack)
                textSize = 13f
                setTextColor(Ui.color(self, R.color.ss_text))
                minimumHeight = dp(48)
                setPadding(0, dp(6), 0, dp(6))
            }
            col.addView(ack)

            col.addView(Ui.primaryButton(this, "Save report and block") {
                val checkedId = radioGroup.checkedRadioButtonId
                if (checkedId < 1000) {
                    Ui.toast(this, "Choose a reason first.")
                    return@primaryButton
                }
                if (!ack.isChecked) {
                    Ui.toast(this, "Tick the acknowledgement first.")
                    return@primaryButton
                }
                val reply = replyField.text.toString().trim()
                if (!Handles.isValidEmail(reply)) {
                    Ui.alert(this, "Check that email", "That email address does not look right.")
                    return@primaryButton
                }
                val reason = reasons[checkedId - 1000]
                purgeExpiredMessages()
                val snapshot = if (chat != null) Exports.chatTranscript(contact, chat) else "No conversation stored on this phone with ${contact.handle}."
                contact.blocked = true
                updateSecureSync()
                data.reports.add(
                    ReportEntry(
                        contactId = contact.id,
                        handle = contact.handle,
                        reason = reason,
                        description = description.text.toString().trim(),
                        replyEmail = reply,
                        snapshot = snapshot,
                        snapshotMessages = messages.size,
                        status = "local_only",
                        createdAt = System.currentTimeMillis()
                    )
                )
                save()
                Ui.alert(
                    this,
                    "Report saved on this phone",
                    "${contact.label()} is blocked on this phone. The block is synced to the relay so new encrypted envelopes from them are discarded after the next sync.\n\nReport transmission and server-side report/IP restrictions are not connected in this build, so the report and conversation snapshot were saved on this phone only and were not transmitted.",
                    onClose = { if (current is Dest.Report) goBack() }
                )
            })
            col.addView(Ui.secondaryButton(this, "Block without reporting") {
                contact.blocked = true
                save()
                updateSecureSync()
                Ui.toast(this, "Blocked on this phone and queued to sync to the relay. No report was sent.")
                if (current is Dest.Report) goBack()
            })
        }
    }
