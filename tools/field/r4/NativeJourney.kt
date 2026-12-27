package au.com.whiterabbit.secretsquirrels.carry
import au.com.whiterabbit.secretsquirrels.mls.*
import au.com.whiterabbit.secretsquirrels.transport.secure.*
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlin.io.path.createTempDirectory
import org.junit.Test

class NativeJourney {
    @Test fun nativeReceiptViaRestoredCarrier(){
        val dir=createTempDirectory().toFile()
        val aKey=java.security.SecureRandom().generateSeed(32)
        val bKey=java.security.SecureRandom().generateSeed(32)
        val adb=File(dir,"a.db").path
        val bdb=File(dir,"b.db").path
        try{
            lateinit var group:String
            lateinit var msg:ByteArray
            lateinit var alice:FfiPublicIdentity
            lateinit var bob:FfiPublicIdentity
            val plain=("R4-CANARY-"+UUID.randomUUID()).toByteArray()
            ffiCreateEngine(adb,aKey,"#origin").use { a->
                ffiCreateEngine(bdb,bKey,"#destination").use { b->
                    alice=a.identity();bob=b.identity()
                    val start=a.createGroup(b.createKeyPackage(),bob.handle,bob.fingerprint)
                    group=start.groupId
                    b.joinGroup(start.welcome,alice.handle,alice.fingerprint)
                    check(a.safetyNumber(bob)==b.safetyNumber(alice))
                    msg=a.encryptFor(group,plain)
                }
            }
            val a=CarryBridge();val b=CarryBridge()
            val file=File(dir,"bag")
            val store=object:BagStore{
                val key=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
                override fun load()=if(file.exists())FieldSeal.open(key,file.readBytes()) else null
                override fun save(bag:ByteArray)=file.writeBytes(FieldSeal.seal(key,bag))
                override fun delete(){file.delete()}
            }
            fun carrier()=CarryBridge(store=store)
            a.send(alice.fingerprint,bob.fingerprint,msg,0)
            Mailbag.meet(a,carrier(),0)
            val snapshot=store.load()!!
            check(!String(snapshot,Charsets.ISO_8859_1).contains("R4-CANARY-"))
            check(carrier().bag.carriedParcels().single().ciphertext.contentEquals(msg))
            MlsFfiClient("#outsider").use{ outsider->
                check(outsider.listGroups().isEmpty())
                check(runCatching{outsider.processIncomingFrom(msg,alice.handle,alice.fingerprint)}.exceptionOrNull() is FfiException)
            }
            Mailbag.meet(carrier(),b,0)
            val wire=b.drainInbound().single().ciphertext
            val target=MlsEnvelope.create(alice.handle,bob.handle,"application",wire,2,alice.fingerprint).id
            val control=MlsReceipts.encode(MlsReceiptType.DELIVERY,target)
            val reply=ffiOpenEngine(bdb,bKey).use{ engine->
                val opened=engine.processIncomingFrom(wire,alice.handle,alice.fingerprint)
                check(opened.plaintext.contentEquals(plain) && opened.groupId==group)
                engine.encryptFor(group,control)
            }
            b.send(bob.fingerprint,alice.fingerprint,reply,0)
            Mailbag.meet(b,carrier(),0)
            check(a.drainInbound().isEmpty())
            Mailbag.meet(carrier(),a,0)
            val returned=a.drainInbound().single().ciphertext
            check(reply.contentEquals(returned))
            ffiOpenEngine(adb,aKey).use { engine->
                fun accepts(x:FfiProcessResult):Boolean{
                    val r=MlsReceipts.decode(x.plaintext) ?: return false
                    val member=engine.snapshotGroup(x.groupId).members.single{it.handle==x.senderHandle}
                    return ReceiptBinding.matches(r.envelopeId,target,bob.handle,group,x.senderHandle,x.groupId,x.senderFingerprint,member.fingerprint)
                }
                MlsFfiClient("#another").use { other->
                    val who=other.identity()
                    val alt=engine.createGroup(other.createKeyPackage(),who.handle,who.fingerprint)
                    other.joinGroup(alt.welcome,alice.handle,alice.fingerprint)
                    val unrelated=other.encryptFor(alt.groupId,control)
                    check(!accepts(engine.processIncomingFrom(unrelated,who.handle,who.fingerprint)))
                }
                check(accepts(engine.processIncomingFrom(returned,bob.handle,bob.fingerprint)))
                val repeat=runCatching{engine.processIncomingFrom(returned,bob.handle,bob.fingerprint)}
                check(repeat.isFailure || repeat.getOrNull()?.kind!="application")
            }
        }finally{dir.deleteRecursively()}
    }
}
