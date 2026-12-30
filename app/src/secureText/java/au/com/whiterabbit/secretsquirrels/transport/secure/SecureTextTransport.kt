package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import au.com.whiterabbit.secretsquirrels.town.Town
import au.com.whiterabbit.secretsquirrels.transport.CallServers
import au.com.whiterabbit.secretsquirrels.transport.FetchedFile
import au.com.whiterabbit.secretsquirrels.transport.FileMove
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPairResult
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryHub
import au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
import au.com.whiterabbit.secretsquirrels.transport.SecureTextQueueResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextStatus
import au.com.whiterabbit.secretsquirrels.transport.SecureTextSyncResult
import au.com.whiterabbit.secretsquirrels.transport.SecureTextTransport as SecureTextTransportContract

/** Reflective bridge entry point compiled only into the secure-text candidate build. */
object SecureTextTransport : SecureTextTransportContract {
    @Volatile
    private var app: Context? = null

    internal val implementation = SecureTextTransportImpl(
        AllDoors(InternetRelayClient(), SealedOwedStore({ app }, MlsKeystore.DEFAULT_ALIAS, "ss_secure_text_owed.bin")) { TownDoors.open() },
        carry = { CarryHub.bridge(it) }
    )

    override fun start(context: Context) {
        app = context.applicationContext
    }

    override fun waitAtTown(town: Town, handle: String, mark: Long): Long? = TownDoors.wait(town, handle, mark)

    override fun localFingerprint(context: Context, handle: String): String? =
        implementation.localFingerprint(context, handle)

    override fun saveToken(context: Context, handle: String, token: String): Boolean =
        implementation.saveToken(context, handle, token)

    override fun hasToken(context: Context, handle: String): Boolean =
        implementation.hasToken(context, handle)

    override fun publishPairing(context: Context, handle: String): SecureTextPairResult =
        implementation.publishPairing(context, handle)

    override fun pairWith(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String
    ): SecureTextPairResult = implementation.pairWith(context, handle, peerHandle, peerFingerprint)

    override fun putFile(handle: String, id: String, dropKey: String, locked: ByteArray): FileMove =
        implementation.putFile(handle, id, dropKey, locked)

    override fun getFile(handle: String, id: String, parts: Int): FetchedFile =
        implementation.getFile(handle, id, parts)

    override fun dropFile(handle: String, id: String, dropKey: String): Boolean =
        implementation.dropFile(handle, id, dropKey)

    override fun callServers(handle: String): CallServers? = implementation.callServers(handle)

    override fun pairContacts(context: Context, handle: String, peers: List<SecureTextPeer>): Int =
        implementation.pairContacts(context, handle, peers)

    override fun queueText(
        context: Context,
        handle: String,
        peerHandle: String,
        peerFingerprint: String,
        text: String
    ): SecureTextQueueResult = implementation.queueText(
        context, handle, peerHandle, peerFingerprint, text
    )

    override fun sync(
        context: Context,
        handle: String,
        readReceiptsEnabled: Boolean,
        peers: List<SecureTextPeer>,
        quick: Boolean
    ): SecureTextSyncResult = implementation.sync(context, handle, readReceiptsEnabled, peers, quick)

    override fun sendWaiting(context: Context, handle: String): Boolean =
        implementation.sendWaiting(context, handle)

    override fun markRead(
        context: Context,
        handle: String,
        envelopeIds: List<String>,
        readReceiptsEnabled: Boolean
    ): SecureTextSyncResult = implementation.markRead(context, handle, envelopeIds, readReceiptsEnabled)

    override fun statuses(context: Context, handle: String): List<SecureTextStatus> =
        implementation.statuses(context, handle)

    override fun registerPushToken(context: Context, handle: String, pushToken: String): Boolean =
        implementation.registerPushToken(context, handle, pushToken)

    override fun syncBlocks(
        context: Context,
        handle: String,
        blockedHandles: List<String>
    ): Boolean = implementation.syncBlocks(context, handle, blockedHandles)

    override fun wipeAll(context: Context): Boolean = implementation.wipeAll(context)

    override fun groups(
        context: Context,
        handle: String
    ): List<au.com.whiterabbit.secretsquirrels.transport.SecureGroupSummary> =
        implementation.groups(context, handle)

    override fun createGroup(
        context: Context,
        handle: String,
        name: String,
        members: List<au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer>
    ): au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult =
        implementation.createGroup(context, handle, name, members)

    override fun addGroupMember(
        context: Context,
        handle: String,
        groupId: String,
        member: au.com.whiterabbit.secretsquirrels.transport.SecureTextPeer
    ): au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult =
        implementation.addGroupMember(context, handle, groupId, member)

    override fun removeGroupMember(
        context: Context,
        handle: String,
        groupId: String,
        memberHandle: String
    ): au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult =
        implementation.removeGroupMember(context, handle, groupId, memberHandle)

    override fun leaveGroup(
        context: Context,
        handle: String,
        groupId: String
    ): au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult =
        implementation.leaveGroup(context, handle, groupId)

    override fun deleteGroup(
        context: Context,
        handle: String,
        groupId: String
    ): au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult =
        implementation.deleteGroup(context, handle, groupId)

    override fun commitGroupPending(
        context: Context,
        handle: String,
        groupId: String
    ): au.com.whiterabbit.secretsquirrels.transport.SecureGroupResult =
        implementation.commitGroupPending(context, handle, groupId)

    override fun queueGroupText(
        context: Context,
        handle: String,
        groupId: String,
        text: String
    ): au.com.whiterabbit.secretsquirrels.transport.SecureTextQueueResult =
        implementation.queueGroupText(context, handle, groupId, text)

    override fun scrubInbound(
        context: Context,
        handle: String,
        envelopeIds: List<String>
    ): Boolean = implementation.scrubInbound(context, handle, envelopeIds)

    override fun purgeMessages(
        context: Context,
        handle: String,
        envelopeIds: List<String>
    ): Boolean = implementation.purgeMessages(context, handle, envelopeIds)

    override fun purgeConversation(
        context: Context,
        handle: String,
        peerHandle: String,
        groupId: String
    ): Boolean = implementation.purgeConversation(context, handle, peerHandle, groupId)

    override fun dropConversationKeys(
        context: Context,
        handle: String,
        peerHandle: String,
        groupId: String
    ): Boolean = implementation.dropConversationKeys(context, handle, peerHandle, groupId)
}
