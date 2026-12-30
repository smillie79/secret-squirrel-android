package au.com.whiterabbit.secretsquirrels.messaging

import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.app.AlertDialog
import au.com.whiterabbit.secretsquirrels.attachments.mediaContent
import au.com.whiterabbit.secretsquirrels.Chat
import au.com.whiterabbit.secretsquirrels.Contact
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.transport.SecureGroupSummary
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.ui.Ui
import au.com.whiterabbit.secretsquirrels.ui.character
import au.com.whiterabbit.secretsquirrels.ui.fill
import au.com.whiterabbit.secretsquirrels.ui.sticker
import au.com.whiterabbit.secretsquirrels.ui.SkySignal
import au.com.whiterabbit.secretsquirrels.ui.openChat

internal fun MainActivity.groupChatRow(chat: Chat): LinearLayout {
    val row = Ui.inboxRow(this).apply {
        isClickable = true
        isFocusable = true
        setOnClickListener { openChat(chat.id) }
    }
    val nameRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    nameRow.addView(
        Ui.text(this, chat.groupName.ifBlank { "Group chat" }, 16f, Ui.color(this, R.color.ss_text), bold = true)
    )
    if (chat.unread > 0) {
        nameRow.addView(Ui.text(this, "  ${chat.unread}", 13f, Ui.color(this, R.color.ss_outgoing), bold = true))
    }
    if (chat.muted) {
        nameRow.addView(Ui.icon(this, R.drawable.ss_bell, "Muted", 14, Ui.color(this, R.color.ss_secondary)).apply {
            setPadding(dp(6), 0, 0, 0)
        })
    }
    row.addView(nameRow)
    val last = chat.messages.lastOrNull()
    val preview = when {
        last == null -> "No messages yet"
        last.outgoing -> "You: ${lastMessagePreview(chat)}"
        last.senderHandle.isNotBlank() -> "${last.senderHandle}: ${lastMessagePreview(chat)}"
        else -> lastMessagePreview(chat)
    }
    row.addView(Ui.muted(this, preview.take(80), 13f))
    row.addView(Ui.muted(this, "Group chat · encrypted", 11f))
    return row
}

