package au.com.whiterabbit.secretsquirrels.calling

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One step in setting up or ending a call. Sent as an ordinary encrypted message. */
data class CallSignal(
    val step: Step,
    val callId: String,
    /** When it was sent, so a phone that was off does not ring for an old call. */
    val at: Long,
    val video: Boolean = false,
    val sdp: String = "",
    val reason: String = ""
) {
    enum class Step(val code: String) {
        OFFER("offer"), ANSWER("answer"), RESTART("restart"), RESTARTED("restarted"), END("end"),

        /**
         * "My phone is ringing." Sent as a RESTARTED with a reason, because versions before
         * this one ignore that for a call nobody has answered. A code of its own would show
         * up in their chat as a message about updating the app.
         */
        RINGING("restarted")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("k", step.code).put("id", callId).put("at", at).put("v", video)
        .put("s", if (step == Step.RINGING) SdpPack.pack(NO_DETAILS) else if (sdp.isBlank()) "" else SdpPack.pack(sdp))
        .put("r", if (step == Step.RINGING) RINGS else reason)

    companion object {
        private val ID = Regex("[0-9a-f]{32}")
        private const val RINGS = "ringing"
        private const val NO_DETAILS = "v=0"

        fun fromJson(o: JSONObject): CallSignal? {
            val step = Step.entries.firstOrNull { it.code == o.optString("k") } ?: return null
            val id = o.optString("id")
            if (!ID.matches(id)) return null
            if (step == Step.RESTARTED && o.optString("r") == RINGS) {
                return CallSignal(Step.RINGING, id, o.optLong("at"), o.optBoolean("v"))
            }
            val sdp = if (step == Step.END) "" else SdpPack.unpack(o.optString("s")) ?: return null
            return CallSignal(step, id, o.optLong("at"), o.optBoolean("v"), sdp, o.optString("r").take(20))
        }
    }
}

/**
 * Call details are several kilobytes and most of it lists formats we never use. Dropping
 * those and squeezing the rest takes it to about 1.5 KB, small enough for one message.
 */
object SdpPack {
    private const val MAX_SDP = 20_000
    private val RTPMAP = Regex("^a=rtpmap:(\\d+) ([^/]+)/.*")
    private val FMTP = Regex("^a=fmtp:(\\d+) (.*)")
    private val PER_FORMAT = Regex("^a=(?:rtpmap|fmtp|rtcp-fb):(\\d+) .*")
    private val REPAIR = Regex("^apt=(\\d+).*")

    fun pack(sdp: String): String {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(slim(sdp).toByteArray(Charsets.UTF_8))
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(2048)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return Base64.getEncoder().withoutPadding().encodeToString(out.toByteArray())
        } finally {
            deflater.end()
        }
    }

    fun unpack(packed: String): String? {
        val inflater = Inflater(true)
        return try {
            // The spare byte is only needed by raw streams at the very end.
            inflater.setInput(Base64.getDecoder().decode(packed) + 0)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(2048)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(buffer, 0, n)
                if (out.size() > MAX_SDP) return null
            }
            String(out.toByteArray(), Charsets.UTF_8).takeIf { it.startsWith("v=0") }
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    /** Keeps Opus for sound, and VP8 plus one kind of H.264 for pictures. */
    fun slim(sdp: String): String {
        val sections = ArrayList<MutableList<String>>()
        for (line in sdp.split("\r\n", "\n")) {
            if (line.isEmpty()) continue
            if (sections.isEmpty() || line.startsWith("m=")) sections.add(ArrayList())
            sections.last().add(line)
        }
        return sections.joinToString("") { section ->
            slimSection(section).joinToString("") { it + "\r\n" }
        }
    }

    private fun slimSection(section: List<String>): List<String> {
        val header = section.first()
        val isVideo = header.startsWith("m=video")
        if (!isVideo && !header.startsWith("m=audio")) return section
        val names = section.mapNotNull { RTPMAP.matchEntire(it)?.destructured }
            .associate { (format, name) -> format to name.uppercase() }
        val settings = section.mapNotNull { FMTP.matchEntire(it)?.destructured }
            .associate { (format, value) -> format to value }
        val fields = header.split(' ')
        val offered = fields.drop(3)
        val keep = LinkedHashSet<String>()
        if (isVideo) {
            offered.filterTo(keep) { names[it] == "VP8" }
            offered.firstOrNull {
                names[it] == "H264" && "packetization-mode=1" in settings[it].orEmpty() &&
                    "profile-level-id=42e0" in settings[it].orEmpty().lowercase()
            }?.let(keep::add)
            settings.filterTo(LinkedHashMap()) { (_, value) -> REPAIR.matchEntire(value)?.groupValues?.get(1) in keep }
                .keys.let(keep::addAll)
        } else {
            offered.filterTo(keep) { names[it] == "OPUS" }
        }
        if (keep.isEmpty()) return section
        return listOf((fields.take(3) + offered.filter { it in keep }).joinToString(" ")) +
            section.drop(1).filter { line ->
                val format = PER_FORMAT.matchEntire(line)?.groupValues?.get(1)
                format == null || format in keep
            }
    }
}
