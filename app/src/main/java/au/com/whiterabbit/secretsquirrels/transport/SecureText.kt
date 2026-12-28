package au.com.whiterabbit.secretsquirrels.transport

import android.content.Context

data class SecureTextPeer(
    val handle: String,
    val fingerprint: String = ""
)

data class SecureTextInbound(
    val envelopeId: String,
    val fromHandle: String,
    val text: String,
    val groupId: String = ""
)

data class SecureTextGroupEvent(
    val groupId: String,
    val kind: String,
    val from: String,
    val epoch: Long
)

data class SecureTextStatus(
    val envelopeId: String,
    val state: String
)

data class SecureTextQueueResult(
    val ok: Boolean,
    val envelopeId: String = "",
    val state: String = "",
    val message: String = "",
    val paired: Boolean = false,
    val peerFingerprint: String = ""
)

data class SecureTextPairResult(
    val ok: Boolean,
    val localFingerprint: String = "",
    val peerFingerprint: String = "",
    val message: String = "",
    val published: Boolean = false
)

data class SecureTextSyncResult(
    val ok: Boolean,
    val inbound: List<SecureTextInbound> = emptyList(),
    val statuses: List<SecureTextStatus> = emptyList(),
    val pairedPeers: List<SecureTextPeer> = emptyList(),
    val rejectedCount: Int = 0,
    val outboundSent: Int = 0,
    val message: String = "",
    val groupEvents: List<SecureTextGroupEvent> = emptyList()
)


data class SecureGroupMemberInfo(
    val handle: String,
    val fingerprint: String
)

data class SecureGroupSummary(
    val groupId: String,
    val name: String,
    val ownerFingerprint: String,
    val localFingerprint: String,
    val members: List<SecureGroupMemberInfo>,
    val epoch: Long,
    val isOwner: Boolean
)

data class SecureGroupResult(
    val ok: Boolean,
    val groupId: String = "",
    val message: String = ""
)

/**
 * Production seam for the minimal 0.3.0 encrypted internet messaging transport.
 *
 * Default builds compile only the no-op bridge and do not contain OpenMLS or
 * relay transport code. The candidate build (`-PssTorCandidate=true`, kept for
 * build-script compatibility) adds the implementation in
 * `au.com.whiterabbit.secretsquirrels.transport.secure`, loaded once via
 * reflection. If the class is absent, the app keeps its local-only preview
 * behaviour and never advertises message delivery.
 */
interface SecureTextTransport {
    fun localFingerprint(context: Context, handle: String): String?
    fun saveToken(context: Context, handle: String, token: String): Boolean
    fun hasToken(context: Context, handle: String): Boolean
    fun publishPairing(context: Context, handle: String): SecureTextPairResult
    fun pairWith(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String
    ): SecureTextPairResult

    /** Swaps keys with contacts that have no chat yet, so a first message works offline. */
    fun pairContacts(context: Context, handle: String, peers: List<SecureTextPeer>): Int
    fun queueText(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String,
        text: String
    ): SecureTextQueueResult
    fun sync(
        context: Context,
        handle: String,
        readReceiptsEnabled: Boolean,
        peers: List<SecureTextPeer>
    ): SecureTextSyncResult
    fun markRead(
        context: Context,
        handle: String,
        envelopeIds: List<String>,
        readReceiptsEnabled: Boolean
    ): SecureTextSyncResult
    fun statuses(context: Context, handle: String): List<SecureTextStatus>
    fun registerPushToken(context: Context, handle: String, pushToken: String): Boolean
    fun syncBlocks(context: Context, handle: String, blockedHandles: List<String>): Boolean
    fun wipeAll(context: Context): Boolean