internal fun MainActivity.showNewGroupDialog() {
    if (!SecureTextBridge.available) {
        Ui.toast(this, "Encrypted messaging is not available in this build.")
        return
    }
    val candidates = data.contacts.filter { !it.isComsend() && it.handle.isNotBlank() && !it.blocked }
    if (candidates.isEmpty()) {
        Ui.toast(this, "Add Secret Squirrel contacts first.")
        return
    }
    val checked = BooleanArray(candidates.size)
    val labels = candidates.map { "${it.label()} (${it.handle})" }.toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("New group — choose contacts")
        .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
        .setPositiveButton("Next") { _, _ ->
            val selected = candidates.filterIndexed { index, _ -> checked[index] }
            if (selected.size < 2) {
                Ui.toast(this, "Choose at least two contacts to start a group chat.")
            } else if (selected.size > 15) {
                Ui.toast(this, "A group can have at most 16 members.")
            } else {
                promptGroupName(selected)
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}

private fun MainActivity.promptGroupName(selected: List<Contact>) {
    val input = EditText(this).apply {
        hint = "Group name (stays on this phone)"
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        setText(R.string.group_default_name)
    }
    AlertDialog.Builder(this)
        .setTitle("Name the group")
        .setView(input)
        .setPositiveButton("Create") { _, _ ->
            val name = input.text.toString().trim().take(64)
                .ifBlank { getString(R.string.group_default_name) }
            createSecureGroup(name, selected)
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}

private fun MainActivity.createSecureGroup(name: String, selected: List<Contact>) {
    val handle = data.identity.handle
    val appContext = applicationContext
    val peers = selected.map { SecureTextPeer(it.handle, it.secureTextFingerprint) }
    io.execute {
        val result = SecureTextBridge.createGroup(appContext, handle, name, peers)
        uiHandler.post {
            if (isFinishing || isDestroyed) return@post
            if (!result.ok) {
                Ui.toast(this, result.message.ifBlank { "Could not create the group." })
                return@post
            }
            val chat = Chat(
                kind = "group",
                groupId = result.groupId,
                groupName = name,
                updatedAt = System.currentTimeMillis()
            )
            data.chats.add(chat)
            save()
            scheduleSecureSync()
            openChat(chat.id)
        }
    }
}

internal fun MainActivity.renderGroupChat(chatId: String): LinearLayout {
    val chat = data.chatById(chatId)
    if (chat == null) {
        return screenScaffold("Group") { col ->
            col.addView(Ui.body(this, "This group is no longer available."))
        }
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
    val info = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), 0, dp(4), 0)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    info.addView(
        Ui.text(this, chat.groupName.ifBlank { "Group chat" }, 15f, Ui.color(this, R.color.ss_text), bold = true)
    )
    info.addView(Ui.muted(this, "Group chat · encrypted", 11f))
    bar.addView(info)
    bar.addView(Ui.iconButton(this, R.drawable.ss_shield, "Group info") { showGroupInfoDialog(chat) })
    root.addView(bar)

    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }
    addMessages(list, chat) { message ->
        val style = message.character(this)
        val ink = Ui.color(this, if (style != null && message.outgoing) R.color.ss_on_outgoing else R.color.ss_text)
        val row = Ui.card(this, 12).apply {
            val fill = style?.fill(context, message.outgoing) ?: Ui.color(context, if (message.outgoing) R.color.ss_mint else R.color.ss_surface)
            background = Ui.bubble(context, message.outgoing, fill)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = if (message.outgoing) Gravity.END else Gravity.START
                if (message.outgoing) marginStart = dp(32) else marginEnd = dp(32)
                bottomMargin = dp(8)
            }
        }
        if (!message.outgoing && message.senderHandle.isNotBlank()) {
            row.addView(Ui.muted(this, message.senderHandle, 11f))
        }
        row.addView(
            mediaContent(message, ink)
                ?: Ui.text(this, message.text.ifBlank { "…" }, 15f, ink)
        )
        val receipt = Ui.row(this)
        style?.let { receipt.addView(it.sticker(this, 24)) }
        if (SkySignal.radio(message.outgoing, message.state)) receipt.addView(SkySignal.radioBadge(this))
        receipt.addView(Ui.text(this, secureTextStateLabel(message.state), 11f, ink))
        row.addView(receipt)
        row
    }
    val scroll = ScrollView(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        addView(list)
    }
    root.addView(scroll)
    settle(scroll, list, chat)

    val inputRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(6), dp(8), dp(8))
    }
    inputRow.addView(Ui.iconButton(this, R.drawable.ss_attach, "Attach") { showAttachMenu(chat.id) })
    inputRow.addView(Ui.iconButton(this, R.drawable.ss_mic, "Record voice note") { startVoiceFlow(chat.id) })
    val input = EditText(this).apply {
        hint = "Message group"
        background = Ui.round(context, Ui.color(context, R.color.ss_surface), 16, Ui.color(context, R.color.ss_line))
        minimumHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(Ui.color(context, R.color.ss_text))
        setHintTextColor(Ui.color(context, R.color.ss_secondary))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    inputRow.addView(input)
    inputRow.addView(
        Ui.iconButton(this, R.drawable.ss_send, "Send message", Ui.color(this, R.color.ss_on_outgoing)) {
            val text = input.text.toString().trim()
            if (text.isNotEmpty()) {
                input.setText("")
                handleSecureSend(chat.id, "", text)
                render()
            }
        }
    )
    root.addView(inputRow)
    return root
}

internal fun MainActivity.showGroupInfoDialog(chat: Chat) {
    val handle = data.identity.handle
    val appContext = applicationContext
    io.execute {
        val summary = SecureTextBridge.groups(appContext, handle).firstOrNull { it.groupId == chat.groupId }
        uiHandler.post {
            if (isFinishing || isDestroyed) return@post
            if (summary == null) {
                Ui.toast(this, "Group info is not available yet. Sync and try again.")
                return@post
            }
            val text = StringBuilder()
            text.append("Members (${summary.members.size}):\n")
            for (member in summary.members) {
                val print = member.fingerprint.take(16)
                text.append("• ${member.handle}  $print…\n")
            }
            val builder = AlertDialog.Builder(this)
                .setTitle(summary.name.ifBlank { "Group chat" })
                .setMessage(text.toString())
                .setPositiveButton("Close", null)
            if (summary.isOwner) {
                builder.setNeutralButton("Manage") { _, _ -> showGroupManageDialog(chat, summary) }
                builder.setNegativeButton("Delete group") { _, _ -> confirmDeleteGroup(chat) }
            } else {
                builder.setNeutralButton(if (chat.muted) "Unmute" else "Mute") { _, _ -> toggleGroupMute(chat) }
                builder.setNegativeButton("Leave group") { _, _ -> confirmLeaveGroup(chat) }
            }
            builder.create().also { Ui.secureDialog(this, it) }
        }
    }
}

