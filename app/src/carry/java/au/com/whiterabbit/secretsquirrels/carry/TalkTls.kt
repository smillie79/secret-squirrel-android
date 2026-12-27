package au.com.whiterabbit.secretsquirrels.carry

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.*
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.*

/** Test identities only. No application data until both users compare the two certificate
 * fingerprints out of band. The private trust manager is scoped to this one socket. */
internal object TalkTls {
    private const val alias="ss_field_talk_temp"
    @Synchronized fun handshake(raw:Socket,client:Boolean,invite:String=""):Pair<SSLSocket,String>{
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val generator=KeyPairGenerator.getInstance("EC","AndroidKeyStore")
        generator.initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // TLS supplies a precomputed digest to the temporary EC signing key.
            .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
            .build())
        val key=generator.generateKeyPair()
        try {
            val certificate=store.getCertificate(alias) as X509Certificate
            return TalkChannel.open(raw,client,key,certificate,invite)
        }finally {store.deleteEntry(alias)}
    }
}