    // ---- multi-person group chats (0.4.0) ----
    fun groups(context: Context, handle: String): List<SecureGroupSummary>
    fun createGroup(context: Context, handle: String, name: String, members: List<SecureTextPeer>): SecureGroupResult
    fun addGroupMember(context: Context, handle: String, groupId: String, member: SecureTextPeer): SecureGroupResult
    fun removeGroupMember(context: Context, handle: String, groupId: String, memberHandle: String): SecureGroupResult
    fun leaveGroup(context: Context, handle: String, groupId: String): SecureGroupResult
    /** Owner only: remove every other member and delete the local group, freeing its chat slot. */
    fun deleteGroup(context: Context, handle: String, groupId: String): SecureGroupResult
    fun commitGroupPending(context: Context, handle: String, groupId: String): SecureGroupResult
    fun queueGroupText(context: Context, handle: String, groupId: String, text: String): SecureTextQueueResult
    fun scrubInbound(context: Context, handle: String, envelopeIds: List<String>): Boolean
    fun purgeMessages(context: Context, handle: String, envelopeIds: List<String>): Boolean
    fun purgeConversation(context: Context, handle: String, peerHandle: String, groupId: String): Boolean
    fun dropConversationKeys(context: Context, handle: String, peerHandle: String, groupId: String): Boolean
}

object SecureTextBridge {
    private const val IMPLEMENTATION =
        "au.com.whiterabbit.secretsquirrels.transport.secure.SecureTextTransport"
    private const val UNAVAILABLE = "Secure text is not available in this build."

    private val implementation: SecureTextTransport? = try {
        val type = Class.forName(IMPLEMENTATION)
        val field = type.getDeclaredField("INSTANCE").apply { isAccessible = true }
        field.get(null) as? SecureTextTransport
    } catch (_: Throwable) {
        null
    }

    val available: Boolean
        get() = implementation != null

    fun localFingerprint(context: Context, handle: String): String? =
        runCatching { implementation?.localFingerprint(context, handle) }.getOrNull()

    fun saveToken(context: Context, handle: String, token: String): Boolean =
        runCatching { implementation?.saveToken(context, handle, token) == true }.getOrDefault(false)

    fun hasToken(context: Context, handle: String): Boolean =
        runCatching { implementation?.hasToken(context, handle) == true }.getOrDefault(false)

    fun publishPairing(context: Context, handle: String): SecureTextPairResult =
        runCatching {
            implementation?.publishPairing(context, handle)
                ?: SecureTextPairResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureTextPairResult(false, message = "Could not publish pairing code.") }

    fun pairWith(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String
    ): SecureTextPairResult =
        runCatching {
            implementation?.pairWith(context, handle, peerHandle, peerFingerprint)
                ?: SecureTextPairResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureTextPairResult(false, message = "Could not pair secure text.") }

    fun pairContacts(context: Context, handle: String, peers: List<SecureTextPeer>): Int =
        runCatching { implementation?.pairContacts(context, handle, peers) ?: 0 }.getOrDefault(0)

    fun queueText(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String,
        text: String
    ): SecureTextQueueResult =
        runCatching {
            implementation?.queueText(context, handle, peerHandle, peerFingerprint, text)
                ?: SecureTextQueueResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureTextQueueResult(false, message = "Could not queue secure text.") }

    fun sync(
        context: Context,
        handle: String,
        readReceiptsEnabled: Boolean,
        peers: List<SecureTextPeer>
    ): SecureTextSyncResult =
        runCatching {
            implementation?.sync(context, handle, readReceiptsEnabled, peers)
                ?: SecureTextSyncResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureTextSyncResult(false, message = "Could not sync secure text.") }

    fun markRead(
        context: Context,
        handle: String,
        envelopeIds: List<String>,
        readReceiptsEnabled: Boolean
    ): SecureTextSyncResult =
        runCatching {
            implementation?.markRead(context, handle, envelopeIds, readReceiptsEnabled)
                ?: SecureTextSyncResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureTextSyncResult(false, message = "Could not mark secure text read.") }

    fun statuses(context: Context, handle: String): List<SecureTextStatus> =
        runCatching { implementation?.statuses(context, handle).orEmpty() }.getOrDefault(emptyList())

    fun registerPushToken(context: Context, handle: String, pushToken: String): Boolean =
        runCatching {
            implementation?.registerPushToken(context, handle, pushToken) == true
        }.getOrDefault(false)

