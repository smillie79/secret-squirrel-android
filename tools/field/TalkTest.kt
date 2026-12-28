package au.com.whiterabbit.secretsquirrels.carry

import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.net.*
import java.security.*
import java.security.cert.X509Certificate
import java.util.concurrent.*
import kotlin.random.Random

class TalkTest {
    @Test fun autoSkipsAbsentRadios(){
        assertEquals(listOf("Direct"),TalkPlan.routes(true,false,true))
        assertEquals(emptyList<String>(),TalkPlan.routes(false,false,false))
        assertEquals(listOf("Join","Publish"),TalkPlan.routes(false,true,false))
    }
    @Test fun rolesReverseExactlyOnce(){
        assertEquals(listOf("Publish","Join","Direct"),TalkPlan.routes(true,true,true))
        assertEquals(listOf("Join","Publish","Direct"),TalkPlan.routes(false,true,true))
    }
    @Test fun retryIsLimitedToPreConnectionFailures(){
        assertTrue(TalkPlan.retry("Join","Aware unavailable",false))
        assertTrue(TalkPlan.retry("Publish","Aware discovery timeout",false))
        assertFalse(TalkPlan.retry("Publish","Aware unavailable",true))
        assertFalse(TalkPlan.retry("Direct","Aware unavailable",false))
        assertFalse(TalkPlan.retry("Join","SSLHandshakeException",false))
        assertFalse(TalkPlan.retry("Join","Cancelled",false))
    }
    @Test fun awareWaitsForPublisherSubmission() {
        val events=mutableListOf<String>()
        val pub=AwareGate<String>(true,{events.add("publish")}){p,b->
            assertEquals("B",p);assertArrayEquals(byteArrayOf(6),b);events.add("ready")
        }
        val sub=AwareGate<String>(false,{events.add("join")}){p,b->
            assertEquals("A",p);assertArrayEquals(byteArrayOf(5),b);events.add("hello")
        }
        sub.discovered("A");sub.discovered("C")
        assertEquals(listOf("hello"),events)
        pub.received("B",byteArrayOf(5));pub.received("C",byteArrayOf(5))
        assertEquals(listOf("hello","publish","ready"),events)
        repeat(2){sub.received("A",byteArrayOf(6))}
        assertEquals(listOf("hello","publish","ready","join"),events)
    }
    @Test fun awareRejectsUnexpectedPeerAndFrames() {
        val sub=AwareGate<String>(false,{fail("unexpected request")}){_,_->}
        sub.received("A",byteArrayOf(6));sub.discovered("A")
        sub.received("C",byteArrayOf(6))
        sub.received("A",byteArrayOf(6,0));sub.received("A",byteArrayOf(5))
        val pub=AwareGate<String>(true,{fail("unexpected request")}){_,_->fail("unexpected reply")}
        pub.discovered("B");pub.received("B",byteArrayOf(6));pub.received("B",byteArrayOf())
    }
    @Test fun awareNeverAcknowledgesFailedSubmission() {
        val pub=AwareGate<String>(true,{throw SecurityException()}){_,_->fail("false ready")}
        assertThrows(SecurityException::class.java){pub.received("B",byteArrayOf(5))}
    }
    private fun encode(f:TalkWire.Frame):ByteArray{
        val dst=ByteArrayOutputStream()
        TalkWire.write(DataOutputStream(dst),f)
        return dst.toByteArray()
    }
    private fun read(b:ByteArray)=TalkWire.read(DataInputStream(b.inputStream()))
    @Test fun sizes(){
        for((kind,max) in listOf(1 to 2048,2 to 512,3 to 65536,4 to 65536)){
            val frame=TalkWire.Frame(kind,3,Random(3).nextBytes(max))
            assertArrayEquals(frame.data,read(encode(frame)).data)
            assertThrows(IOException::class.java){encode(frame.copy(data=ByteArray(max+1)))}
            assertThrows(IOException::class.java){encode(frame.copy(data=ByteArray(0)))}
        }
    }
    @Test fun invalid(){
        val good=encode(TalkWire.Frame(1,2,byteArrayOf(10)))
        for(n in 0 until good.size)assertThrows(IOException::class.java){read(good.copyOf(n))}
        for(i in listOf(0,4,13))assertThrows(IOException::class.java){read(good.copyOf().apply{this[i]=127})}
    }
    @Test fun ack(){
        val q=TalkWire.Queue()
        val id=q.send(TalkWire.TEXT,"ready".toByteArray())
        assertFalse(q.confirmed(id+1));assertEquals(id,q.next().id)
        assertTrue(q.confirmed(id));assertFalse(q.confirmed(id))
        repeat(8){q.send(4,byteArrayOf(1))}
        assertThrows(IOException::class.java){q.send(1,byteArrayOf(1))}
    }
    @Test fun limitVoiceBacklog(){
        val q=TalkWire.Queue()
        repeat(24){q.send(2,byteArrayOf(it.toByte()))}
        assertThrows(IOException::class.java){q.send(2,byteArrayOf(1))}
        repeat(24){assertEquals(it.toByte(),q.next().data.single())}
    }
    @Test fun note(){
        val packets=List(490){Random(it).nextBytes(35)}
        val data=TalkWire.pack(packets)
        val after=TalkWire.unpack(data)
        packets.indices.forEach { assertArrayEquals(packets[it],after[it]) }
        assertThrows(IOException::class.java){TalkWire.unpack(data.copyOf(data.size-1))}
        assertThrows(IllegalArgumentException::class.java){TalkWire.unpack(byteArrayOf(0,0))}
        assertThrows(IllegalArgumentException::class.java){TalkWire.pack(List(501){byteArrayOf(1)})}
    }
    @Test(timeout=25000) fun tlsDuplex()=duplex("","")
    @Test(timeout=30000) fun sameAutoInvite()=duplex("ABCDEFGHIJKLMNOP","ABCDEFGHIJKLMNOP")
    @Test(timeout=30000) fun wrongAutoInvite()=duplex("ABCDEFGHIJKLMNOP","ABCDEFGHIJKLMNOP".reversed())
    private fun duplex(a:String,b:String){
        val executor=Executors.newSingleThreadExecutor()
        fun side(socket:Socket,client:Boolean):String{
            val path=File(System.getProperty("test.keys"),if(client)"a.p12" else "b.p12")
            val keys=KeyStore.getInstance("PKCS12")
            val pass="testonly".toCharArray()
            path.inputStream().use{keys.load(it,pass)}
            val cert=keys.getCertificate("peer") as X509Certificate
            val kp=KeyPair(cert.publicKey,keys.getKey("peer",pass) as PrivateKey)
            val (tls,code)=TalkChannel.open(socket,client,kp,cert,if(client)a else b)
            tls.use {
                assertEquals("TLSv1.3",tls.session.protocol)
                val source=DataInputStream(it.inputStream);val sink=DataOutputStream(it.outputStream)
                for(i in 1..(if(a.isEmpty())100 else 1)){
                    val kind=if(i==1)TalkWire.READY else if(i==2)TalkWire.DATA else TalkWire.LIVE
                    val payload=Random(i).nextBytes(if(i==1)0 else if(i==2)65536 else 30)
                    val f=TalkWire.Frame(kind,i.toLong(),payload)
                    val received=if(client){TalkWire.write(sink,f);TalkWire.read(source)}
                        else TalkWire.read(source).also {TalkWire.write(sink,it)}
                    assertEquals(f.id,received.id);assertArrayEquals(payload,received.data)
                }
            }
            return code
        }
        try{
            ServerSocket(0,1,InetAddress.getLoopbackAddress()).use {listener->
                val other=executor.submit(Callable{listener.accept().use{side(it,false)}})
                val code=Socket(listener.inetAddress,listener.localPort).use{side(it,true)}
                assertEquals(39,code.length);assertEquals(a==b,code==other.get(5,TimeUnit.SECONDS))
            }
        }finally{executor.shutdownNow()}
    }
}
