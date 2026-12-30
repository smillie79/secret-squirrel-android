package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.messaging.MsgKind
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object PolicyLinks {
    const val HUB = "https://secret.comsend.com.au/"
    const val TERMS = "https://secret.comsend.com.au/terms/"
    const val PRIVACY = "https://secret.comsend.com.au/privacy/"
    const val SECURITY = "https://secret.comsend.com.au/security/"
}

/**
 * Up to 0.4.9 people could save a Comsend contact for a link between the apps that was never
 * connected. No more can be added. Ones already saved stay readable, and cannot be messaged.
 */
object OldComsendContact {
    const val LABEL = "Comsend contact · can't be messaged"
    const val NOTE = "Secret Squirrel does not connect to Comsend, and nothing you wrote here was sent. You can still read it on this phone, or delete it."
}

object ConnectionPolicy {
    /**
     * Whether a contact is allowed to start a chat or call. Blocked always wins.
     * In friends-only mode the contact must be an explicit friend or have arrived
     * through an invite link. Existing contacts default to friends so upgrades keep working.
     */
    fun canConnect(friendsOnly: Boolean, isFriend: Boolean, invited: Boolean, blocked: Boolean): Boolean =
        !blocked && (!friendsOnly || isFriend || invited)
}


data class Identity(
    var handle: String = "",
    var displayName: String = "",
    var avatar: String = "ss_shadow",
    var fingerprint: String = "",
    var phone: String = "",
    var email: String = "",
    var createdAt: Long = 0L,
    /** Encrypted media id for an uploaded profile photo; blank uses the mascot avatar. */
    var avatarMediaId: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("handle", handle)
        .put("displayName", displayName)
        .put("avatar", avatar)
        .put("fingerprint", fingerprint)
        .put("phone", phone)
        .put("email", email)
        .put("createdAt", createdAt)
        .put("avatarMediaId", avatarMediaId)

    companion object {
        fun fromJson(o: JSONObject): Identity = Identity(
            handle = o.optString("handle"),
            displayName = o.optString("displayName"),
            avatar = o.optString("avatar", "ss_shadow"),
            fingerprint = o.optString("fingerprint"),
            phone = o.optString("phone"),
            email = o.optString("email"),
            createdAt = o.optLong("createdAt"),
            avatarMediaId = o.optString("avatarMediaId")
        )
    }
}

data class SettingsState(
    var onboardingDone: Boolean = false,
    /** True once the user has accepted the current Terms and Privacy notice. */
    var termsAccepted: Boolean = false,
    var appLockEnabled: Boolean = false,
    var pinSalt: String = "",
    var pinHash: String = "",
    var screenCaptureProtection: Boolean = true,
    /** When on (default), only friends or invited contacts can start a chat or call. */
    var friendsOnly: Boolean = true,
    var discoverName: Boolean = false,
    var discoverPhone: Boolean = false,
    var discoverEmail: Boolean = false,
    /** Opt-in same-Wi-Fi nearby discovery; answers nearby searches while the app is open. */
    var discoverNearby: Boolean = false,
    var readReceipts: Boolean = false,
    /** Calls only through the relay, so the other person cannot see this phone's address. */
    var hideCallAddress: Boolean = true,
    var defaultDisappearing: Int = 0,
    /** True until the current discovery/profile state has been confirmed by the directory. */
    var directorySyncPending: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("onboardingDone", onboardingDone)
        .put("termsAccepted", termsAccepted)
        .put("appLockEnabled", appLockEnabled)
        .put("pinSalt", pinSalt)
        .put("pinHash", pinHash)
        .put("screenCaptureProtection", screenCaptureProtection)
        .put("friendsOnly", friendsOnly)
        .put("discoverName", discoverName)
        .put("discoverPhone", discoverPhone)
        .put("discoverEmail", discoverEmail)
        .put("discoverNearby", discoverNearby)
        .put("readReceipts", readReceipts)
        .put("hideCallAddress", hideCallAddress)
        .put("defaultDisappearing", defaultDisappearing)
        .put("directorySyncPending", directorySyncPending)

    companion object {
        fun fromJson(o: JSONObject): SettingsState = SettingsState(
            onboardingDone = o.optBoolean("onboardingDone"),
            termsAccepted = o.optBoolean("termsAccepted"),
            appLockEnabled = o.optBoolean("appLockEnabled"),
            pinSalt = o.optString("pinSalt"),
            pinHash = o.optString("pinHash"),
            screenCaptureProtection = o.optBoolean("screenCaptureProtection", true),
            friendsOnly = o.optBoolean("friendsOnly", true),
            discoverName = o.optBoolean("discoverName"),
            discoverPhone = o.optBoolean("discoverPhone"),
            discoverEmail = o.optBoolean("discoverEmail"),
            discoverNearby = o.optBoolean("discoverNearby"),
            readReceipts = o.optBoolean("readReceipts"),
            hideCallAddress = (o.opt("hideCallAddress") as? Boolean) ?: true,
            defaultDisappearing = o.optInt("defaultDisappearing"),
            directorySyncPending = o.optBoolean("directorySyncPending")
        )
    }
}

