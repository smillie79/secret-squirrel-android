package au.com.whiterabbit.secretsquirrels.carry

import java.net.Socket
import java.security.*
import java.security.cert.X509Certificate
import javax.net.ssl.*

/** Peer identity is conditional on comparing both screens before sending READY. */
internal object TalkChannel {
    private const val alias="field"
    fun open(raw:Socket,client:Boolean,key:KeyPair,certificate:X509Certificate,invite:String=""):Pair<SSLSocket,String>{
        val identity=object:X509ExtendedKeyManager(){
            override fun chooseClientAlias(k:Array<out String>?,i:Array<out Principal>?,s:Socket?)=alias
            override fun chooseServerAlias(k:String?,i:Array<out Principal>?,s:Socket?)=if(k=="EC")alias else null
            override fun chooseEngineClientAlias(k:Array<out String>?,i:Array<out Principal>?,e:SSLEngine?)=alias
            override fun chooseEngineServerAlias(k:String?,i:Array<out Principal>?,e:SSLEngine?)=if(k=="EC")alias else null
            override fun getClientAliases(k:String?,i:Array<out Principal>?)=arrayOf(alias)
            override fun getServerAliases(k:String?,i:Array<out Principal>?)=arrayOf(alias)
            override fun getCertificateChain(a:String?)=arrayOf(certificate)
            override fun getPrivateKey(a:String?)=key.private
        }
        val trust=object:X509TrustManager{
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(c:Array<out X509Certificate>,t:String)=verify(c)
            override fun checkServerTrusted(c:Array<out X509Certificate>,t:String)=verify(c)
            fun verify(c:Array<out X509Certificate>){
                require(c.size==1 && c[0].publicKey.algorithm=="EC")
                c[0].verify(c[0].publicKey)
            }
        }
        val ctx=SSLContext.getInstance("TLS").apply{init(arrayOf(identity),arrayOf(trust),SecureRandom())}
        val tls=ctx.socketFactory.createSocket(raw,raw.inetAddress.hostAddress,raw.port,true) as SSLSocket
        tls.useClientMode=client
        tls.enabledProtocols=arrayOf("TLSv1.3")
        if(!client)tls.needClientAuth=true
        tls.soTimeout=30000
        tls.startHandshake()
        val peer=tls.session.peerCertificates.single().encoded
        val digest=MessageDigest.getInstance("SHA-256")
        // Bind Auto's comparison to the same invitation even on Direct fallback.
        // The invitation is never written to the socket or the CSV.
        if(invite.isNotEmpty())digest.update(("TalkR2/Auto/"+invite).toByteArray(Charsets.UTF_8))
        digest.update(if(client)certificate.encoded else peer)
        val code=digest.digest(if(client)peer else certificate.encoded)
            .take(16).joinToString(""){"%02X".format(it)}.chunked(4).joinToString(" ")
        return tls to code
    }
}
