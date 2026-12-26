package au.com.whiterabbit.secretsquirrels.lora

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.util.UUID

/**
 * Bluetooth LE client for a MeshCore companion radio (Heltec V4 / Heltec V3 / RAK4631, etc).
 *
 * MeshCore companion BLE is NUS-style:
 *  - service 6E400001-B5A3-F393-E0A9-E50E24DCCA9E
 *  - RX 6E400002-… (write, app -> device): command bytes
 *  - TX 6E400003-… (notify, device -> app): packet bytes
 *
 * The client sends App Start (+ Device Query) on connect, sends binary Secret Squirrel frames as
 * Channel Data Datagrams (0x3E), and feeds inbound Channel Data (0x1B) payloads to the listener.
 */
class MeshCoreBle(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onScanResult(address: String, name: String)
        fun onScanFinished()
        fun onConnected(deviceName: String)
        fun onDisconnected(reason: String)
        fun onData(payload: ByteArray)
        fun onStatus(message: String)
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val RX_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val TX_UUID: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SCAN_MS: Long = 12_000
    }

    private val main = Handler(Looper.getMainLooper())
    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    /** Entry points are permission-gated in LoraRadio; callbacks re-check after a revocation. */
    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanning = false

    private var gatt: BluetoothGatt? = null
    private var deviceName: String = ""
    private var rx: BluetoothGattCharacteristic? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var mtu: Int = 23
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writing = false
    private var started = false

    private val scanStop = Runnable {
        stopScan()
        listener.onScanFinished()
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!hasConnectPermission()) return
            val device = result.device ?: return
            val name = result.scanRecord?.deviceName
                ?: runCatching { device.name }.getOrNull()
                ?: "MeshCore"
            listener.onScanResult(device.address, name)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            listener.onStatus("Bluetooth scan failed (code $errorCode).")
            listener.onScanFinished()
        }
    }

    fun isBluetoothReady(): Boolean = adapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun startScan(): Boolean {
        val a = adapter
        if (a == null) {
            listener.onStatus("Bluetooth is not available on this phone.")
            return false
        }
        if (!a.isEnabled) {
            listener.onStatus("Turn Bluetooth on to scan for the LoRa radio.")
            return false
        }
        if (scanning) return true
        val s = a.bluetoothLeScanner
        if (s == null) {
            listener.onStatus("Bluetooth scanning is unavailable.")
            return false
        }
        scanner = s
        scanning = true
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            s.startScan(filters, settings, scanCallback)
        } catch (_: Exception) {
            scanning = false
            listener.onStatus("Could not start the Bluetooth scan.")
            return false
        }
        main.postDelayed(scanStop, SCAN_MS)
        return true
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        main.removeCallbacks(scanStop)
        if (!scanning) return
        scanning = false
        runCatching { scanner?.stopScan(scanCallback) }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String): Boolean {
        val a = adapter
        if (a == null) {
            listener.onStatus("Bluetooth is not available on this phone.")
            return false
        }
        val device: BluetoothDevice = try {
            a.getRemoteDevice(address)
        } catch (_: Exception) {
            listener.onStatus("Unknown LoRa device address.")
            return false
        }
        deviceName = runCatching { device.name }.getOrNull() ?: device.address
        closeGatt()
        gatt = try {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: Exception) {
            null
        }
        if (gatt == null) {
            listener.onStatus("Could not start the Bluetooth connection.")
            return false
        }
        return true
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        stopScan()
        val g = gatt
        if (g != null) runCatching { g.disconnect() }
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val g = gatt ?: return
        gatt = null
        rx = null
        tx = null
        writing = false
        started = false
        synchronized(writeQueue) { writeQueue.clear() }
        runCatching { g.close() }
    }

    /** Sends one Secret Squirrel frame as a MeshCore Channel Data Datagram (flood, channel 0). */
    fun sendDatagram(frame: ByteArray) {
        if (frame.isEmpty() || frame.size > MeshCoreProto.MAX_CHANNEL_DATA) return
        writeCommand(MeshCoreProto.encodeSendChannelData(frame))
    }

    /** Writes raw companion-protocol command bytes to the RX characteristic (chunked by MTU). */
    fun writeCommand(bytes: ByteArray) {
        if (gatt == null) return
        val chunkSize = maxOf(20, mtu - 3)
        synchronized(writeQueue) {
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(bytes.size, offset + chunkSize)
                writeQueue.addLast(bytes.copyOfRange(offset, end))
                offset = end
            }
        }
        drainWrites()
    }

    private fun sendStart() {
        if (started) return
        started = true
        writeCommand(MeshCoreProto.appStart())
        writeCommand(MeshCoreProto.deviceQuery())
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (hasConnectPermission()) runCatching { g.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                listener.onDisconnected("LoRa radio disconnected.")
                closeGatt()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                listener.onStatus("Service discovery failed.")
                return
            }
            if (!hasConnectPermission()) {
                listener.onStatus("Bluetooth permission was revoked.")
                return
            }
            val service = g.getService(SERVICE_UUID)
            if (service == null) {
                listener.onStatus("Not a MeshCore LoRa radio.")
                runCatching { g.disconnect() }
                return
            }
            rx = service.getCharacteristic(RX_UUID)
            tx = service.getCharacteristic(TX_UUID)
            if (rx == null || tx == null) {
                listener.onStatus("This radio does not expose the MeshCore companion service.")
                runCatching { g.disconnect() }
                return
            }
            tx?.let { c ->
                runCatching { g.setCharacteristicNotification(c, true) }
                val descriptor = c.getDescriptor(CCCD_UUID)
                if (descriptor != null) {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    runCatching {
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(descriptor)
                    }
                }
            }
            listener.onConnected(deviceName)
            runCatching { g.requestMtu(517) }
            main.postDelayed({ sendStart() }, 1200)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtuValue: Int, status: Int) {
            mtu = mtuValue.coerceAtLeast(23)
            sendStart()
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid == RX_UUID) {
                writing = false
                drainWrites()
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid != TX_UUID) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            handleNotification(value)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            // Reads are not used by the MeshCore companion protocol.
        }
    }

    /**
     * Parses what the device pushed on TX. Handles Channel Data (0x1B), Messages Waiting (0x83)
     * and No More Msgs (0x0A). Anything else is ignored.
     */
    private fun handleNotification(value: ByteArray) {
        var i = 0
        while (i < value.size) {
            val type = value[i].toInt() and 0xFF
            when (type) {
                MeshCoreProto.PACKET_CHANNEL_DATA_RECV -> {
                    if (i + 9 > value.size) return
                    val len = value[i + 8].toInt() and 0xFF
                    if (i + 9 + len > value.size) return
                    val slice = value.copyOfRange(i, i + 9 + len)
                    MeshCoreProto.parseChannelDataRecv(slice)?.let { listener.onData(it.payload) }
                    i += 9 + len
                }
                MeshCoreProto.PACKET_MESSAGES_WAITING -> {
                    // Ask the device for the next queued message; repeat until 0x0A (no more).
                    writeCommand(MeshCoreProto.getNextMessage())
                    i += 1
                }
                MeshCoreProto.PACKET_NO_MORE_MSGS -> i += 1
                else -> return
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainWrites() {
        val g = gatt ?: return
        val c = rx ?: return
        val chunk: ByteArray
        synchronized(writeQueue) {
            if (writing) return
            chunk = writeQueue.removeFirstOrNull() ?: return
            writing = true
        }
        main.post {
            val ok = try {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(
                        c,
                        chunk,
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    ) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    c.value = chunk
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(c)
                }
            } catch (_: Exception) {
                false
            }
            if (!ok) writing = false
        }
    }
}
