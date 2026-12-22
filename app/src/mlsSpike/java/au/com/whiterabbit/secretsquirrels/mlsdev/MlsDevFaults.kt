package au.com.whiterabbit.secretsquirrels.mlsdev

/**
 * Development-only crash-injection points for persistence-boundary tests.
 * Never compiled into default/production builds.
 */
enum class MlsDevCrashPoint {
    BEFORE_MLS_STATE_SAVE,
    AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND,
    AFTER_QUEUE_APPEND_BEFORE_TRANSMISSION,
    AFTER_DECRYPT_BEFORE_INBOX_UPDATE,
    AFTER_REMOTE_ACK
}

class MlsDevSimulatedCrash(point: MlsDevCrashPoint) :
    RuntimeException("Simulated crash at $point")

/**
 * One-shot fault injector used by instrumentation tests. [hit] clears the armed
 * point before throwing so recovery paths cannot re-trigger the same crash.
 */
class MlsDevFaults {
    var point: MlsDevCrashPoint? = null

    fun arm(target: MlsDevCrashPoint) {
        point = target
    }

    fun hit(target: MlsDevCrashPoint) {
        if (point == target) {
            point = null
            throw MlsDevSimulatedCrash(target)
        }
    }
}
