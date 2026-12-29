package au.com.whiterabbit.secretsquirrels.transport

/**
 * Decides whether the app may connect directly. Any doubt counts as "Tor is on": if Tor is
 * missing from a build that should have it, or the choice could not be read or saved, new
 * connections wait. Kept apart from Android so it can be tested.
 */
internal class TorGate(private val expected: Boolean, private val present: Boolean) {
    /** This build should have Tor and does not. */
    val missing: Boolean get() = expected && !present

    /** True from the moment a choice is made until it is known to be saved. */
    @Volatile
    var saveFailed = false
        private set

    fun isOn(readChoice: () -> Boolean): Boolean = when {
        saveFailed -> true
        !present -> missing
        else -> runCatching(readChoice).getOrDefault(true)
    }

    fun save(write: () -> Boolean): Boolean {
        saveFailed = true
        val saved = present && runCatching(write).getOrDefault(false)
        saveFailed = !saved
        return saved
    }

    /** 0 means nothing may be sent. */
    fun port(readPort: () -> Int): Int =
        if (saveFailed || !present) 0 else runCatching(readPort).getOrDefault(0)
}