data class Contact(
    var id: String = UUID.randomUUID().toString(),
    var handle: String = "",
    var displayName: String = "",
    var avatar: String = "ss_pip",
    var fingerprint: String = "",
    /** True only after independent (out-of-band) safety-number confirmation. */
    var verified: Boolean = false,
    /** True when a valid self-signed profile/card was received; not the same as verified. */
    var profileSigned: Boolean = false,
    /** True after a confirmed key change until the user verifies the new safety number. */
    var keyChanged: Boolean = false,
    var blocked: Boolean = false,
    var discoveredVia: String = "",
    var firstContactDone: Boolean = false,
    var localOnly: Boolean = false,
    var phone: String = "",
    var email: String = "",
    /** Encrypted media id for a locally chosen contact photo; blank uses the mascot avatar. */
    var avatarMediaId: String = "",
    /** "ss" (Secret Squirrel) or "comsend" (saved by an old version, see [OldComsendContact]). */
    var platform: String = "ss",
    /** Explicit friend. Existing contacts default to true so upgrades stay connected. */
    var isFriend: Boolean = true,
    /** True when this contact was admitted through an invite link. */
    var invited: Boolean = false,
    /** True after a Tor secure-text MLS group is established with this contact. */
    var secureTextPaired: Boolean = false,
    /** The contact's MLS identity fingerprint for the secure-text group (64 hex). */
    var secureTextFingerprint: String = ""
) {
    fun label(): String = displayName.ifBlank { handle.ifBlank { "Secret Squirrel" } }

    fun isComsend(): Boolean = platform == "comsend"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("handle", handle)
        .put("displayName", displayName)
        .put("avatar", avatar)
        .put("fingerprint", fingerprint)
        .put("verified", verified)
        .put("profileSigned", profileSigned)
        .put("keyChanged", keyChanged)
        .put("blocked", blocked)
        .put("discoveredVia", discoveredVia)
        .put("firstContactDone", firstContactDone)
        .put("localOnly", localOnly)
        .put("phone", phone)
        .put("email", email)
        .put("avatarMediaId", avatarMediaId)
        .put("platform", platform)
        .put("isFriend", isFriend)
        .put("invited", invited)
        .put("secureTextPaired", secureTextPaired)
        .put("secureTextFingerprint", secureTextFingerprint)

    companion object {
        fun fromJson(o: JSONObject): Contact = Contact(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            handle = o.optString("handle"),
            displayName = o.optString("displayName"),
            avatar = o.optString("avatar", "ss_pip"),
            fingerprint = o.optString("fingerprint"),
            verified = o.optBoolean("verified"),
            profileSigned = o.optBoolean("profileSigned"),
            keyChanged = o.optBoolean("keyChanged"),
            blocked = o.optBoolean("blocked"),
            discoveredVia = o.optString("discoveredVia"),
            firstContactDone = o.optBoolean("firstContactDone"),
            localOnly = o.optBoolean("localOnly"),
            phone = o.optString("phone"),
            email = o.optString("email"),
            avatarMediaId = o.optString("avatarMediaId"),
            platform = o.optString("platform", "ss").ifBlank { "ss" },
            isFriend = o.optBoolean("isFriend", true),
            invited = o.optBoolean("invited"),
            secureTextPaired = o.optBoolean("secureTextPaired"),
            secureTextFingerprint = o.optString("secureTextFingerprint")
        )
    }
}

data class Message(
    var id: String = UUID.randomUUID().toString(),
    var kind: String = MsgKind.TEXT,
    var text: String = "",
    var mediaId: String = "",
    var fileName: String = "",
    var mime: String = "",
    var durationSeconds: Int = 0,
    var outgoing: Boolean = true,
    var timestamp: Long = System.currentTimeMillis(),
    var state: String = "local",
    /** MLS envelope id for a Tor secure-text message; blank for local-only messages. */
    var secureRef: String = "",
    /** Sender handle for group-chat messages (blank for direct chats). */
    var senderHandle: String = "",
    /** How to fetch and open a file that has not been fetched yet; blank afterwards. */
    var fileTicket: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("kind", kind)
        .put("text", text)
        .put("mediaId", mediaId)
        .put("fileName", fileName)
        .put("mime", mime)
        .put("durationSeconds", durationSeconds)
        .put("outgoing", outgoing)
        .put("timestamp", timestamp)
        .put("state", state)
        .put("secureRef", secureRef)
        .put("senderHandle", senderHandle)
        .put("fileTicket", fileTicket)

    companion object {
        fun fromJson(o: JSONObject): Message = Message(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            kind = o.optString("kind", MsgKind.TEXT),
            text = o.optString("text"),
            mediaId = o.optString("mediaId"),
            fileName = o.optString("fileName"),
            mime = o.optString("mime"),
            durationSeconds = o.optInt("durationSeconds"),
            outgoing = o.optBoolean("outgoing", true),
            timestamp = o.optLong("timestamp", System.currentTimeMillis()),
            state = o.optString("state", "local"),
            secureRef = o.optString("secureRef"),
            senderHandle = o.optString("senderHandle"),
            fileTicket = o.optString("fileTicket")
        )
    }
}

