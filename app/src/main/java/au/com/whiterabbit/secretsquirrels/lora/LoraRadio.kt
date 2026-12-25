package au.com.whiterabbit.secretsquirrels.lora

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Collections

/**
 * Secret Squirrel LoRa radio manager (0.3.3 first slice).
 *
 * Deliberate scope for this slice: pair the phone to a Meshtastic-compatible LoRa radio over
 * Bluetooth LE, then send and receive short lab payloads over LoRa between two phones that
 * each have a radio connected. Nothing here weakens message encryption: this slice carries a
 * labelled test payload only (the MLS envelope path over LoRa is the next slice).
 *
 * Consent is opt-in and off by default; all state is in-memory except the consent flag and the
 * last connected device address (SharedPreferences).
 */
object LoraRadio {
    enum class Phase { DISABLED, IDLE, SCANNING, CONNECTING, CONNECTED }

    data class Device(val address: String, val name: String)

    private const val PREFS = "ss_lora_prefs"
    private const val KEY_ENABLED = "lora_enabled"
    private const val KEY_ADDRESS = "lora_device_address"
    private const val KEY_NAME = "lora_device_name"
    private const val MAX_LOG = 30
    private const val MAX_TEST_TEXT = 240

    private val main = Handler(Looper.getMainLooper())
    private val random = SecureRandom()
    private val reassembler = LoraProtocol.Reassembler()

    @Volatile
    var phase: Phase = Phase.DISABLED
        private set

    @Volatile
    var connectedName: String = ""
        private set

    @Volatile
    var statusLine: String = "LoRa radio is off."
        private set

    val devices: MutableList<Device> = Collections.synchronizedList(ArrayList())
    val messages: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** Called on the main thread whenever state changes; the LoRa screen re-renders. */
    var onChanged: (() -> Unit)? = null

    private var ble: MeshtasticBle? = null
    private var appContext: Context? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun savedDevice(context: Context): Device? {
        val p = prefs(context)
        val address = p.getString(KEY_ADDRESS, null) ?: return null
        return Device(address, p.getString(KEY_NAME, "") ?: "")
    }

