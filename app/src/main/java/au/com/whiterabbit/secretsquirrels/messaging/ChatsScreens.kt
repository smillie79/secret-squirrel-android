package au.com.whiterabbit.secretsquirrels.messaging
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


internal fun MainActivity.renderChats(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(10), dp(6))
        }
        bar.addView(Ui.title(this, "Chats", 28f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        bar.addView(Ui.iconButton(this, R.drawable.ss_search, "Search people") { navigate(Dest.Search) })
        bar.addView(Ui.iconButton(this, R.drawable.ss_compose, "New chat", Ui.color(this, R.color.ss_action)) {
            showComposeMenu()
        })
        root.addView(bar)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        if (data.chats.isEmpty()) {
            content.addView(emptyChatsView())
        } else {
            val scroll = ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
            }
            val list = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(20))
            }
            val modeText = if (SecureTextBridge.available) {
                "Encrypted messaging works over the internet. New messages use content-free push wakes when Google Play services is available, with a 15-minute background check as fallback."
            } else {
                "Local mode — the relay is not connected yet. Chats stay encrypted on this phone."
            }
            val mode = Ui.card(this, 10).apply { addView(Ui.muted(self, modeText, 12f)) }
            list.addView(mode)
            for (chat in data.chats.sortedByDescending { it.updatedAt }) {
                if (chat.kind == "group") {
                    list.addView(groupChatRow(chat))
                    continue
                }
                val contact = data.contactById(chat.contactId) ?: continue
                list.addView(chatRow(chat, contact))
            }
            scroll.addView(list)
            content.addView(scroll)
        }
        root.addView(content)
        addBottomNav(root, "chats")
        return root
    }

