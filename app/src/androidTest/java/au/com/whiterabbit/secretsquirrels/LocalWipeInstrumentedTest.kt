package au.com.whiterabbit.secretsquirrels
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*

import au.com.whiterabbit.secretsquirrels.deletion.CleanupPendingRecord
import au.com.whiterabbit.secretsquirrels.deletion.DirectoryRemovalStatus
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class LocalWipeInstrumentedTest {
    private lateinit var context: android.content.Context
    private lateinit var store: VaultStore

    @Before
    fun setUp() {
        VaultStore.failNextWipeForTest = false
        VaultStore.failNextMarkerWriteForTest = false
        context = InstrumentationRegistry.getInstrumentation().targetContext
        store = VaultStore(context)
        store.wipe()
        IdentityKeyStore.deleteKey()
    }

    @After
    fun tearDown() {
        VaultStore.failNextWipeForTest = false
        VaultStore.failNextMarkerWriteForTest = false
        store.wipe()
        IdentityKeyStore.deleteKey()
    }

    private fun visibleTexts(activity: MainActivity): List<String> {
        val texts = mutableListOf<String>()
        fun walk(view: View?) {
            if (view == null) return
            if (view is TextView) {
                val value = view.text?.toString().orEmpty()
                if (value.isNotBlank()) texts.add(value)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(activity.window.decorView)
        return texts
    }

    private fun waitForScreen(
        scenario: ActivityScenario<MainActivity>,
        predicate: (List<String>) -> Boolean,
    ): List<String> {
        val deadline = System.currentTimeMillis() + 10_000L
        var snapshot: List<String> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            scenario.onActivity { snapshot = visibleTexts(it) }
            if (predicate(snapshot)) return snapshot
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for screen. Visible text: $snapshot")
    }

    private fun clickText(scenario: ActivityScenario<MainActivity>, label: String) {
        scenario.onActivity { activity ->
            fun find(view: View?): View? {
                if (view == null) return null
                if (view is TextView && view.text?.toString() == label && view.hasOnClickListeners()) {
                    return view
                }
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        val match = find(view.getChildAt(index))
                        if (match != null) return match
                    }
                }
                return null
            }
            val button = find(activity.window.decorView)
            assertTrue("button '$label' not found", button != null)
            button!!.performClick()
        }
    }

    private fun prepareSensitiveState() {
        IdentityKeyStore.createFresh()
        store.save(VaultData())
        store.saveMedia(byteArrayOf(1, 2, 3, 4))
        store.saveMedia(byteArrayOf(5, 6, 7, 8))
        store.setWipeAfterFailures(5)
        store.recordPinFailure(1_000L)
        val capture = File(context.cacheDir, "ss_capture").apply { mkdirs() }
        File(capture, "capture.jpg").writeBytes(byteArrayOf(9, 9, 9))
        File(context.cacheDir, "ss_tmp_pending").writeBytes(byteArrayOf(7, 7))
        assertTrue(File(context.filesDir, "ss_vault.bin").exists())
        assertTrue(File(context.filesDir, "ss_media").exists())
        assertTrue(IdentityKeyStore.hasKey())
        assertTrue(keystore().containsAlias("ss_vault_key"))
    }

    private fun keystore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Test
    fun wipeRemovesFilesAndKeysAndReportsVerifiedSuccess() {
        prepareSensitiveState()
        assertTrue(store.markCleanupPending(DirectoryRemovalStatus.UNCONFIRMED.name))

        val result = store.wipe()

        assertTrue("wipe failed: ${result.failedItems}", result.success)
        assertTrue(result.failedItems.isEmpty())
        assertFalse(File(context.filesDir, "ss_vault.bin").exists())
        assertFalse(File(context.filesDir, "ss_vault.bin.bak").exists())
        assertFalse(File(context.filesDir, "ss_vault.bin.new").exists())
        assertFalse(File(context.filesDir, "ss_media").exists())
        assertFalse(File(context.filesDir, "ss_pin_attempts.json").exists())
        assertFalse(File(context.filesDir, "ss_lock_prefs.json").exists())
        assertFalse(File(context.filesDir, "ss_cleanup_pending.json").exists())
        assertFalse(File(context.cacheDir, "ss_capture").exists())
        assertFalse(File(context.cacheDir, "ss_tmp_pending").exists())
        assertFalse(IdentityKeyStore.hasKey())
        assertFalse(keystore().containsAlias("ss_identity_key"))
        assertFalse(keystore().containsAlias("ss_vault_key"))
        assertFalse(store.hasPendingCleanup())
    }

    @Test
    fun pendingCleanupSurvivesAndRecoveryCompletesWipe() {
        prepareSensitiveState()
        assertTrue(store.markCleanupPending(DirectoryRemovalStatus.REMOVED.name))

        // Simulate a process restart that must recover from the persistent marker.
        val restarted = VaultStore(context)
        assertTrue(restarted.hasPendingCleanup())
        val record = restarted.readPendingCleanup()
        assertEquals(DirectoryRemovalStatus.REMOVED.name, record?.directoryStatus)

        val result = restarted.wipe()

        assertTrue("recovery wipe failed: ${result.failedItems}", result.success)
        assertFalse(restarted.hasPendingCleanup())
        assertFalse(restarted.readPendingCleanup() != null)
        assertFalse(File(context.filesDir, "ss_vault.bin").exists())
        assertFalse(File(context.filesDir, "ss_media").exists())
        assertFalse(IdentityKeyStore.hasKey())
        assertFalse(keystore().containsAlias("ss_vault_key"))
    }

    @Test
    fun activityStartupRecoversPendingCleanupBeforeOpeningVault() {
        prepareSensitiveState()
        assertTrue(store.markCleanupPending(DirectoryRemovalStatus.UNCONFIRMED.name))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val deadline = System.currentTimeMillis() + 10_000L
            var recovered = false
            while (System.currentTimeMillis() < deadline && !recovered) {
                scenario.onActivity { activity ->
                    recovered = !activity.isFinishing && !store.hasPendingCleanup()
                }
                if (!recovered) Thread.sleep(100)
            }
            assertTrue("activity did not finish pending cleanup", recovered)
            assertFalse(IdentityKeyStore.hasKey())
            assertFalse(File(context.filesDir, "ss_vault.bin").exists())
            assertFalse(File(context.filesDir, "ss_media").exists())
            assertFalse(keystore().containsAlias("ss_vault_key"))
        }
    }

    @Test
    fun failedCleanupBlocksOnboardingAndRestartPreservesNewIdentity() {
        prepareSensitiveState()
        assertTrue(store.markCleanupPending(DirectoryRemovalStatus.UNCONFIRMED.name))
        VaultStore.failNextWipeForTest = true

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val blocked = waitForScreen(scenario) { texts ->
                texts.any { it == "Deletion incomplete" } &&
                    texts.any { it == "Retry cleanup" } &&
                    texts.any { it.contains("New identity creation is blocked") }
            }
            assertFalse(
                "onboarding must stay blocked while cleanup is pending",
                blocked.any { it == "Get started" || it == "I have an invite" },
            )
            assertTrue("failed wipe should have left the old vault intact", File(context.filesDir, "ss_vault.bin").exists())
            assertTrue(store.hasPendingCleanup())
        }

        // Restart while the marker is pending: recovery completes before onboarding opens.
        ActivityScenario.launch(MainActivity::class.java).use { recovered ->
            waitForScreen(recovered) { texts ->
                texts.any { it == "Get started" } && !store.hasPendingCleanup()
            }
            assertFalse(store.hasPendingCleanup())
            assertFalse(File(context.filesDir, "ss_vault.bin").exists())
            assertFalse(File(context.filesDir, "ss_media").exists())
            assertFalse(IdentityKeyStore.hasKey())
            assertFalse(keystore().containsAlias("ss_vault_key"))
        }

        // Simulate creating a new identity after cleanup, then restart the activity.
        val newFingerprint = IdentityKeyStore.createFresh()
        val newStore = VaultStore(context)
        newStore.save(
            VaultData(
                identity = Identity(
                    handle = "#newidentity",
                    displayName = "New identity",
                    fingerprint = newFingerprint,
                )
            )
        )
        ActivityScenario.launch(MainActivity::class.java).use { restarted ->
            waitForScreen(restarted) { texts -> texts.none { it.contains("Deletion") } }
            restarted.onActivity { assertFalse(it.isFinishing) }
            assertFalse(newStore.hasPendingCleanup())
        }
        val opened = VaultStore(context).open()
        assertTrue("new identity vault must survive restart", opened is VaultStore.OpenResult.Ready)
        assertEquals(
            "#newidentity",
            (opened as VaultStore.OpenResult.Ready).data.identity.handle,
        )
        assertTrue(IdentityKeyStore.hasKey())
    }

    @Test
    fun markerPersistenceFailureBlocksAndRetryCompletes() {
        prepareSensitiveState()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForScreen(scenario) { texts -> texts.any { it == "Get started" } }
            VaultStore.failNextMarkerWriteForTest = true
            scenario.onActivity { activity -> activity.beginIdentityDeletion { } }

            val blocked = waitForScreen(scenario) { texts ->
                texts.any { it == "Deletion could not start" } &&
                    texts.any { it == "Retry cleanup" } &&
                    texts.any { it.contains("cleanup marker could not be saved") } &&
                    texts.any { it.contains("New identity creation is blocked") }
            }
            assertFalse(
                "onboarding must stay blocked when the cleanup marker cannot be persisted",
                blocked.any { it == "Get started" || it == "I have an invite" },
            )
            assertTrue("local data must be untouched when marker persistence fails", File(context.filesDir, "ss_vault.bin").exists())
            assertFalse(store.hasPendingCleanup())

            clickText(scenario, "Retry cleanup")
            waitForScreen(scenario) { texts ->
                texts.any { it == "Get started" } && !store.hasPendingCleanup()
            }
            assertFalse(File(context.filesDir, "ss_vault.bin").exists())
            assertFalse(File(context.filesDir, "ss_media").exists())
            assertFalse(IdentityKeyStore.hasKey())
            assertFalse(keystore().containsAlias("ss_vault_key"))
        }
    }

    private fun markerFile(suffix: String = ""): File =
        File(context.filesDir, "ss_cleanup_pending.json$suffix")

    private fun writeMarker(suffix: String, status: DirectoryRemovalStatus) {
        markerFile(suffix).writeText(
            CleanupPendingRecord(status.name, 123456L).toJson().toString()
        )
    }

    @Test
    fun loneNewMarkerIsUncommittedAndDoesNotWipeVault() {
        prepareSensitiveState()
        writeMarker(".new", DirectoryRemovalStatus.UNCONFIRMED)

        val restarted = VaultStore(context)
        assertFalse("a lone .new sidecar is not a committed deletion marker", restarted.hasPendingCleanup())
        assertTrue("readPendingCleanup must ignore uncommitted .new", restarted.readPendingCleanup() == null)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForScreen(scenario) { texts -> texts.any { it == "Get started" } }
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline && markerFile(".new").exists()) {
                Thread.sleep(100)
            }
            assertFalse("stale .new marker should be removed on startup", markerFile(".new").exists())
            scenario.onActivity { assertFalse(it.isFinishing) }
        }
        assertTrue("old vault must survive an uncommitted marker write", File(context.filesDir, "ss_vault.bin").exists())
        assertTrue(File(context.filesDir, "ss_media").exists())
        assertTrue(IdentityKeyStore.hasKey())
        assertTrue(keystore().containsAlias("ss_vault_key"))
    }

    @Test
    fun backupMarkerRecoversASWipe() {
        prepareSensitiveState()
        writeMarker(".bak", DirectoryRemovalStatus.REMOVED)

        val restarted = VaultStore(context)
        assertTrue("AtomicFile .bak represents a committed marker", restarted.hasPendingCleanup())
        assertEquals(
            DirectoryRemovalStatus.REMOVED.name,
            restarted.readPendingCleanup()?.directoryStatus,
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForScreen(scenario) { texts ->
                texts.any { it == "Get started" } && !store.hasPendingCleanup()
            }
        }
        assertFalse(markerFile().exists())
        assertFalse(markerFile(".bak").exists())
        assertFalse(markerFile(".new").exists())
        assertFalse(File(context.filesDir, "ss_vault.bin").exists())
        assertFalse(File(context.filesDir, "ss_media").exists())
        assertFalse(IdentityKeyStore.hasKey())
        assertFalse(keystore().containsAlias("ss_vault_key"))
    }

    @Test
    fun baseMarkerWinsOverNewSidecarAndWipeClearsAllMarkerFiles() {
        prepareSensitiveState()
        writeMarker("", DirectoryRemovalStatus.REMOVED)
        writeMarker(".new", DirectoryRemovalStatus.UNAVAILABLE)

        val restarted = VaultStore(context)
        assertTrue(restarted.hasPendingCleanup())
        assertEquals(
            "the committed base marker must win over an uncommitted .new sidecar",
            DirectoryRemovalStatus.REMOVED.name,
            restarted.readPendingCleanup()?.directoryStatus,
        )
        val result = restarted.wipe()
        assertTrue("wipe failed: ${result.failedItems}", result.success)
        assertFalse(markerFile().exists())
        assertFalse(markerFile(".bak").exists())
        assertFalse(markerFile(".new").exists())
        assertFalse(File(context.filesDir, "ss_vault.bin").exists())
        assertFalse(File(context.filesDir, "ss_media").exists())
        assertFalse(IdentityKeyStore.hasKey())
        assertFalse(keystore().containsAlias("ss_vault_key"))
    }

    @Test
    fun cleanupUncommittedMarkerPreservesCommittedBase() {
        prepareSensitiveState()
        writeMarker("", DirectoryRemovalStatus.REMOVED)
        writeMarker(".new", DirectoryRemovalStatus.UNAVAILABLE)

        assertTrue(store.cleanupUncommittedCleanupMarker())
        assertFalse(markerFile(".new").exists())
        assertTrue(markerFile().exists())
        assertTrue(store.hasPendingCleanup())
        assertEquals(
            DirectoryRemovalStatus.REMOVED.name,
            store.readPendingCleanup()?.directoryStatus,
        )
    }
}