    /** Runtime permissions needed before scanning/connecting on this Android version. */
    fun permissionsFor(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun missingPermissions(context: Context): List<String> =
        permissionsFor().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    /** Syncs the in-memory phase with the stored consent flag. Call when the screen opens. */
    fun refresh(context: Context) {
        val enabled = isEnabled(context)
        if (!enabled) {
            phase = Phase.DISABLED
            statusLine = "LoRa radio is off."
            return
        }
        if (phase == Phase.DISABLED) {
            phase = Phase.IDLE
            statusLine = "LoRa radio is on. Scan for your radio."
            connectedName = ""
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext
        appContext = ctx
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) {
            disconnect()
            phase = Phase.DISABLED
            connectedName = ""
            statusLine = "LoRa radio is off."
            notifyChanged()
        } else {
            refresh(ctx)
            notifyChanged()
        }
    }

    private fun ensureBle(context: Context): MeshtasticBle {
        appContext = context.applicationContext
        val existing = ble
        if (existing != null) return existing
        val created = MeshtasticBle(context.applicationContext, bleListener)
        ble = created
        return created
    }

    private fun notifyChanged() {
        val callback = onChanged ?: return
        main.post { callback() }
    }

    private val bleListener = object : MeshtasticBle.Listener {
        override fun onScanResult(address: String, name: String) {
            main.post {
                if (devices.none { it.address == address }) devices.add(Device(address, name))
                notifyChanged()
            }
        }

        override fun onScanFinished() {
            main.post {
                if (phase == Phase.SCANNING) {
                    phase = Phase.IDLE
                    statusLine = if (devices.isEmpty()) {
                        "No LoRa radio found. Check the radio is on and nearby."
                    } else {
                        "Select your LoRa radio below."
                    }
                }
                notifyChanged()
            }
        }

        override fun onConnected(deviceName: String) {
            main.post {
                phase = Phase.CONNECTED
                connectedName = deviceName
                statusLine = "Connected to $deviceName."
                appContext?.let { ctx ->
                    prefs(ctx).edit().putString(KEY_NAME, deviceName).apply()
                }
                notifyChanged()
            }
        }

        override fun onDisconnected(reason: String) {
            main.post {
                if (phase != Phase.DISABLED) {
                    phase = Phase.IDLE
                    connectedName = ""
                }
                statusLine = reason
                notifyChanged()
            }
        }

        override fun onInbound(packets: List<MeshtasticProto.InboundPacket>) {
            for (packet in packets) {
                if (packet.portnum != MeshtasticProto.PORT_PRIVATE_APP) continue
                val payload = reassembler.accept(packet.payload, System.currentTimeMillis()) ?: continue
                handlePayload(payload)
            }
        }

        override fun onStatus(message: String) {
            main.post {
                statusLine = message
                notifyChanged()
            }
        }
    }

    private fun handlePayload(payload: ByteArray) {
        val text = try {
            val obj = JSONObject(String(payload, Charsets.UTF_8))
            if (obj.optString("kind") == "text") {
                val from = obj.optString("from").ifBlank { "LoRa" }
                "$from: ${obj.optString("body")}"
            } else {
                "LoRa message (${payload.size} bytes)"
            }
        } catch (_: Exception) {
            "LoRa: ${String(payload, Charsets.UTF_8)}"
        }
        main.post {
            messages.add(0, text)
            while (messages.size > MAX_LOG) messages.removeAt(messages.size - 1)
            statusLine = "Received a LoRa message."
            notifyChanged()
        }
    }

    fun startScan(context: Context): Boolean {
        if (!isEnabled(context)) {
            statusLine = "Turn LoRa on first."
            notifyChanged()
            return false
        }
        val ctx = context.applicationContext
        appContext = ctx
        if (missingPermissions(ctx).isNotEmpty()) return false
        val b = ensureBle(ctx)
        if (!b.isBluetoothReady()) {
            statusLine = "Turn Bluetooth on to scan for the LoRa radio."
            notifyChanged()
            return false
        }
        devices.clear()
        phase = Phase.SCANNING
        statusLine = "Searching for a Meshtastic LoRa radio…"
        notifyChanged()
        val started = b.startScan()
        if (!started) {
            phase = Phase.IDLE
            notifyChanged()
        }
        return started
    }

    fun stopScan() {
        ble?.stopScan()
        if (phase == Phase.SCANNING) {
            phase = Phase.IDLE
            notifyChanged()
        }
    }

    fun connect(context: Context, device: Device) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!isEnabled(ctx)) return
        if (missingPermissions(ctx).isNotEmpty()) return
        val b = ensureBle(ctx)
        prefs(ctx).edit()
            .putString(KEY_ADDRESS, device.address)
            .putString(KEY_NAME, device.name)
            .apply()
        phase = Phase.CONNECTING
        statusLine = "Connecting to ${device.name}…"
        notifyChanged()
        if (!b.connect(device.address)) {
            phase = Phase.IDLE
            notifyChanged()
        }
    }

    fun disconnect() {
        runCatching { ble?.disconnect() }
        if (phase == Phase.CONNECTED || phase == Phase.CONNECTING) {
            phase = if (isEnabled(appContext ?: return)) Phase.IDLE else Phase.DISABLED
            connectedName = ""
            statusLine = "LoRa radio disconnected."
            notifyChanged()
        }
    }

    /**
     * Sends one short lab text over LoRa (fragmented if needed). Returns a status line for the
     * screen; the payload is a labelled test message, not an encrypted envelope.
     */
    fun sendText(context: Context, text: String, fromHandle: String): String {
        if (phase != Phase.CONNECTED) return "Connect a LoRa radio first."
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return "Type a message to send over LoRa."
        if (trimmed.length > MAX_TEST_TEXT) return "LoRa test messages are limited to $MAX_TEST_TEXT characters."
        val body = try {
            JSONObject().apply {
                put("v", 1)
                put("kind", "text")
                put("from", fromHandle)
                put("body", trimmed)
            }.toString().toByteArray(Charsets.UTF_8)
        } catch (_: Exception) {
            return "Could not prepare the LoRa payload."
        }
        return sendPayload(context, body)
    }

    /** Sends an opaque payload as Secret Squirrel LoRa frames. */
    fun sendPayload(context: Context, payload: ByteArray): String {
        val b = ble ?: return "Connect a LoRa radio first."
        if (phase != Phase.CONNECTED) return "Connect a LoRa radio first."
        if (payload.isEmpty() || payload.size > LoraProtocol.MAX_PAYLOAD) return "Payload is too large for LoRa."
        val msgId = random.nextInt().let { if (it == 0) 1 else it }
        val frames = try {
            LoraProtocol.fragment(msgId, payload)
        } catch (_: Exception) {
            return "Could not split the payload for LoRa."
        }
        var packetId = random.nextInt()
        for (frame in frames) {
            packetId += 1
            b.writeToRadio(MeshtasticProto.encodeToRadioPacket(frame, packetId))
        }
        return "Sent ${frames.size} LoRa packet${if (frames.size == 1) "" else "s"} (${payload.size} bytes)."
    }

    /** Wipes in-memory LoRa state (messages, devices) when the identity is deleted. */
    fun wipe() {
        runCatching { ble?.disconnect() }
        ble = null
        devices.clear()
        messages.clear()
        phase = Phase.DISABLED
        connectedName = ""
        statusLine = "LoRa radio is off."
        appContext?.let { prefs(it).edit().clear().apply() }
    }
}
