package au.com.whiterabbit.secretsquirrels.deletion

import java.util.Locale

/** Result of the directory removal attempt made before local identity destruction. */
enum class DirectoryRemovalStatus {
    NOT_APPLICABLE,
    REMOVED,
    ALREADY_ABSENT,
    UNCONFIRMED,
    UNAVAILABLE,
}

/** How the directory profile should be addressed during identity deletion. */
sealed class DeletionDirectoryTarget {
    /** Unlocked with a known handle and fingerprint, or locked with a Keystore-only fingerprint. */
    data class Remove(val handle: String, val fingerprint: String) : DeletionDirectoryTarget()

    /** No identity had been created, so no directory row exists. */
    object NeverRegistered : DeletionDirectoryTarget()

    /** A locked vault exists but its Keystore identity key or fingerprint is unavailable. */
    object CannotConfirm : DeletionDirectoryTarget()
}

object IdentityDeletion {
    /**
     * Resolve the removal target without decrypting a locked vault. When the vault is
     * locked the handle is unknown, so removal uses the Keystore fingerprint and the
     * server's key-only unregister path; local key destruction happens only after the
     * removal attempt or its timeout.
     */
    fun targetFor(
        sessionUnlocked: Boolean,
        hasIdentity: Boolean,
        handle: String,
        fingerprint: String,
        keystoreFingerprint: String?,
        keystoreHasKey: Boolean,
    ): DeletionDirectoryTarget {
        val cleanHandle = handle.trim().lowercase(Locale.US)
        val cleanFingerprint = fingerprint.trim().lowercase(Locale.US)
        if (sessionUnlocked) {
            if (!hasIdentity) return DeletionDirectoryTarget.NeverRegistered
            if (cleanHandle.isNotBlank() && cleanFingerprint.isNotBlank()) {
                return DeletionDirectoryTarget.Remove(cleanHandle, cleanFingerprint)
            }
        }
        val keyFingerprint = keystoreFingerprint?.trim()?.lowercase(Locale.US).orEmpty()
        if (keystoreHasKey && keyFingerprint.isNotBlank()) {
            // Locked vault: the handle is encrypted, but the Keystore identity key can
            // still authenticate key-only directory removal.
            return DeletionDirectoryTarget.Remove("", keyFingerprint)
        }
        return DeletionDirectoryTarget.CannotConfirm
    }

    fun directoryMessage(status: DirectoryRemovalStatus): String = when (status) {
        DirectoryRemovalStatus.REMOVED ->
            "Directory removal confirmed — the directory entry was removed."
        DirectoryRemovalStatus.ALREADY_ABSENT ->
            "Directory removal confirmed — the directory entry was already absent."
        DirectoryRemovalStatus.UNCONFIRMED ->
            "Directory removal is unconfirmed — if the directory was not reached, the profile expires automatically within 90 days."
        DirectoryRemovalStatus.UNAVAILABLE ->
            "The directory service was unavailable, so directory removal was not confirmed; any remaining profile expires automatically within 90 days."
        DirectoryRemovalStatus.NOT_APPLICABLE ->
            "No directory profile was registered."
    }

    fun message(status: DirectoryRemovalStatus): String =
        "Local identity deleted. " + directoryMessage(status)
}
