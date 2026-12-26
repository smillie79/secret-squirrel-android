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
 * Secret Squirrel LoRa radio manager — hybrid transport.
 *
 * Two radio backends behind one Secret Squirrel framing layer:
 *  - MESHTASTIC — Meshtastic companion radios (BLE GATT service; PRIVATE_APP datagrams)
 *  - MESHCORE   — MeshCore companion radios (BLE NUS service; Channel Data datagrams)
 *
 * Both carry the same LoraProtocol frames (12-byte SS header + fragments) and the same payload
 * (slice 1: a labelled test text; slice 2 will carry the MLS envelope). The radio protocol is
 * only the pipe — our framing and encryption stay ours.
 *
 * Consent is opt-in and off by default; all state is in-memory except the consent flag and the
 * last connected device (address, name, kind).
 */
object LoraRadio {
    enum class Phase { DISABLED, IDLE, SCANNING, CONNECTING, CONNECTED }

    const val KIND_MESHTASTIC = "MESHTASTIC"
    const val KIND_MESHCORE = "MESHCORE"

    private const val PREFS = "ss_lora_prefs"
    private const val KEY_ENABLED = "lora_enabled"
    private const val KEY_ADDRESS = "lora_device_address"
    private const val KEY_NAME = "lora_device_name"
    private const val KEY_KIND = "lora_device_kind"
    private const val MAX_LOG = 30
    private const val MAX_TEST_TEXT = 240

    data class Device(
        val address: String,
        val name: String,
        val kind: String = KIND_MESHTASTIC
    )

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
    var connectedKind: String = ""
        private set

    @Volatile
    var statusLine: String = "LoRa radio is off."
        private set

    val devices: MutableList<Device> = Collections.synchronizedList(ArrayList())
    val messages: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** Called on the main thread whenever state changes; the LoRa screen re-renders. */
    var onChanged: (() -> Unit)? = null

    /**
     * Optional consumer for a reassembled payload (for example an MLS envelope
     * carried over LoRa). Return true when consumed so the payload is not shown
     * in the LoRa test-message log.
     */
    @Volatile
    var payloadConsumer: ((ByteArray) -> Boolean)? = null

