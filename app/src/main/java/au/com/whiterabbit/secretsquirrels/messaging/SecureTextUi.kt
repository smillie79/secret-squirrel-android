package au.com.whiterabbit.secretsquirrels.messaging

import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.Chat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.Message
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.ui.Ui
import au.com.whiterabbit.secretsquirrels.ui.self

private val SECURE_FINGERPRINT = Regex("[0-9a-f]{64}")

internal fun MainActivity.secureTextStateLabel(state: String): String = when (state) {
    "local" -> "Saved on this phone"
    "queued" -> "Queued"
    "relay_accepted" -> "Relay accepted"
    "delivered" -> "Delivered"
    "read" -> "Read"
    else -> "Saved on this phone"
}

internal fun MainActivity.syncOnChatOpen(chatId: String, showMessage: Boolean = false) {
    val chat = data.chatById(chatId) ?: return
    val contact = data.contactById(chat.contactId) ?: return
    if (!SecureTextBridge.available || contact.isComsend()) return
    if (contact.secureTextPaired) {
        markSecureMessagesRead(chatId)
        scheduleSecureSync(showMessage)
    } else if (SECURE_FINGERPRINT.matches(contact.secureTextFingerprint)) {
        scheduleSecureSync(showMessage)
    }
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
    val peers = data.contacts
        .filter { it.handle.isNotBlank() && SECURE_FINGERPRINT.matches(it.secureTextFingerprint) }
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
            if (secureSyncQueued) {
                secureSyncQueued = false
                scheduleSecureSync(showMessage = false)
            }
        }
    }
}

