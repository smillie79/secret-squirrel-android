package au.com.whiterabbit.secretsquirrels.notifications

import au.com.whiterabbit.secretsquirrels.transport.SecureTextInbound

/**
 * Muted chats are kept in the sealed background-sync config so a content-free wake can
 * skip notifications without opening the PIN-locked vault. Direct chats are keyed by
 * the peer's lowercase #handle; group chats by "group:<groupId>".
 */
object NotificationMutePolicy {
    private const val GROUP_PREFIX = "group:"
    private val HANDLE = Regex("^#[a-z0-9]{4,32}$")
    private val GROUP_ID = Regex("^group:[0-9a-f]{8,128}$")

    fun directKey(handle: String): String = handle.trim().lowercase()

    fun groupKey(groupId: String): String = GROUP_PREFIX + groupId.trim().lowercase()

    fun inboundKey(inbound: SecureTextInbound): String =
        if (inbound.groupId.isNotBlank()) groupKey(inbound.groupId) else directKey(inbound.fromHandle)

    fun isMuted(inbound: SecureTextInbound, mutedKeys: Collection<String>): Boolean =
        inboundKey(inbound) in mutedKeys

    /** Keeps the sealed config from accepting malformed values. */
    fun normalise(keys: Collection<String>): List<String> =
        keys.map { it.trim().lowercase() }
            .filter { key ->
                if (key.startsWith(GROUP_PREFIX)) GROUP_ID.matches(key) else HANDLE.matches(key)
            }
            .distinct()
}