data class Chat(
    var id: String = UUID.randomUUID().toString(),
    var contactId: String = "",
    /** "direct" (one contact) or "group" (MLS multi-person group chat). */
    var kind: String = "direct",
    /** MLS group id (hex) for group chats; blank for direct chats. */
    var groupId: String = "",
    /** Local display name for group chats. */
    var groupName: String = "",
    var messages: MutableList<Message> = mutableListOf(),
    var disappearingSeconds: Int = 0,
    var muted: Boolean = false,
    var unread: Int = 0,
    var updatedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("contactId", contactId)
        .put("kind", kind)
        .put("groupId", groupId)
        .put("groupName", groupName)
        .put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })
        .put("disappearingSeconds", disappearingSeconds)
        .put("muted", muted)
        .put("unread", unread)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject): Chat {
            val messages = mutableListOf<Message>()
            o.optJSONArray("messages")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { messages.add(Message.fromJson(it)) }
                }
            }
            return Chat(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                contactId = o.optString("contactId"),
                kind = o.optString("kind", "direct"),
                groupId = o.optString("groupId"),
                groupName = o.optString("groupName"),
                messages = messages,
                disappearingSeconds = o.optInt("disappearingSeconds"),
                muted = o.optBoolean("muted"),
                unread = o.optInt("unread"),
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
            )
        }
    }
}

data class CallEntry(
    var id: String = UUID.randomUUID().toString(),
    var contactId: String = "",
    var kind: String = "voice",
    var outgoing: Boolean = true,
    var durationSeconds: Int = 0,
    var timestamp: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("contactId", contactId)
        .put("kind", kind)
        .put("outgoing", outgoing)
        .put("durationSeconds", durationSeconds)
        .put("timestamp", timestamp)

    companion object {
        fun fromJson(o: JSONObject): CallEntry = CallEntry(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            contactId = o.optString("contactId"),
            kind = o.optString("kind", "voice"),
            outgoing = o.optBoolean("outgoing", true),
            durationSeconds = o.optInt("durationSeconds"),
            timestamp = o.optLong("timestamp", System.currentTimeMillis())
        )
    }
}

data class ReportEntry(
    var id: String = UUID.randomUUID().toString(),
    var contactId: String = "",
    var handle: String = "",
    var reason: String = "",
    var description: String = "",
    var replyEmail: String = "",
    var snapshot: String = "",
    var snapshotMessages: Int = 0,
    var status: String = "pending_relay",
    var createdAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("contactId", contactId)
        .put("handle", handle)
        .put("reason", reason)
        .put("description", description)
        .put("replyEmail", replyEmail)
        .put("snapshot", snapshot)
        .put("snapshotMessages", snapshotMessages)
        .put("status", status)
        .put("createdAt", createdAt)

    companion object {
        fun fromJson(o: JSONObject): ReportEntry = ReportEntry(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            contactId = o.optString("contactId"),
            handle = o.optString("handle"),
            reason = o.optString("reason"),
            description = o.optString("description"),
            replyEmail = o.optString("replyEmail"),
            snapshot = o.optString("snapshot"),
            snapshotMessages = o.optInt("snapshotMessages"),
            status = o.optString("status", "pending_relay"),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )
    }
}

