package au.com.whiterabbit.secretsquirrels.carry

import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.io.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class FieldTest {
    private class TestDisk:BagStore {
        val key=javax.crypto.KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        var bytes:ByteArray?=null
        override fun save(bag:ByteArray){bytes=FieldSeal.seal(key,bag)}
        override fun load()=bytes?.let { FieldSeal.open(key,it) }
        override fun delete(){bytes=null}
        fun restart()=CarryBridge(store=this,synthetic=true)
    }
    @Test fun sealedStoreRejectsTampering(){
        val disk=TestDisk()
        val data=Random.nextBytes(512)
        disk.save(data)
        val first=disk.bytes!!
        disk.save(data)
        assertFalse(first.contentEquals(disk.bytes!!))
        assertArrayEquals(data,disk.load())
        disk.bytes!![22]=(disk.bytes!![22].toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java){disk.load()}
    }
    @Test fun threePhonesWithRestartAndEcho(){
        val a=TestDisk();val b=TestDisk();val c=TestDisk()
        val payload=Random.nextBytes(128)
        a.restart().send("field-a","field-b",payload,0)
        val expected=CarryParcel.create("field-a","field-b",payload,0)!!
        Mailbag.meet(a.restart(),b.restart(),0)
        assertEquals(expected.id,b.restart().bag.carriedParcels().single().id)
        Mailbag.meet(b.restart(),c.restart(),0)
        val atC=c.restart().bag.carriedParcels().single()
        assertArrayEquals(expected.bytes,atC.bytes)
        val echo=FieldProbe.echoFor(atC,0)!!
        c.restart().send("echo-b","echo-a",echo,0)
        Mailbag.meet(c.restart(),b.restart(),0)
        Mailbag.meet(b.restart(),a.restart(),0)
        assertEquals(expected.id,FieldProbe.echoId(a.restart().bag.carriedParcels().single()))
        a.restart().clear()
        assertEquals(0,a.restart().bag.size())
    }
    @Test fun noEchoLoopsOrExpiredProbes(){
        val original=CarryParcel.create("field-a","field-b",ByteArray(128),0)!!
        val echo=CarryParcel.create("echo-b","echo-a",FieldProbe.echoFor(original,0)!!,0)!!
        assertNull(FieldProbe.echoFor(original,8))
        assertNull(FieldProbe.echoFor(echo,0))
        assertNull(FieldProbe.echoFor(parcel,1))
        assertNull(FieldProbe.echoId(original))
    }
    @Test fun twentyDistinctProbesRemainUnique(){
        val a=TestDisk().restart();val b=TestDisk()
        repeat(20){a.send("batch-$it","other",Random.nextBytes(256),0)}
        repeat(3){Mailbag.meet(a,b.restart(),0)}
        assertEquals(20,b.restart().bag.carriedParcels().map{it.id}.toSet().size)
    }
    private val parcel=CarryParcel.create("first","second",ByteArray(1024){it.toByte()},1)!!
    @Test fun blockExistingBagAndInventory() {
        var enabled=true
        val b=CarryBridge(permitted={enabled})
        b.send("a","b",byteArrayOf(1),1L)
        enabled=false
        val out=ByteArrayOutputStream()
        assertThrows(IOException::class.java) {
            CarrySession.run(ByteArrayInputStream(byteArrayOf()),out,true,123,b,0)
        }
        assertEquals(0,out.size())
        assertEquals(0,b.received(listOf(parcel),1))
        val c=CarryBridge()
        assertThrows(IOException::class.java){Mailbag.meet(b,c,1)}
        assertEquals(0,c.bag.size())
        enabled=true
        Mailbag.meet(b,c,1)
        assertEquals(1,c.bag.size())
    }
    @Test fun policySwitchAfterHello(){
        var allowed=true
        val b=CarryBridge(permitted={allowed})
        b.bag.addOwn(parcel)
        val out=object:ByteArrayOutputStream(){override fun flush(){allowed=false}}
        val data=ByteArrayOutputStream()
        DataOutputStream(data).apply {writeInt(0x53534331);writeInt(7);writeShort(0);writeShort(0)}
        assertThrows(IOException::class.java){
            CarrySession.run(data.toByteArray().inputStream(),out,true,1,b,1)
        }
        assertEquals(18,out.size())
    }
    @Test fun datesAndBoundaries(){
        assertTrue(CarryParcel.create("a","b",byteArrayOf(1),Int.MIN_VALUE)!!.expired(20000))
        assertFalse(parcel.expired(8));assertTrue(parcel.expired(9))
        assertNull(CarryParcel.create("a","b",ByteArray(1025),1))
        assertNull(CarryParcel.create("a","b",byteArrayOf(),1))
    }
    @Test fun isolatedWire(){
        val test=CarryBridge(synthetic=true)
        val out=ByteArrayOutputStream()
        assertThrows(EOFException::class.java){CarrySession.run(byteArrayOf().inputStream(),out,true,0,test,1)}
        val response=ByteArrayOutputStream()
        assertThrows(IOException::class.java){CarrySession.run(out.toByteArray().inputStream(),response,false,0,CarryBridge(),1)}
        assertEquals(0,response.size())
    }
    @Test fun pairingBoundaries(){
        val offer=PairWire.Packet("#first","#other","a".repeat(64),byteArrayOf(3,4))
        val out=ByteArrayOutputStream()
        PairWire.write(DataOutputStream(out),offer)
        fun read(pin:String,me:String="#other",data:ByteArray=out.toByteArray())=
            PairWire.read(DataInputStream(data.inputStream()),me,"#first",pin)
        assertArrayEquals(offer.body,read(offer.fingerprint).body)
        assertThrows(IllegalArgumentException::class.java){read("b".repeat(64))}
        assertThrows(IllegalArgumentException::class.java){read("","#wrong")}
        assertThrows(EOFException::class.java){read("",data=out.toByteArray().dropLast(1).toByteArray())}
        assertThrows(IllegalArgumentException::class.java){
            PairWire.write(DataOutputStream(out),offer.copy(body=ByteArray(65537)))
        }
    }
    @Test fun fragments(){
        for(kind in listOf(PathKind.LORA,PathKind.HF,PathKind.PC5,PathKind.AUDIO)){
            val link=ModelDatagrams(kind)
            val f=link.frames(parcel)
            assertTrue(link.transfer(parcel,listOf(f.last())+f.reversed()))
            assertFalse(link.transfer(parcel,f.drop(1)))
            f.first()[12]=(f.first()[12].toInt() xor 1).toByte()
            assertFalse(link.transfer(parcel,f))
        }
    }
    @Test fun acousticProbe(){
        val r=Random(502)
        for (prefix in listOf(0,49,213,8221)){
            val code=r.nextInt()
            val signal=ShortArray(prefix)+ToneProbe.samples(code)+ShortArray(200)
            for(i in signal.indices)signal[i]=(signal[i]+r.nextInt(-200,200)).toShort()
            assertEquals(code,ToneProbe.find(signal))
        }
        assertNull(ToneProbe.find(ShortArray(48000)))
        assertNull(ToneProbe.find(ToneProbe.samples(21).dropLast(960).toShortArray()))
    }
    @Test fun audioNoise(){
        val rng=Random(57)
        val bytes=rng.nextBytes(200)
        val pcm=AudioLab.encode(bytes)
        for(i in pcm.indices)pcm[i]=(pcm[i]+rng.nextInt(-700,700)).toShort()
        assertArrayEquals(bytes,AudioLab.decode(pcm))
        assertThrows(IllegalArgumentException::class.java){AudioLab.decode(ShortArray(128))}
    }
    @Test fun policies(){
        val all=PathKind.values().map{ LinkSample(it,true,300,10.0,120.0,1.0,1.0) }
        fun rank(i:Boolean,t:Boolean)=FieldRoutes.rank(all,200,i,t,false)
        assertEquals(listOf(PathKind.TOR),rank(false,true))
        assertEquals(listOf(PathKind.RELAY,PathKind.TOR),rank(true,false))
        assertEquals(5,rank(false,false).size)
        assertTrue(FieldRoutes.rank(all,301,false,false,false).isEmpty())
        assertTrue(FieldRoutes.rank(all.drop(2),10,true,false,false).isEmpty())
        assertTrue(FieldRoutes.rank(all.map{it.copy(ready=false)},10,false,false,false).isEmpty())
    }
    @Test fun throughputAndPower(){
        val list=listOf(LinkSample(PathKind.BLE,true,1000,5.0,500.0,1.0,1.0),
            LinkSample(PathKind.DIRECT,true,1000,50.0,50000.0,1.0,150.0))
        assertEquals(PathKind.BLE, FieldRoutes.rank(list,1,false,false,false).first())
        assertEquals(PathKind.DIRECT,FieldRoutes.rank(list,1000,false,false,false).first())
        assertEquals(PathKind.BLE, FieldRoutes.rank(list,1000,false,false,true).first())
    }
    @Test fun storeForwardAndDuplicates(){
        val a=CarryBridge();val b=CarryBridge();val c=CarryBridge()
        a.bag.addOwn(parcel)
        Mailbag.meet(a,b,1)
        val saved=b.bag.encode()
        val restarted=CarryBridge()
        assertTrue(restarted.bag.restore(saved))
        Mailbag.meet(restarted,c,2);Mailbag.meet(a,c,2)
        assertEquals(1,c.drainInbound().size)
        assertEquals(0,c.drainInbound().size)
        assertTrue(restarted.bag.parcelsFor(emptySet(),10).isEmpty())
    }
}

