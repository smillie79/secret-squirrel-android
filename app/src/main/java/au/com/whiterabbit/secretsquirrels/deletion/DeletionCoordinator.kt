package au.com.whiterabbit.secretsquirrels.deletion

import au.com.whiterabbit.secretsquirrels.identity.IdentityKeyStore
import au.com.whiterabbit.secretsquirrels.transport.DirectoryClient
import au.com.whiterabbit.secretsquirrels.transport.DirectoryUnregisterResult
import au.com.whiterabbit.secretsquirrels.vault.VaultStore
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Result of the storage/directory deletion workflow. UI screens remain in MainActivity;
 * this component owns the crash-safe ordering, directory call, wipe and retry marker
 * semantics so they can be tested independently.
 */
sealed class DeletionRunOutcome {
    abstract val recovered: Boolean

    data class Finished(
        val outcome: LocalDeletionOutcome,
        override val recovered: Boolean,
    ) : DeletionRunOutcome()

    data class Blocked(
        val block: CleanupBlockState,
        override val recovered: Boolean,
    ) : DeletionRunOutcome()
}

/**
 * Coordinates identity deletion off the UI thread:
 * 1. persist the cleanup marker before any network/file/Keystore mutation;
 * 2. attempt directed directory removal with a bounded timeout;
 * 3. wipe and verify local storage/Keystore;
 * 4. retain a committed marker on failure or interruption for startup recovery.
 */