data class VaultData(
    var identity: Identity = Identity(),
    var settings: SettingsState = SettingsState(),
    var contacts: MutableList<Contact> = mutableListOf(),
    var chats: MutableList<Chat> = mutableListOf(),
    var calls: MutableList<CallEntry> = mutableListOf(),
    var reports: MutableList<ReportEntry> = mutableListOf(),
    var invites: MutableList<InviteGrant> = mutableListOf()
) {
    fun contactById(id: String): Contact? = contacts.firstOrNull { it.id == id }
    fun chatById(id: String): Chat? = chats.firstOrNull { it.id == id }
    fun chatForContact(contactId: String): Chat? = chats.firstOrNull { it.contactId == contactId }

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("identity", identity.toJson())
        .put("settings", settings.toJson())
        .put("contacts", JSONArray().apply { contacts.forEach { put(it.toJson()) } })
        .put("chats", JSONArray().apply { chats.forEach { put(it.toJson()) } })
        .put("calls", JSONArray().apply { calls.forEach { put(it.toJson()) } })
        .put("reports", JSONArray().apply { reports.forEach { put(it.toJson()) } })
        .put("invites", JSONArray().apply { invites.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): VaultData {
            val contacts = mutableListOf<Contact>()
            o.optJSONArray("contacts")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { contacts.add(Contact.fromJson(it)) }
            }
            val chats = mutableListOf<Chat>()
            o.optJSONArray("chats")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { chats.add(Chat.fromJson(it)) }
            }
            val calls = mutableListOf<CallEntry>()
            o.optJSONArray("calls")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { calls.add(CallEntry.fromJson(it)) }
            }
            val reports = mutableListOf<ReportEntry>()
            o.optJSONArray("reports")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { reports.add(ReportEntry.fromJson(it)) }
            }
            val invites = mutableListOf<InviteGrant>()
            o.optJSONArray("invites")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { invites.add(InviteGrant.fromJson(it)) }
            }
            return VaultData(
                identity = o.optJSONObject("identity")?.let { Identity.fromJson(it) } ?: Identity(),
                settings = o.optJSONObject("settings")?.let { SettingsState.fromJson(it) } ?: SettingsState(),
                contacts = contacts,
                chats = chats,
                calls = calls,
                reports = reports,
                invites = invites
            )
        }
    }
}

data class InviteGrant(
    var token: String = "",
    var createdAt: Long = 0L,
    var expiresAt: Long = 0L,
    var revoked: Boolean = false
) {
    fun isActive(now: Long = System.currentTimeMillis()): Boolean =
        token.isNotBlank() && !revoked && expiresAt > now

    fun toJson(): JSONObject = JSONObject()
        .put("token", token)
        .put("createdAt", createdAt)
        .put("expiresAt", expiresAt)
        .put("revoked", revoked)

    companion object {
        fun fromJson(o: JSONObject): InviteGrant = InviteGrant(
            token = o.optString("token"),
            createdAt = o.optLong("createdAt"),
            expiresAt = o.optLong("expiresAt"),
            revoked = o.optBoolean("revoked")
        )
    }
}

data class Invite(
    val handle: String,
    val fingerprint: String,
    val token: String = "",
    val expiresAt: Long = 0L,
    /** Fingerprint of the key that messages are encrypted with. Blank from older apps. */
    val messageKey: String = ""
) {
    fun isExpired(now: Long = System.currentTimeMillis()): Boolean = expiresAt > 0L && now > expiresAt
}

object Handles {
    /** Must stay free of duplicates (checked by ModelsTest). */
    internal val WORDS = listOf(
        "acorn", "amber", "apple", "apron", "arrow", "aspen", "badge", "bagel", "baker", "balmy",
        "bambi", "banjo", "barge", "barley", "basil", "basket", "beacon", "bean", "bear", "beaver",
        "berry", "birch", "biscuit", "bison", "blanket", "blossom", "blue", "bobcat", "bonnet", "bottle",
        "bramble", "brave", "bread", "bright", "brook", "broom", "bubble", "bucket", "bumble", "bunny",
        "butter", "button", "cabin", "cactus", "candle", "canoe", "canvas", "carrot", "castle", "cedar",
        "cello", "chalk", "cherry", "chestnut", "chick", "cider", "cinder", "citrus", "clever", "clover",
        "cloud", "cocoa", "comet", "copper", "coral", "cotton", "cougar", "coyote", "cradle", "crane",
        "crumpet", "cupcake", "daisy", "dapper", "deer", "dewdrop", "dolphin", "donkey", "doodle", "dragon",
        "dream", "eagle", "echo", "elder", "ember", "emerald", "fable", "falcon", "fancy", "fawn",
        "feather", "fennel", "fern", "fiddle", "finch", "fir", "flannel", "flicker", "flint", "fluffy",
        "forest", "fossil", "fox", "freckle", "friendly", "frog", "frost", "galaxy", "garden", "garlic",
        "gentle", "geode", "ginger", "glade", "gleam", "glimmer", "globe", "gold", "goose", "gopher",
        "grain", "granite", "grape", "grass", "happy", "harbor", "harvest", "hazel", "heather", "hedge",
        "hickory", "hills", "honey", "hopper", "humming", "ivy", "jacket", "jade", "jasper", "jelly",
        "jolly", "juniper", "kettle", "key", "kind", "kite", "kiwi", "koala", "ladybug", "lantern",
        "lark", "laurel", "lavender", "leaf", "lemon", "lilac", "lily", "linden", "locket", "lucky",
        "lupin", "magic", "maple", "marble", "marmot", "meadow", "melon", "mint", "mitten", "mocha",
        "moon", "moss", "muffin", "nectar", "needle", "nest", "nettle", "noble", "nutmeg", "oak",
        "oat", "ocelot", "olive", "opal", "orange", "orchid", "otter", "owl", "paddle", "panda",
        "pansy", "parcel", "parrot", "peach", "peanut", "pear", "pebble", "pecan", "penguin", "peony",
        "pepper", "petal", "pigeon", "pink", "pip", "plum", "pocket", "pollen", "pond", "poppy",
        "porch", "possum", "potato", "pouch", "puffin", "pumpkin", "quartz", "quilt", "rabbit", "raccoon",
        "radish", "rain", "raisin", "rapid", "raven", "ribbon", "ridge", "river", "robin", "rosey",
        "ruby", "sable", "saffron", "sage", "salmon", "sandy", "satin", "scarlet", "seed", "sesame",
        "shadow", "shell", "shimmer", "silver", "skunk", "sloth", "smile", "snug", "socks", "sorbet",
        "sparrow", "spice", "sprout", "spruce", "squirrel", "star", "stone", "storm", "straw", "sunny",
        "swan", "sweet", "syrup", "tabby", "tansy", "teacup", "thicket", "thistle", "thorn", "thyme",
        "tiger", "timber", "toffee", "topaz", "trail", "tulip", "turtle", "twig", "valley", "velvet",
        "violet", "waffle", "walnut", "warm", "water", "weasel", "willow", "winter", "wisp", "wolf",
        "wombat", "wood", "wool", "wren", "yarrow", "yew", "zebra", "zephyr", "zesty", "zinnia",
        "elephant", "badger", "beetle", "cricket", "glider", "hedgehog"
    )

