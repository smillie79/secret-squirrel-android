package au.com.whiterabbit.secretsquirrels.carry

import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only random lab probes. Any tester can create this echo. It is not proof of identity. */
internal object FieldProbe {
    fun echoFor(p:CarryParcel,today:Int):ByteArray? =
        if(p.expired(today) || !p.isFor("field-a","field-b") || p.ciphertext.size!=128)null
        else ("echo3:"+p.id).toByteArray(Charsets.US_ASCII)
    fun echoId(p:CarryParcel):String? {
        if(!p.isFor("echo-b","echo-a") || p.ciphertext.size!=38)return null
        val text=String(p.ciphertext,Charsets.US_ASCII)
        return if(text.matches(Regex("echo3:[a-f0-9]{32}")))text.drop(6) else null
    }
}

internal object FieldSeal {
    private const val ALG="AES/GCM/NoPadding"
    fun seal(key:SecretKey,plain:ByteArray):ByteArray {
        val c=Cipher.getInstance(ALG)
        c.init(Cipher.ENCRYPT_MODE,key)
        require(c.iv.size==12)
        return c.iv+c.doFinal(plain)
    }
    fun open(key:SecretKey,data:ByteArray):ByteArray {
        require(data.size in 28..1048576)
        val c=Cipher.getInstance(ALG)
        c.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data,0,12))
        return c.doFinal(data,12,data.size-12)
    }
}