    fun syncBlocks(context: Context, handle: String, blockedHandles: List<String>): Boolean =
        runCatching {
            implementation?.syncBlocks(context, handle, blockedHandles) == true
        }.getOrDefault(false)

    fun wipeAll(context: Context): Boolean =
        runCatching {
            val impl = implementation ?: return@runCatching true
            impl.wipeAll(context)
        }.getOrDefault(false)

    fun groups(context: Context, handle: String): List<SecureGroupSummary> =
        runCatching { implementation?.groups(context, handle).orEmpty() }.getOrDefault(emptyList())

    fun createGroup(
        context: Context,
        handle: String,
        name: String,
        members: List<SecureTextPeer>
    ): SecureGroupResult =
        runCatching {
            implementation?.createGroup(context, handle, name, members)
                ?: SecureGroupResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureGroupResult(false, message = "Could not create the group.") }

    fun addGroupMember(
        context: Context,
        handle: String,
        groupId: String,
        member: SecureTextPeer
    ): SecureGroupResult =
        runCatching {
            implementation?.addGroupMember(context, handle, groupId, member)
                ?: SecureGroupResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureGroupResult(false, message = "Could not add the member.") }

    fun removeGroupMember(
        context: Context,
        handle: String,
        groupId: String,
        memberHandle: String
    ): SecureGroupResult =
        runCatching {
            implementation?.removeGroupMember(context, handle, groupId, memberHandle)
                ?: SecureGroupResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureGroupResult(false, message = "Could not remove the member.") }

    fun leaveGroup(context: Context, handle: String, groupId: String): SecureGroupResult =
        runCatching {
            implementation?.leaveGroup(context, handle, groupId)
                ?: SecureGroupResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureGroupResult(false, message = "Could not leave the group.") }

    fun deleteGroup(context: Context, handle: String, groupId: String): SecureGroupResult =
        runCatching {
            implementation?.deleteGroup(context, handle, groupId)
                ?: SecureGroupResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureGroupResult(false, message = "Could not delete the group.") }

    fun commitGroupPending(context: Context, handle: String, groupId: String): SecureGroupResult =
        runCatching {
            implementation?.commitGroupPending(context, handle, groupId)
                ?: SecureGroupResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureGroupResult(false, message = "Could not update the group.") }

    fun queueGroupText(
        context: Context,
        handle: String,
        groupId: String,
        text: String
    ): SecureTextQueueResult =
        runCatching {
            implementation?.queueGroupText(context, handle, groupId, text)
                ?: SecureTextQueueResult(false, message = UNAVAILABLE)
        }.getOrElse { SecureTextQueueResult(false, message = "Could not queue the group message.") }

    /** Removes the redundant ledger plaintext copy once the UI vault has imported it. */
    fun scrubInbound(context: Context, handle: String, envelopeIds: List<String>): Boolean =
        runCatching {
            implementation?.scrubInbound(context, handle, envelopeIds) == true
        }.getOrDefault(false)

    /** Deletes specific messages from the MLS ledger and queues (disappearing/deleted). */
    fun purgeMessages(context: Context, handle: String, envelopeIds: List<String>): Boolean =
        runCatching {
            implementation?.purgeMessages(context, handle, envelopeIds) == true
        }.getOrDefault(false)

    /** Wipes a direct conversation (peerHandle) or group chat (groupId) from ledger/queues, keeping keys. */
    fun purgeConversation(
        context: Context,
        handle: String,
        peerHandle: String,
        groupId: String
    ): Boolean =
        runCatching {
            implementation?.purgeConversation(context, handle, peerHandle, groupId) == true
        }.getOrDefault(false)

    /** Drops local MLS keys for a deleted contact or an evicted slot (contact deletion / limit). */
    fun dropConversationKeys(
        context: Context,
        handle: String,
        peerHandle: String,
        groupId: String
    ): Boolean =
        runCatching {
            implementation?.dropConversationKeys(context, handle, peerHandle, groupId) == true
        }.getOrDefault(false)
}
