package au.com.whiterabbit.secretsquirrels.carry

import android.app.*
import android.os.*
import android.content.*
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.provider.Settings
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.*
import java.text.SimpleDateFormat
import java.util.*

/** Only this lab process. No boot receiver, passive opt-in or automatic restart. */
class Lab:Application(){
    val prefs by lazy { getSharedPreferences("r4",MODE_PRIVATE) }
    internal val store by lazy { LocalTestBag(this) }
    val bridge by lazy { CarryBridge(store=store,permitted={store.healthy && prefs.getBoolean("enabled",false)}) }
    val role get()=prefs.getString("role","")!!
    val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile var running=false
    @Volatile var busy=false
    @Volatile var status="Stopped"
    fun battery()=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    fun isolated()=Settings.Global.getInt(contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1 &&
        !getSystemService(WifiManager::class.java).isWifiEnabled &&
        getSystemService(ConnectivityManager::class.java).activeNetwork==null
    @Synchronized fun event(kind:String) {
        val now=System.currentTimeMillis()
        val row="$now,${SystemClock.elapsedRealtime()},$kind,${battery()},${bridge.bag.size()}\n"
        val file=java.io.File(noBackupFilesDir,"events.csv")
        runCatching {
            if(file.length()<500000)file.appendText(row)
        }
    }
}
class Radio:Service(){
    private val lab get()=application as Lab
    private var link:BluetoothLink?=null
    private val h=Handler(Looper.getMainLooper())
    private var until=0L
    private val check=object:Runnable{
        override fun run(){
            if(!lab.bridge.allowed() || !lab.isolated() || SystemClock.elapsedRealtime()>=until) {
                lab.status="Stopped • isolation, storage, policy or timer"
                stopSelf()
            }else h.postDelayed(this,2000)
        }
    }
    override fun onBind(i:Intent?)=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        if(i?.action=="stop"){stopSelf();return START_NOT_STICKY}
        if(link!=null)return START_NOT_STICKY
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("carry","Carry test",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,0,Intent(this,Radio::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val n=Notification.Builder(this,"carry").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Squirrel R4 • Bluetooth test").setContentText("Exchanging sealed parcels for up to 15 minutes")
            .addAction(Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build()
        startForeground(44,n)
        try{
            require(lab.bridge.allowed() && lab.isolated() && !lab.busy)
            lab.running=true
            lab.status="Scanning • 15 minute limit"
            lab.event("start")
            until=SystemClock.elapsedRealtime()+900000
            link=BluetoothLink(applicationContext,lab.bridge){o->
                lab.status="Accepted ${o.received} • given ${o.given}"
                lab.event("exchange_${o.received}_${o.given}")
            }.also { b->
                b.trace={name,_->lab.event(name)}
                b.fault={reason->lab.status=reason;lab.event("radio_error");stopSelf()}
            }
            link!!.start()
            h.post(check)
        }catch(_:Exception){lab.status="Could not start • check permissions and isolation";stopSelf()}
        return START_NOT_STICKY
    }
    override fun onDestroy(){
        h.removeCallbacksAndMessages(null)
        link?.stop();link=null
        lab.running=false
        lab.event("stop")
        super.onDestroy()
    }
}
