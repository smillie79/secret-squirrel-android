package au.com.whiterabbit.secretsquirrels.attachments

import android.app.AlertDialog
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import au.com.whiterabbit.secretsquirrels.Chat
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.Message
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.contacts.ContactPolicy
import au.com.whiterabbit.secretsquirrels.messaging.MessageBody
import au.com.whiterabbit.secretsquirrels.messaging.MsgKind
import au.com.whiterabbit.secretsquirrels.messaging.playVoice
import au.com.whiterabbit.secretsquirrels.messaging.scheduleSecureSync
import au.com.whiterabbit.secretsquirrels.messaging.updateSecureSync
import au.com.whiterabbit.secretsquirrels.transport.FileMove
import au.com.whiterabbit.secretsquirrels.transport.InternetRoute
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import au.com.whiterabbit.secretsquirrels.transport.SecureTextQueueResult
import au.com.whiterabbit.secretsquirrels.ui.Ui
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** States a message with a file goes through before it becomes an ordinary sent message. */
internal object FileState {
    const val WAITING = "file_waiting"
    const val SENDING = "file_sending"
    const val REFUSED = "file_refused"
    const val GONE = "file_gone"
}

private const val RETRY_MS = 30_000L

/** Files other than photos and voice notes wait for a tap above this size. */
private const val FETCH_WITHOUT_ASKING = 2 * 1024 * 1024

internal fun MainActivity.sendsOverInternet(chat: Chat): Boolean {
    if (!SecureTextBridge.available) return false
    if (chat.kind == "group") return true
    val contact = data.contactById(chat.contactId) ?: return false
    return !contact.isComsend() && contact.handle.isNotBlank()
}

// ------------------------------------------------------------------ choosing something

/** Reads a photo or file off the screen's thread, then sends it. */
internal fun MainActivity.attachUri(chatId: String, uri: Uri, preferPhoto: Boolean) {
    filesIo.execute {
        try {
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            val photo = if (mime.startsWith("image/") || preferPhoto && !mime.startsWith("video/")) {
                MediaFiles.preparePhoto(this, uri)
            } else {
                null
            }
            val name = MediaFiles.displayName(this, uri) ?: if (photo != null) "Photo" else "File"
            val bytes = photo ?: MediaFiles.readLimited(this, uri, SharedFile.MAX_BYTES)
            if (bytes.isEmpty()) throw IOException("empty")
            val mediaId = store.saveMedia(bytes)
            runOnUiThread {
                if (photo != null) {
                    addMediaMessage(chatId, MsgKind.PHOTO, mediaId, "$name.jpg".replace(IMAGE_EXTENSION, ".jpg"), "image/jpeg")
                } else {
                    addMediaMessage(chatId, MsgKind.FILE, mediaId, name, mime)
                }
            }
        } catch (_: IOException) {
            runOnUiThread { Ui.toast(this, "That is over 20 MB, or could not be read.") }
        } catch (_: Exception) {
            runOnUiThread { Ui.toast(this, "That could not be attached.") }
        }
    }
}

private val IMAGE_EXTENSION = Regex("(\\.[A-Za-z0-9]{2,5})?\\.jpg$")

/** The camera can only write to a file, so it is deleted the moment it has been read. */
internal fun MainActivity.keepCameraPhoto(chatId: String, file: File) {
    filesIo.execute {
        val mediaId = try {
            MediaFiles.preparePhoto(this, Uri.fromFile(file))?.let(store::saveMedia)
        } catch (_: Exception) {
            null
        } finally {
            file.delete()
        }
        runOnUiThread {
            if (mediaId != null) {
                addMediaMessage(chatId, MsgKind.PHOTO, mediaId, "Photo.jpg", "image/jpeg")
            } else {
                Ui.toast(this, "Could not keep that photo.")
            }
        }
    }
}

