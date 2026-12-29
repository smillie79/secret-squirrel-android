package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.util.AtomicFile
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What a town box took and the main relay has not seen yet. The messages are encrypted
 * already; this is sealed as well because it says who they are for.
 */
internal class SealedOwedStore(private val context: () -> Context?, keyAlias: String, private val fileName: String) : OwedStore {
    private val keystore = MlsKeystore(keyAlias)
    private var seen: List<Owed>? = null

    private fun file(): AtomicFile? = context()?.let { AtomicFile(File(it.filesDir, fileName)) }

    override fun load(): List<Owed> {
        val file = file() ?: return emptyList()
        // Deleting an identity removes the file underneath us.
        if (!file.baseFile.exists()) return emptyList<Owed>().also { seen = it }
        seen?.let { return it }
        val rows = try {
            JSONArray(String(keystore.open(file.readFully(), AAD), Charsets.UTF_8))
        } catch (_: Exception) {
            JSONArray()
        }
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::read) }.also { seen = it }
    }

    override fun save(owed: List<Owed>) {
        val file = file() ?: return
        seen = owed
        if (owed.isEmpty()) {
            file.delete()
            return
        }
        val rows = JSONArray()
        for (item in owed) {
            rows.put(
                when (item) {
                    is Owed.Post -> JSONObject().put("h", item.handle).put("to", item.to).put("k", item.kind)
                        .put("c", item.ciphertextB64).put("at", item.at)
                    is Owed.File -> JSONObject().put("h", item.handle).put("door", item.door).put("f", item.id)
                        .put("p", item.part).put("d", item.dropHash).put("at", item.at)
                }
            )
        }
        val sealed = keystore.seal(rows.toString().toByteArray(Charsets.UTF_8), AAD)
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
    }

    // Fingerprints of locked messages. They say nothing about who or what.
    private fun prefs() = context()?.getSharedPreferences("ss_town_seen", Context.MODE_PRIVATE)

    override fun loadFinished(): List<String> =
        prefs()?.getString("seen", null).orEmpty().split(' ').filter { it.isNotEmpty() }

    override fun saveFinished(prints: Collection<String>) {
        prefs()?.edit { putString("seen", prints.joinToString(" ")) }
    }

    private fun read(o: JSONObject): Owed =
        if (o.has("f")) {
            Owed.File(o.optString("h"), o.optString("door"), o.optString("f"), o.optInt("p"), o.optString("d"), o.optLong("at"))
        } else {
            Owed.Post(o.optString("h"), o.optString("to"), o.optString("k"), o.optString("c"), o.optLong("at"))
        }

    private companion object {
        val AAD = "ss-owed-v1".toByteArray()
    }
}
