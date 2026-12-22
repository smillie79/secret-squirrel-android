package au.com.whiterabbit.secretsquirrels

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
        context = InstrumentationRegistry.getInstrumentation().targetContext
        store = VaultStore(context)
        store.wipe()
        IdentityKeyStore.deleteKey()
    }

    @After
    fun tearDown() {
        store.wipe()
        IdentityKeyStore.deleteKey()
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
}
