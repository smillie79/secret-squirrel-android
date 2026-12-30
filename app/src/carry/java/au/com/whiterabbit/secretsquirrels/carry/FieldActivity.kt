package au.com.whiterabbit.secretsquirrels.carry

import android.Manifest
import androidx.core.widget.doAfterTextChanged
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.ui.SkySignal
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.net.wifi.aware.WifiAwareManager
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import android.widget.*
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.security.SecureRandom

@android.annotation.TargetApi(33)
class FieldActivity:Activity(){
    private val env by lazy { FieldEnvironment(this) }
    private val rng=SecureRandom()
    private lateinit var root:LinearLayout
    private lateinit var state:TextView
    private lateinit var peers:LinearLayout
    private lateinit var pin:EditText
    private var wifi:FieldWifi?=null
    private var bluetooth:BluetoothLink?=null
    private val history=mutableMapOf<PathKind,Pair<Int,Int>>()
    private val timer=Handler(Looper.getMainLooper())
    private var fallback:List<PathKind> = emptyList()
    private val attemptTimeout=Runnable {
        if (mode=="BLE" && fallback.isNotEmpty()) {
            record("timeout")
            tryNext()
        }
    }
    private fun auto(){
        halt()
        val pm=packageManager
        val perms=arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.NEARBY_WIFI_DEVICES)
        if(perms.any {checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}){
            requestPermissions(perms,12);state.text="Allow Nearby devices then retry";return
        }
        fun estimate(k:PathKind,ready:Boolean,setup:Double,rate:Double,energy:Double):LinkSample{
            val h=history[k] ?: (0 to 0)
            return LinkSample(k,ready,104700,setup,rate,(1.0+h.first)/(2.0+h.second),energy)
        }
        val b=estimate(PathKind.BLE,getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled==true,1200.0,2000.0,10.0)
        val d=estimate(PathKind.DIRECT,pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) &&
            applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled &&
            getSystemService(LocationManager::class.java).isLocationEnabled,3000.0,100000.0,180.0)
        val low=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..20
        val bytes=env.bridge.bag.parcelsFor(emptySet(),CarryParcel.dayOf(System.currentTimeMillis())).sumOf { it.bytes.size }
        fallback=FieldRoutes.rank(listOf(b,d),maxOf(1,bytes),false,false,low)
        tryNext()
    }
    private fun tryNext(){
        val next=fallback.firstOrNull()
        if(next==null){state.text="No further local route";return}
        val rest=fallback.drop(1)
        begin(if(next==PathKind.BLE)"BLE" else "Direct",rest)
        if(mode=="BLE" && rest.isNotEmpty())timer.postDelayed(attemptTimeout,30000)
    }
    private var sound:SoundCheck?=null
    private var attempt=0
    private var started=0L
    private var mode="idle"
    private val log=StringBuilder("event_epoch_ms,link,elapsed_ms,outcome,accepted_local,given,held,battery_pct,attempt\n")
    private fun label(s:String,size:Float=15f)=TextView(this).also {
        it.text=s;it.textSize=size;it.setTextColor(Color.rgb(221,232,240))
        it.setPadding(0,18,0,18);root.addView(it)
    }
    private fun button(name:String,where:LinearLayout=root,action:()->Unit){
        where.addView(Button(this).apply {
            text=name;isAllCaps=false
            setOnClickListener { runCatching { action() }.onFailure { e->halt();state.text=e.javaClass.simpleName } }
        },-1,-2)
    }
    private fun record(result:String,o:CarrySession.Outcome?=null){
        if(mode in listOf("BLE","Direct") && result in listOf("exchange","timeout","failed")){
            val k=if(mode=="BLE")PathKind.BLE else PathKind.DIRECT
            val h=history[k] ?: (0 to 0)
            history[k]=(h.first+if(result=="exchange")1 else 0) to (h.second+1)
            if(result=="exchange"){fallback=emptyList();timer.removeCallbacks(attemptTimeout)}
        }
        val elapsed=SystemClock.elapsedRealtime()-started
        log.append("${System.currentTimeMillis()},$mode,$elapsed,$result,${o?.received?:0},${o?.given?:0},${env.bridge.bag.size()},${getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)},$attempt\n")
        state.text="$mode • $result • ${elapsed} ms\nAccepted here ${o?.received?:0}   Given ${o?.given?:0}   Held ${env.bridge.bag.size()}"
        if(env.synthetic)state.append("\n"+env.storageStatus())
        if(result!="stopped")Toast.makeText(this,"$mode • $result",Toast.LENGTH_SHORT).show()
        if(o!=null && o.received>0)env.received()
    }
    private fun halt(){
        timer.removeCallbacks(attemptTimeout)
        fallback=emptyList()
        if(mode!="idle")record("stopped")
        sound?.cancel();sound=null
        wifi?.stop();wifi=null;bluetooth?.stop();bluetooth=null
        peers.removeAllViews();mode="idle"
    }
    private fun begin(kind:String,rest:List<PathKind> = emptyList()){
        halt()
        if(!env.bridge.allowed()){state.text=if(env.synthetic)env.storageStatus() else "Internet only • local exchange paused";return}
        val bt=kind=="BLE"
        val perms=if(bt)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE) else arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        if(perms.any {checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}){
            state.text="Allow Nearby devices, then tap the same button again"
            requestPermissions(perms,12);return
        }
        if(!bt && (!applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled ||
            !getSystemService(LocationManager::class.java).isLocationEnabled)){
            state.text="Enable Wi-Fi and Location services for discovery";return
        }
        if(bt && getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled!=true){
            state.text="Enable Bluetooth";return
        }
        if(env.synthetic){
            val cm=getSystemService(ConnectivityManager::class.java)
            val net=cm.activeNetwork
            val blocked=when{
                Settings.Global.getInt(contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)!=1 -> "Turn on Airplane Mode"
                bt && applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled -> "Turn Wi-Fi off for BLE isolation"
                net!=null && cm.getNetworkCapabilities(net)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true -> "VPN active • isolation unverified"
                net!=null -> "Active network • disconnect router or tethering"
                else -> null
            }
            if(blocked!=null){state.text=blocked;return}
        }
        attempt++
        fallback=rest
        mode=kind;started=SystemClock.elapsedRealtime();record("started")
        if(bt){
            val token=started
            val trial=attempt
            bluetooth=BluetoothLink(applicationContext,env.bridge){o->runOnUiThread {
                if(mode=="BLE" && trial==attempt) record("exchange",o)
            }}.also { link ->
                link.trace={stage,at->runOnUiThread {
                    if(mode=="BLE" && trial==attempt && log.length<500000)
                        log.append("${System.currentTimeMillis()},BLE,${at-token},$stage,0,0,${env.bridge.bag.size()},,$trial\n")
                }}
                link.fault={reason->runOnUiThread { if(mode=="BLE" && trial==attempt){
                    record("failed");state.append("\n$reason")
                } }}
                link.start()
            }
        } else {
            wifi=FieldWifi(this,env.bridge,{state.text=it},{title,select->button(title,peers,select)}){o,s->
                record(if(o==null)"failed" else "exchange",o)
                state.append("\n$s")
                if (SkySignal.wifi(kind, o != null)) {
                    val bearer = if (kind == "Direct") "Wi-Fi Direct" else "Wi-Fi Aware"
                    state.append("\n$bearer exchange · delivery unconfirmed")
                    state.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ss_signal_cloud, 0, 0, 0)
                }
                mode="idle";peers.removeAllViews()
                if(o==null && fallback.isNotEmpty())tryNext()
            }.also {
                if(kind.startsWith("Pair"))it.pair=env.pairing()
                if(kind=="Direct")it.direct() else it.aware(kind.endsWith("Publish"),pin.text.toString())
            }
        }
    }
    private fun soundTest(listen:Boolean){
        halt()
        if(listen && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            state.text="Allow microphone, then tap Listen again"
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),14);return
        }
        mode=if(listen)"Listen" else "Tone"
        started=SystemClock.elapsedRealtime()
        record("started")
        val job=SoundCheck()
        sound=job
        state.text=if(listen)"Listening for six seconds…" else "Playing test tone…"
        Thread {
            val result=runCatching {if(listen)job.listen() else rng.nextInt().also {job.play(it)} }
            runOnUiThread {
                if(sound===job){
                    val code=result.getOrNull()
                    record(if(code==null)"failed" else if(listen)"decoded" else "played")
                    state.append(if(code==null)"\nNo valid code" else "\nCompare  %08X".format(code))
                    Toast.makeText(this,state.text,Toast.LENGTH_LONG).show()
                    mode="idle";sound=null
                }
            }
        }.start()
    }
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        if(Build.VERSION.SDK_INT<33){finish();return}
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(46,110,46,140)}
        setContentView(ScrollView(this).apply{setBackgroundColor(0xff101b30.toInt());addView(root)})
        label("SECRET SQUIRREL   /   FIELD   0.5.0").setTextColor(0xffe7c86a.toInt())
        label(if(env.synthetic)"R3 • Offline test parcels" else "Encrypted mailbag",25f)
        label(if(env.synthetic)"Random test data only. Match the sender’s ID against Received on the other phone. Keep the app open."
            else "Start only with consenting test phones. Nearby peers can receive sealed parcels and see inventory IDs. Bluetooth operates separately in the carry service.")
        button("Talk lab • chat, voice and files"){
            halt()
            startActivity(Intent(this,TalkActivity::class.java))
        }
        val pm=packageManager
        val aware=pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) &&
            getSystemService(WifiAwareManager::class.java)?.isAvailable==true
        label("Direct hardware ${pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)}  •  Aware available $aware\nCellular hardware ${pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)}  •  PC5 unverified")
        state=label("Ready • local exchange only",17f)
        state.compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()
        state.doAfterTextChanged {
            state.setCompoundDrawablesRelative(null, null, null, null)
        }
        state.setTextColor(0xff65e5cc.toInt())
        if(env.synthetic){
            val ids=label("${env.storageStatus()} • held ${env.bridge.bag.size()}")
            fun showBag(){
                val items=env.bridge.bag.carriedParcels()
                val day=CarryParcel.dayOf(System.currentTimeMillis())
                ids.text="${env.storageStatus()} • held ${env.bridge.bag.size()}"+
                    "\nReceived • "+items.filterNot{it.expired(day)}.takeLast(6).joinToString("  "){
                        FieldProbe.echoId(it)?.let { id->"echo "+id.take(12) } ?: it.id.take(12)
                    }
            }
            button("Queue fresh test parcel"){
                val payload=ByteArray(128).also(rng::nextBytes)
                val now=System.currentTimeMillis()
                env.bridge.send("field-a","field-b",payload,now)
                val id=CarryParcel.create("field-a","field-b",payload,CarryParcel.dayOf(now))!!.id
                ids.text=if(env.bridge.allowed()) "Last sent ID  "+id.take(12)+" • "+env.storageStatus() else env.storageStatus()
            }
            button("Queue 20 test parcels"){
                val now=System.currentTimeMillis()
                repeat(20){env.bridge.send("batch-$it","other",ByteArray(256).also(rng::nextBytes),now)}
                state.text="Held ${env.bridge.bag.size()} • ${env.storageStatus()}"
            }
            button("Show received IDs"){showBag()}
            button("Return test echo • destination only"){
                halt()
                val now=System.currentTimeMillis()
                val today=CarryParcel.dayOf(now)
                val echoes=env.bridge.bag.carriedParcels().mapNotNull{ FieldProbe.echoFor(it,today) }
                if(echoes.size!=1)state.text="Need exactly one fresh single probe • reset between runs"
                else {
                    val data=echoes.single()
                    env.bridge.send("echo-b","echo-a",data,now)
                    state.text=if(env.bridge.allowed())"Echo for "+String(data,Charsets.US_ASCII).drop(6).take(12)+" • "+env.storageStatus() else env.storageStatus()
                }
            }
            button("Reset test bag"){
                halt()
                android.app.AlertDialog.Builder(this).setMessage("Delete all synthetic parcels and duplicate history on this phone?")
                    .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                        env.bridge.clear();showBag();state.text=env.storageStatus()
                    }.show()
            }
            button("Auto trial • BLE / Direct"){auto()}
            button("Bluetooth LE • start both"){begin("BLE")}
        }
        button("Wi-Fi Direct • scan both"){begin("Direct")}
        peers=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};root.addView(peers)
        if(aware){
            label("Wi-Fi Aware • copy A’s random code onto B in person. Use only for this run.")
            pin=EditText(this).apply{
                setSingleLine();inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(List(16){"ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[rng.nextInt(32)]}.joinToString(""))
            };root.addView(pin)
            button("Aware • A publishes"){begin("Publish")}
            button("Aware • B joins"){begin("Join")}
            if(!env.synthetic){
                label("First contact • use only between two approved contacts in person. Copy a fresh code privately. Confirm safety numbers afterwards.")
                env.picker(this,root)
                button("Pair • A publishes"){begin("PairPublish")}
                button("Pair • B joins"){begin("PairJoin")}
            }
        }
        button("Stop field link"){halt()}
        if(env.synthetic){
            label("Acoustic test • no radios required. Use low media volume. Keep speakers away from ears. B listens first, A plays once. Recording stays in memory.")
            button("B • listen for 6 seconds"){soundTest(true)}
            button("A • play short tone"){soundTest(false)}
            button("Device capability check"){
                val sim=runCatching {getSystemService(android.telephony.TelephonyManager::class.java).simState}.getOrNull()
                state.text="Model ${Build.MODEL}  •  Android ${Build.VERSION.RELEASE}\nSoC ${Build.SOC_MODEL}\nModem ${Build.getRadioVersion()?:"unknown"}\nSIM state ${if(sim==1)"absent" else "other / unknown"} • PC5 unverified"
            }
        }
        button("Run local datagram and audio checks"){
            halt()
            Thread {
                val result=runCatching {
                    val p=CarryParcel.create("a","b",ByteArray(256).also(rng::nextBytes),1)!!
                    listOf(PathKind.LORA,PathKind.HF,PathKind.PC5,PathKind.AUDIO).joinToString("\n"){
                        val m=ModelDatagrams(it);val frames=m.frames(p)
                        val ok=m.transfer(p,frames.reversed()) && !m.transfer(p,frames.drop(1))
                        "$it • model only • "+if(ok)"PASS" else "FAIL"
                    }
                }.getOrElse {"Check failed"}
                runOnUiThread {state.text=result;Toast.makeText(this,result,Toast.LENGTH_LONG).show()}
            }.start()
        }
        button("Save CSV"){
            halt();startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"field-${System.currentTimeMillis()}.csv"),7)
        }
        label("Elapsed time includes discovery and waiting. An exchange does not confirm MLS delivery. Stop before switching radios.")
    }
    override fun onActivityResult(request:Int,result:Int,data:Intent?){
        super.onActivityResult(request,result,data)
        if(request==7 && result==RESULT_OK)data?.data?.let {uri->
            state.text=runCatching {requireNotNull(contentResolver.openOutputStream(uri)).use{it.write(log.toString().toByteArray())};"Saved"}.getOrElse{"Save failed"}
        }
    }
    override fun onStop(){if(::peers.isInitialized)halt();super.onStop()}
}