internal fun MainActivity.handleSecureSend(chatId: String, contactId: String, text: String) {
    if (!SecureTextBridge.available) return
    val contact = data.contactById(contactId)
    val chat = data.chatById(chatId)
    if (contact == null || chat == null) return
    if (!contact.secureTextPaired || !SECURE_FINGERPRINT.matches(contact.secureTextFingerprint)) {
        navigate(Dest.SecureSetup(contactId))
        return
    }
    if (text.toByteArray(Charsets.UTF_8).size > 4096) {
        Ui.toast(this, "Keep secure text to 4096 bytes or fewer.")
        return
    }
    val handle = data.identity.handle
    val peerHandle = contact.handle
    val peerFingerprint = contact.secureTextFingerprint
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
        if (SECURE_FINGERPRINT.matches(peer.fingerprint) &&
            (!contact.secureTextPaired || contact.secureTextFingerprint != peer.fingerprint)
        ) {
            contact.secureTextPaired = true
            contact.secureTextFingerprint = peer.fingerprint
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
    val newlyReceived = ArrayList<String>()
    for (message in result.inbound) {
        val contact = data.contacts.firstOrNull {
            it.handle.equals(message.fromHandle, ignoreCase = true)
        } ?: continue
        val chat = data.chatForContact(contact.id) ?: Chat(
            contactId = contact.id,
            disappearingSeconds = data.settings.defaultDisappearing
        ).also { data.chats.add(it) }
        if (chat.messages.any { it.secureRef == message.envelopeId }) continue
        val inbound = Message(
            kind = MsgKind.TEXT,
            text = message.text,
            outgoing = false,
            timestamp = System.currentTimeMillis(),
            state = "delivered",
            secureRef = message.envelopeId
        )
        chat.messages.add(inbound)
        chat.updatedAt = inbound.timestamp
        if (chat.id != activeChatId) chat.unread += 1
        changed = true
        newlyReceived.add(message.envelopeId)
        if (chat.id == activeChatId && SECURE_FINGERPRINT.matches(contact.secureTextFingerprint)) {
            // The chat screen is rebuilt below before marking presented messages read.
            markReadAfterRender(chat.id)
        }
    }
    if (changed) {
        save()
        val canRender = current is Dest.Chats || current is Dest.Verify ||
            current is Dest.SecureSetup ||
            (current is Dest.ChatScreen && (!userIsTyping() || newlyReceived.isNotEmpty()))
        if (canRender) render()
    }
    if (showMessage && result.message.isNotBlank()) Ui.toast(this, result.message)
}

private fun MainActivity.markReadAfterRender(chatId: String) {
    uiHandler.post {
        if (!isFinishing && !isDestroyed && (current as? Dest.ChatScreen)?.chatId == chatId) {
            markSecureMessagesRead(chatId)
        }
    }
}

internal fun MainActivity.renderSecureSetup(contactId: String): LinearLayout {
    val contact = data.contactById(contactId)
        ?: return screenScaffold("Secure text") { col ->
            col.addView(Ui.body(this, "This contact is no longer available."))
        }
    if (!SecureTextBridge.available) {
        return screenScaffold("Secure text") { col ->
            col.addView(Ui.heading(this, "Not available in this build", 18f))
            col.addView(Ui.body(this, "This is the local-only preview build. Tor secure text is included only in the 0.3.0 candidate build.", 14f))
        }
    }
    if (contact.isComsend() || contact.handle.isBlank()) {
        return screenScaffold("Secure text") { col ->
            col.addView(Ui.heading(this, "Secret Squirrel contact needed", 18f))
            col.addView(Ui.body(this, "Secure text uses a Secret Squirrel #handle. Current Comsend mixed chats stay recorded by Comsend and are not end-to-end encrypted.", 14f))
        }
    }
    val handle = data.identity.handle
    val hasToken = SecureTextBridge.hasToken(this, handle)
    val localFingerprint = SecureTextBridge.localFingerprint(this, handle)
    val paired = contact.secureTextPaired && SECURE_FINGERPRINT.matches(contact.secureTextFingerprint)
    return screenScaffold("Secure text") { col ->
        col.addView(Ui.card(this, 14).apply {
            addView(Ui.heading(self, "Tor secure text", 18f))
            addView(Ui.body(self, "Text messages in this conversation are end-to-end encrypted with OpenMLS over Tor. Delivery works while Secret Squirrel is open and Orbot is connected; there is no background push yet. Direct connections are never used.", 13f))
            addView(Ui.muted(self, "Compare the 60-digit safety number with ${contact.label()} in person or over a channel you already trust before sharing anything private.", 12f).apply {
                setPadding(0, dp(8), 0, 0)
            })
        })
        if (secureTextSetupMessage.isNotBlank()) {
            col.addView(Ui.card(this, 12).apply {
                addView(Ui.body(self, secureTextSetupMessage, 13f))
            })
        }
        col.addView(Ui.sectionLabel(this, "1 · Relay token"))
        col.addView(Ui.card(this, 14).apply {
            addView(Ui.body(self, if (hasToken) "Relay token saved on this phone." else "Enter the private relay token issued for your #handle. It is stored encrypted on this phone and is never exported.", 13f))
            if (!hasToken || secureTextTokenReplace) {
                val tokenInput = Ui.editText(
                    self,
                    "Relay token (64 hex characters)",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                )
                tokenInput.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
                addView(tokenInput)
                addView(Ui.primaryButton(self, "Save relay token") {
                    val token = tokenInput.text.toString().trim().lowercase()
                    if (!SecureTextBridge.saveToken(self, handle, token)) {
                        Ui.toast(self, "That relay token is not valid.")
                        return@primaryButton
                    }
                    tokenInput.text.clear()
                    secureTextTokenReplace = false
                    secureTextSetupMessage = "Relay token saved encrypted on this phone."
                    render()
                })
            } else {
                addView(Ui.secondaryButton(self, "Replace relay token") {
                    secureTextTokenReplace = true
                    render()
                })
            }
        })
        col.addView(Ui.sectionLabel(this, "2 · Your secure fingerprint"))
        col.addView(Ui.card(this, 14).apply {
            addView(Ui.body(self, "Show this fingerprint to your contact on a channel you trust. It is not a secret; it proves which phone holds your secure-text identity.", 13f))
            val fpView = Ui.text(
                self,
                localFingerprint ?: "Secure identity not created yet",
                12f,
                Ui.color(self, R.color.ss_text)
            ).apply {
                setTextIsSelectable(true)
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            addView(fpView)
        })
        col.addView(Ui.sectionLabel(this, "3 · Pair this contact"))
        col.addView(Ui.card(this, 14).apply {
            if (paired) {
                addView(Ui.heading(self, "Paired with ${contact.label()}", 17f))
                addView(Ui.muted(self, "Messages you send now use Tor secure text. Delivery status is shown beside each outgoing message.", 12f))
                addView(Ui.primaryButton(self, "Sync now") {
                    secureTextSetupMessage = ""
                    scheduleSecureSync(showMessage = true)
                })
                addView(Ui.secondaryButton(self, "Verify safety number") {
                    navigate(Dest.Verify(contact.id))
                })
            } else {
                addView(Ui.heading(self, "Not paired yet", 17f))
                addView(Ui.muted(self, "Option A — this phone creates an invite:", 12f))
                addView(Ui.secondaryButton(self, "Create invite") {
                    if (!SecureTextBridge.hasToken(self, handle)) {
                        Ui.toast(self, "Save your relay token first.")
                        return@secondaryButton
                    }
                    secureTextSetupMessage = "Publishing invite over Tor…"
                    render()
                    val appContext = applicationContext
                    io.execute {
                        val result = SecureTextBridge.publishPairing(appContext, handle)
                        uiHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            secureTextSetupMessage = result.message.ifBlank { if (result.ok) "Invite ready." else "Could not publish invite." }
                            if (!result.ok) Ui.toast(self, secureTextSetupMessage)
                            render()
                        }
                    }
                })
                addView(Ui.muted(self, "Option B — this phone pairs with their invite:", 12f).apply {
                    setPadding(0, dp(10), 0, 0)
                })
                val fpInput = Ui.editText(
                    self,
                    "Other phone's 64-character secure fingerprint",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    maxLength = 64,
                    value = contact.secureTextFingerprint
                )
                fpInput.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
                addView(fpInput)
                addView(Ui.primaryButton(self, "Pair with ${contact.label()}") {
                    val fingerprint = fpInput.text.toString().trim().lowercase()
                    if (!SECURE_FINGERPRINT.matches(fingerprint)) {
                        Ui.toast(self, "Enter the other phone's full 64-character secure fingerprint.")
                        return@primaryButton
                    }
                    if (!SecureTextBridge.hasToken(self, handle)) {
                        Ui.toast(self, "Save your relay token first.")
                        return@primaryButton
                    }
                    secureTextSetupMessage = "Pairing over Tor…"
                    render()
                    val appContext = applicationContext
                    val peerHandle = contact.handle
                    val contactIdLocal = contact.id
                    io.execute {
                        val result = SecureTextBridge.pairWith(appContext, handle, peerHandle, fingerprint)
                        uiHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            if (result.ok) {
                                val target = data.contactById(contactIdLocal)
                                if (target != null) {
                                    target.secureTextPaired = true
                                    target.secureTextFingerprint = result.peerFingerprint.ifBlank { fingerprint }
                                    save()
                                }
                            }
                            secureTextSetupMessage = result.message.ifBlank { if (result.ok) "Paired." else "Could not pair." }
                            if (!result.ok) Ui.toast(self, secureTextSetupMessage)
                            render()
                        }
                    }
                })
                addView(Ui.secondaryButton(self, "Save fingerprint & sync") {
                    val fingerprint = fpInput.text.toString().trim().lowercase()
                    if (!SECURE_FINGERPRINT.matches(fingerprint)) {
                        Ui.toast(self, "Enter the other phone's full 64-character secure fingerprint.")
                        return@secondaryButton
                    }
                    contact.secureTextFingerprint = fingerprint
                    save()
                    secureTextSetupMessage = "Checking the relay over Tor…"
                    render()
                    scheduleSecureSync(showMessage = true)
                })
            }
        })
        col.addView(Ui.muted(this, "Attachments and voice notes are not sent over secure text in this candidate. They stay on this phone for now.", 12f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(14), dp(4), dp(6))
        })
    }
}
