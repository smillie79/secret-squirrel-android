package au.com.whiterabbit.secretsquirrels

import org.json.JSONObject

/**
 * Verified result of deleting local vault material. Every field reflects a post-delete
 * check, not merely an attempted API call.
 */
data class LocalWipeResult(
    val vaultFilesRemoved: Boolean,
    val mediaRemoved: Boolean,
    val unreadableVaultRemoved: Boolean,
    val unreadableMediaRemoved: Boolean,
    val pinAttemptsRemoved: Boolean,
    val lockPrefsRemoved: Boolean,
    val tempRemoved: Boolean,
    val identityKeyAbsent: Boolean,
    val vaultKeyAbsent: Boolean,
    val pendingMarkerCleared: Boolean,
) {
    val success: Boolean
        get() = vaultFilesRemoved && mediaRemoved && unreadableVaultRemoved &&
            unreadableMediaRemoved && pinAttemptsRemoved && lockPrefsRemoved &&
            tempRemoved && identityKeyAbsent && vaultKeyAbsent && pendingMarkerCleared

    /** Human-readable names of operations whose verification failed. */
    val failedItems: List<String>
        get() = buildList {
            if (!vaultFilesRemoved) add("vault files")
            if (!mediaRemoved) add("media files")
            if (!unreadableVaultRemoved) add("unreadable vault copy")
            if (!unreadableMediaRemoved) add("unreadable media copy")
            if (!pinAttemptsRemoved) add("PIN attempt state")
            if (!lockPrefsRemoved) add("lock preferences")
            if (!tempRemoved) add("temporary captures")
            if (!identityKeyAbsent) add("identity Keystore key")
            if (!vaultKeyAbsent) add("vault Keystore key")
            if (!pendingMarkerCleared) add("cleanup marker")
        }
}

/** Persistent marker written before local deletion so an interrupted wipe resumes at launch. */
data class CleanupPendingRecord(
    val directoryStatus: String,
    val startedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schema", 1)
        .put("reason", "identity_deletion")
        .put("directory_status", directoryStatus)
        .put("started_at", startedAt)

    companion object {
        fun fromJson(o: JSONObject): CleanupPendingRecord = CleanupPendingRecord(
            directoryStatus = o.optString("directory_status", DirectoryRemovalStatus.UNCONFIRMED.name),
            startedAt = o.optLong("started_at", 0L),
        )
    }
}

data class LocalDeletionOutcome(
    val directoryStatus: DirectoryRemovalStatus,
    val wipe: LocalWipeResult,
    /** True when a failed wipe left a persistent marker for retry at next launch. */
    val cleanupPendingSaved: Boolean,
)

object LocalDeletionMessages {
    fun complete(outcome: LocalDeletionOutcome): String {
        val directory = IdentityDeletion.directoryMessage(outcome.directoryStatus)
        if (outcome.wipe.success) {
            return "Local identity deleted and verified: vault, media files, temporary captures and Android Keystore keys are absent. $directory"
        }
        val remaining = outcome.wipe.failedItems.joinToString(", ")
        val retry = if (outcome.cleanupPendingSaved) {
            "Cleanup retry is saved and will run the next time Secret Squirrel starts."
        } else {
            "Automatic cleanup retry could not be saved; clear Secret Squirrel's storage in Android settings or try deleting again."
        }
        return "Local deletion is incomplete. Remaining items: $remaining. $retry $directory"
    }

    fun recovered(outcome: LocalDeletionOutcome): String {
        val directory = IdentityDeletion.directoryMessage(outcome.directoryStatus)
        if (outcome.wipe.success) {
            return "Previous deletion completed. Local identity deleted and verified: vault, media files, temporary captures and Android Keystore keys are absent. $directory"
        }
        val remaining = outcome.wipe.failedItems.joinToString(", ")
        val retry = if (outcome.cleanupPendingSaved) {
            "Cleanup retry remains saved and will run the next time Secret Squirrel starts."
        } else {
            "The cleanup retry marker could not be saved; clear Secret Squirrel's storage in Android settings."
        }
        return "Previous deletion cleanup is still incomplete. Remaining items: $remaining. $retry $directory"
    }

    fun parseDirectoryStatus(name: String?): DirectoryRemovalStatus =
        runCatching { DirectoryRemovalStatus.valueOf(name.orEmpty()) }
            .getOrDefault(DirectoryRemovalStatus.UNCONFIRMED)
}
