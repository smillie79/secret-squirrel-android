package au.com.whiterabbit.secretsquirrels.messaging

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.edit
import au.com.whiterabbit.secretsquirrels.notifications.NotificationMutePolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Minimal state needed by the periodic background sync job (no message content). */
data class SecureSyncConfig(
    val handle: String,
    val readReceipts: Boolean,
    val peers: List<Pair<String, String>>,
    val blocked: List<String> = emptyList(),
    /** Muted chat keys: lowercase #handle for direct chats, "group:<id>" for groups. */
    val muted: List<String> = emptyList(),
    /** People whose calls must not ring: not friends, or a changed key nobody has checked. */
    val noRing: List<String> = emptyList(),
    /** Send calls through the relay so the other person cannot see this phone's address. */
    val hideCallAddress: Boolean = true
)

/**
 * Sealed configuration for the periodic background sync job. It contains only
 * the local public handle, public contact handles/Mls fingerprints and the read
 * receipt preference; message content never enters this file. The file, its
 * Android Keystore key and notification de-duplication state are removed and
 * verified during identity wipe.
 */
object SecureSyncConfigStore {
    const val FILE_NAME = "ss_sync_config.bin"
    const val KEY_ALIAS = "ss_sync_config_key_v1"
    const val PREFS_NAME = "ss_sync_state"
    const val PREF_NOTIFIED = "notified_envelope_ids"
    private const val SCHEMA = 1
    private val AAD = "ss-sync-config-v1".toByteArray(Charsets.UTF_8)
    private val SIDECARS = listOf("", ".bak", ".new")

    fun notifiedIds(context: Context): Set<String> =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(PREF_NOTIFIED, emptySet())?.toSet() ?: emptySet()