    /** Names that are blocked anywhere inside a display name. */
    private val BRAND_NAMES = listOf("secret squirrel", "white rabbit", "whiterabbit")
    /** Words that are blocked on their own or combined only with each other ("Support Team"). */
    private val STAFF_WORDS = listOf(
        "secret", "admin", "administrator", "support", "moderator", "mod", "system", "official",
        "staff", "team", "help", "helpdesk", "security", "safety", "trust", "verified", "service"
    )
    private val HANDLE_BODY = Regex("^[a-z0-9]{4,32}$")
    private val EMAIL = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun generate(random: SecureRandom = SecureRandom()): String {
        val a = WORDS[random.nextInt(WORDS.size)]
        val b = WORDS[random.nextInt(WORDS.size)]
        return "#$a$b"
    }

    /** Number of distinct two-word handles before any suffix. */
    fun combinations(): Int = WORDS.size * WORDS.size

    /**
     * Adds a random 2-digit suffix (10–99), as the spec describes for a handle that is
     * already taken. The directory must call this (and retry) on a collision; with
     * ~93k two-word combinations, collisions become likely after a few hundred users.
     */
    fun withSuffix(handle: String, random: SecureRandom = SecureRandom()): String {
        val base = canonical(handle) ?: throw IllegalArgumentException("invalid handle")
        val suffixed = base + (10 + random.nextInt(90))
        return canonical(suffixed) ?: throw IllegalArgumentException("handle too long for a suffix")
    }

    fun canonical(raw: String): String? {
        var s = raw.trim().lowercase(Locale.US)
        if (s.startsWith("#")) s = s.substring(1)
        if (!HANDLE_BODY.matches(s)) return null
        return "#$s"
    }

    fun isValid(raw: String): Boolean = canonical(raw) != null

    /** Returns an error message, or null when the display name is acceptable. */
    fun validateDisplayName(name: String): String? {
        val trimmed = name.trim()
        if (trimmed.length > 40) return "Keep the display name to 40 characters or fewer."
        if (trimmed.isNotEmpty() && isReservedName(trimmed)) {
            return "That name is reserved."
        }
        return null
    }

    /**
     * Catches spacing, punctuation, accents, digit swaps and common Cyrillic/Greek
     * look-alikes ("Secret-Squirrel", "S3cret Squ1rrel", "Ѕecret Squirrel") as well as
     * staff-style names built only from reserved words ("Official Support Team").
     */
    fun isReservedName(name: String): Boolean {
        val key = lookalikeKey(name)
        if (key.isEmpty()) return false
        if (BRAND_NAMES.any { key.contains(lookalikeKey(it)) }) return true
        return isOnlyStaffWords(key)
    }