    private var meshtastic: MeshtasticBle? = null
    private var meshcore: MeshCoreBle? = null
    private var appContext: Context? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun savedDevice(context: Context): Device? {
        val p = prefs(context)
        val address = p.getString(KEY_ADDRESS, null) ?: return null
        return Device(
            address,
            p.getString(KEY_NAME, "") ?: "",
            p.getString(KEY_KIND, KIND_MESHTASTIC) ?: KIND_MESHTASTIC
        )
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
            connectedKind = ""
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
            connectedKind = ""
            statusLine = "LoRa radio is off."
            notifyChanged()
        } else {
            refresh(ctx)
            notifyChanged()
        }
    }

    private fun notifyChanged() {
        val callback = onChanged ?: return
        main.post { callback() }
    }

    private fun finishScan() {
        main.post {
            if (phase == Phase.SCANNING) {
                phase = Phase.IDLE
                statusLine = if (devices.isEmpty()) {
                    "No LoRa radio found. Check the radio is on and nearby."
                } else {
                    "Select your LoRa radio below."
                }
                runCatching { meshtastic?.stopScan() }
                runCatching { meshcore?.stopScan() }
                notifyChanged()
            }
        }
    }

    private fun addDevice(address: String, name: String, kind: String) {
        main.post {
            if (devices.none { it.address == address }) devices.add(Device(address, name, kind))
            notifyChanged()
        }
    }

    private fun handleFrame(payload: ByteArray) {
        val complete = reassembler.accept(payload, System.currentTimeMillis()) ?: return
        handlePayload(complete)
    }

    private fun handleConnected(name: String, kind: String) {
        main.post {
            phase = Phase.CONNECTED
            connectedName = name
            connectedKind = kind
            statusLine = "Connected to $name (${if (kind == KIND_MESHCORE) "MeshCore" else "Meshtastic"})."
            appContext?.let { ctx ->
                prefs(ctx).edit()
                    .putString(KEY_NAME, name)
                    .putString(KEY_KIND, kind)
                    .apply()
            }
            notifyChanged()
        }
    }

    private fun handleDisconnected(reason: String) {
        main.post {
            if (phase != Phase.DISABLED) {
                phase = Phase.IDLE
                connectedName = ""
                connectedKind = ""
            }
            statusLine = reason
            notifyChanged()
        }
    }

    private fun handleStatus(message: String) {
        main.post {
            statusLine = message
            notifyChanged()
        }
    }

    private val meshtasticListener = object : MeshtasticBle.Listener {
        override fun onScanResult(address: String, name: String) =
            addDevice(address, name, KIND_MESHTASTIC)

        override fun onScanFinished() = finishScan()
        override fun onConnected(deviceName: String) = handleConnected(deviceName, KIND_MESHTASTIC)
        override fun onDisconnected(reason: String) = handleDisconnected(reason)

        override fun onInbound(packets: List<MeshtasticProto.InboundPacket>) {
            for (packet in packets) {
                if (packet.portnum != MeshtasticProto.PORT_PRIVATE_APP) continue
                handleFrame(packet.payload)
            }
        }

        override fun onStatus(message: String) = handleStatus(message)
    }

    private val meshcoreListener = object : MeshCoreBle.Listener {
        override fun onScanResult(address: String, name: String) =
            addDevice(address, name, KIND_MESHCORE)

        override fun onScanFinished() = finishScan()
        override fun onConnected(deviceName: String) = handleConnected(deviceName, KIND_MESHCORE)
        override fun onDisconnected(reason: String) = handleDisconnected(reason)
        override fun onData(payload: ByteArray) = handleFrame(payload)
        override fun onStatus(message: String) = handleStatus(message)
    }

    private fun ensureBle(context: Context): Pair<MeshtasticBle, MeshCoreBle> {
        appContext = context.applicationContext
        val m = meshtastic ?: MeshtasticBle(context.applicationContext, meshtasticListener).also { meshtastic = it }
        val c = meshcore ?: MeshCoreBle(context.applicationContext, meshcoreListener).also { meshcore = it }
        return m to c
    }

    private fun handlePayload(payload: ByteArray) {
        val consumed = try {
            payloadConsumer?.invoke(payload) ?: false
        } catch (_: Exception) {
            false
        }
        if (consumed) return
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
        val (m, c) = ensureBle(ctx)
        if (!m.isBluetoothReady()) {
            statusLine = "Turn Bluetooth on to scan for the LoRa radio."
            notifyChanged()
            return false
        }
        devices.clear()
        phase = Phase.SCANNING
        statusLine = "Searching for a Meshtastic or MeshCore LoRa radio…"
        notifyChanged()
        val startedM = m.startScan()
        val startedC = c.startScan()
        if (!startedM && !startedC) {
            phase = Phase.IDLE
            notifyChanged()
        }
        return startedM || startedC
    }

    fun stopScan() {
        runCatching { meshtastic?.stopScan() }
        runCatching { meshcore?.stopScan() }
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
        val (m, c) = ensureBle(ctx)
        prefs(ctx).edit()
            .putString(KEY_ADDRESS, device.address)
            .putString(KEY_NAME, device.name)
            .putString(KEY_KIND, device.kind)
            .apply()
        phase = Phase.CONNECTING
        statusLine = "Connecting to ${device.name}…"
        notifyChanged()
        val ok = if (device.kind == KIND_MESHCORE) c.connect(device.address) else m.connect(device.address)
        if (!ok) {
            phase = Phase.IDLE
            notifyChanged()
        }
    }

    fun disconnect() {
        runCatching { meshtastic?.disconnect() }
        runCatching { meshcore?.disconnect() }
        if (phase == Phase.CONNECTED || phase == Phase.CONNECTING) {
            phase = if (appContext?.let { isEnabled(it) } == true) Phase.IDLE else Phase.DISABLED
            connectedName = ""
            connectedKind = ""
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

    /** Sends an opaque payload as Secret Squirrel LoRa frames; false when the radio cannot. */
    fun sendRawPayload(payload: ByteArray): Boolean = sendFrameCount(payload) > 0

    private fun sendFrameCount(payload: ByteArray): Int {
        if (phase != Phase.CONNECTED) return -1
        if (payload.isEmpty() || payload.size > LoraProtocol.MAX_PAYLOAD) return -1
        val msgId = random.nextInt().let { if (it == 0) 1 else it }
        val meshCore = connectedKind == KIND_MESHCORE
        val maxChunk = if (meshCore) MeshCoreProto.MAX_CHUNK else LoraProtocol.MAX_CHUNK
        val frames = try {
            LoraProtocol.fragment(msgId, payload, maxChunk)
        } catch (_: Exception) {
            return -1
        }
        return try {
            if (meshCore) {
                val c = meshcore ?: return -1
                for (frame in frames) c.sendDatagram(frame)
            } else {
                val m = meshtastic ?: return -1
                var packetId = random.nextInt()
                for (frame in frames) {
                    packetId += 1
                    m.writeToRadio(MeshtasticProto.encodeToRadioPacket(frame, packetId))
                }
            }
            frames.size
        } catch (_: Exception) {
            -1
        }
    }

    /** Sends an opaque payload as Secret Squirrel LoRa frames over the connected radio. */
    @Suppress("UNUSED_PARAMETER")
    fun sendPayload(context: Context, payload: ByteArray): String {
        if (phase != Phase.CONNECTED) return "Connect a LoRa radio first."
        if (payload.isEmpty() || payload.size > LoraProtocol.MAX_PAYLOAD) return "Payload is too large for LoRa."
        val frames = sendFrameCount(payload)
        if (frames <= 0) return "Could not send the payload over LoRa."
        return "Sent $frames LoRa packet${if (frames == 1) "" else "s"} (${payload.size} bytes)."
    }

    /** Wipes in-memory LoRa state (messages, devices) when the identity is deleted. */
    fun wipe() {
        runCatching { meshtastic?.disconnect() }
        runCatching { meshcore?.disconnect() }
        meshtastic = null
        meshcore = null
        devices.clear()
        messages.clear()
        phase = Phase.DISABLED
        connectedName = ""
        connectedKind = ""
        statusLine = "LoRa radio is off."
        appContext?.let { prefs(it).edit().clear().apply() }
    }
}
