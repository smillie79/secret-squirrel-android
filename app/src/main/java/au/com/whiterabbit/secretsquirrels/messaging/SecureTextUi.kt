package au.com.whiterabbit.secretsquirrels.messaging

import au.com.whiterabbit.secretsquirrels.calling.recordFinishedCalls
import au.com.whiterabbit.secretsquirrels.calling.callArrived
import android.app.AlertDialog
import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.Contact
import au.com.whiterabbit.secretsquirrels.Chat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.attachments.FileState
import au.com.whiterabbit.secretsquirrels.attachments.moveFiles
import au.com.whiterabbit.secretsquirrels.contacts.ContactPolicy
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.Message
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.ui.Ui

private val SECURE_FINGERPRINT = Regex("[0-9a-f]{64}")

internal fun MainActivity.secureTextStateLabel(state: String): String = when (state) {
    "local" -> "Saved on this phone"
    "queued" -> if (au.com.whiterabbit.secretsquirrels.transport.PhoneCarry.included(this) &&
        au.com.whiterabbit.secretsquirrels.lora.SecureRouteStore.get(this) ==
        au.com.whiterabbit.secretsquirrels.lora.SecureRoutePolicy.P2P_FIRST
    ) "Trying nearby first" else "Waiting to send"
    FileState.WAITING -> "Waiting for a connection"
    FileState.SENDING -> "Sending"
    FileState.REFUSED -> "Not sent. Over today's limit, or too big"
    "lora_sent" -> "Handed to LoRa radio"
    "relay_accepted" -> "Sent"
    "delivered" -> "Delivered"
    "read" -> "Read"
    else -> "Saved on this phone"
}

internal fun MainActivity.securePeers(): List<SecureTextPeer> = data.contacts
    .filter { !it.isComsend() && it.handle.isNotBlank() }
    .map { SecureTextPeer(it.handle, it.secureTextFingerprint) }

internal fun MainActivity.syncOnChatOpen(chatId: String, showMessage: Boolean = false) {
    val chat = data.chatById(chatId) ?: return
    val contact = data.contactById(chat.contactId) ?: return
    if (!SecureTextBridge.available || contact.isComsend() || contact.handle.isBlank()) return
    if (contact.secureTextPaired && SECURE_FINGERPRINT.matches(contact.secureTextFingerprint)) {
        markSecureMessagesRead(chatId)
    }
    scheduleSecureSync(showMessage)
}

internal fun MainActivity.markSecureMessagesRead(chatId: String) {
    if (!SecureTextBridge.available) return
    val chat = data.chatById(chatId) ?: return
    val ids = chat.messages
        .filter { !it.outgoing && it.secureRef.isNotBlank() && it.state != "read" }
        .map { it.secureRef }
    if (ids.isEmpty()) return
    for (m in chat.messages) {
        if (m.secureRef in ids) m.state = "read"
    }
    save()
    val handle = data.identity.handle
    val readReceipts = data.settings.readReceipts
    val appContext = applicationContext
    io.execute {
        val result = SecureTextBridge.markRead(appContext, handle, ids, readReceipts)
        uiHandler.post {
            if (!isFinishing && !isDestroyed) applySecureSyncResult(result, showMessage = false)
        }
    }
}

internal fun MainActivity.scheduleSecureSync(showMessage: Boolean = false) {
    if (!SecureTextBridge.available || !hasIdentity || cleanupBlocked != null) return
    val handle = data.identity.handle
    if (handle.isBlank()) return
    if (secureSyncInFlight) {
        secureSyncQueued = true
        return
    }
    secureSyncInFlight = true
    val readReceipts = data.settings.readReceipts
    val peers = securePeers()
    val toPair = data.contacts
        .filter { !it.isComsend() && !it.blocked && !it.localOnly && it.handle.isNotBlank() }
        .map { SecureTextPeer(it.handle, it.secureTextFingerprint) }
    val appContext = applicationContext
    io.execute {
        val result = SecureTextBridge.sync(appContext, handle, readReceipts, peers)
        uiHandler.post {
            if (isFinishing || isDestroyed) {
                secureSyncInFlight = false
                return@post
            }
            applySecureSyncResult(result, showMessage)
            secureSyncInFlight = false
            pairContactsEarly(handle, toPair)
            if (secureSyncQueued) {
                secureSyncQueued = false
                scheduleSecureSync(showMessage = false)
            }
        }
    }
}

