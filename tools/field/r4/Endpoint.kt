package au.com.whiterabbit.secretsquirrels.carry

import au.com.whiterabbit.secretsquirrels.transport.secure.*
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.security.MessageDigest
import java.io.*
import java.net.Socket

internal const val A="#origin"
internal const val B="#destination"
internal const val C="carrier"
internal fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
internal class Endpoint(private val lab:Lab){
    val me=lab.role.also { require(it==A || it==B) }
    val peer=if(me==A)B else A
    private fun <T> open(f:(MlsMessaging)->T)=MlsMessaging(lab,me,2L).use(f)
    @Synchronized fun pair(socket:Socket)=open { m->
        require(m.listGroups().isEmpty())
        val input=DataInputStream(socket.getInputStream())
        val out=DataOutputStream(socket.getOutputStream())
        val fp=m.identity().fingerprint
        if(me==B){
            PairWire.write(out,PairWire.Packet(me,peer,fp,m.createKeyPackage()))
            val p=PairWire.read(input,me,peer,"")
            m.receive(listOf(MlsEnvelope.create(peer,me,MlsEnvelope.KIND_WELCOME,p.body,2L,p.fingerprint)))
            check(m.drainInbox().joinedGroups.size==1)
            out.writeByte(1);out.flush()
        }else{
            val p=PairWire.read(input,me,peer,"")
            val start=m.createGroup(p.body,peer,p.fingerprint)
            PairWire.write(out,PairWire.Packet(me,peer,fp,start.welcome))
            check(input.read()==1)
        }
    }
    private fun target(m:MlsMessaging)=m.listGroups().single().let { g->
        require(g.members.size==2)
        g.members.single { it.handle==peer }
    }
    fun digits()=open { it.safetyNumber(target(it)) }
    fun verify(shown:String){
        val current=digits()
        check(shown.isNotEmpty() && shown==current)
        check(lab.prefs.edit().putString("verified",hash(current.toByteArray())).commit())
    }
    fun sync(send:String?=null):String=open { m->
        val other=target(m)
        check(hash(m.safetyNumber(other).toByteArray())==lab.prefs.getString("verified","")){"Compare safety numbers first"}
        val own=m.identity().fingerprint
        val remote=other.fingerprint
        val group=m.directGroupIdFor(peer,remote) ?: error("Missing group")
        lab.bridge.checkLink()
        if(send!=null){
            require(me==A && send.isNotBlank() && send.toByteArray().size<=160)
            require(m.messageStatuses().size<10)
            m.encryptAndQueue(peer,send.toByteArray(),groupId=group)
        }
        val today=CarryParcel.dayOf(System.currentTimeMillis())
        val seen=lab.prefs.getStringSet("processed",emptySet())!!.toMutableSet()
        val matching=lab.bridge.bag.carriedParcels().filter{
            !it.expired(today) && it.isFor(remote,own) && it.id !in seen
        }
        m.receive(matching.map { MlsEnvelope.create(peer,me,MlsEnvelope.KIND_APPLICATION,it.ciphertext,2L,remote) })
        val result=m.drainInbox()
        seen.addAll(matching.map{it.id})
        check(lab.prefs.edit().putStringSet("processed",seen).commit())
        for(e in m.outboxEnvelopes()){
            if(e.kind!=MlsEnvelope.KIND_APPLICATION || e.to!=peer) continue
            if(m.messageState(e.id)==MlsDeliveryState.DELIVERED)continue
            check(e.ciphertext.size<=CarryParcel.MAX_CIPHERTEXT)
            lab.bridge.send(own,remote,e.ciphertext,System.currentTimeMillis())
            lab.bridge.checkLink()
        }
        val report=m.messageStatuses().joinToString("\n"){it.envelopeId.take(12)+"  "+it.state}
        val text=m.pendingInbound().joinToString("\n"){String(it.plaintext,Charsets.UTF_8)}
        lab.event("processed_${result.messages.size}_receipts_${result.receipts.size}_rejected_${result.rejected.size}")
        "MLS ledger • rejected ${result.rejected.size}\n$report\n$text"
    }
}

internal fun inspect(lab:Lab):String {
    if(lab.role==C)check(!java.io.File(lab.filesDir,
        MlsStateStore.databaseFileName(MlsStateStore.DEFAULT_FILE_NAME)).exists())
    // Load a fresh snapshot from disk. No MLS engine, export or decryption on the carrier.
    val snapshot=lab.store.load() ?: error("No saved bag")
    val bag=Mailbag()
    check(bag.restore(snapshot))
    val parcels=bag.parcelsFor(emptySet(),CarryParcel.dayOf(System.currentTimeMillis()))
    val marker="R4-CANARY-".toByteArray()
    val found=(0..snapshot.size-marker.size).any{i->marker.indices.all{snapshot[i+it]==marker[it]}}
    return "Saved bag • ${parcels.size} • canary prefix "+(if(found)"FOUND" else "absent")+
        "\nCiphertext SHA-256\n"+parcels.joinToString("\n"){hash(it.ciphertext)}
}
