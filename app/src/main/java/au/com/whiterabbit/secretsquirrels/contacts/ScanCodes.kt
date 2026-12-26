package au.com.whiterabbit.secretsquirrels.contacts

import au.com.whiterabbit.secretsquirrels.Handles
import au.com.whiterabbit.secretsquirrels.Invite
import au.com.whiterabbit.secretsquirrels.Invites
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A 60-digit safety number and which keys it covers: the messaging (MLS) keys once two
 * people are paired, or only their profile keys before that. Numbers made from different
 * keys can never match, so they must not be compared.
 */
data class SafetyCode(val number: String, val messagingKeys: Boolean)

/** Text carried by QR codes, and the decision about what a scanned one means. No Android. */
object ScanCodes {
    private const val VERIFY_PREFIX = "ss://verify?"
    private val NUMBER = Regex("^[0-9]{60}$")

    sealed class Result {
        object NotOurs : Result()
        object OwnCode : Result()
        object ExpiredInvite : Result()
        data class OpenInvite(val invite: Invite) : Result()
        /** A good code, but from somebody other than the contact on screen. */
        data class WrongPerson(val handle: String) : Result()
        data class NotAContact(val handle: String) : Result()
        /** One phone has messaging keys for the other and one has not. */
        data class NotReady(val handle: String) : Result()
        data class Match(val handle: String) : Result()
        data class Mismatch(val handle: String) : Result()
    }

    /** What this phone shows so the other person can check the safety number by camera. */
    fun encodeVerify(ownHandle: String, code: SafetyCode): String =
        VERIFY_PREFIX + "handle=" + URLEncoder.encode(ownHandle, "UTF-8") +
            "&sn=" + code.number + "&keys=" + if (code.messagingKeys) "m" else "p"

    /**
     * [expectedHandle] is the contact whose screen the scan started from, if any.
     * [safetyFor] gives this phone's own number for a contact, or null when it has none.
     */
    fun evaluate(
        raw: String,
        ownHandle: String,
        expectedHandle: String?,
        now: Long,
        isContact: (String) -> Boolean,
        safetyFor: (String) -> SafetyCode?
    ): Result {
        val text = raw.trim()
        val verify = parseVerify(text)
        // A shop's QR code can be any plain word, so a bare handle must start with '#'.
        val couldBeInvite = verify == null &&
            (text.startsWith("ss://", ignoreCase = true) || text.startsWith("#"))
        val invite = if (couldBeInvite) Invites.parse(text) else null
        val handle = verify?.first ?: invite?.handle ?: return Result.NotOurs
        if (handle.equals(ownHandle, ignoreCase = true)) return Result.OwnCode
        if (!expectedHandle.isNullOrBlank() && !handle.equals(expectedHandle, ignoreCase = true)) {
            return Result.WrongPerson(handle)
        }
        if (verify == null) {
            val offer = invite ?: return Result.NotOurs
            val expired = offer.token.isNotBlank() && offer.isExpired(now)
            return if (expired) Result.ExpiredInvite else Result.OpenInvite(offer)
        }
        if (!isContact(handle)) return Result.NotAContact(handle)
        val mine = safetyFor(handle) ?: return Result.NotReady(handle)
        val theirs = verify.second
        return when {
            mine.messagingKeys != theirs.messagingKeys -> Result.NotReady(handle)
            mine.number == theirs.number -> Result.Match(handle)
            else -> Result.Mismatch(handle)
        }
    }

    private fun parseVerify(text: String): Pair<String, SafetyCode>? {
        if (!text.startsWith(VERIFY_PREFIX, ignoreCase = true)) return null
        val fields = HashMap<String, String>()
        for (part in text.substringAfter("?").split("&")) {
            val split = part.indexOf('=')
            if (split <= 0) return null
            val value = try {
                URLDecoder.decode(part.substring(split + 1), "UTF-8")
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (fields.put(part.substring(0, split), value) != null) return null
        }
        val handle = Handles.canonical(fields["handle"].orEmpty()) ?: return null
        val number = fields["sn"].orEmpty()
        if (!NUMBER.matches(number)) return null
        val messagingKeys = when (fields["keys"]) {
            "m" -> true
            "p" -> false
            else -> return null
        }
        return handle to SafetyCode(number, messagingKeys)
    }
}
