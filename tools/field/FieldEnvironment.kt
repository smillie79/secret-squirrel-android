package au.com.whiterabbit.secretsquirrels.carry

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private class LocalTestBag(context:Context):BagStore {
    private val file=AtomicFile(File(context.noBackupFilesDir,"r3-test-bag"))
    private val alias="squirrel_r3_test_bag"
    @Volatile var status="Empty test bag"
    @Volatile var healthy=true
    private fun key(create:Boolean):SecretKey {
        val keys=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias,null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance("AES","AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    private fun blocked(){
        healthy=false
        status="Storage failed • export CSV and reset test bag"
    }
    override fun load():ByteArray? {
        if(!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists())return null
        return try {
            val plain=FieldSeal.open(key(false),file.readFully())
            check(Mailbag().restore(plain))
            status="Restored encrypted test bag"
            plain
        } catch(_:Exception){blocked();null}
    }
    override fun save(bag:ByteArray) {
        if(!healthy)return
        try {
            val bytes=FieldSeal.seal(key(true),bag)
            val out=file.startWrite()
            try { out.write(bytes);file.finishWrite(out) }
            catch(e:Exception){file.failWrite(out);throw e}
            check(file.readFully().contentEquals(bytes))
            status="Encrypted test bag saved"
        }catch(_:Exception){blocked()}
    }
    override fun delete(){
        file.delete()
        if(file.baseFile.exists() || File(file.baseFile.path+".bak").exists())blocked()
        else {healthy=true;status="Empty test bag"}
    }
}

internal class FieldEnvironment(context: Context) {
    private val store=LocalTestBag(context.applicationContext)
    val bridge = CarryBridge(store=store,synthetic=true,permitted={store.healthy})
    fun storageStatus()=store.status
    fun picker(a:android.app.Activity,v:android.widget.LinearLayout) {}
    fun pairing():(java.net.Socket,Boolean)->Unit=error("No MLS in synthetic lab")
    val synthetic = true
    fun received() {}
}