    private fun isOnlyStaffWords(key: String): Boolean {
        val words = STAFF_WORDS.map { lookalikeKey(it) }
        val reachable = BooleanArray(key.length + 1)
        reachable[0] = true
        for (i in 0 until key.length) {
            if (!reachable[i]) continue
            for (w in words) if (key.startsWith(w, i)) reachable[i + w.length] = true
        }
        return reachable[key.length]
    }

    private val CONFUSABLES: Map<Char, Char> = mapOf(
        // Digits and symbols
        '0' to 'o', '1' to 'l', '!' to 'l', '|' to 'l', '3' to 'e', '4' to 'a', '@' to 'a',
        '5' to 's', '$' to 's', '7' to 't', '8' to 'b', '9' to 'g',
        // Letters that look alike
        'i' to 'l',
        // Cyrillic
        'а' to 'a', 'в' to 'b', 'е' to 'e', 'ё' to 'e', 'к' to 'k', 'м' to 'm', 'н' to 'h',
        'о' to 'o', 'р' to 'p', 'с' to 'c', 'т' to 't', 'у' to 'y', 'х' to 'x', 'і' to 'l',
        'ї' to 'l', 'ѕ' to 's', 'ј' to 'j', 'ԁ' to 'd', 'ԛ' to 'q', 'ԝ' to 'w',
        // Greek
        'α' to 'a', 'β' to 'b', 'ε' to 'e', 'η' to 'n', 'ι' to 'l', 'κ' to 'k', 'ν' to 'v',
        'ο' to 'o', 'ρ' to 'p', 'τ' to 't', 'υ' to 'u', 'χ' to 'x', 'ω' to 'w'
    )

    /** Lower-cased, accent-free, look-alikes folded together, letters and digits only. */
    internal fun lookalikeKey(name: String): String {
        val decomposed = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
        val sb = StringBuilder(decomposed.length)
        for (c in decomposed) {
            val mapped = CONFUSABLES[c] ?: c
            if (mapped in 'a'..'z') sb.append(mapped)
        }
        return sb.toString().replace("rn", "m").replace("vv", "w")
    }

    fun isValidPhone(phone: String): Boolean {
        val trimmed = phone.trim()
        if (trimmed.isEmpty()) return true
        if (!trimmed.all { it.isDigit() || it in "+ -()" }) return false
        val digits = trimmed.count { it.isDigit() }
        return digits in 6..15
    }

    fun isValidEmail(email: String): Boolean {
        val trimmed = email.trim()
        if (trimmed.isEmpty()) return true
        return trimmed.length <= 254 && EMAIL.matches(trimmed)
    }

    fun validAvatar(key: String): String = when (key) {
        "ss_shadow", "ss_pip", "ss_chatter", "ss_dash", "ss_professor", "ss_vix", "ss_ranger", "ss_rescue" -> key
        else -> "ss_pip"
    }
}

object Invites {
    private val TOKEN = Regex("^[0-9a-f]{32}$")

    fun newToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    fun encode(
        handle: String,
        fingerprint: String,
        token: String = "",
        expiresAt: Long = 0L,
        messageKey: String = ""
    ): String {
        val h = URLEncoder.encode(handle, "UTF-8")
        val mk = messageKey.trim().lowercase(Locale.US)
        // Older apps skip parts of the link they do not know.
        val withKey = if (SafetyNumbers.isFullFingerprint(mk)) "&mk=$mk" else ""
        val base = "ss://invite?handle=$h&fp=${fingerprint.lowercase(Locale.US)}$withKey"
        val t = token.lowercase(Locale.US)
        return if (TOKEN.matches(t) && expiresAt > 0L) "$base&inv=$t&exp=$expiresAt" else base
    }

    fun parse(raw: String): Invite? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (Handles.canonical(text) != null) return Invite(Handles.canonical(text)!!, "")
        if (!text.startsWith("ss://invite?", ignoreCase = true)) return null
        val query = text.substringAfter("?", "")
        var handle: String? = null
        var fp = ""
        var token = ""
        var expiresAt = 0L
        var hasExpiry = false
        var messageKey = ""
        for (part in query.split("&")) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val key = part.substring(0, idx)
            val value = try {
                URLDecoder.decode(part.substring(idx + 1), "UTF-8")
            } catch (e: Exception) {
                return null
            }
            when (key) {
                "handle" -> handle = Handles.canonical(value)
                "fp" -> fp = value.lowercase(Locale.US)
                "mk" -> messageKey = value.lowercase(Locale.US)
                "inv" -> token = value.lowercase(Locale.US)
                "exp" -> {
                    expiresAt = value.toLongOrNull() ?: return null
                    hasExpiry = true
                }
            }
        }
        if (handle == null) return null
        // Only a full SHA-256 key fingerprint is accepted; shorter prefixes are too easy to collide.
        if (fp.isNotEmpty() && !SafetyNumbers.isFullFingerprint(fp)) return null
        if (messageKey.isNotEmpty() && !SafetyNumbers.isFullFingerprint(messageKey)) return null
        if (token.isNotEmpty() || hasExpiry) {
            // Offers with an invite token must carry both a valid token and an expiry.
            if (!TOKEN.matches(token) || expiresAt <= 0L) return null
        }
        return Invite(handle, fp, token, expiresAt, messageKey)
    }
}