/** Swaps keys while there is still signal, so a first message can be written without any. */
private fun MainActivity.pairContactsEarly(handle: String, peers: List<SecureTextPeer>) {
    if (peers.isEmpty()) return
    val appContext = applicationContext
    io.execute {
        val paired = SecureTextBridge.pairContacts(appContext, handle, peers)
        if (paired > 0) {
            uiHandler.post { if (!isFinishing && !isDestroyed) scheduleSecureSync() }
        }
    }
}

private const val KEY_CHANGED_NOTE =
    "Their security key has changed. That is normal after a new phone or a reinstall, but it can also mean someone else is using their name."

/** Shown in the chat until the user says the person with the new key is who they think. */
internal fun MainActivity.keyChangedCard(contact: Contact): LinearLayout {
    val card = Ui.card(this, 12)
    card.addView(Ui.body(this, "Is this still ${contact.label()}?", 15f))
    card.addView(Ui.muted(this, "$KEY_CHANGED_NOTE Recent messages here may not be from them.", 12f))
    card.addView(Ui.compactButton(this, "Check it's them") { askIfStillThem(contact) { render() } })
    return card
}

internal fun MainActivity.askIfStillThem(contact: Contact, onAccepted: () -> Unit) {
    val contactId = contact.id
    val keyAsked = contact.secureTextFingerprint
    val dialog = AlertDialog.Builder(this)
        .setTitle("Is this still ${contact.label()}?")
        .setMessage("$KEY_CHANGED_NOTE\n\nRing them or ask in person before you carry on.")
        .setPositiveButton("It's them") { _, _ ->
            val current = data.contactById(contactId) ?: return@setPositiveButton
            // The key may have changed again while the question was open.
            if (current.secureTextFingerprint == keyAsked) {
                ContactPolicy.acceptChangedKey(current)
                save()
                onAccepted()
            } else {
                render()
            }
        }
        .setNeutralButton("Compare codes") { _, _ -> navigate(Dest.Verify(contactId)) }
        .setNegativeButton("Not now", null)
        .create()
    Ui.secureDialog(this, dialog)
}

