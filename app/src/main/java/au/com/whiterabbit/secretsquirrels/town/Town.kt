package au.com.whiterabbit.secretsquirrels.town

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * A community's own message box. [key] is the fingerprint of the box's key, read from its QR
 * code, and the only thing the phone trusts when it connects.
 */
data class Town(val name: String, val address: String, val key: String) {
    /** Tells boxes apart in logs of what was sent where, without the address. */
    val id: String get() = key.take(12)

    fun link(): String = PREFIX + "name=" + encode(name) + "&at=" + encode(address) + "&key=" + key

    companion object {
        private const val PREFIX = "ss://town?"
        private val KEY = Regex("[A-Za-z0-9_-]{43}")
        private val ADDRESS = Regex("([0-9]{1,3}(?:\\.[0-9]{1,3}){3}):([0-9]{2,5})")

        private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        fun isLink(text: String): Boolean = text.trim().startsWith(PREFIX, ignoreCase = true)

        /** Null unless it is a whole, sensible code for a box on a local network. */
        fun parse(text: String): Town? {
            if (!isLink(text)) return null
            val fields = HashMap<String, String>()
            for (part in text.trim().substringAfter('?').split('&')) {
                val at = part.indexOf('=')
                if (at <= 0) return null
                val value = runCatching { URLDecoder.decode(part.substring(at + 1), "UTF-8") }.getOrNull() ?: return null
                if (fields.put(part.substring(0, at), value) != null) return null
            }
            val name = fields["name"].orEmpty().filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim()
            val address = fields["at"].orEmpty()
            val key = fields["key"].orEmpty()
            val sound = name.isNotEmpty() && name.length <= 40 && KEY.matches(key) && isLocal(address) &&
                runCatching { Base64.getUrlDecoder().decode(key).size == 32 }.getOrDefault(false)
            return if (sound) Town(name, address, key) else null
        }

        /**
         * Local addresses only. A code that pointed out onto the internet would quietly hand
         * somebody a list of who this phone writes to.
         */
        fun isLocal(address: String): Boolean {
            val match = ADDRESS.matchEntire(address) ?: return false
            val numbers = match.groupValues[1].split('.').map { it.toInt() }
            if (numbers.any { it > 255 } || match.groupValues[2].toInt() !in 1..65535) return false
            val (a, b) = numbers
            return a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31
        }
    }
}