/**
 * Safety numbers in the style of Signal's: each party gets 30 digits from an iterated
 * SHA-512 over their key fingerprint and handle, and the 60-digit number shown is the
 * two halves in sorted order, so both people see the same number and it changes if
 * either key changes. Each 5-digit group comes from 5 hash bytes (40 bits) mod 100000,
 * so the digits are effectively unbiased, and no part of the number repeats another.
 *
 * Inputs are the SHA-256 key fingerprints carried in invites. When the transport
 * protocol is chosen, switch the input to the protocol's identity public keys.
 */
object SafetyNumbers {
    private const val VERSION = 1
    private const val ITERATIONS = 5200
    private val FULL_FINGERPRINT = Regex("^[0-9a-f]{64}$")

    fun isFullFingerprint(fingerprint: String): Boolean = FULL_FINGERPRINT.matches(fingerprint)

    /** 30 digits for one party. */
    fun partyDigits(fingerprint: String, handle: String): String {
        val fp = fingerprint.lowercase(Locale.US)
        require(isFullFingerprint(fp)) { "full 64-hex fingerprint required" }
        val key = ByteArray(32) { i -> fp.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        val id = handle.trim().lowercase(Locale.US).toByteArray(Charsets.UTF_8)
        val md = MessageDigest.getInstance("SHA-512")
        md.update(byteArrayOf(0, VERSION.toByte()))
        md.update(key)
        md.update(id)
        var hash = md.digest()
        repeat(ITERATIONS) {
            md.update(hash)
            md.update(key)
            hash = md.digest()
        }
        val sb = StringBuilder(30)
        for (chunk in 0 until 6) {
            var v = 0L
            for (k in 0 until 5) v = (v shl 8) or (hash[chunk * 5 + k].toLong() and 0xFF)
            sb.append(String.format(Locale.US, "%05d", v % 100_000L))
        }
        return sb.toString()
    }

    /** The 60-digit number both people see. Null if either fingerprint is missing or short. */
    fun digits(myFingerprint: String, myHandle: String, theirFingerprint: String, theirHandle: String): String? {
        if (!isFullFingerprint(myFingerprint.lowercase(Locale.US)) || !isFullFingerprint(theirFingerprint.lowercase(Locale.US))) return null
        val mine = partyDigits(myFingerprint, myHandle)
        val theirs = partyDigits(theirFingerprint, theirHandle)
        return if (mine <= theirs) mine + theirs else theirs + mine
    }

    fun grouped(digits: String): String = digits.chunked(5).joinToString(" ")
}

/**
 * Unlock attempt limiting. The first [FREE_ATTEMPTS] wrong PINs cost nothing; after
 * that each failure locks the unlock screen for 30 s, doubling up to 1 hour.
 * 10^6 PINs at one guess per hour is out of reach by hand or by script.
 */
object PinAttempts {
    const val FREE_ATTEMPTS = 4
    private const val BASE_DELAY_MS = 30_000L
    private const val MAX_DELAY_MS = 60L * 60_000L

    fun delayAfter(failures: Int): Long {
        if (failures <= FREE_ATTEMPTS) return 0L
        val steps = (failures - FREE_ATTEMPTS - 1).coerceIn(0, 20)
        return (BASE_DELAY_MS shl steps).coerceAtMost(MAX_DELAY_MS)
    }

    fun remaining(lockedUntil: Long, now: Long): Long =
        if (lockedUntil <= 0L) 0L else (lockedUntil - now).coerceAtLeast(0L)

    fun describe(ms: Long): String {
        val seconds = ((ms + 999L) / 1000L).coerceAtLeast(1L)
        return when {
            seconds < 60L -> "$seconds second${if (seconds == 1L) "" else "s"}"
            else -> {
                val minutes = (seconds + 59L) / 60L
                "$minutes minute${if (minutes == 1L) "" else "s"}"
            }
        }
    }
}

/**
 * A wait after wrong PINs, counted in time the phone has been on. The phone's clock can be
 * set forward by whoever is holding it; this cannot. [boot] counts restarts, because the
 * time since switching on starts again from nothing.
 */
data class PinWait(val failures: Int, val waitMs: Long, val since: Long, val boot: Int) {
    /** What is left now. After a restart only the time since then counts, never too much. */
    fun left(uptime: Long, bootNow: Int): PinWait {
        val passed = if (boot == bootNow && uptime >= since) uptime - since else uptime
        return PinWait(failures, (waitMs - passed).coerceAtLeast(0L), uptime, bootNow)
    }
}

/** 0.2.0 PIN hash. Only used to migrate an existing locked vault; not used for new PINs. */
object PinHasher {
    private const val ITERATIONS = 12000
    private const val KEY_BITS = 256

