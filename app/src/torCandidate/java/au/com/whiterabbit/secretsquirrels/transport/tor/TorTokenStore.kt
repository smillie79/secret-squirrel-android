package au.com.whiterabbit.secretsquirrels.transport.tor

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * Sealed relay token storage. Tokens are credentials and are never stored in
 * the exportable vault or logs. The file is encrypted with Android Keystore
 * AES-256-GCM under a separate alias and removed during identity wipe.
 */
internal class TorTokenStore(
    context: Context,
    private val keyAlias: String = KEY_ALIAS
) {
    companion object {
        const val FILE_NAME = "ss_secure_text_tokens.bin"
        const val KEY_ALIAS = "ss_secure_text_config_key_v1"
        private const val SCHEMA = 1
        private val TOKEN = Regex("[a-f0-9]{64}")
        private val HANDLE = Regex("^#[a-z0-9._-]{3,63}$")
    }

    private val file = File(context.applicationContext.filesDir, FILE_NAME)
    private val atomicFile = AtomicFile(file)
    private val keystore = MlsKeystore(keyAlias)
    private val aad = "ss-secure-text-tokens-v1".toByteArray(Charsets.UTF_8)

    fun isValidToken(token: String): Boolean = TOKEN.matches(token)

    fun isValidHandle(handle: String): Boolean = HANDLE.matches(handle.lowercase())

    @Synchronized
    fun hasToken(handle: String): Boolean {
        val token = getToken(handle)
        return token != null && TOKEN.matches(token)
    }

    @Synchronized
    fun getToken(handle: String): String? {
        if (!file.exists()) return null
        val root = read() ?: return null
        return root.optString(handle.lowercase(), "").takeIf { TOKEN.matches(it) }
    }

    @Synchronized
    fun saveToken(handle: String, token: String): Boolean {
        val key = handle.lowercase()
        if (!HANDLE.matches(key) || !TOKEN.matches(token)) return false
        val root = if (file.exists()) read() ?: return false else JSONObject().put("schema", SCHEMA)
        root.put("schema", SCHEMA)
        root.put(key, token)
        write(root)
        return true
    }

    private fun read(): JSONObject? {
        val sealed = try {
            atomicFile.readFully()
        } catch (_: FileNotFoundException) {
            return null
        } catch (_: Exception) {
            return null
        }
        if (sealed.isEmpty()) return null
        return try {
            val plain = keystore.open(sealed, aad)
            try {
                val root = JSONObject(String(plain, Charsets.UTF_8))
                if (root.optInt("schema", -1) != SCHEMA) null else root
            } finally {
                plain.fill(0)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun write(root: JSONObject) {
        val plain = root.toString().toByteArray(Charsets.UTF_8)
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
    fun deleteAll(): Boolean {
        runCatching { atomicFile.delete() }
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).forEach {
            runCatching { if (it.exists()) it.delete() }
        }
        val keyRemoved = keystore.deleteKey() || !keystore.hasKey()
        val filesGone = listOf(file, File(file.path + ".bak"), File(file.path + ".new"))
            .none { it.exists() }
        return keyRemoved && filesGone
    }

    fun remainingFiles(): List<File> =
        listOf(file, File(file.path + ".bak"), File(file.path + ".new")).filter { it.exists() }
}