private fun MainActivity.promptAddGroupMember(chat: Chat) {
    val candidates = data.contacts.filter { !it.isComsend() && it.handle.isNotBlank() && !it.blocked }
    if (candidates.isEmpty()) {
        Ui.toast(this, "Add Secret Squirrel contacts first.")
        return
    }
    val labels = candidates.map { "${it.label()} (${it.handle})" }.toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Add member")
        .setItems(labels) { _, which ->
            val contact = candidates[which]
            val handle = data.identity.handle
            val appContext = applicationContext
            io.execute {
                val result = SecureTextBridge.addGroupMember(
                    appContext, handle, chat.groupId, SecureTextPeer(contact.handle, contact.secureTextFingerprint)
                )
                uiHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    Ui.toast(this, result.message.ifBlank { if (result.ok) "Added." else "Could not add the member." })
                    if (result.ok) scheduleSecureSync()
                }
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}

private fun MainActivity.promptRemoveGroupMember(chat: Chat, summary: SecureGroupSummary) {
    val own = data.identity.handle.lowercase()
    val others = summary.members.filter { it.handle.lowercase() != own }
    if (others.isEmpty()) {
        Ui.toast(this, "There is nobody else in this group.")
        return
    }
    val labels = others.map { it.handle }.toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Remove member")
        .setItems(labels) { _, which ->
            val memberHandle = others[which].handle
            val handle = data.identity.handle
            val appContext = applicationContext
            io.execute {
                val result = SecureTextBridge.removeGroupMember(appContext, handle, chat.groupId, memberHandle)
                uiHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    Ui.toast(this, result.message.ifBlank { if (result.ok) "Removed." else "Could not remove the member." })
                    if (result.ok) scheduleSecureSync()
                }
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}

private fun MainActivity.confirmLeaveGroup(chat: Chat) {
    AlertDialog.Builder(this)
        .setTitle("Leave group")
        .setMessage("Leave ${chat.groupName.ifBlank { "this group" }}? The remaining members confirm the removal on their next sync.")
        .setPositiveButton("Leave") { _, _ ->
            val handle = data.identity.handle
            val appContext = applicationContext
            io.execute {
                val result = SecureTextBridge.leaveGroup(appContext, handle, chat.groupId)
                uiHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (!result.ok) {
                        Ui.toast(this, result.message.ifBlank { "Could not leave the group." })
                        return@post
                    }
                    data.chats.removeAll { it.id == chat.id }
                    save()
                    updateSecureSync()
                    scheduleSecureSync()
                    navigateRoot(Dest.Chats)
                }
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}

private fun MainActivity.toggleGroupMute(chat: Chat) {
    chat.muted = !chat.muted
    save()
    updateSecureSync()
    render()
}

private fun MainActivity.showGroupManageDialog(chat: Chat, summary: SecureGroupSummary) {
    val options = arrayOf(
        "Add member",
        "Remove member",
        if (chat.muted) "Unmute notifications" else "Mute notifications",
        "Delete group"
    )
    AlertDialog.Builder(this)
        .setTitle("Manage group")
        .setItems(options) { _, which ->
            when (which) {
                0 -> promptAddGroupMember(chat)
                1 -> promptRemoveGroupMember(chat, summary)
                2 -> toggleGroupMute(chat)
                3 -> confirmDeleteGroup(chat)
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}

private fun MainActivity.confirmDeleteGroup(chat: Chat) {
    AlertDialog.Builder(this)
        .setTitle("Delete group")
        .setMessage("Delete ${chat.groupName.ifBlank { "this group" }} for everyone? The other members are removed on their next sync, and the chat and its encrypted keys are removed from this phone, freeing the chat slot.")
        .setPositiveButton("Delete") { _, _ ->
            val handle = data.identity.handle
            val appContext = applicationContext
            io.execute {
                val result = SecureTextBridge.deleteGroup(appContext, handle, chat.groupId)
                uiHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (!result.ok) {
                        Ui.toast(this, result.message.ifBlank { "Could not delete the group." })
                        return@post
                    }
                    data.chats.removeAll { it.id == chat.id }
                    save()
                    updateSecureSync()
                    scheduleSecureSync()
                    navigateRoot(Dest.Chats)
                }
            }
        }
        .setNegativeButton("Cancel", null)
        .create()
        .also { Ui.secureDialog(this, it) }
}
