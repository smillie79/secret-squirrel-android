package au.com.whiterabbit.secretsquirrels.messaging

import au.com.whiterabbit.secretsquirrels.attachments.FileTicket
import au.com.whiterabbit.secretsquirrels.calling.CallSignal
import org.json.JSONObject

/**
 * What one encrypted message holds: words, a ticket for a file, or a step in setting up a
 * call. All three travel the same way, so the servers cannot tell them apart by type.
 *
 * Tickets and call steps start with a plain sentence for phones on an older version.
 */
sealed class MessageBody {
    data class Words(val text: String) : MessageBody()
    data class File(val ticket: FileTicket) : MessageBody()
    data class Call(val signal: CallSignal) : MessageBody()

    companion object {
        /** An invisible character nobody types, on a line of its own before the data. */
        private const val MARK = "\n\u2063"

        fun file(ticket: FileTicket): String {
            val what = when (ticket.kind) {
                MsgKind.PHOTO -> "Photo"
                MsgKind.VOICE -> "Voice note"
                else -> "File"
            }
            return "$what. Update Secret Squirrel to open it.$MARK" +
                JSONObject().put("t", "file").put("f", ticket.toJson())
        }

        fun call(signal: CallSignal): String =
            "Secret Squirrel call. Update the app to answer.$MARK" +
                JSONObject().put("t", "call").put("c", signal.toJson())

        fun parse(text: String): MessageBody {
            val at = text.indexOf(MARK)
            if (at < 0) return Words(text)
            val plain = Words(text.substring(0, at))
            val data = runCatching { JSONObject(text.substring(at + MARK.length)) }.getOrNull() ?: return plain
            return when (data.optString("t")) {
                "file" -> data.optJSONObject("f")?.let(FileTicket::fromJson)?.let(::File)
                "call" -> data.optJSONObject("c")?.let(CallSignal::fromJson)?.let(::Call)
                else -> null
            } ?: plain
        }
    }
}
