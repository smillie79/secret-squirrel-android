package au.com.whiterabbit.secretsquirrels.carry

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryBridge
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryLink
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarryParcel
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.CarrySession
import au.com.whiterabbit.secretsquirrels.transport.secure.carry.MeetingPlanner
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bluetooth Low Energy link. No pairing and nothing to tap.
 *
 * Each phone quietly announces that it is here and listens for others. The announcement
 * holds a fixed app id, a random number that changes with every [refresh], and the channel
 * to connect to. It holds no name or handle, but anyone scanning nearby can tell that some
 * phone here runs Secret Squirrel.
 */
@SuppressLint("MissingPermission") // CarryService starts this only when permission is held.
internal class BluetoothLink(
    context: Context,
    private val bridge: CarryBridge,
    private val onMeeting: (CarrySession.Outcome) -> Unit
) : CarryLink {
    override val name = "Bluetooth"

    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "squirrel:carry")
        .apply { setReferenceCounted(true) }
    private val planner = MeetingPlanner()
    private val random = SecureRandom()
    private val dialer = Executors.newSingleThreadExecutor()
    private val answerer = Executors.newCachedThreadPool()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val dialling = AtomicBoolean()
    private val answering = AtomicBoolean()

    @Volatile
    private var nonce = 0

    @Volatile
    private var server: BluetoothServerSocket? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null

    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<BluetoothSocket>()
    private val detected=AtomicBoolean()
    var trace:(String,Long)->Unit={_,_->}
    private fun mark(name:String){ if(bridge.synthetic)trace(name,SystemClock.elapsedRealtime()) }
    var fault: (String) -> Unit = {}
    private val serviceId = if (bridge.synthetic)
        ParcelUuid(UUID.fromString("85628cf5-e6bd-4237-ad8c-894fcc6f8af3")) else SERVICE
    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settings:AdvertiseSettings){mark("advertising")}
        override fun onStartFailure(errorCode: Int) { fault("Advertising failed $errorCode") }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) { fault("Scan failed $errorCode") }
        override fun onScanResult(callbackType: Int, result: ScanResult) = heard(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::heard)
    }

    @Synchronized
    override fun start() {
        stopRadio()
        if (!bridge.allowed()) return
        val radio = adapter?.takeIf { it.isEnabled } ?: return fault("Bluetooth off")
        val socket = runCatching { radio.listenUsingInsecureL2capChannel() }.getOrNull() ?: return fault("L2CAP unavailable")
        server = socket
        nonce = random.nextInt()
        answerer.execute { answer(socket) }
        if (radio.bluetoothLeAdvertiser == null || radio.bluetoothLeScanner == null) fault("BLE scan or advertising unavailable")
        announce(radio.bluetoothLeAdvertiser, socket.psm)
        listen(radio.bluetoothLeScanner)
    }

    /** Android winds down scans that run for a long time, so begin again now and then. */
    override fun refresh() = start()

    @Synchronized
    override fun stop() {
        stopRadio()
        dialer.shutdownNow()
        answerer.shutdownNow()
        watchdog.shutdownNow()
    }

    private fun stopRadio() {
        active.forEach { runCatching { it.close() } }
        runCatching { scanner?.stopScan(scanCallback) }
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        runCatching { server?.close() }
        scanner = null
        advertiser = null
        server = null
    }

    private fun announce(target: BluetoothLeAdvertiser?, channel: Int) {
        val hello = ByteBuffer.allocate(5).put(channel.toByte()).putInt(nonce).array()
        runCatching {
            target?.startAdvertising(
                AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(true)
                    .build(),
                // 3 + 18 + 9 bytes: just inside the 31 an announcement can hold.
                AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addServiceUuid(serviceId)
                    .addManufacturerData(NO_MANUFACTURER, hello)
                    .build(),
                advertiseCallback
            )
            advertiser = target
        }.onFailure { if(bridge.synthetic)fault("Advertise start failed") }
    }

    private fun listen(target: BluetoothLeScanner?) {
        runCatching {
            // The filter matters: Android stops unfiltered scans when the screen is off.
            target?.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(serviceId).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(),
                scanCallback
            )
            scanner = target
            mark("scan_started")
        }.onFailure { if(bridge.synthetic)fault("Scan start failed") }
    }

    private fun heard(result: ScanResult) {
        if (!bridge.allowed() || server == null) return
        val hello = result.scanRecord?.getManufacturerSpecificData(NO_MANUFACTURER) ?: return
        if (hello.size != 5) return
        if(detected.compareAndSet(false,true))mark("first_seen")
        val fields = ByteBuffer.wrap(hello)
        val channel = fields.get().toInt() and 0xFF
        val other = fields.getInt()
        val now = SystemClock.elapsedRealtime()
        if (!planner.shouldConnect(nonce, other, bridge.bag.version, now)) return
        if (!dialling.compareAndSet(false, true)) return
        val submitted = runCatching {
            dialer.execute {
                try {
                    dial(result.device, channel, other)
                } finally {
                    dialling.set(false)
                }
            }
        }
        if (submitted.isFailure) dialling.set(false)
    }

    private fun dial(device: BluetoothDevice, channel: Int, other: Int) {
        mark("dial")
        val met = runCatching {
            meet(device.createInsecureL2capChannel(channel), dialled = true)
        }.isSuccess
        if (!met) {mark("dial_failed");planner.failed(other, SystemClock.elapsedRealtime())}
    }

    private fun answer(listening: BluetoothServerSocket) {
        while (server === listening) {
            val socket = try {
                listening.accept()
            } catch (_: Exception) {
                return
            }
            // One caller at a time; anyone else tries again in a few seconds.
            if (!answering.compareAndSet(false, true)) {
                runCatching { socket.close() }
                continue
            }
            answerer.execute {
                try {
                    runCatching { meet(socket, dialled = false) }.onFailure { mark("answer_failed") }
                } finally {
                    answering.set(false)
                }
            }
        }
    }

    private fun meet(socket: BluetoothSocket, dialled: Boolean) {
        active.add(socket)
        try {
            if (server != null && bridge.allowed()) exchange(socket, dialled)
        } finally {
            active.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun exchange(socket: BluetoothSocket, dialled: Boolean) {
        wakeLock.acquire(MEETING_MS + 1000)
        // Bluetooth sockets have no timeout of their own.
        val hangUp = watchdog.schedule({ runCatching { socket.close() } }, MEETING_MS, TimeUnit.MILLISECONDS)
        try {
            socket.use {
                if (dialled) it.connect()
                mark(if(dialled)"connected_out" else "connected_in")
                val outcome = CarrySession.run(
                    it.inputStream, it.outputStream, dialled, nonce, bridge,
                    CarryParcel.dayOf(System.currentTimeMillis())
                )
                mark("transfer_done")
                planner.met(outcome.otherNonce, bridge.bag.version, SystemClock.elapsedRealtime())
                onMeeting(outcome)
            }
        } finally {
            hangUp.cancel(false)
            runCatching { wakeLock.release() }
        }
    }

    private companion object {
        val SERVICE = ParcelUuid(UUID.fromString("5a1c7e0d-3b52-4f7e-9c0a-53534341525e"))

        /** Reserved for use without a registered company number. */
        const val NO_MANUFACTURER = 0xFFFF
        const val MEETING_MS = 30_000L
    }
}
