package au.com.whiterabbit.secretsquirrels.mlsdev

import java.io.IOException

/**
 * Development-only crash-injection points for persistence-boundary tests.
 * Never compiled into default/production builds.
 */
enum class MlsDevCrashPoint {
    BEFORE_MLS_STATE_SAVE,
    AFTER_MLS_SAVE_BEFORE_QUEUE_APPEND,
    AFTER_QUEUE_APPEND_BEFORE_TRANSMISSION,
    AFTER_DECRYPT_BEFORE_INBOX_UPDATE,
    AFTER_REMOTE_ACK,
    RECOVERY_AFTER_STATE_WRITE,
    RECOVERY_AFTER_OUTBOX_WRITE,
    RECOVERY_AFTER_INBOX_WRITE,
    RECOVERY_BEFORE_JOURNAL_CLEAR,
    WIPE_AFTER_JOURNAL_DELETE,
    WIPE_AFTER_DATA_FILES_DELETE,
    WIPE_AFTER_KEY_DELETE
}

/** Simulated local storage failures (for example ENOSPC) at commit boundaries. */
enum class MlsDevStoragePoint {
    COMMIT_JOURNAL_WRITE,
    COMMIT_STATE_WRITE,
    COMMIT_OUTBOX_WRITE,
    COMMIT_INBOX_WRITE,
    COMMIT_MESSAGES_WRITE,
    COMMIT_JOURNAL_CLEAR
}

class MlsDevSimulatedCrash(point: MlsDevCrashPoint) :
    RuntimeException("Simulated crash at $point")

class MlsDevSimulatedStorageFailure(point: MlsDevStoragePoint) :
    IOException("Simulated storage failure at $point")

class MlsDevSimulatedReceiptEncryptionFailure :
    RuntimeException("Simulated receipt encryption failure")

/**
 * One-shot fault injector used by instrumentation tests. [hit]/[hitStorage]
 * clear the armed point before throwing so recovery paths cannot re-trigger
 * the same fault.
 */
class MlsDevFaults {
    private var crashPoint: MlsDevCrashPoint? = null
    private var storagePoint: MlsDevStoragePoint? = null
    private var receiptEncryptionFailure = false

    fun arm(target: MlsDevCrashPoint) {
        crashPoint = target
    }

    fun armStorage(target: MlsDevStoragePoint) {
        storagePoint = target
    }

    fun armReceiptEncryptionFailure() {
        receiptEncryptionFailure = true
    }

    fun clear() {
        crashPoint = null
        storagePoint = null
        receiptEncryptionFailure = false
    }

    fun hit(target: MlsDevCrashPoint) {
        if (crashPoint == target) {
            crashPoint = null
            throw MlsDevSimulatedCrash(target)
        }
    }

    fun hitStorage(target: MlsDevStoragePoint) {
        if (storagePoint == target) {
            storagePoint = null
            throw MlsDevSimulatedStorageFailure(target)
        }
    }

    fun hitReceiptEncryptionFailure() {
        if (receiptEncryptionFailure) {
            receiptEncryptionFailure = false
            throw MlsDevSimulatedReceiptEncryptionFailure()
        }
    }
}