internal fun MainActivity.emptyChatsView(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val image = ImageView(this).apply {
            setImageResource(R.drawable.ss_pip)
            contentDescription = "Pip the Secret Squirrel"
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        col.addView(image)
        col.addView(Ui.heading(this, "Quiet in here.", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(Ui.body(this, "Find someone by #handle, name, phone or email, or share your code. Phone, email and contacts are optional; Secret Squirrel never uploads your contact list.", 14f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(Ui.primaryButton(this, "Find someone") { navigate(Dest.Search) })
        col.addView(Ui.secondaryButton(this, "Share my code") { navigate(Dest.Invite) })
        col.addView(Ui.textButton(this, "Scan a code") { startCodeScan() })
        val emptyMode = if (SecureTextBridge.available) {
            "Encrypted messaging works over the internet through the Secret Squirrel relay; the directory is connected for people search. Calls are not connected yet."
        } else {
            "Local mode: messages are stored encrypted on this phone. The Secret Squirrel directory is connected for people search; the message relay and calls are not connected in this build."
        }
        col.addView(Ui.muted(this, emptyMode, 12f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        })
        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return scroll
    }

internal fun MainActivity.chatRow(chat: Chat, contact: Contact): LinearLayout {
        val row = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openChat(chat.id) }
            setOnLongClickListener {
                showChatListMenu(chat, contact)
                true
            }
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line.addView(avatarView(contact.avatar, contact.avatarMediaId, 48, "${contact.label()} avatar"))
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(Ui.text(this, contact.label(), 16f, Ui.color(this, R.color.ss_text), bold = true))
        if (contact.verified && !contact.keyChanged) {
            nameRow.addView(Ui.icon(this, R.drawable.ss_shield, "Verified contact", 15, Ui.color(this, R.color.ss_outgoing)).apply {
                setPadding(dp(6), 0, 0, 0)
            })
        }
        middle.addView(nameRow)
        if (contact.isComsend()) {
            middle.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        } else {
            middle.addView(Ui.text(this, contactTrustLabel(contact), 11f, contactTrustColor(contact), bold = contact.verified || contact.keyChanged).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        val preview = if (contact.blocked) "Blocked · " + lastMessagePreview(chat) else lastMessagePreview(chat)
        middle.addView(Ui.muted(this, preview, 13f).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        line.addView(middle)
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        side.addView(Ui.muted(this, Formatting.timestamp(chat.updatedAt), 12f))
        if (chat.unread > 0) {
            side.addView(Ui.text(this, chat.unread.toString(), 11f, Ui.color(this, R.color.ss_on_outgoing), bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.round(self, Ui.color(self, R.color.ss_outgoing), 10)
                setPadding(dp(6), dp(1), dp(6), dp(1))
            })
        } else if (chat.muted) {
            side.addView(Ui.icon(this, R.drawable.ss_bell, "Muted", 14, Ui.color(this, R.color.ss_secondary)))
        }
        line.addView(side)
        row.addView(line)
        return row
    }

internal fun MainActivity.lastMessagePreview(chat: Chat): String {
        val m = chat.messages.lastOrNull() ?: return "No messages yet"
        return when (m.kind) {
            MsgKind.PHOTO -> if (m.text.isBlank()) "Photo" else "Photo · ${m.text}"
            MsgKind.FILE -> "File · ${m.fileName.ifBlank { "file" }}"
            MsgKind.VOICE -> "Voice note · ${Formatting.duration(m.durationSeconds)}"
            MsgKind.CALL -> "Call · ${m.text}"
            MsgKind.SYSTEM -> m.text
            else -> m.text
        }
    }

internal fun MainActivity.showComposeMenu() {
        val options = arrayOf("New group", "Share my code", "Find someone", "Scan a code", "Contacts", "New local contact", "New Comsend contact")
        val dialog = AlertDialog.Builder(this)
            .setTitle("New chat")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showNewGroupDialog()
                    1 -> navigate(Dest.Invite)
                    2 -> navigate(Dest.Search)
                    3 -> startCodeScan()
                    4 -> navigate(Dest.Contacts)
                    5 -> navigate(Dest.ContactEdit(null))
                    6 -> showComsendContactDialog()
                }
            }
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.confirmComsendMixedChat(onCancel: (() -> Unit)? = null, onContinue: () -> Unit) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(ComsendDisclosure.TITLE)
            .setMessage(ComsendDisclosure.WARNING + "\n\n" + ComsendDisclosure.WITHHELD)
            .setPositiveButton("I understand — continue") { _, _ -> onContinue() }
            .setNegativeButton("Cancel") { _, _ -> onCancel?.invoke() }
            .setOnCancelListener { onCancel?.invoke() }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.isConnectionAllowed(contact: Contact): Boolean =
        ConnectionPolicy.canConnect(
            friendsOnly = data.settings.friendsOnly,
            isFriend = contact.isFriend,
            invited = contact.invited,
            blocked = contact.blocked
        )

internal fun MainActivity.promptFriendsOnly(contact: Contact, onAdded: (() -> Unit)? = null) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Friends only")
            .setMessage("${contact.label()} is not a friend and did not come through your invite, so they cannot start a chat or call with you while Friends only is on.\n\nAdd them as a friend to allow it.")
            .setPositiveButton("Add friend") { _, _ ->
                contact.isFriend = true
                save()
                if (onAdded != null) onAdded() else render()
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.activeInviteGrant(): InviteGrant {
        val now = System.currentTimeMillis()
        data.invites.lastOrNull { it.isActive(now) }?.let { return it }
        val grant = InviteGrant(
            token = Invites.newToken(),
            createdAt = now,
            expiresAt = now + MainActivity.INVITE_TTL_MS
        )
        data.invites.add(grant)
        save()
        return grant
    }

internal fun MainActivity.inviteLinkFor(grant: InviteGrant): String =
        Invites.encode(data.identity.handle, data.identity.fingerprint, grant.token, grant.expiresAt)

internal fun MainActivity.revokeAndReplaceInvite() {
        val now = System.currentTimeMillis()
        data.invites.forEach { it.revoked = true }
        data.invites.add(InviteGrant(Invites.newToken(), now, now + MainActivity.INVITE_TTL_MS))
        save()
        Ui.toast(this, "Old invite revoked. A new 7-day invite is ready.")
        render()
    }

internal fun MainActivity.showComsendContactDialog() {
        val input = Ui.editText(this, "Comsend email or phone")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Add Comsend contact")
            .setMessage("Enter the email address or phone number a Comsend user has shared with you. Nothing is sent until the Comsend bridge is connected.")
            .setView(wrap)
            .setPositiveButton("Continue") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    Ui.toast(this, "Enter an email address or phone number.")
                    return@setPositiveButton
                }
                val email = if (raw.contains("@")) raw else ""
                val phone = if (email.isBlank()) raw else ""
                if (email.isNotBlank() && !Handles.isValidEmail(email)) {
                    Ui.toast(this, "That email address does not look right.")
                    return@setPositiveButton
                }
                if (phone.isNotBlank() && !Handles.isValidPhone(phone)) {
                    Ui.toast(this, "That phone number does not look right.")
                    return@setPositiveButton
                }
                confirmComsendMixedChat {
                    val contact = Contact(
                        displayName = raw,
                        handle = "",
                        phone = phone,
                        email = email,
                        avatar = "ss_pip",
                        discoveredVia = "comsend",
                        localOnly = true,
                        platform = "comsend",
                        comsendWarningAcknowledged = true
                    )
                    data.contacts.add(contact)
                    save()
                    navigate(Dest.FirstContact(contact.id))
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.showChatListMenu(chat: Chat, contact: Contact) {
        val options = arrayOf(
            "Mark as read",
            if (chat.muted) "Unmute notifications" else "Mute notifications",
            "Delete conversation"
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle(contact.label())
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        chat.unread = 0
                        save()
                        render()
                    }
                    1 -> {
                        chat.muted = !chat.muted
                        save()
                        render()
                    }
                    2 -> Ui.confirm(this, "Delete conversation?", "This deletes the local copy of this conversation on this phone. Nothing is deleted on the other person's phone, if they have one.", "Delete") {
                        deleteChat(chat.id)
                    }
                }
            }
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.deleteChat(chatId: String, navigate: Boolean = true) {
        val chat = data.chatById(chatId) ?: return
        val peerHandle = if (chat.kind == "group") "" else {
            data.contactById(chat.contactId)?.handle.orEmpty()
        }
        val groupId = if (chat.kind == "group") chat.groupId else ""
        val secureRefs = chat.messages
            .mapNotNull { it.secureRef.takeIf(String::isNotBlank) }
            .distinct()
        for (m in chat.messages) if (m.mediaId.isNotBlank()) store.deleteMedia(m.mediaId)
        data.chats.remove(chat)
        save()
        // Wipe the encrypted ledger/queue copy but keep MLS keys, so the other side
        // can keep messaging and this phone still decrypts. Keys are dropped only on
        // contact deletion (or when a slot is needed at the 8-chat limit).
        if (SecureTextBridge.available && data.identity.handle.isNotBlank()) {
            val handle = data.identity.handle
            val appContext = applicationContext
            io.execute {
                if (peerHandle.isNotBlank() || groupId.isNotBlank()) {
                    SecureTextBridge.purgeConversation(appContext, handle, peerHandle, groupId)
                }
                if (secureRefs.isNotEmpty()) {
                    SecureTextBridge.purgeMessages(appContext, handle, secureRefs)
                }
            }
        }
        if (navigate) navigateRoot(Dest.Chats)
    }

internal fun MainActivity.renderChat(chatId: String): LinearLayout {
        val groupChat = data.chatById(chatId)
        if (groupChat != null && groupChat.kind == "group") return renderGroupChat(chatId)
        val chat = data.chatById(chatId)
        val contact = chat?.let { data.contactById(it.contactId) }
        if (chat == null || contact == null) {
            return screenScaffold("Chat") { col -> col.addView(Ui.body(this, "This conversation is no longer available.")) }
        }
        if (chat.unread != 0) {
            chat.unread = 0
            save()
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(4), dp(6))
        }
        bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Back") { goBack() })
        bar.addView(avatarView(contact.avatar, contact.avatarMediaId, 36, "${contact.label()} avatar"))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(Ui.text(this, contact.label(), 15f, Ui.color(this, R.color.ss_text), bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (contact.verified && !contact.keyChanged) {
            nameRow.addView(Ui.icon(this, R.drawable.ss_shield, "Verified contact", 14, Ui.color(this, R.color.ss_outgoing)).apply {
                setPadding(dp(5), 0, 0, 0)
            })
        }
        info.addView(nameRow)
        if (contact.isComsend()) {
            info.addView(Ui.text(this, ComsendDisclosure.HEADER, 11f, Ui.color(this, R.color.ss_warning), bold = true).apply {
                maxLines = 2
            })
        } else {
            info.addView(Ui.text(this, contactTrustLabel(contact), 11f, contactTrustColor(contact), bold = contact.verified || contact.keyChanged))
            val subtitle = when {
                SecureTextBridge.available && !contact.isComsend() && contact.handle.isNotBlank() -> "Encrypted messaging"
                else -> "Local preview · relay not connected"
            }
            info.addView(Ui.muted(this, subtitle, 11f))
        }
        bar.addView(info)
        bar.addView(Ui.iconButton(this, R.drawable.ss_call, "Voice call") {
            startCall(contact, video = false)
        })
        bar.addView(Ui.iconButton(this, R.drawable.ss_video, "Video call") {
            startCall(contact, video = true)
        })
        bar.addView(Ui.iconButton(this, R.drawable.ss_next, "More options") {
            showChatMenu(chat, contact)
        })
        root.addView(bar)

        val mode = Ui.card(this, 8).apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        if (SecureTextBridge.available && !contact.isComsend() && contact.handle.isNotBlank()) {
            mode.addView(Ui.muted(this, "End-to-end encrypted · sends over the internet · content-free push wake + fallback", 11f))
            if (contact.secureTextPaired) {
                mode.addView(Ui.compactButton(this, "Verify safety number") {
                    navigate(Dest.Verify(contact.id))
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(4) }
                })
            }
        } else {
            mode.addView(Ui.muted(this, "Local mode — relay not connected. Messages are saved encrypted on this phone only.", 11f))
        }
        root.addView(mode, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), 0, dp(12), dp(4))
        })

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        if (chat.messages.isEmpty()) {
            messages.addView(Ui.muted(this, "No messages yet. Say hello — messages stay encrypted on this phone.", 13f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(20), 0, 0)
            })
        } else {
            for (m in chat.messages) {
                messages.addView(messageView(m))
            }
        }
        scroll.addView(messages)
        root.addView(scroll)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        if (contact.blocked) {
            val blockedCard = Ui.card(this, 12).apply {
                addView(Ui.body(self, "You blocked this contact.", 14f))
                addView(Ui.muted(self, "They cannot message or call you on this phone. Blocks sync to the relay after the next sync so new encrypted envelopes from them are discarded. Reports stay on this phone in this build.", 12f))
                addView(Ui.compactButton(self, "Unblock") {
                    contact.blocked = false
                    contact.firstContactDone = true
                    save()
                    updateSecureSync()
                    render()
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
            }
            root.addView(blockedCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(12))
            })
        } else if (!isConnectionAllowed(contact)) {
            val friendsOnlyCard = Ui.card(this, 12).apply {
                addView(Ui.body(self, "Friends only is on.", 14f))
                addView(Ui.muted(self, "${contact.label()} can't start a chat or call with you unless they're a friend or invited. Existing messages stay readable on this phone.", 12f))
                addView(Ui.compactButton(self, "Add friend") {
                    contact.isFriend = true
                    save()
                    render()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
            root.addView(friendsOnlyCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(12))
            })
        } else {
            val composer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(4), dp(6), dp(8))
            }
            val internetSecureChat = SecureTextBridge.available && !contact.isComsend() && contact.handle.isNotBlank()
            composer.addView(Ui.iconButton(this, R.drawable.ss_attach, "Attach") {
                if (internetSecureChat) {
                    Ui.toast(this, "Attachments are not sent over encrypted messaging yet.")
                } else {
                    showAttachMenu(chat.id)
                }
            })
            composer.addView(Ui.iconButton(this, R.drawable.ss_mic, "Record voice note") {
                if (internetSecureChat) {
                    Ui.toast(this, "Voice notes are not sent over encrypted messaging yet.")
                } else {
                    startVoiceFlow(chat.id)
                }
            })
            val input = Ui.editText(this, "Message")
            input.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            composer.addView(input)
            composer.addView(Ui.iconButton(this, R.drawable.ss_send, "Send message", Ui.color(this, R.color.ss_action)) {
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@iconButton
                if (contact.blocked) {
                    Ui.toast(this, "You blocked this contact.")
                    return@iconButton
                }
                if (!isConnectionAllowed(contact)) {
                    Ui.toast(this, "Friends only is on. Add this person as a friend first.")
                    return@iconButton
                }
                if (SecureTextBridge.available && !contact.isComsend() && contact.handle.isNotBlank()) {
                    handleSecureSend(chat.id, contact.id, text)
                    return@iconButton
                }
                val msg = Message(
                    kind = MsgKind.TEXT,
                    text = text,
                    outgoing = true,
                    timestamp = System.currentTimeMillis(),
                    state = "local"
                )
                chat.messages.add(msg)
                chat.updatedAt = msg.timestamp
                save()
                render()
            })
            root.addView(composer)
        }
        return root
    }

internal fun MainActivity.messageView(m: Message): View {
        if (m.kind == MsgKind.SYSTEM || m.kind == MsgKind.CALL) {
            val label = if (m.kind == MsgKind.CALL) "Call · ${m.text}" else m.text
            return Ui.muted(this, label, 12f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(4)
                }
            }
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (m.outgoing) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        val bubbleColor = if (m.outgoing) Ui.color(this, R.color.ss_outgoing) else Ui.color(this, R.color.ss_incoming)
        val textColor = if (m.outgoing) Ui.color(this, R.color.ss_on_outgoing) else Ui.color(this, R.color.ss_text)
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(self, bubbleColor, 18)
            setPadding(dp(12), dp(8), dp(12), dp(6))
        }
        when (m.kind) {
            MsgKind.PHOTO -> {
                val bytes = store.readMedia(m.mediaId)
                val bmp = bytes?.let { MediaFiles.decodeThumbnail(it, 720) }
                if (bmp != null) {
                    val width = dp(210)
                    val height = (width * bmp.height / bmp.width.coerceAtLeast(1)).coerceIn(dp(100), dp(280))
                    bubble.addView(ImageView(this).apply {
                        setImageBitmap(bmp)
                        contentDescription = "Photo"
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(width, height)
                    })
                } else {
                    bubble.addView(Ui.text(this, "[Photo]", 15f, textColor))
                }
                if (m.text.isNotBlank()) bubble.addView(Ui.text(this, m.text, 15f, textColor))
            }
            MsgKind.FILE -> {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(Ui.icon(this, R.drawable.ss_archive, "", 22, textColor))
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), 0, 0, 0)
                }
                col.addView(Ui.text(this, m.fileName.ifBlank { "File" }, 15f, textColor, bold = true))
                if (m.text.isNotBlank()) col.addView(Ui.text(this, m.text, 13f, textColor))
                row.addView(col)
                bubble.addView(row)
            }
            MsgKind.VOICE -> {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val playing = playingMessageId == m.id
                val play = Ui.iconButton(
                    this,
                    if (playing) R.drawable.ss_timer else R.drawable.ss_play,
                    if (playing) "Playing voice note" else "Play voice note",
                    textColor
                ) { playVoice(m) }
                row.addView(play)
                row.addView(Ui.text(this, "Voice note · ${Formatting.duration(m.durationSeconds)}", 15f, textColor).apply {
                    setPadding(dp(2), 0, dp(4), 0)
                })
                row.addView(Ui.icon(this, R.drawable.ss_mic, "", 16, textColor))
                bubble.addView(row)
            }
            else -> {
                val tv = Ui.text(this, m.text, 16f, textColor)
                tv.maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
                bubble.addView(tv)
            }
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), 0)
        }
        footer.addView(Ui.muted(this, Formatting.timestamp(m.timestamp), 11f))
        if (m.outgoing) {
            val statusLabel = secureTextStateLabel(m.state)
            val statusIcon = when (m.state) {
                "relay_accepted", "lora_sent" -> R.drawable.ss_sent
                "delivered", "read" -> R.drawable.ss_read
                else -> R.drawable.ss_timer
            }
            footer.addView(Ui.icon(this, statusIcon, statusLabel, 12, Ui.color(this, R.color.ss_secondary)).apply {
                setPadding(dp(4), 0, 0, 0)
            })
            if (m.state != "local") {
                footer.addView(Ui.muted(this, statusLabel, 10f).apply {
                    setPadding(dp(3), 0, 0, 0)
                })
            }
        }
        wrap.addView(bubble)
        wrap.addView(footer)
        return wrap
    }

