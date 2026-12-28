package au.com.whiterabbit.secretsquirrels.carry

import android.annotation.SuppressLint
import android.content.Context
import android.net.*
import android.net.wifi.aware.*
import android.net.wifi.p2p.*
import android.os.*
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.net.*
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/** One foreground, time-bounded meeting. Never opens a default-route client. */
@android.annotation.TargetApi(33)
@SuppressLint("MissingPermission")
internal class FieldWifi(private val ctx: Context, private val bridge: CarryBridge,
    private val status: (String)->Unit, private val offer:(String,()->Unit)->Unit,
    private val finish:(CarrySession.Outcome?,String)->Unit) {
    var trace:(String)->Unit={}
    var autoAttempt=0
    var talk: ((Socket,Boolean)->Unit)? = null
    var pair: ((Socket, Boolean)->Unit)? = null
    private val port get()=if(talk!=null)42856 else if(bridge.synthetic)42851 else 42850
    private val h=Handler(Looper.getMainLooper())
    private val cm=ctx.getSystemService(ConnectivityManager::class.java)
    private var p2p: WifiP2pManager?=null
    private var channel: WifiP2pManager.Channel?=null
    private var aware: WifiAwareSession?=null
    private var discovery: DiscoverySession?=null
    private var callback: ConnectivityManager.NetworkCallback?=null
    private var invited=false
    private var running=false
    private val closed=AtomicBoolean()
    @Volatile private var listener: ServerSocket?=null
    @Volatile private var socket: Socket?=null
    init { h.postDelayed({ fail("Timeout") },90000) }
    fun stop() {
        if(!closed.compareAndSet(false,true))return
        h.removeCallbacksAndMessages(null)
        runCatching { socket?.close() }; runCatching { listener?.close() }
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        runCatching { discovery?.close() }; runCatching { aware?.close() }
        channel?.let { ch ->
            runCatching { p2p?.stopPeerDiscovery(ch,null) }
            if(invited || running) runCatching { p2p?.removeGroup(ch,null) }
            runCatching { ch.close() }
        }
    }
    private fun fail(text:String) { if(!closed.get()) {
        trace("failed_"+text.replace(Regex("[^A-Za-z0-9_]"),"_"))
        stop(); finish(null,text)
    } }
    private fun guard(block:()->Unit) {
        if(!closed.get())try { block() } catch(e:Exception){fail(e.javaClass.simpleName)}
    }
    private fun exchange(client:Boolean, open:()->Socket) {
        if(running || closed.get())return
        running=true
        trace("transport_ready")
        status("Opening local channel…")
        Thread {
            try {
                bridge.checkLink()
                val result=open().use {
                    socket=it
                    check(!closed.get())
                    it.soTimeout=15000
                    talk?.let { conversation ->
                        h.removeCallbacksAndMessages(null)
                        conversation(it,client)
                        return@use CarrySession.Outcome(0,0,0)
                    }
                    pair?.let { pairing ->
                        pairing(it,client)
                        return@use CarrySession.Outcome(0,0,0)
                    }
                    CarrySession.run(it.getInputStream(),it.getOutputStream(),client,
                        SecureRandom().nextInt(),bridge,CarryParcel.dayOf(System.currentTimeMillis()))
                }
                h.post { if(!closed.get()){stop();finish(result,if(pair!=null)"Paired • verify safety numbers" else "Complete")} }
            } catch(e:Exception){ h.post { fail(e.javaClass.simpleName) } }
        }.start()
    }
    private fun actions(done:()->Unit)=object: WifiP2pManager.ActionListener {
        override fun onSuccess()=guard(done)
        override fun onFailure(reason:Int)=fail("Wi-Fi Direct error $reason")
    }
    fun direct()=guard {
        val m=requireNotNull(ctx.getSystemService(WifiP2pManager::class.java))
        p2p=m
        val ch=requireNotNull(m.initialize(ctx,h.looper){fail("Channel lost")})
        channel=ch
        val shown=HashSet<String>()
        fun poll(){
            if(closed.get() || running)return
            guard {
                m.requestConnectionInfo(ch){info->guard {
                    if(info.groupFormed && !running){
                        m.requestGroupInfo(ch){group->guard requestGroupInfoSafe@{
                            if(group!=null && !running){
                                val owner=info.groupOwnerAddress ?: return@requestGroupInfoSafe
                                if(info.isGroupOwner && group.clientList.size!=1) {
                                    if(group.clientList.size>1)fail("Expected one client")
                                } else exchange(!info.isGroupOwner){
                                    trace("direct_interface")
                                    val link=NetworkInterface.getByName(group.getInterface())
                                        .interfaceAddresses.first { it.address is Inet4Address && matches(it,owner) }
                                    if(info.isGroupOwner){
                                        val server=ServerSocket()
                                        trace("direct_listen")
                                        listener=server
                                        if(closed.get()){server.close();error("Cancelled")}
                                        server.reuseAddress=true
                                        server.bind(InetSocketAddress(link.address,port),1)
                                        server.soTimeout=20000
                                        server.accept().also {
                                            if(!matches(link,it.inetAddress)){it.close();error("Wrong interface")}
                                        }
                                    }else connect { s ->
                                        trace("direct_connect")
                                        s.bind(InetSocketAddress(link.address,0))
                                        s.connect(InetSocketAddress(owner,port),1300)
                                    }
                                }
                            }
                        }}
                    }
                }}
                if(!invited)m.requestPeers(ch){peers->guard {
                    peers.deviceList.forEach { d ->
                        if(!running && !invited && shown.add(d.deviceAddress))offer("Invite "+d.deviceName){
                            guard {
                                if(!invited && !running){
                                    invited=true
                                    m.connect(ch,WifiP2pConfig().apply { deviceAddress=d.deviceAddress },
                                        actions {status("Accept on the second phone")})
                                }
                            }
                        }
                    }
                }}
                h.postDelayed({poll()},1500)
            }
        }
        // Group teardown is asynchronous. Never remove a pre-existing user group.
        fun scan(remaining:Int) {
            m.requestConnectionInfo(ch){info->guard {
                if(!info.groupFormed) {
                    trace("direct_scanning")
                    m.discoverPeers(ch,actions {status("Scan on both. Only the starter taps Invite.");poll()})
                } else if(remaining>0) {
                    status("Waiting for previous Direct group to close…")
                    h.postDelayed({guard{scan(remaining-1)}},500)
                } else fail("Disconnect the existing Wi-Fi Direct group first")
            }}
        }
        scan(8)
    }
    private fun matches(a:InterfaceAddress,b:InetAddress):Boolean {
        val x=a.address.address; val y=b.address; val n=a.networkPrefixLength.toInt()
        return x.size==4 && y.size==4 && n in 1..32 && (0 until n).all {
            ((x[it/8].toInt() xor y[it/8].toInt()) and (128 shr (it%8)))==0
        }
    }
    private fun connect(factory:()->Socket={Socket()}, action:(Socket)->Unit):Socket{
        repeat(12){
            val s=factory()
            socket=s
            try { check(!closed.get());action(s);return s }
            catch(e:Exception){s.close();if(closed.get())throw e;Thread.sleep(400)}
        }
        error("Connect timeout")
    }
    fun aware(publish:Boolean,pass:String)=guard {
        val m=ctx.getSystemService(WifiAwareManager::class.java)
        if(m?.isAvailable!=true){fail("Aware unavailable");return@guard}
        if(!pass.matches(Regex("[A-Za-z0-9]{12,32}"))){fail("Use 12–32 letters or digits");return@guard}
        val early=talk!=null
        val timeout=Runnable { if(!running)fail("Aware discovery timeout") }
        if(autoAttempt>0)h.postDelayed(timeout,18000)
        fun pathPending(){
            if(autoAttempt==0)return
            h.removeCallbacks(timeout)
            h.postDelayed({if(!running)fail("Aware setup timeout")},20000)
        }
        val service=if(talk!=null)"SS-Talk-06-$autoAttempt" else if(bridge.synthetic)"SS-Field-050-r2" else if(pair!=null)"SS-Pair-050-r2" else "SS-Carry-050-r2"
        val cb=object: DiscoverySessionCallback(){
            override fun onPublishStarted(s:PublishDiscoverySession){
                if(closed.get()){s.close();return}
                discovery=s
                if(early)guard { request(null) }
            }
            override fun onSubscribeStarted(s:SubscribeDiscoverySession){if(closed.get())s.close() else discovery=s}
            override fun onSessionConfigFailed()=fail("Aware configuration failed")
            private val gate=AwareGate<PeerHandle>(publish,{peer->
                trace("aware_peer")
                pathPending()
                if(!publish || !early)request(peer)
            }){peer,data->
                discovery!!.sendMessage(peer,data.single().toInt(),data)
            }
            override fun onServiceDiscovered(peer:PeerHandle,info:ByteArray?,filter:MutableList<ByteArray>?)=guard {
                gate.discovered(peer)
            }
            override fun onMessageSendFailed(id:Int)=fail("Aware handshake failed")
            override fun onMessageReceived(peer:PeerHandle,data:ByteArray)=guard {
                gate.received(peer,data)
            }
            private fun request(peer:PeerHandle?){
                status(if(peer==null)"Publishing • waiting for joiner" else "Waiting for private data path")
                val spec=if(peer==null) WifiAwareNetworkSpecifier.Builder(discovery as PublishDiscoverySession)
                    else WifiAwareNetworkSpecifier.Builder(discovery!!,peer)
                spec.setPskPassphrase(pass)
                if(publish){
                    listener=ServerSocket(0,1,InetAddress.getByName("::")).apply {soTimeout=25000}
                    spec.setPort(listener!!.localPort)
                }
                val request=NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
                    .setNetworkSpecifier(spec.build()).build()
                val cb=object:ConnectivityManager.NetworkCallback(){
                    override fun onUnavailable(){if(!running)fail("Aware unavailable")}
                    override fun onCapabilitiesChanged(network:Network,c:NetworkCapabilities)=guard {
                        val info=c.transportInfo as? WifiAwareNetworkInfo
                        val addr=info?.peerIpv6Addr
                        if(addr!=null && (publish || info.port>0))exchange(!publish){
                            if(publish)listener!!.use { it.accept() }.also {
                                if(it.inetAddress!=addr){it.close();error("Unexpected peer")}
                            } else connect({ network.socketFactory.createSocket() }){
                                it.connect(InetSocketAddress(addr,info.port),1500)
                            }
                        }
                    }
                }
                callback=cb
                cm.requestNetwork(request,cb,h)
                trace("aware_request_submitted")
            }
        }
        m.attach(object:AttachCallback(){
            override fun onAttachFailed()=fail("Aware attach failed")
            override fun onAttached(s:WifiAwareSession){
                if(closed.get()){s.close();return}
                aware=s
                guard {
                    if(publish)s.publish(PublishConfig.Builder().setServiceName(service).build(),cb,h)
                    else s.subscribe(SubscribeConfig.Builder().setServiceName(service).build(),cb,h)
                    status(if(publish)"Publishing • join from B" else "Searching for publisher")
                }
            }
        },h)
    }
}
