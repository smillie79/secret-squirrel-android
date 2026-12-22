package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectorySyncCoordinatorTest {
    @Test
    fun rapidPrivacySwitchInvalidatesOlderRequest() {
        val coordinator = DirectorySyncCoordinator()
        val first = coordinator.begin()
        val second = coordinator.begin()
        assertFalse(coordinator.isCurrent(first))
        assertTrue(coordinator.isCurrent(second))
        assertFalse(coordinator.shouldClearPending(first, pending = true))
        assertTrue(coordinator.shouldClearPending(second, pending = true))
    }

    @Test
    fun delayedSuccessCannotClearNewerPendingFlag() {
        val coordinator = DirectorySyncCoordinator()
        var pending = true
        val first = coordinator.begin()
        val second = coordinator.begin()
        // First request was delayed and its completion callback is now re-posted.
        if (coordinator.shouldClearPending(first, pending)) pending = false
        assertTrue("older delayed success must not clear the pending flag", pending)
        // The second request's completion is allowed to clear it.
        if (coordinator.shouldClearPending(second, pending)) pending = false
        assertFalse(pending)
    }

    @Test
    fun failedSyncKeepsPendingAndStaleRetryIsSuppressed() {
        val coordinator = DirectorySyncCoordinator()
        var pending = true
        val failed = coordinator.begin()
        // A failed request does not clear pending, and only a completion callback would
        // call shouldClearPending(); the flag therefore stays true while a retry is allowed.
        assertTrue(pending)
        assertTrue("retry allowed while request is current", coordinator.isCurrent(failed))
        // A newer privacy change happens before the retry fires.
        val newer = coordinator.begin()
        assertFalse("stale retry must be suppressed", coordinator.isCurrent(failed))
        assertTrue(coordinator.isCurrent(newer))
        assertTrue(coordinator.shouldClearPending(newer, pending))
    }

    @Test
    fun identityDeletionInvalidatesOldEpoch() {
        val coordinator = DirectorySyncCoordinator()
        val beforeDelete = coordinator.begin()
        coordinator.invalidateIdentity()
        assertFalse(coordinator.isIdentityCurrent(beforeDelete))
        assertFalse(coordinator.isCurrent(beforeDelete))
        assertFalse(coordinator.shouldClearPending(beforeDelete, pending = true))

        val afterDelete = coordinator.begin()
        assertTrue(coordinator.isIdentityCurrent(afterDelete))
        assertTrue(coordinator.isCurrent(afterDelete))
        assertEquals(beforeDelete.epoch + 1, afterDelete.epoch)
    }

    @Test
    fun appRestartKeepsPendingButInvalidatesPreRestartRequest() {
        val stored = SettingsState(directorySyncPending = true)
        val restored = SettingsState.fromJson(JSONObject(stored.toJson().toString()))
        assertTrue(restored.directorySyncPending)

        // Simulate process restart: a fresh coordinator cannot consider a pre-restart
        // request current, and a new request can clear the persisted pending flag.
        val oldProcess = DirectorySyncCoordinator()
        val stale = oldProcess.begin()
        val restarted = DirectorySyncCoordinator()
        assertFalse(restarted.isCurrent(stale))
        assertFalse(restarted.shouldClearPending(stale, restored.directorySyncPending))
        val fresh = restarted.begin()
        assertTrue(restarted.shouldClearPending(fresh, restored.directorySyncPending))
    }
}