    fun newSalt(): String {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    fun hash(pin: String, saltB64: String): String {
        val salt = Base64.getDecoder().decode(saltB64)
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return Base64.getEncoder().encodeToString(factory.generateSecret(spec).encoded)
    }

    fun verify(pin: String, saltB64: String, expectedHash: String): Boolean {
        return try {
            MessageDigest.isEqual(
                hash(pin, saltB64).toByteArray(Charsets.UTF_8),
                expectedHash.toByteArray(Charsets.UTF_8)
            )
        } catch (e: Exception) {
            false
        }
    }
}

object Formatting {
    fun timestamp(ts: Long): String {
        val now = System.currentTimeMillis()
        val sameDay = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now)) ==
            SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ts))
        return if (sameDay) {
            SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))
        } else {
            SimpleDateFormat("dd MMM", Locale.US).format(Date(ts))
        }
    }

    fun fullTimestamp(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ts))

    fun duration(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val m = s / 60
        val r = s % 60
        return String.format(Locale.US, "%d:%02d", m, r)
    }

    fun disappearingLabel(seconds: Int): String = when (seconds) {
        3600 -> "1 hour"
        86400 -> "1 day"
        604800 -> "7 days"
        else -> "Off"
    }
}

object Exports {
    fun chatTranscript(contact: Contact, chat: Chat): String {
        val sb = StringBuilder()
        sb.append("Secret Squirrel conversation\n")
        sb.append("With: ${oneLine(contact.label())} (${oneLine(contact.handle)})\n")
        sb.append("Exported: ${Formatting.fullTimestamp(System.currentTimeMillis())}\n")
        sb.append("Saved from this phone only. No server copy exists.\n")
        sb.append("------------------------------------------------------------\n")
        if (chat.messages.isEmpty()) {
            sb.append("(no messages)\n")
        } else {
            for (m in chat.messages) {
                val who = if (m.outgoing) "You" else oneLine(contact.label())
                val whenText = Formatting.fullTimestamp(m.timestamp)
                val body = when (m.kind) {
                    MsgKind.PHOTO -> "[Photo]${if (m.text.isNotBlank()) " " + m.text else ""}"
                    MsgKind.FILE -> "[File: ${oneLine(m.fileName).ifBlank { "file" }}]${if (m.text.isNotBlank()) " " + m.text else ""}"
                    MsgKind.VOICE -> "[Voice note · ${Formatting.duration(m.durationSeconds)}]"
                    MsgKind.SYSTEM -> "[System] ${m.text}"
                    MsgKind.CALL -> "[Call] ${m.text}"
                    else -> m.text
                }
                // Indent continuation lines so message text cannot fake a new "[time] Name:" entry.
                sb.append("[$whenText] $who: ${body.replace(NEWLINES, "\n    ")}\n")
            }
        }
        return sb.toString()
    }

    fun allChatsTranscript(data: VaultData): String {
        if (data.chats.isEmpty()) {
            return "Secret Squirrel export\n\nNo conversations saved on this phone.\n"
        }
        val sb = StringBuilder()
        sb.append("Secret Squirrel export\n")
        sb.append("Exported: ${Formatting.fullTimestamp(System.currentTimeMillis())}\n")
        sb.append("This file is not protected by Secret Squirrel's encryption.\n\n")
        for (chat in data.chats.sortedByDescending { it.updatedAt }) {
            val contact = data.contactById(chat.contactId)
            if (contact != null) {
                sb.append(chatTranscript(contact, chat))
                sb.append("\n")
            }
        }
        return sb.toString()
    }

    fun contactsVCard(contacts: List<Contact>): String {
        val sb = StringBuilder()
        for (c in contacts) {
            sb.append("BEGIN:VCARD\r\n")
            sb.append("VERSION:3.0\r\n")
            sb.append("FN:${escape(c.label())}\r\n")
            if (c.handle.isNotBlank()) sb.append("NICKNAME:${escape(c.handle)}\r\n")
            sb.append("NOTE:Secret Squirrel contact")
            if (c.verified) sb.append(" (verified)")
            sb.append("\r\n")
            sb.append("END:VCARD\r\n")
        }
        return sb.toString()
    }

    private val NEWLINES = Regex("\r\n|\r|\n|\u2028|\u2029")

    private fun oneLine(value: String): String = value.replace(NEWLINES, " ")

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")
}
