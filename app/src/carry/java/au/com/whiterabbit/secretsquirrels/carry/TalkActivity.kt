package au.com.whiterabbit.secretsquirrels.carry

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.*
import android.os.*
import android.view.*
import android.widget.*
import java.io.*
import java.net.*
import java.security.*
import java.util.concurrent.*

/** Foreground lab, one peer. Never passes media through the MLS relay or the parcel store. */
@android.annotation.TargetApi(33)
class TalkActivity:Activity(){
    private val env by lazy{FieldEnvironment(this)}
    private val main=Handler(Looper.getMainLooper())
    private lateinit var root:LinearLayout
    private lateinit var state:TextView
    private lateinit var pin:EditText
    private lateinit var peers:LinearLayout
    private lateinit var input:EditText
    private lateinit var log:TextView
    private lateinit var setup:LinearLayout
    private lateinit var controls:LinearLayout
    private lateinit var confirm:Button
    private var wifi:FieldWifi?=null
    @Volatile private var active:Call?=null
    private val events=StringBuffer("elapsed_ms,route,event,id,type,bytes,ack_ms,session\n")
    private var sessionCounter=0
    private var note:ByteArray?=null
    private var picked:ByteArray?=null
    private var received:ByteArray?=null
    private fun box(parent:LinearLayout)=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;parent.addView(this,-1,-2)}
    private fun text(parent:LinearLayout,s:String,size:Float=15f)=TextView(this).apply{
        text=s;textSize=size;setTextColor(0xffd4e7ee.toInt());setPadding(0,15,0,15);parent.addView(this)
    }
    private fun button(parent:LinearLayout,s:String,action:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;setOnClickListener { runCatching{action()}.onFailure{line("Action failed • "+it.javaClass.simpleName)} }
        parent.addView(this,-1,-2)
    }
    private fun line(s:String){
        log.text=(s+"\n"+log.text).take(2500)
        if(!s.startsWith("Peer •") && !s.startsWith("You •"))Toast.makeText(this,s.take(65),Toast.LENGTH_SHORT).show()
    }
    private fun fingerprint(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).take(8).joinToString(""){"%02x".format(it)}
    private fun newInvite():String {
        val rng=SecureRandom()
        // Direct-only starters advertise that capability in the first character.
        val prefix=if(awareAvailable())"A" else "D"
        return prefix+List(15){"ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[rng.nextInt(32)]}.joinToString("")
    }
    private fun close(reason:String){
        val old=active;active=null
        if(old!=null){
            picked=null
            pin.setText(newInvite())
        }
        old?.close()
        wifi?.stop();wifi=null
        peers.removeAllViews();state.text=reason
        confirm.visibility=View.GONE;setup.visibility=View.VISIBLE;controls.visibility=View.GONE
    }
    private fun allowed()=env.bridge.allowed()
    private inner class Call(var route:String,val invite:String=""){
        @Volatile var connected=false
        @Volatile var socket:Socket?=null
        @Volatile var writer:Thread?=null
        @Volatile var audio:TalkAudio?=null
        @Volatile var ready=false
        val approved=CountDownLatch(1)
        val queue=TalkWire.Queue()
        private val sessionNumber=++sessionCounter
        private val since=SystemClock.elapsedRealtime()
        private val times=ConcurrentHashMap<Long,Long>()
        fun event(name:String,id:Long=0,type:Int=0,bytes:Int=0,delay:Long=-1){
            if(events.length<500000)events.append("${SystemClock.elapsedRealtime()-since},$route,$name,$id,$type,$bytes,$delay,$sessionNumber\n")
        }
        private var burst=0
        private var start=0L
        fun current()=active===this && allowed()
        fun ui(f:()->Unit)=main.post {if(active===this)f()}
        fun close(){
            event("closed")
            ready=false;approved.countDown();audio?.close();writer?.interrupt()
            val old=socket
            Thread {runCatching{old?.close()}}.start()
        }
        fun send(k:Int,data:ByteArray){
            check(ready && current())
            val id=queue.send(k,data)
            if(k!=TalkWire.LIVE)ui{line("Queued #$id • ${data.size} bytes")}
        }
        fun session(raw:Socket,client:Boolean){
            socket=raw
            check(current())
            connected=true
            event("tls_start")
            val (tls,code)=TalkTls.handshake(raw,client,invite)
            event("compare")
            tls.use{
                check(current())
                ui{
                    peers.removeAllViews()
                    state.text="$route • Compare every group in person\n$code\nIf different, disconnect."
                    confirm.visibility=View.VISIBLE
                }
                check(approved.await(90,TimeUnit.SECONDS) && current())
                tls.soTimeout=95000
                val input=DataInputStream(tls.inputStream)
                val output=DataOutputStream(tls.outputStream)
                TalkWire.write(output,TalkWire.Frame(TalkWire.READY,1))
                check(TalkWire.read(input).kind==TalkWire.READY && current())
                tls.soTimeout=180000
                val player=TalkAudio{s->ui{line(s)}}
                audio=player
                try{
                    check(current())
                    event("confirmed")
                    ready=true
                    ui{state.text="$route • both confirmed • TLS 1.3";controls.visibility=View.VISIBLE}
                    writer=Thread {
                        try{
                            while(current()){
                                val f=queue.next()
                                check(current())
                                if(f.kind!=TalkWire.ACK && f.kind!=TalkWire.LIVE)times[f.id]=SystemClock.elapsedRealtime()
                                TalkWire.write(output,f)
                                event("sent",f.id,f.kind,f.data.size)
                            }
                        }catch(_:Exception){runCatching{raw.close()}}
                    }.apply{start()}
                    var last=1L
                    while(current()){
                        val f=TalkWire.read(input)
                        check(current())
                        if(f.kind==TalkWire.ACK){
                            if(queue.confirmed(f.id)){
                                val elapsed=times.remove(f.id)?.let{SystemClock.elapsedRealtime()-it} ?: -1L
                                event("ack",f.id,f.kind,0,elapsed)
                                ui{line("Peer received #${f.id} • $elapsed ms")}
                            }
                            continue
                        }
                        check(f.id>last);last=f.id
                        event("received",f.id,f.kind,f.data.size)
                        when(f.kind){
                            TalkWire.TEXT->ui{line("Peer • "+f.data.decodeToString(throwOnInvalidSequence=false))}
                            TalkWire.NOTE->{
                                val packets=TalkWire.unpack(f.data)
                                ui{note=f.data;line("Voice note • ${packets.size} frames. Tap Play.")}
                            }
                            TalkWire.DATA->ui{received=f.data;line("File • ${f.data.size} B • ${fingerprint(f.data)}")}
                            TalkWire.LIVE->{
                                if(burst++==0)start=SystemClock.elapsedRealtime()
                                player.receive(listOf(f.data))
                                continue
                            }
                            TalkWire.END->{
                                val count=burst
                                val ms=SystemClock.elapsedRealtime()-start
                                burst=0
                                ui{line("PTT • $count frames in $ms ms")}
                            }
                            else->error("Unexpected message")
                        }
                        queue.ack(f.id)
                    }
                }finally{ready=false;player.close();writer?.interrupt()}
            }
        }
    }
    private fun awareAvailable()=packageManager.hasSystemFeature("android.hardware.wifi.aware") &&
        getSystemService(android.net.wifi.aware.WifiAwareManager::class.java)?.isAvailable==true
    private fun directAvailable()=packageManager.hasSystemFeature("android.hardware.wifi.direct")
    private lateinit var awareBox:LinearLayout
    override fun onResume(){
        super.onResume()
        awareBox.visibility=if(awareAvailable())View.VISIBLE else View.GONE
    }
    private fun start(route:String){
        close("Starting $route…")
        if(!allowed()){state.text="Internet only • local links disabled";return}
        val radio=route.startsWith("Node")
        if(!radio && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES),3)
            state.text="Grant Nearby devices, then retry";return
        }
        val auto=route.startsWith("Auto")
        val host=route=="AutoStart"
        val invite=pin.text.toString().trim()
        if(auto && !invite.matches(Regex("[A-Za-z0-9]{16}"))){
            state.text="Copy the 16-character invitation exactly";return
        }
        val plan=if(auto)TalkPlan.routes(host,awareAvailable() && !invite.startsWith("D"),directAvailable()) else listOf(route)
        if(plan.isEmpty()){state.text="No supported nearby link available";return}
        val call=Call(plan.first(),if(auto)invite else "");active=call;setup.visibility=View.GONE
        note=null;received=null;log.text=""
        if(radio){
            val cm=getSystemService(ConnectivityManager::class.java)
            val net=cm.allNetworks.firstOrNull { n->
                cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true &&
                cm.getLinkProperties(n)?.linkAddresses?.any{it.address.hostAddress?.startsWith("192.168.84.")==true}==true
            }
            if(net==null){close("Join your lab node Wi-Fi first");return}
            Thread {
                try{
                    net.socketFactory.createSocket().use { s->
                        call.socket=s
                        check(call.current())
                        s.connect(InetSocketAddress("192.168.84.1",42744),5000)
                        call.session(s,route=="Node A")
                    }
                }catch(e:Exception){call.ui{close("Node ended • "+e.javaClass.simpleName)}}
            }.start()
            return
        }
        fun attempt(index:Int){
            if(active!==call)return
            if(!allowed()){close("Internet only • local links disabled");return}
            val path=plan[index]
            call.route=path
            call.event("attempt_"+(index+1))
            val link=FieldWifi(this,env.bridge,{if(active===call)state.text=it},
                {s,task->if(active===call)button(peers,s){peers.removeAllViews();task()}},
                {_,reason->if(active===call){
                    if(index<plan.lastIndex && TalkPlan.retry(path,reason,call.connected)){
                        call.event("retry")
                        state.text="Trying another local link…"
                        main.postDelayed({attempt(index+1)},900)
                    }else {
                        val message=when(reason){
                            "EOFException"->"Peer closed the link"
                            "SocketTimeoutException"->"Connection timed out"
                            "IllegalArgumentException","IllegalStateException","SocketException"->"Link failed • disconnect both phones and try again"
                            else->reason
                        }
                        close("Disconnected • $message")
                    }
                }})
            wifi=link
            link.trace={call.event(it)}
            link.autoAttempt=if(auto)index+1 else 0
            link.talk={s,c->call.session(s,c)}
            if(path=="Direct")link.direct() else link.aware(path=="Publish",invite)
        }
        attempt(0)
    }
    private fun hold(label:String,note:Boolean){
        val btn=button(controls,label){}
        btn.setOnTouchListener {v,e->
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),4)
                    }else active?.let {call->
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        btn.text="Release to finish"
                        call.audio?.capture(note,call::send)
                    }
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    active?.audio?.stop();btn.text=label
                    v.parent.requestDisallowInterceptTouchEvent(false)
                    if(e.actionMasked==MotionEvent.ACTION_UP)v.performClick()
                }
            }
            true
        }
    }
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(48,110,48,145)}
        setContentView(ScrollView(this).apply{setBackgroundColor(0xff0b1921.toInt());addView(root)})
        text(root,"SECRET SQUIRREL    /    TALK R2",15f).setTextColor(0xffe7c86a.toInt())
        state=text(root,"Choose a link on both phones",18f).apply{setTextColor(0xff74eed0.toInt())}
        confirm=button(root,"Both screens match"){
            active?.approved?.countDown();confirm.visibility=View.GONE;state.text="Waiting for peer confirmation…"
        }.apply{visibility=View.GONE}
        peers=box(root)
        button(root,"Disconnect"){close("Disconnected")}
        setup=box(root)
        text(setup,"Foreground test only. Separate from MLS chats. Use throwaway data. Enable Wi-Fi and Location services for discovery.")
        text(setup,"Copy the starter’s 16 characters privately onto the second phone. Tap Start and Join together. If prompted, only the starter invites. Always compare both screens.")
        pin=EditText(this).apply{
            setSingleLine();inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSaveEnabled=false
            setText(newInvite())
        };setup.addView(pin)
        button(setup,"Auto • Start"){start("AutoStart")}
        button(setup,"Auto • Join"){start("AutoJoin")}
        text(setup,"Manual tests • single attempt, no fallback")
        if(directAvailable())button(setup,"Wi-Fi Direct • scan both"){start("Direct")}
        awareBox=box(setup)
        button(awareBox,"Aware • A publishes"){start("Publish")}
        button(awareBox,"Aware • B joins"){start("Join")}
        text(setup,"ESP32 + nRF24 trial • join the matching node hotspot first.")
        button(setup,"Node A • TLS client"){start("Node A")}
        button(setup,"Node B • TLS server"){start("Node B")}
        button(setup,"Choose test file before linking • 64 KiB max"){
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),10)
        }
        button(setup,"Save last received file after disconnect"){
            if(received!=null)startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE,"received.bin"),11) else line("No file received")
        }
        button(setup,"Export timing CSV after disconnect"){
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv")
                .putExtra(Intent.EXTRA_TITLE,"talk-${System.currentTimeMillis()}.csv"),12)
        }
        controls=box(root).apply{visibility=View.GONE}
        input=EditText(this).apply{hint="Test message";setMaxLines(3);isSaveEnabled=false};controls.addView(input)
        button(controls,"Send text"){
            val msg=input.text.toString()
            if(msg.isNotBlank()){active?.send(TalkWire.TEXT,msg.toByteArray());input.text.clear();line("You • $msg")}
        }
        hold("Hold to talk • 30 s max",false)
        hold("Hold for voice note • 9 s suggested",true)
        button(controls,"Play last voice note"){
            note?.let{active?.audio?.receive(TalkWire.unpack(it))} ?: line("No voice note yet")
        }
        button(controls,"Send selected file or 1 KiB random probe"){
            val data=picked ?: ByteArray(1024).also(SecureRandom()::nextBytes)
            active?.send(TalkWire.DATA,data);line("Sent test ID • "+fingerprint(data))
        }
        log=text(root,"No network relay. Idle timeout 3 minutes. Microphone only while holding a voice button.")
    }
    override fun onActivityResult(req:Int,result:Int,intent:Intent?){
        super.onActivityResult(req,result,intent)
        val uri=intent?.data ?:return
        if(result!=RESULT_OK)return
        if(req==10)picked=null
        Thread {
            val msg=runCatching{
                if(req==10){
                    val data=contentResolver.openInputStream(uri)!!.use{stream->
                        val out=ByteArrayOutputStream();val buf=ByteArray(4096)
                        while(true){
                            val n=stream.read(buf);if(n<0)break
                            require(n>0 && out.size()+n<=TalkWire.MAX);out.write(buf,0,n)
                        }
                        out.toByteArray()
                    }
                    require(data.isNotEmpty())
                    runOnUiThread{picked=data}
                    "Selected ${data.size} bytes • ${fingerprint(data)}"
                }else if(req==12){
                    contentResolver.openOutputStream(uri,"wt")!!.use{it.write(events.toString().toByteArray())}
                    "Timing CSV saved"
                }else{
                    contentResolver.openOutputStream(uri,"wt")!!.use{it.write(received!!)}
                    "Saved"
                }
            }.getOrElse{"File unavailable or too large"}
            runOnUiThread{line(msg)}
        }.start()
    }
    override fun onPause(){active?.audio?.stop();super.onPause()}
    override fun onStop(){close("Link closed • foreground tests only");super.onStop()}
}