internal fun MainActivity.handleSecureSend(chatId: String, contactId: String, text: String) {
    if (!SecureTextBridge.available) return
    val contact = data.contactById(contactId)
    val chat = data.chatById(chatId)
    if (chat == null) return
    if (chat.kind == "group") {
        if (text.toByteArray(Charsets.UTF_8).size > 4096) {
            Ui.toast(this, "Keep secure text to 4096 bytes or fewer.")
            return
        }
        val handle = data.identity.handle
        val groupId = chat.groupId
        val appContext = applicationContext
        io.execute {
            val queued = SecureTextBridge.queueGroupText(appContext, handle, groupId, text)
            uiHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (!queued.ok) {
                    Ui.toast(this, queued.message)
                    return@post
                }
                val currentChat = data.chatById(chatId) ?: return@post
                val message = Message(
                    kind = MsgKind.TEXT,
                    text = text,
                    outgoing = true,
                    timestamp = System.currentTimeMillis(),
                    state = queued.state.ifBlank { "queued" },
                    secureRef = queued.envelopeId,
                    senderHandle = handle
                )
                currentChat.messages.add(message)
                currentChat.updatedAt = message.timestamp
                save()
                val dest = current as? Dest.ChatScreen
                if (dest?.chatId == chatId) render()
                updateSecureSync()
                scheduleSecureSync()
            }
        }
        return
    }
    if (contact == null) return
    if (contact.isComsend() || contact.handle.isBlank()) {
        Ui.toast(this, "Encrypted messaging is for Secret Squirrel contacts.")
        return
    }
    if (text.toByteArray(Charsets.UTF_8).size > 4096) {
        Ui.toast(this, "Keep secure text to 4096 bytes or fewer.")
        return
    }
    if (ContactPolicy.askBeforeSending(contact)) {
        askIfStillThem(contact) { handleSecureSend(chatId, contactId, text) }
        return
    }
    val handle = data.identity.handle
    val peerHandle = contact.handle
    val peerFingerprint = contact.secureTextFingerprint
    val contactIdLocal = contact.id
    val appContext = applicationContext
    io.execute {
        val queued = SecureTextBridge.queueText(
            appContext,
            handle,
            peerHandle,
            peerFingerprint,
            text
        )
        uiHandler.post {
            if (isFinishing || isDestroyed) return@post
            if (!queued.ok) {
                Ui.toast(this, queued.message)
                return@post
            }
            if (queued.paired && SECURE_FINGERPRINT.matches(queued.peerFingerprint)) {
                val target = data.contactById(contactIdLocal)
                if (target != null) {
                    ContactPolicy.applySecureTextFingerprint(target, queued.peerFingerprint)
                    save()
                }
            }
            val currentChat = data.chatById(chatId) ?: return@post
            val message = Message(
                kind = MsgKind.TEXT,
                text = text,
                outgoing = true,
                timestamp = System.currentTimeMillis(),
                state = queued.state.ifBlank { "queued" },
                secureRef = queued.envelopeId
            )
            currentChat.messages.add(message)
            currentChat.updatedAt = message.timestamp
            save()
            val dest = current as? Dest.ChatScreen
            if (dest?.chatId == chatId) render()
            updateSecureSync()
            scheduleSecureSync()
        }
    }
}