internal fun MainActivity.addMediaMessage(
    chatId: String,
    kind: String,
    mediaId: String,
    fileName: String,
    mime: String,
    seconds: Int = 0
) {
    val chat = data.chatById(chatId) ?: return
    val message = Message(
        kind = kind,
        mediaId = mediaId,
        fileName = fileName,
        mime = mime,
        durationSeconds = seconds,
        outgoing = true,
        timestamp = System.currentTimeMillis(),
        state = if (sendsOverInternet(chat)) FileState.WAITING else "local"
    )
    chat.messages.add(message)
    chat.updatedAt = message.timestamp
    save()
    if (current is Dest.ChatScreen) render()
    moveFiles()
}

// ------------------------------------------------------------------ sending and fetching

/** Sends the next waiting file, or fetches the next one that arrived. One at a time. */
internal fun MainActivity.moveFiles() {
    if (fileMoveBusy || !SecureTextBridge.available || !sessionUnlocked || !hasIdentity) return
    if (InternetRoute.light) return
    val now = System.currentTimeMillis()
    for (chat in data.chats) {
        val contact = data.contactById(chat.contactId)
        if (chat.kind != "group" && (contact == null || contact.blocked)) continue
        val mayWrite = contact == null || !ContactPolicy.askBeforeSending(contact)
        for (message in chat.messages) {
            if ((fileRetryAt[message.id] ?: 0L) > now) continue
            if (message.outgoing && message.mediaId.isNotBlank()) {
                val waits = message.state == FileState.WAITING || message.state == FileState.SENDING
                if (waits && mayWrite && sendsOverInternet(chat)) return sendFile(chat, message)
            } else if (!message.outgoing && message.fileTicket.isNotBlank() && message.state != FileState.GONE) {
                val ticket = ticketOf(message) ?: continue
                val asked = message.id in filesAskedFor
                if (asked || ticket.kind != MsgKind.FILE || ticket.size <= FETCH_WITHOUT_ASKING) {
                    return fetchFile(chat, message, ticket)
                }
            }
        }
    }
}

private fun ticketOf(message: Message): FileTicket? =
    runCatching { FileTicket.fromJson(JSONObject(message.fileTicket)) }.getOrNull()

private fun MainActivity.sendFile(chat: Chat, message: Message) {
    fileMoveBusy = true
    message.state = FileState.SENDING
    val handle = data.identity.handle
    val contact = data.contactById(chat.contactId)
    val peerHandle = contact?.handle.orEmpty()
    val peerFingerprint = contact?.secureTextFingerprint.orEmpty()
    val groupId = chat.groupId
    val isGroup = chat.kind == "group"
    val copy = message.copy()
    val appContext = applicationContext
    filesIo.execute {
        var queued: SecureTextQueueResult? = null
        val moved = try {
            val plain = store.readMedia(copy.mediaId) ?: throw IOException("missing")
            val locked = SharedFile.lock(plain, copy.kind, copy.fileName, copy.mime, copy.durationSeconds)
            val put = SecureTextBridge.putFile(handle, locked.ticket.id, locked.ticket.dropKey, locked.bytes)
            if (put == FileMove.DONE) {
                val body = MessageBody.file(locked.ticket)
                queued = if (isGroup) {
                    SecureTextBridge.queueGroupText(appContext, handle, groupId, body)
                } else {
                    SecureTextBridge.queueText(appContext, handle, peerHandle, peerFingerprint, body)
                }
                if (queued.ok) FileMove.DONE else FileMove.LATER
            } else {
                put
            }
        } catch (_: Exception) {
            FileMove.REFUSED
        }
        uiHandler.post {
            fileMoveBusy = false
            finishSending(message.id, moved, queued)
        }
    }
}

private fun MainActivity.finishSending(messageId: String, moved: FileMove, queued: SecureTextQueueResult?) {
    val message = findMessage(messageId)?.second
    when {
        // Deleted while it was on its way.
        message == null -> Unit
        moved == FileMove.DONE && queued != null -> {
            message.state = queued.state.ifBlank { "queued" }
            message.secureRef = queued.envelopeId
            scheduleSecureSync()
        }
        moved == FileMove.REFUSED -> message.state = FileState.REFUSED
        else -> {
            message.state = FileState.WAITING
            tryAgainLater(messageId)
        }
    }
    save()
    refreshAfterFile()
    moveFiles()
}

