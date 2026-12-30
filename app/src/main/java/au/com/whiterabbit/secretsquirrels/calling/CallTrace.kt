package au.com.whiterabbit.secretsquirrels.calling

import android.os.Trace
import au.com.whiterabbit.secretsquirrels.BuildConfig

/** Debug system traces only. No logcat, event payloads, identifiers or files. */
internal inline fun <T> setupTrace(section: String, block: () -> T): T {
    if (!BuildConfig.DEBUG || !Trace.isEnabled()) return block()
    Trace.beginSection(section)
    return try {
        block()
    } finally {
        Trace.endSection()
    }
}