class DeletionCoordinator(
    private val store: VaultStore,
    private val directoryExecutor: Executor,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    suspend fun deleteIdentity(
        sessionUnlocked: Boolean,
        hasIdentity: Boolean,
        handle: String,
        fingerprint: String,
    ): DeletionRunOutcome {
        var removal = DirectoryRemovalStatus.UNCONFIRMED
        var cleanupPendingSaved = false
        var markerSaved = false
        var markerFailure = false
        var completedWipe: LocalWipeResult? = null

        try {
            val prepared = withContext(Dispatchers.IO) {
                val resolved = IdentityDeletion.targetFor(
                    sessionUnlocked = sessionUnlocked,
                    hasIdentity = hasIdentity,
                    handle = handle,
                    fingerprint = fingerprint,
                    keystoreFingerprint = IdentityKeyStore.publicFingerprint(),
                    keystoreHasKey = IdentityKeyStore.hasKey(),
                )
                // Persist deletion intent before touching network, files or keys. If the
                // marker cannot be saved, abort before any deletion so a later startup
                // cannot erase an identity created while cleanup was pending.
                val marked = store.markCleanupPending(DirectoryRemovalStatus.UNCONFIRMED.name)
                resolved to marked
            }
            val target = prepared.first
            markerSaved = prepared.second
            if (!markerSaved) {
                markerFailure = true
            } else {
                removal = when (target) {
                    DeletionDirectoryTarget.NeverRegistered -> DirectoryRemovalStatus.NOT_APPLICABLE
                    DeletionDirectoryTarget.CannotConfirm -> DirectoryRemovalStatus.UNCONFIRMED
                    is DeletionDirectoryTarget.Remove -> withTimeoutOrNull(timeoutMs) {
                        suspendCancellableCoroutine { cont ->
                            // Queue on the single-thread executor so any in-flight
                            // registration and its stale-row cleanup finish first.
                            directoryExecutor.execute {
                                val result = try {
                                    DirectoryClient.unregister(target.handle, target.fingerprint)
                                } catch (_: Exception) {
                                    DirectoryUnregisterResult.UNAVAILABLE
                                }
                                if (cont.isActive) cont.resume(result)
                            }
                        }
                    }?.toRemovalStatus() ?: DirectoryRemovalStatus.UNAVAILABLE
                }
                val local = withContext(Dispatchers.IO) {
                    store.updatePendingCleanup(removal.name)
                    val result = store.wipe()
                    val saved = if (!result.success) {
                        store.markCleanupPending(removal.name) || store.hasPendingCleanup()
                    } else {
                        false
                    }
                    result to saved
                }
                completedWipe = local.first
                cleanupPendingSaved = local.second
            }
        } catch (_: CancellationException) {
            // Complete the fallback below before returning the durable outcome.
        } catch (_: Exception) {
            // Fall through to the cleanup fallback; never abandon an in-progress marker.
        } finally {
            if (completedWipe == null && !markerFailure) {
                val fallback = withContext(NonCancellable + Dispatchers.IO) {
                    val marked = if (markerSaved || store.hasPendingCleanup()) {
                        true
                    } else {
                        store.markCleanupPending(removal.name)
                    }
                    if (!marked) {
                        false to null
                    } else {
                        markerSaved = true
                        val result = store.wipe()
                        cleanupPendingSaved = if (!result.success) {
                            store.markCleanupPending(removal.name) || store.hasPendingCleanup()
                        } else {
                            false
                        }
                        true to result
                    }
                }
                if (!fallback.first) {
                    markerFailure = true
                } else {
                    completedWipe = fallback.second
                }
            }
        }

        val finalWipe = completedWipe
        return when {
            markerFailure || finalWipe == null -> DeletionRunOutcome.Blocked(
                CleanupBlockState(removal, wipe = null, markerSaved = false),
                recovered = false,
            )
            finalWipe.success -> DeletionRunOutcome.Finished(
                LocalDeletionOutcome(removal, finalWipe, cleanupPendingSaved),
                recovered = false,
            )
            else -> DeletionRunOutcome.Blocked(
                CleanupBlockState(removal, finalWipe, cleanupPendingSaved),
                recovered = false,
            )
        }
    }

    suspend fun recoverPendingCleanup(): DeletionRunOutcome {
        var record: CleanupPendingRecord? = null
        var cleanupPendingSaved = true
        var markerFailure = false
        var completedWipe: LocalWipeResult? = null

        try {
            val recovered = withContext(Dispatchers.IO) {
                val found = store.readPendingCleanup()
                val status = found?.directoryStatus ?: DirectoryRemovalStatus.UNCONFIRMED.name
                val result = store.wipe()
                val saved = if (!result.success) {
                    store.markCleanupPending(status) || store.hasPendingCleanup()
                } else {
                    false
                }
                Triple(found, result, saved)
            }
            record = recovered.first
            completedWipe = recovered.second
            cleanupPendingSaved = recovered.third
        } catch (_: CancellationException) {
            // Complete the fallback below before returning the durable outcome.
        } catch (_: Exception) {
            // Fall through to the cleanup fallback.
        } finally {
            if (completedWipe == null) {
                completedWipe = withContext(NonCancellable + Dispatchers.IO) {
                    val found = record ?: store.readPendingCleanup().also { record = it }
                    val status = found?.directoryStatus ?: DirectoryRemovalStatus.UNCONFIRMED.name
                    val marked = store.hasPendingCleanup() || store.markCleanupPending(status)
                    if (!marked) {
                        markerFailure = true
                        null
                    } else {
                        val result = store.wipe()
                        cleanupPendingSaved = if (!result.success) {
                            store.markCleanupPending(status) || store.hasPendingCleanup()
                        } else {
                            false
                        }
                        result
                    }
                }
            }
        }

        val finalRecord = record ?: withContext(NonCancellable + Dispatchers.IO) {
            store.readPendingCleanup()
        }
        val status = LocalDeletionMessages.parseDirectoryStatus(finalRecord?.directoryStatus)
        val finalWipe = completedWipe
        return when {
            markerFailure || finalWipe == null -> DeletionRunOutcome.Blocked(
                CleanupBlockState(status, wipe = null, markerSaved = false),
                recovered = true,
            )
            finalWipe.success -> DeletionRunOutcome.Finished(
                LocalDeletionOutcome(status, finalWipe, cleanupPendingSaved),
                recovered = true,
            )
            else -> DeletionRunOutcome.Blocked(
                CleanupBlockState(status, finalWipe, cleanupPendingSaved),
                recovered = true,
            )
        }
    }

    private fun DirectoryUnregisterResult.toRemovalStatus(): DirectoryRemovalStatus = when (this) {
        DirectoryUnregisterResult.REMOVED -> DirectoryRemovalStatus.REMOVED
        DirectoryUnregisterResult.ALREADY_ABSENT -> DirectoryRemovalStatus.ALREADY_ABSENT
        DirectoryUnregisterResult.UNCONFIRMED -> DirectoryRemovalStatus.UNCONFIRMED
        DirectoryUnregisterResult.UNAVAILABLE -> DirectoryRemovalStatus.UNAVAILABLE
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 6_000L
    }
}
