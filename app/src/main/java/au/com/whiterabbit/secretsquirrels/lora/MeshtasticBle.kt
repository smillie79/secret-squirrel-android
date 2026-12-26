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
 * Bluetooth LE client for a Meshtastic-compatible LoRa radio (Heltec V4 portable / D5L fixed).
 *
 * Meshtastic exposes one GATT service with:
 *  - toRadio  (write)  one ToRadio protobuf per write
 *  - fromRadio (read)  one FromRadio protobuf per read; an empty read means drained
 *  - fromNum  (notify) wake signal that fromRadio has data
 *
 * The phone drains fromRadio after every fromNum notification until it reads empty.
 */
class MeshtasticBle(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onScanResult(address: String, name: String)
        fun onScanFinished()
        fun onConnected(deviceName: String)
        fun onDisconnected(reason: String)
        fun onInbound(packets: List<MeshtasticProto.InboundPacket>)
        fun onStatus(message: String)
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd")
        val TORADIO_UUID: UUID = UUID.fromString("f75c76d2-129e-4dad-a1dd-7866124401e7")
        val FROMRADIO_UUID: UUID = UUID.fromString("2c55e69e-4993-11ed-b878-0242ac120002")
        val FROMNUM_UUID: UUID = UUID.fromString("ed9da18c-a800-4f66-a670-aa7547e34453")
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
    private var toRadio: BluetoothGattCharacteristic? = null
    private var fromRadio: BluetoothGattCharacteristic? = null
    private var fromNum: BluetoothGattCharacteristic? = null
    private var mtu: Int = 23
    private var reading = false
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writing = false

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
                ?: "Meshtastic"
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
        toRadio = null
        fromRadio = null
        fromNum = null
        reading = false
        writing = false
        synchronized(writeQueue) { writeQueue.clear() }
        runCatching { g.close() }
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
                listener.onStatus("Not a Meshtastic LoRa radio.")
                runCatching { g.disconnect() }
                return
            }
            toRadio = service.getCharacteristic(TORADIO_UUID)
            fromRadio = service.getCharacteristic(FROMRADIO_UUID)
            fromNum = service.getCharacteristic(FROMNUM_UUID)
            if (toRadio == null || fromRadio == null) {
                listener.onStatus("This radio does not expose the Meshtastic service.")
                runCatching { g.disconnect() }
                return
            }
            fromNum?.let { c ->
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
            main.postDelayed({ if (mtu == 23) sendWantConfig() }, 1500)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtuValue: Int, status: Int) {
            mtu = mtuValue.coerceAtLeast(23)
            sendWantConfig()
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid == TORADIO_UUID) {
                writing = false
                drainWrites()
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == FROMNUM_UUID) readAllFromRadio()
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid != FROMRADIO_UUID) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: ByteArray(0)
            if (status != BluetoothGatt.GATT_SUCCESS || value.isEmpty()) {
                reading = false
                return
            }
            val packets = MeshtasticProto.parseFromRadio(value)
            if (packets.isNotEmpty()) listener.onInbound(packets)
            reading = false
            readAllFromRadio()
        }
    }

    private fun sendWantConfig() {
        val nonce = (System.nanoTime() and 0x7FFFFFFF).toInt()
        writeToRadio(MeshtasticProto.encodeWantConfig(nonce))
    }

    @SuppressLint("MissingPermission")
    private fun readAllFromRadio() {
        if (reading) return
        val g = gatt ?: return
        val c = fromRadio ?: return
        if (!hasConnectPermission()) return
        reading = true
        main.post {
            val started = runCatching { g.readCharacteristic(c) }.getOrDefault(false)
            if (!started) reading = false
        }
    }

    /** Queues one ToRadio message; large messages are split into MTU-sized writes. */
    fun writeToRadio(bytes: ByteArray) {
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

    @SuppressLint("MissingPermission")
    private fun drainWrites() {
        val g = gatt ?: return
        val c = toRadio ?: return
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
