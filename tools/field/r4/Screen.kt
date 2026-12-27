package au.com.whiterabbit.secretsquirrels.carry

import android.app.*
import android.os.*
import android.content.*
import android.view.*
import android.widget.*
import android.graphics.Color
import android.Manifest.permission.*
import android.bluetooth.BluetoothManager
import java.io.File
import java.util.UUID

class Screen:Activity(){
    private val lab get()=application as Lab
    private val h=Handler(Looper.getMainLooper())
    private lateinit var panel:LinearLayout
    private lateinit var result:TextView
    private lateinit var state:TextView
    private var wifi:FieldWifi?=null
    private var shown=""
    private val radio get()=Intent(this,Radio::class.java)
    private fun text(value:String,size:Float=16f)=TextView(this).apply{
        text=value;textSize=size;setTextColor(Color.rgb(226,234,241));setPadding(6,16,6,16)
        panel.addView(this,-1,-2)
    }
    private fun button(title:String,action:()->Unit){
        panel.addView(Button(this).apply{
            text=title;isAllCaps=false
            setOnClickListener{ runCatching{action()}.onFailure{result.text="Action blocked • check pairing, radios and permissions"} }
        },-1,-2)
    }
    private fun permission(vararg perms:String):Boolean{
        val list=perms.filter{checkSelfPermission(it)!=0}
        if(list.isEmpty())return true
        result.text="Allow permissions, then tap again"
        requestPermissions(list.toTypedArray(),1)
        return false
    }
    private fun job(work:()->String){
        if(lab.running || lab.busy || wifi!=null){result.text="Stop the link first";return}
        lab.busy=true
        result.text="Working…"
        lab.worker.execute{
            val reply=try{work()}catch(e:Throwable){
                "Could not complete • ${e.javaClass.simpleName}\nCheck endpoint roles, pairing and safety numbers."
            }
            lab.busy=false
            h.post{if(!isFinishing && !isDestroyed && !isStopped)result.text=reply}
        }
    }
    private var isStopped=true
    private fun pairing(){
        if(lab.running || lab.busy || wifi!=null)return
        if(!permission(NEARBY_WIFI_DEVICES))return
        if(!lab.bridge.allowed()){result.text="Enable local links first";return}
        val endpoint=Endpoint(lab)
        val link=FieldWifi(this,lab.bridge,{result.text=it},{title,action->
            if(lab.role==A)button(title){if(wifi!=null)action()}
        }){outcome,reason->
            wifi=null
            draw()
            result.text=if(outcome==null)"Pairing stopped • $reason" else "Pairing complete • compare safety numbers"
        }
        wifi=link
        link.pair={socket,_-> endpoint.pair(socket)}
        link.direct()
    }
    private fun draw(){
        panel.removeAllViews()
        text("SECRET SQUIRREL   /   R4",15f).setTextColor(0xffe5bc67.toInt())
        text(when(lab.role){A->"Origin";B->"Destination";C->"Carrier";else->"Choose this phone’s role"},26f)
        state=text("",14f).apply{setTextColor(0xff63ded0.toInt())}
        result=text("Offline MLS trial • use test devices and disposable data only")
        if(lab.role.isBlank()){
            text("Role stays fixed until you clear this lab’s app storage. Pair only the two endpoints.")
            for((key,title) in listOf(A to "Origin",B to "Destination",C to "Carrier • no MLS identity")){
                button(title){check(lab.prefs.edit().putString("role",key).commit());draw()}
            }
            return
        }
        val endpoint=lab.role!=C
        button("Enable local links"){check(lab.prefs.edit().putBoolean("enabled",true).commit());result.text="Local trials enabled"}
        button("Disable local links"){
            lab.prefs.edit().putBoolean("enabled",false).commit()
            stopService(radio);wifi?.stop();wifi=null;draw()
        }
        button("Stop link"){stopService(radio);wifi?.stop();wifi=null;draw()}
        if(endpoint){
            text("1   Pair endpoints once over Wi-Fi Direct. Only Origin invites. Scroll down for peer buttons.")
            button("Scan for pairing"){pairing()}
            button("Show safety number"){
                job{shown=Endpoint(lab).digits();shown.chunked(5).joinToString(" ")}
            }
            button("All groups match in person"){
                if(shown.isBlank())result.text="Show and compare both numbers first"
                else job{Endpoint(lab).verify(shown);"Verified locally • disable Wi-Fi for BLE"}
            }
            if(lab.role==A)button("Queue a fresh MLS test message"){
                val msg="R4-CANARY-"+UUID.randomUUID().toString()
                job{val ledger=Endpoint(lab).sync(msg);"$msg\n$ledger"}
            }
        }
        text("2   Airplane mode on • Wi-Fi off • Bluetooth on. Only run one pair at a time.")
        button("Start BLE • allow background for 15 min"){
            if(lab.busy || lab.running || wifi!=null)return@button
            if(!lab.bridge.allowed()){result.text="Enable local links and check storage";return@button}
            if(!permission(BLUETOOTH_SCAN,BLUETOOTH_ADVERTISE,BLUETOOTH_CONNECT,POST_NOTIFICATIONS))return@button
            if(!lab.isolated() || getSystemService(BluetoothManager::class.java).adapter?.isEnabled!=true){
                result.text="Check airplane mode, Bluetooth, Wi-Fi and any active network";return@button
            }
            startForegroundService(radio)
        }
        if(endpoint)button("Process parcels • show ledger"){job{Endpoint(lab).sync()}}
        button("Inspect saved ciphertext"){job{inspect(lab)}}
        button("Save ciphertext hashes • linkable test evidence"){
            if(lab.running || lab.busy || wifi!=null)result.text="Stop the link first"
            else startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"r4-hash-${System.currentTimeMillis()}.txt"),6)
        }
        button("Save timing CSV"){
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"r4-${System.currentTimeMillis()}.csv"),5)
        }
        text("Stop before processing or inspecting. Only the destination can issue the MLS receipt. No emergency service.",14f)
    }
    private val tick=object:Runnable{
        override fun run(){
            state.text=(if(lab.running)"BLE active" else "BLE off")+" • held ${lab.bridge.bag.size()} • ${lab.battery()}%\n"+
                (if(lab.bridge.allowed())"Enabled" else "Disabled")+" • ${lab.store.status}\n${lab.status}"
            h.postDelayed(this,800)
        }
    }
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(42,108,42,160)}
        setContentView(ScrollView(this).apply{setBackgroundColor(0xff101b30.toInt());addView(panel)})
        draw()
    }
    override fun onStart(){super.onStart();isStopped=false;tick.run()}
    override fun onStop(){
        isStopped=true;h.removeCallbacks(tick);wifi?.stop();wifi=null;shown=""
        result.text="Stopped displaying test content"
        super.onStop()
    }
    override fun onActivityResult(request:Int,code:Int,data:Intent?){
        super.onActivityResult(request,code,data)
        if(request==6 && code==RESULT_OK)data?.data?.let {uri->
            result.text=runCatching {
                check(!lab.running && !lab.busy)
                val summary=inspect(lab)
                requireNotNull(contentResolver.openOutputStream(uri)).use{it.write(summary.toByteArray())}
                "Saved ciphertext hashes"
            }.getOrDefault("Could not read saved bag or write report")
        }
        if(request==5 && code==RESULT_OK)data?.data?.let {uri->
            result.text=runCatching{
                val file=File(noBackupFilesDir,"events.csv")
                requireNotNull(contentResolver.openOutputStream(uri)).use{
                    it.write("epoch_ms,elapsed_realtime_ms,event,battery_pct,held\n".toByteArray())
                    if(file.exists())it.write(file.readBytes())
                };"Saved"
            }.getOrDefault("Export failed")
        }
    }
}
