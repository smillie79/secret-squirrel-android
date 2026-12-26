package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One member of an encrypted group chat (handle + MLS identity fingerprint). */
data class SecureGroupMember(
    val handle: String,
    val fingerprint: String
)

/**
 * Local metadata for one MLS group (display name, owner and member registry).
 * MLS group state itself lives in [MlsStateStore]; this registry only carries
 * the local label and the member list shown in the UI.
 */
data class SecureGroupInfo(
    val groupId: String,
    val name: String,
    val ownerFingerprint: String,
    val createdAt: Long,
    val members: List<SecureGroupMember>,
    /** False for legacy two-person direct-chat entries; true for group chats. */
    val isChat: Boolean = true,
    /** When the user deleted this private conversation; 0 while it is in use. */
    val deletedAt: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("group_id", groupId)
        put("name", name)
        put("owner_fingerprint", ownerFingerprint)
        put("created_at", createdAt)
        put("is_chat", isChat)
        put("deleted_at", deletedAt)
        put(
            "members",
            JSONArray().apply {
                for (member in members) {
                    put(
                        JSONObject()
                            .put("handle", member.handle)
                            .put("fingerprint", member.fingerprint)
                    )
                }
            }
        )
    }

    companion object {
        fun fromJson(obj: JSONObject): SecureGroupInfo {
            val members = ArrayList<SecureGroupMember>()
            val array = obj.optJSONArray("members") ?: JSONArray()
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                members.add(
                    SecureGroupMember(
                        handle = item.getString("handle"),
                        fingerprint = item.getString("fingerprint")
                    )
                )
            }
            val name = obj.optString("name", "")
            val legacyChat = members.size > 2 ||
                (name.isNotBlank() && name != "Group (2)" && name != "Group")
            return SecureGroupInfo(
                groupId = obj.getString("group_id"),
                name = name,
                ownerFingerprint = obj.optString("owner_fingerprint", ""),
                createdAt = obj.optLong("created_at", 0L),
                members = members,
                isChat = obj.optBoolean("is_chat", legacyChat),
                deletedAt = obj.optLong("deleted_at", 0L)
            )
        }
    }
}

/**
 * Encrypted registry of multi-person MLS group chats, sealed with the same
 * Android Keystore AES-256-GCM key as the MLS state and AAD-bound to the handle.
 */
internal class SecureGroupStore(
    context: Context,
    val handle: String,
    keyAlias: String = MlsKeystore.DEFAULT_ALIAS,
    fileName: String = DEFAULT_FILE_NAME
) {
    companion object {
        const val DEFAULT_FILE_NAME = "ss_secure_text_groups.bin"
        const val MAX_GROUPS = 32
        const val MAX_MEMBERS = 16

        /** Private chats kept readable per person (both phones may start one at once). */
        const val MAX_DIRECT_CHATS_PER_PERSON = 2
    }

    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, fileName)
    private val atomicFile = AtomicFile(file)
    private val keystore = MlsKeystore(keyAlias)
    private val aad = "ss-secure-text-groups-v1:$handle".toByteArray(Charsets.UTF_8)

    @Synchronized
    fun load(): List<SecureGroupInfo> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        val plain = keystore.open(file.readBytes(), aad)
        return try {
            val array = JSONArray(String(plain, Charsets.UTF_8))
            val groups = ArrayList<SecureGroupInfo>()
            for (i in 0 until array.length()) {
                groups.add(SecureGroupInfo.fromJson(array.getJSONObject(i)))
            }
            groups
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(groups: List<SecureGroupInfo>) {
        val array = JSONArray()
        for (group in groups) array.put(group.toJson())
        val plain = String(array.toString().toByteArray(Charsets.UTF_8), Charsets.UTF_8).toByteArray(Charsets.UTF_8)
        val sealed = try {
            keystore.seal(plain, aad)
        } finally {
            plain.fill(0)
        }
        val stream = atomicFile.startWrite()
        try {
            stream.write(sealed)
            atomicFile.finishWrite(stream)
        } catch (error: Exception) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    fun deleteFiles() {
        atomicFile.delete()
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).forEach {
            if (it.exists()) it.delete()
        }
    }
}