/** Synthetic encounter opportunities, not a prediction of geography or range. */
fun main(){
    println("phones,scenario,seed,encounters,holders,first_destination_round")
    for(n in listOf(2,3,5,20,100,500,1000)){
        for(scenario in listOf("connected","outage","partition","battery","congestion")){
            val r=Random(501)
            val nodes=List(n){CarryBridge()}
            val p=CarryParcel.create("source","destination",r.nextBytes(120),1)!!
            nodes[0].bag.addOwn(p)
            var meets=0;var first=-1
            for(round in 1..24){
                if(scenario=="outage" && round<=12)continue
                val ids=nodes.indices.shuffled(r)
                for(k in 0 until n-1 step 2){
                    val x=ids[k];val y=ids[k+1]
                    if(scenario=="partition" && (x<n/2)!=(y<n/2))continue
                    if(scenario=="battery" && (x%5==2 || y%5==2))continue
                    if(scenario=="congestion" && r.nextInt(4)!=0)continue
                    Mailbag.meet(nodes[x],nodes[y],1);meets++
                }
                if(first<0 && nodes.last().bag.size()>0)first=round
            }
            check(scenario!="partition" || first<0)
            check(scenario!="outage" || first<0 || first>12)
            println("$n,$scenario,501,$meets,${nodes.count{it.bag.size()>0}},$first")
        }
    }
}