private fun MainActivity.applySecureSyncResult(result: SecureTextSyncResult, showMessage: Boolean) {
    var changed = false
    for (peer in result.pairedPeers) {
        val contact = data.contacts.firstOrNull {
            it.handle.equals(peer.handle, ignoreCase = true)
        } ?: continue
        val beforePaired = contact.secureTextPaired
        val beforeFp = contact.secureTextFingerprint
        val beforeVerified = contact.verified
        val beforeKeyChanged = contact.keyChanged
        ContactPolicy.applySecureTextFingerprint(contact, peer.fingerprint)
        if (contact.secureTextPaired != beforePaired ||
            contact.secureTextFingerprint != beforeFp ||
            contact.verified != beforeVerified ||
            contact.keyChanged != beforeKeyChanged
        ) {
            changed = true
        }
    }
    if (result.statuses.isNotEmpty()) {
        val statusById = result.statuses.associate { it.envelopeId to it.state }
        for (chat in data.chats) {
            for (message in chat.messages) {
                val state = statusById[message.secureRef]
                if (state != null && message.state != state) {
                    message.state = state
                    changed = true
                }
            }
        }
    }
    val activeChatId = (current as? Dest.ChatScreen)?.chatId
    for (event in result.groupEvents) {
        if (event.kind == "removed") {
            val before = data.chats.size
            data.chats.removeAll { it.kind == "group" && it.groupId == event.groupId }
            if (data.chats.size != before) {
                changed = true
                Ui.toast(this, "You were removed from the group.")
            }
            continue
        }
        if (event.kind == "welcome" || event.kind == "commit") {
            if (data.chats.none { it.kind == "group" && it.groupId == event.groupId }) {
                data.chats.add(Chat(kind = "group", groupId = event.groupId, groupName = "Group chat"))
                changed = true
            }
        }
        // Pending owner commits (including a member's leave proposal) are confirmed by
        // the transport on every sync, including background wakeups, so no UI follow-up
        // is needed here.
    }
    val importedIds = LinkedHashSet<String>()
    for (message in result.inbound) {
        val body = MessageBody.parse(message.text)
        if (message.groupId.isNotBlank()) {
            val groupChat = data.chats.firstOrNull { it.kind == "group" && it.groupId == message.groupId }
                ?: Chat(kind = "group", groupId = message.groupId, groupName = "Group chat").also { data.chats.add(it) }
            if (groupChat.messages.any { it.secureRef == message.envelopeId }) {
                importedIds.add(message.envelopeId)
                continue
            }
            if (body is MessageBody.Call) {
                // Calls are between two people. Nothing in a group can make a phone ring.
                importedIds.add(message.envelopeId)
                continue
            }
            val inbound = arrivedMessage(message, body)
            groupChat.messages.add(inbound)
            groupChat.updatedAt = inbound.timestamp
            if (groupChat.id != activeChatId) groupChat.unread += 1
            importedIds.add(message.envelopeId)
            changed = true
            continue
        }
        val contact = data.contacts.firstOrNull {
            it.handle.equals(message.fromHandle, ignoreCase = true)
        } ?: continue
        val chat = data.chatForContact(contact.id) ?: Chat(
            contactId = contact.id,
            disappearingSeconds = data.settings.defaultDisappearing
        ).also { data.chats.add(it) }
        if (body is MessageBody.Call) {
            importedIds.add(message.envelopeId)
            if (callArrived(contact, chat, body.signal)) changed = true
            continue
        }
        if (chat.messages.any { it.secureRef == message.envelopeId }) {
            importedIds.add(message.envelopeId)
            continue
        }
        val inbound = arrivedMessage(message, body)
        chat.messages.add(inbound)
        chat.updatedAt = inbound.timestamp
        if (chat.id != activeChatId) chat.unread += 1
        importedIds.add(message.envelopeId)
        changed = true
        if (chat.id == activeChatId && SECURE_FINGERPRINT.matches(contact.secureTextFingerprint)) {
            markReadAfterRender(chat.id)
        }
    }
    // Persist the PIN-protected vault before removing the redundant MLS-ledger
    // plaintext copy, so a crash cannot lose the message.
    if (changed) save()
    if (importedIds.isNotEmpty() && SecureTextBridge.available && data.identity.handle.isNotBlank()) {
        val handle = data.identity.handle
        val appContext = applicationContext
        val ids = importedIds.toList()
        io.execute { SecureTextBridge.scrubInbound(appContext, handle, ids) }
    }
    if (changed) {
        val canRender = current is Dest.Chats || current is Dest.Verify ||
            (current is Dest.ChatScreen && (!userIsTyping() || result.inbound.isNotEmpty()))
        if (canRender) render()
        updateSecureSync()
    }
    recordFinishedCalls()
    moveFiles()
    if (showMessage && result.message.isNotBlank()) Ui.toast(this, result.message)
}

private fun arrivedMessage(from: SecureTextInbound, body: MessageBody): Message {
    val ticket = (body as? MessageBody.File)?.ticket
    return Message(
        kind = ticket?.kind ?: MsgKind.TEXT,
        text = (body as? MessageBody.Words)?.text.orEmpty(),
        fileName = ticket?.name.orEmpty(),
        mime = ticket?.mime.orEmpty(),
        durationSeconds = ticket?.seconds ?: 0,
        fileTicket = ticket?.toJson()?.toString().orEmpty(),
        outgoing = false,
        timestamp = System.currentTimeMillis(),
        state = "delivered",
        secureRef = from.envelopeId,
        senderHandle = if (from.groupId.isNotBlank()) from.fromHandle else ""
    )
}

private fun MainActivity.markReadAfterRender(chatId: String) {
    uiHandler.post {
        if (!isFinishing && !isDestroyed && (current as? Dest.ChatScreen)?.chatId == chatId) {
            markSecureMessagesRead(chatId)
        }
    }
}