internal fun MainActivity.addMediaMessage(chatId: String, kind: String, mediaId: String, fileName: String, mime: String, caption: String) {
        val chat = data.chatById(chatId) ?: return
        val msg = Message(
            kind = kind,
            text = caption,
            mediaId = mediaId,
            fileName = fileName,
            mime = mime,
            outgoing = true,
            timestamp = System.currentTimeMillis(),
            state = "local"
        )
        chat.messages.add(msg)
        chat.updatedAt = msg.timestamp
        save()
        if (current is Dest.ChatScreen) render()
    }

internal fun MainActivity.showAttachMenu(chatId: String) {
        val options = arrayOf("Photo from phone", "Take photo", "File", "Voice note")
        val dialog = AlertDialog.Builder(this)
            .setTitle("Attach")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> launchPicker(chatId, imagesOnly = true)
                    1 -> launchCamera(chatId)
                    2 -> launchPicker(chatId, imagesOnly = false)
                    3 -> startVoiceFlow(chatId)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.launchPicker(chatId: String, imagesOnly: Boolean) {
        pendingChatId = chatId
        suppressLockOnce = true
        if (imagesOnly) pickImage.launch(arrayOf("image/*")) else pickFile.launch(arrayOf("*/*"))
    }

internal fun MainActivity.launchCamera(chatId: String) {
        if (!hasCameraPermission()) {
            pendingCameraPermissionChatId = chatId
            suppressLockOnce = true
            cameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        try {
            // The camera app can only write to a file, so this is the one place plaintext
            // touches disk: a dedicated folder, deleted as soon as the photo is encrypted
            // and swept on every launch.
            val dir = VaultStore.captureDir(this).apply { mkdirs() }
            val file = File(dir, "ss_tmp_cam_${System.currentTimeMillis()}.jpg")
            cameraFile = file
            cameraChatId = chatId
            pendingChatId = chatId
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            suppressLockOnce = true
            takePicture.launch(uri)
        } catch (e: Exception) {
            cameraFile = null
            cameraChatId = null
            Ui.toast(this, "Could not open the camera.")
        }
    }

internal fun MainActivity.handlePickedUri(uri: Uri, preferPhoto: Boolean) {
        val chatId = pendingChatId
        pendingChatId = null
        if (chatId == null) return
        try {
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            val name = MediaFiles.displayName(this, uri) ?: if (mime.startsWith("image/")) "Photo" else "File"
            val bytes = MediaFiles.readLimited(this, uri, MainActivity.MAX_MEDIA_BYTES)
            val isPhoto = mime.startsWith("image/") || preferPhoto && mime == "application/octet-stream"
            val mediaId = store.saveMedia(bytes)
            if (isPhoto) {
                addMediaMessage(chatId, MsgKind.PHOTO, mediaId, name, mime, "")
            } else {
                addMediaMessage(chatId, MsgKind.FILE, mediaId, name, mime, "")
            }
        } catch (e: IOException) {
            Ui.toast(this, "That file is too large or could not be read.")
        } catch (e: Exception) {
            Ui.toast(this, "That file could not be attached.")
        }
    }

internal fun MainActivity.startVoiceFlow(chatId: String) {
        val contact = data.chatById(chatId)?.let { data.contactById(it.contactId) }
        if (contact?.blocked == true) {
            Ui.toast(this, "You blocked this contact.")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRecording(chatId)
        } else {
            pendingVoiceChatId = chatId
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

internal fun MainActivity.startRecording(chatId: String) {
        abortRecordingSilently()
        try {
            // AAC in an ADTS stream can be written to a pipe (MP4 needs a seekable file),
            // so the recording goes straight into memory and is encrypted on stop.
            val pipe = ParcelFileDescriptor.createPipe()
            val readSide = pipe[0]
            val writeSide = pipe[1]
            val buffer = ByteArrayOutputStream()
            val reader = Thread({
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(readSide).use { input ->
                        val chunk = ByteArray(8192)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            synchronized(buffer) {
                                if (buffer.size() + n <= MainActivity.MAX_MEDIA_BYTES) buffer.write(chunk, 0, n)
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Pipe closed early (recording aborted).
                }
            }, "ss-voice-reader")
            reader.isDaemon = true
            reader.start()
            recordPipeWrite = writeSide
            recordBuffer = buffer
            recordReader = reader
            @Suppress("DEPRECATION")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioChannels(1)
            rec.setAudioSamplingRate(44_100)
            rec.setAudioEncodingBitRate(64_000)
            rec.setMaxDuration(300_000)
            rec.setOutputFile(writeSide.fileDescriptor)
            rec.prepare()
            rec.start()
            recorder = rec
            recordChatId = chatId
            recordStartedAt = System.currentTimeMillis()
            uiHandler.post(recordTicker)
            navigate(Dest.VoiceRecorder(chatId))
        } catch (e: Exception) {
            abortRecordingSilently()
            Ui.toast(this, "Could not start recording on this device.")
        }
    }

internal fun MainActivity.stopRecording(send: Boolean) {
        val rec = recorder
        val chatId = recordChatId
        val duration = ((System.currentTimeMillis() - recordStartedAt) / 1000L).toInt().coerceIn(0, 300)
        recorder = null
        recordChatId = null
        recordStartedAt = 0L
        uiHandler.removeCallbacks(recordTicker)
        try {
            rec?.stop()
        } catch (e: Exception) {
            // Stopping too early can throw; the file is still checked below.
        }
        try {
            rec?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        val recorded = finishRecordingPipe()
        if (send && recorded != null) {
            try {
                val bytes = recorded
                if (bytes.isNotEmpty() && chatId != null) {
                    val mediaId = store.saveMedia(bytes)
                    val chat = data.chatById(chatId)
                    if (chat != null) {
                        val msg = Message(
                            kind = MsgKind.VOICE,
                            mediaId = mediaId,
                            mime = MainActivity.VOICE_MIME,
                            durationSeconds = duration,
                            outgoing = true,
                            timestamp = System.currentTimeMillis(),
                            state = "local"
                        )
                        chat.messages.add(msg)
                        chat.updatedAt = msg.timestamp
                        save()
                    }
                }
            } catch (e: Exception) {
                Ui.toast(this, "Could not save that voice note.")
            }
        }
        if (current is Dest.VoiceRecorder) {
            if (backStack.isNotEmpty() && backStack.last() is Dest.ChatScreen) {
                current = backStack.removeLast()
            } else if (chatId != null) {
                current = Dest.ChatScreen(chatId)
            } else {
                current = Dest.Chats
            }
            render()
        } else if (send == false) {
            // Cancelled from lifecycle without navigation.
        }
    }

internal fun MainActivity.abortRecordingSilently() {
        uiHandler.removeCallbacks(recordTicker)
        val rec = recorder
        recorder = null
        try {
            rec?.stop()
        } catch (e: Exception) {
            // Ignore.
        }
        try {
            rec?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        finishRecordingPipe()
        recordChatId = null
        recordStartedAt = 0L
    }

    /**
     * Closes our end of the recording pipe (the recorder must already be released),
     * waits for the reader to drain it, and returns what was recorded.
     */
internal fun MainActivity.finishRecordingPipe(): ByteArray? {
        val writeSide = recordPipeWrite
        val buffer = recordBuffer
        val reader = recordReader
        recordPipeWrite = null
        recordBuffer = null
        recordReader = null
        try {
            writeSide?.close()
        } catch (e: Exception) {
            // Ignore.
        }
        try {
            reader?.join(2_000L)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (buffer == null) return null
        return synchronized(buffer) { buffer.toByteArray() }
    }

internal fun MainActivity.renderVoiceRecorder(chatId: String): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        bar.addView(Ui.iconButton(this, R.drawable.ss_back, "Cancel recording") { stopRecording(send = false) })
        bar.addView(Ui.text(this, "Voice note", 21f, Ui.color(this, R.color.ss_text), bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(30), dp(24), dp(24))
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ss_mic)
            imageTintList = android.content.res.ColorStateList.valueOf(Ui.color(self, R.color.ss_outgoing))
            contentDescription = "Recording"
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        col.addView(icon)
        col.addView(Ui.heading(this, "Recording voice note", 22f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val timer = Ui.text(this, "0:00", 32f, Ui.color(this, R.color.ss_text), bold = true).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        recordDurationView = timer
        col.addView(timer)
        col.addView(Ui.muted(this, "Up to 5 minutes. Encrypted on this phone. Secret Squirrel never records calls or keeps a server copy.", 13f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(Ui.primaryButton(this, "Stop and send") { stopRecording(send = true) })
        col.addView(Ui.secondaryButton(this, "Cancel") { stopRecording(send = false) })
        root.addView(col)
        return root
    }

internal fun MainActivity.playVoice(m: Message) {
        if (playingMessageId == m.id) {
            stopPlayback()
            render()
            return
        }
        stopPlayback()
        val bytes = store.readMedia(m.mediaId)
        if (bytes == null) {
            Ui.toast(this, "That voice note is no longer on this phone.")
            return
        }
        try {
            // Play straight from the decrypted bytes in memory; no temporary file.
            val player = MediaPlayer()
            player.setDataSource(ByteArrayMediaSource(bytes))
            player.prepare()
            player.start()
            mediaPlayer = player
            playingMessageId = m.id
            player.setOnCompletionListener {
                stopPlayback()
                if (!isFinishing && !isDestroyed) render()
            }
            render()
        } catch (e: Exception) {
            stopPlayback()
            Ui.toast(this, "Could not play that voice note.")
        }
    }

internal fun MainActivity.stopPlayback() {
        try {
            mediaPlayer?.stop()
        } catch (e: Exception) {
            // Ignore stop errors.
        }
        try {
            mediaPlayer?.release()
        } catch (e: Exception) {
            // Ignore release errors.
        }
        mediaPlayer = null
        playingMessageId = null
    }

internal fun MainActivity.showChatMenu(chat: Chat, contact: Contact) {
        val options = arrayOf(
            if (contact.isComsend()) "Comsend details" else "Verify safety number",
            "Disappearing messages",
            if (chat.muted) "Unmute notifications" else "Mute notifications",
            "Report abuse",
            "Delete conversation",
            "Block and delete",
            "Contact settings"
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle("Conversation")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> navigate(Dest.Verify(contact.id))
                    1 -> chooseDisappearing(chat.disappearingSeconds) { seconds ->
                        chat.disappearingSeconds = seconds
                        chat.messages.add(Message(kind = MsgKind.SYSTEM, text = "Disappearing messages set to ${Formatting.disappearingLabel(seconds).lowercase()}.", outgoing = false, timestamp = System.currentTimeMillis()))
                        chat.updatedAt = System.currentTimeMillis()
                        save()
                        render()
                    }
                    2 -> {
                        chat.muted = !chat.muted
                        save()
                        render()
                    }
                    3 -> navigate(Dest.Report(contact.id))
                    4 -> Ui.confirm(this, "Delete conversation?", "This deletes the local copy on this phone only. Nothing is deleted on the other person's phone, if they have one.", "Delete") {
                        deleteChat(chat.id)
                    }
                    5 -> Ui.confirm(this, "Block and delete?", "They will not be able to message or call you on this phone, and the local conversation will be deleted. The block syncs to the relay so new encrypted envelopes from them are discarded after the next sync.", "Block and delete") {
                        contact.blocked = true
                        updateSecureSync()
                        deleteChat(chat.id)
                    }
                    6 -> navigate(Dest.ContactSettings(contact.id))
                }
            }
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.chooseDisappearing(currentSeconds: Int, onPick: (Int) -> Unit) {
        val values = intArrayOf(0, 3600, 86400, 604800)
        val labels = values.map { Formatting.disappearingLabel(it) }.toTypedArray()
        val checked = values.indexOf(currentSeconds).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Disappearing messages")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(values[which])
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.choosePreview(currentValue: String, onPick: (String) -> Unit) {
        val values = arrayOf("sender", "full", "hidden")
        val labels = arrayOf("Sender only", "Full preview", "Hidden")
        val checked = values.indexOf(currentValue).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Notification previews")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(values[which])
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.chooseAutoDownload(currentValue: String, onPick: (String) -> Unit) {
        val values = arrayOf("wifi", "always", "never")
        val labels = arrayOf("Wi-Fi only", "Always", "Never")
        val checked = values.indexOf(currentValue).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Auto-download media")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(values[which])
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }
