package au.com.whiterabbit.secretsquirrels.transport.secure.carry

import android.content.Context
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.transport.PhoneCarry
import au.com.whiterabbit.secretsquirrels.transport.secure.MlsKeystore
import java.io.File

/**
 * A way for two nearby phones to reach each other. Any link that can find another phone and
 * give it a stream each way fits here: it calls [CarryHub.meet] once per connection.
 */
interface CarryLink {
    val name: String
    fun start()

    /** Called now and then so a link can renew anything the system lets lapse. */
    fun refresh()
    fun stop()
}

/** The one mailbag on this phone, shared by the message queue and every link. */
object CarryHub {
    @Volatile
    private var shared: CarryBridge? = null

    /** Null in builds without phone-to-phone carrying. */
    fun bridge(context: Context): CarryBridge? {
        shared?.let { return it }
        if (!PhoneCarry.included(context)) return null
        return synchronized(this) {
            shared ?: CarryBridge(store = SealedBagStore(context.applicationContext)).also { shared = it }
        }
    }
}

/**
 * Keeps the mailbag encrypted with this phone's Android Keystore key. The file name starts
 * like the other secure-text files so that wiping the app removes it with them.
 */
internal class SealedBagStore(context: Context) : BagStore {
    private val file = AtomicFile(File(context.filesDir, "ss_secure_text_carry.bin"))
    private val keystore = MlsKeystore()
    private val aad = "ss-carry-bag-v1".toByteArray(Charsets.UTF_8)

    override fun load(): ByteArray? {
        if (!file.baseFile.isFile) return null
        return keystore.open(file.readFully(), aad)
    }

    override fun save(bag: ByteArray) {
        val sealed = keystore.seal(bag, aad)
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    override fun delete() = file.delete()
}