private fun MainActivity.fetchFile(chat: Chat, message: Message, ticket: FileTicket) {
    fileMoveBusy = true
    val handle = data.identity.handle
    val isGroup = chat.kind == "group"
    filesIo.execute {
        val fetched = SecureTextBridge.getFile(handle, ticket.id, ticket.parts)
        val plain = fetched.bytes?.let { SharedFile.unlock(ticket, it) }
        val mediaId = plain?.let { runCatching { store.saveMedia(it) }.getOrNull() }
        val result = when {
            mediaId != null -> FileMove.DONE
            // All of it arrived, but it is not what the sender locked.
            fetched.result == FileMove.DONE && plain == null -> FileMove.GONE
            fetched.result == FileMove.DONE -> FileMove.LATER
            else -> fetched.result
        }
        uiHandler.post {
            fileMoveBusy = false
            val current = findMessage(message.id)?.second
            when {
                current == null -> mediaId?.let(store::deleteMedia)
                result == FileMove.DONE -> {
                    current.mediaId = mediaId.orEmpty()
                    current.fileTicket = ""
                    filesAskedFor.remove(current.id)
                }
                result == FileMove.LATER -> tryAgainLater(current.id)
                else -> current.state = FileState.GONE
            }
            save()
            refreshAfterFile()
            // In a group the others may not have fetched it yet; it expires by itself.
            if (result == FileMove.DONE && !isGroup) {
                filesIo.execute { SecureTextBridge.dropFile(handle, ticket.id, ticket.dropKey) }
            }
            moveFiles()
        }
    }
}

private fun MainActivity.tryAgainLater(messageId: String) {
    fileRetryAt[messageId] = System.currentTimeMillis() + RETRY_MS
    uiHandler.removeCallbacks(fileRetry)
    uiHandler.postDelayed(fileRetry, RETRY_MS + 500L)
}

private fun MainActivity.findMessage(id: String): Pair<Chat, Message>? {
    for (chat in data.chats) chat.messages.firstOrNull { it.id == id }?.let { return chat to it }
    return null
}

private fun MainActivity.refreshAfterFile() {
    if (isFinishing || isDestroyed) return
    if (current is Dest.ChatScreen && !userIsTyping() || current is Dest.Chats) render()
    updateSecureSync()
}

// ------------------------------------------------------------------ showing them in a chat

/** The inside of a chat bubble for a photo, voice note or file. Null for anything else. */
internal fun MainActivity.mediaContent(m: Message, textColor: Int): View? {
    if (m.kind != MsgKind.PHOTO && m.kind != MsgKind.FILE && m.kind != MsgKind.VOICE) return null
    if (m.mediaId.isBlank()) return notHereYet(m, textColor)
    return when (m.kind) {
        MsgKind.PHOTO -> photoContent(m, textColor)
        MsgKind.VOICE -> iconRow(
            if (playingMessageId == m.id) R.drawable.ss_timer else R.drawable.ss_play,
            "Voice note · ${au.com.whiterabbit.secretsquirrels.Formatting.duration(m.durationSeconds)}",
            if (playingMessageId == m.id) "Tap to stop" else "Tap to play",
            textColor
        ) { playVoice(m) }
        else -> iconRow(R.drawable.ss_archive, m.fileName.ifBlank { "File" }, "Tap to save", textColor) {
            offerToSave(m)
        }
    }
}

private fun MainActivity.notHereYet(m: Message, textColor: Int): View {
    val what = when (m.kind) {
        MsgKind.PHOTO -> "Photo"
        MsgKind.VOICE -> "Voice note"
        else -> m.fileName.ifBlank { "File" }
    }
    val size = ticketOf(m)?.let { " · ${sizeLabel(it.size)}" }.orEmpty()
    return when {
        m.state == FileState.GONE || m.fileTicket.isBlank() ->
            iconRow(R.drawable.ss_archive, what, "No longer available. Ask them to send it again.", textColor) {}
        m.id in filesAskedFor || m.kind != MsgKind.FILE && !InternetRoute.light ->
            iconRow(R.drawable.ss_timer, what + size, "On its way", textColor) {
                fileRetryAt.remove(m.id)
                moveFiles()
            }
        else -> iconRow(R.drawable.ss_archive, what + size, "Tap to get it", textColor) {
            if (InternetRoute.light) {
                Ui.toast(this, "Files wait for a normal internet connection.")
                return@iconRow
            }
            filesAskedFor.add(m.id)
            fileRetryAt.remove(m.id)
            render()
            moveFiles()
        }
    }
}