    fun markNotified(context: Context, ids: Collection<String>) {
        val merged = (notifiedIds(context) + ids).toList().takeLast(200).toSet()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) { putStringSet(PREF_NOTIFIED, merged) }
    }

    /**
     * Background wakeups can observe a contact's new MLS key before the UI vault is
     * unlocked. Persist those observed fingerprints for existing contacts so later
     * background syncs authenticate the new leaf and the UI can clear Verified on
     * its next sync without waiting for a reply.
     */
    fun mergePeers(context: Context, updates: List<Pair<String, String>>): Boolean {
        if (updates.isEmpty()) return true
        val config = load(context) ?: return false
        val byHandle = HashMap<String, String>()
        for ((rawHandle, rawFingerprint) in updates) {
            val handle = rawHandle.trim().lowercase()
            val fingerprint = rawFingerprint.trim().lowercase()
            if (Regex("^#[a-z0-9]{4,32}$").matches(handle) &&
                Regex("[0-9a-f]{64}").matches(fingerprint)
            ) {
                byHandle[handle] = fingerprint
            }
        }
        if (byHandle.isEmpty()) return true
        var changed = false
        // A new key means someone else might be using this name. Stay quiet until the user looks.
        val unchecked = LinkedHashSet(config.noRing)
        val merged = config.peers.map { (handle, current) ->
            val observed = byHandle[handle.trim().lowercase()]
            if (observed != null && observed != current) {
                changed = true
                if (current.isNotBlank()) unchecked.add(handle.trim().lowercase())
                handle to observed
            } else {
                handle to current
            }
        }
        if (!changed) return true
        return save(context, config.copy(peers = merged, noRing = unchecked.toList()))
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(create: Boolean): SecretKey? {
        val store = keyStore()
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null || !create) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    fun save(context: Context, config: SecureSyncConfig): Boolean {
        val peers = JSONArray()
        config.peers.forEach { (handle, fingerprint) ->
            peers.put(JSONObject().put("handle", handle).put("fingerprint", fingerprint))
        }
        val blocked = JSONArray()
        config.blocked.forEach { blocked.put(it) }
        val muted = JSONArray()
        config.muted.forEach { muted.put(it) }
        val plain = JSONObject()
            .put("schema", SCHEMA)
            .put("handle", config.handle)
            .put("read_receipts", config.readReceipts)
            .put("peers", peers)
            .put("blocked", blocked)
            .put("muted", muted)
            .put("no_ring", JSONArray(config.noRing))
            .put("hide_call_address", config.hideCallAddress)
            .toString()
            .toByteArray(Charsets.UTF_8)
        return try {
            val secretKey = key(create = true) ?: return false
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val sealed = cipher.doFinal(plain, 0, plain.size)
            val iv = cipher.iv
            val payload = ByteArray(1 + 1 + iv.size + sealed.size)
            payload[0] = 1
            payload[1] = iv.size.toByte()
            System.arraycopy(iv, 0, payload, 2, iv.size)
            System.arraycopy(sealed, 0, payload, 2 + iv.size, sealed.size)
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(payload)
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                throw error
            } finally {
                plain.fill(0)
            }
            true
        } catch (_: Exception) {
            plain.fill(0)
            false
        }
    }

    fun load(context: Context): SecureSyncConfig? {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.isFile || file.length() == 0L) return null
        return try {
            val payload = AtomicFile(file).readFully()
            if (payload.size < 18 || payload[0].toInt() != 1) return null
            val ivSize = payload[1].toInt() and 0xff
            if (ivSize < 12 || 2 + ivSize >= payload.size) return null
            val secretKey = key(create = false) ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(128, payload, 2, ivSize)
            )
            val plain = cipher.doFinal(payload, 2 + ivSize, payload.size - 2 - ivSize)
            val root = try {
                JSONObject(String(plain, Charsets.UTF_8))
            } finally {
                plain.fill(0)
            }
            if (root.optInt("schema") != SCHEMA) return null
            val handle = root.optString("handle", "").trim().lowercase()
            if (!Regex("^#[a-z0-9]{4,32}$").matches(handle)) return null
            val peers = ArrayList<Pair<String, String>>()
            val array = root.optJSONArray("peers") ?: JSONArray()
            for (index in 0 until array.length()) {
                val row = array.optJSONObject(index) ?: continue
                val peerHandle = row.optString("handle", "").trim().lowercase()
                val fingerprint = row.optString("fingerprint", "").trim().lowercase()
                if (!Regex("^#[a-z0-9]{4,32}$").matches(peerHandle)) continue
                if (fingerprint.isNotEmpty() && !Regex("[0-9a-f]{64}").matches(fingerprint)) continue
                peers.add(peerHandle to fingerprint)
            }
            val blocked = ArrayList<String>()
            val blockedArray = root.optJSONArray("blocked") ?: JSONArray()
            for (index in 0 until blockedArray.length()) {
                val peer = blockedArray.optString(index, "").trim().lowercase()
                if (Regex("^#[a-z0-9]{4,32}$").matches(peer) && peer != handle && peer !in blocked) {
                    blocked.add(peer)
                }
            }
            val muted = ArrayList<String>()
            val mutedArray = root.optJSONArray("muted") ?: JSONArray()
            for (index in 0 until mutedArray.length()) {
                muted.add(mutedArray.optString(index, ""))
            }
            SecureSyncConfig(
                handle,
                root.optBoolean("read_receipts", false),
                peers,
                blocked,
                NotificationMutePolicy.normalise(muted),
                (root.optJSONArray("no_ring") ?: JSONArray()).let { quiet ->
                    (0 until quiet.length()).map { quiet.optString(it).trim().lowercase() }
                },
                (root.opt("hide_call_address") as? Boolean) ?: true
            )
        } catch (_: FileNotFoundException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun deleteAll(context: Context): Boolean {
        val appContext = context.applicationContext
        val file = File(appContext.filesDir, FILE_NAME)
        SIDECARS.forEach { suffix ->
            runCatching { File(file.path + suffix).delete() }
        }
        runCatching { AtomicFile(file).delete() }
        val filesGone = SIDECARS.none { File(file.path + it).exists() }
        val keysGone = try {
            val store = keyStore()
            if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
            !keyStore().containsAlias(KEY_ALIAS)
        } catch (_: Exception) {
            false
        }
        val prefsCleared = runCatching {
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit(commit = true) { clear() }
            true
        }.getOrDefault(false) && notifiedIds(appContext).isEmpty()
        return filesGone && keysGone && prefsCleared
    }
}
