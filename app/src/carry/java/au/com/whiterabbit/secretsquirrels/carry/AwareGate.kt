package au.com.whiterabbit.secretsquirrels.carry

/** Single peer, main handler only. Discovery messages are untrusted coordination
 * hints. Neither the data-path PSK nor Talk screen verification is skipped. */
internal class AwareGate<P:Any>(
    private val publisher:Boolean,
    private val request:(P)->Unit,
    private val send:(P,ByteArray)->Unit
) {
    private var selected:P?=null
    private var requested=false
    fun discovered(peer:P) {
        if(publisher || selected!=null)return
        selected=peer
        send(peer,byteArrayOf(5))
    }
    fun received(peer:P,data:ByteArray) {
        if(requested)return
        if(publisher){
            if(!data.contentEquals(byteArrayOf(5)))return
            requested=true
            // Advertise submission only after requestNetwork returns successfully.
            // Waiting for onAvailable would deadlock until the joiner requests too.
            request(peer)
            send(peer,byteArrayOf(6))
        }else if(peer==selected && data.contentEquals(byteArrayOf(6))){
            requested=true
            request(peer)
        }
    }
}

/** Lab-only Auto plan. Each role is attempted once. Never retry a connected socket. */
internal object TalkPlan {
    fun routes(host:Boolean,aware:Boolean,direct:Boolean):List<String> = buildList {
        if(aware) {
            add(if(host)"Publish" else "Join")
            add(if(host)"Join" else "Publish")
        }
        if(direct)add("Direct")
    }
    fun retry(current:String,reason:String,connected:Boolean):Boolean =
        !connected && current in listOf("Publish","Join") &&
        reason in setOf("Aware unavailable","Aware attach failed","Aware handshake failed",
            "Aware configuration failed","Aware discovery timeout","Aware setup timeout")
}