internal fun sizeLabel(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(java.util.Locale.US, bytes / (1024f * 1024f))
    else -> "${(bytes / 1024).coerceAtLeast(1)} KB"
}

private fun MainActivity.iconRow(icon: Int, title: String, hint: String, textColor: Int, onTap: () -> Unit): View {
    val row = Ui.row(this)
    row.minimumHeight = dp(48)
    row.isFocusable = true
    row.addView(Ui.icon(this, icon, "", 22, textColor))
    val column = Ui.column(this).apply { setPadding(dp(8), 0, 0, 0) }
    column.addView(Ui.text(this, title, 15f, textColor, bold = true).apply {
        maxWidth = (resources.displayMetrics.widthPixels * 0.6f).toInt()
    })
    column.addView(Ui.text(this, hint, 12f, textColor))
    row.addView(column)
    row.contentDescription = "$title. $hint"
    row.isClickable = true
    row.setOnClickListener { onTap() }
    return row
}

private fun MainActivity.photoContent(m: Message, textColor: Int): View {
    val picture = thumbnail(m) ?: return iconRow(R.drawable.ss_archive, "Photo", "Could not be shown", textColor) {}
    val width = dp(210)
    val height = (width * picture.height / picture.width.coerceAtLeast(1)).coerceIn(dp(100), dp(280))
    return ImageView(this).apply {
        setImageBitmap(picture)
        contentDescription = "Photo. Tap to open"
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(width, height)
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
            }
        }
        clipToOutline = true
        isFocusable = true
        setOnClickListener { openPhoto(m) }
    }
}

/** A chat is redrawn often, and unlocking every photo each time would make it crawl. */
private fun MainActivity.thumbnail(m: Message): Bitmap? {
    thumbnails.get(m.mediaId)?.let { return it }
    val picture = store.readMedia(m.mediaId)?.let { MediaFiles.decodeThumbnail(it, 720) } ?: return null
    thumbnails.put(m.mediaId, picture)
    return picture
}

private fun MainActivity.openPhoto(m: Message) {
    val picture = store.readMedia(m.mediaId)?.let { MediaFiles.decodeThumbnail(it, 2048) } ?: return
    val view = ImageView(this).apply {
        setImageBitmap(picture)
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = "Photo"
    }
    val dialog = AlertDialog.Builder(this)
        .setView(view)
        .setPositiveButton("Close", null)
        .setNeutralButton("Save to phone") { _, _ -> offerToSave(m) }
        .create()
    Ui.secureDialog(this, dialog)
}

private fun MainActivity.offerToSave(m: Message) {
    val name = m.fileName.ifBlank { if (m.kind == MsgKind.PHOTO) "Photo.jpg" else "File" }
    Ui.confirm(
        this,
        "Save \"$name\" to this phone?",
        "The saved copy is an ordinary file. Secret Squirrel no longer protects it, and other apps may be able to open it." +
            if (m.outgoing || m.kind == MsgKind.PHOTO) "" else " Only open files from people you trust.",
        "Save"
    ) {
        pendingSaveMediaId = m.mediaId
        suppressLockOnce = true
        saveMedia.launch(name)
    }
}

internal fun MainActivity.finishSavingMedia(uri: Uri?) {
    val mediaId = pendingSaveMediaId
    pendingSaveMediaId = null
    if (uri == null || mediaId == null) return
    filesIo.execute {
        val saved = runCatching {
            val bytes = requireNotNull(store.readMedia(mediaId))
            requireNotNull(contentResolver.openOutputStream(uri)).use { it.write(bytes) }
        }.isSuccess
        runOnUiThread { Ui.toast(this, if (saved) "Saved." else "Could not save that.") }
    }
}
