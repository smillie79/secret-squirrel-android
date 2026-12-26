package au.com.whiterabbit.secretsquirrels.messaging

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SecureSyncConfigStoreInstrumentedTest {
    private val base: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(base.filesDir, "sync_config_test_${System.nanoTime()}")
    private val context = object : ContextWrapper(base) {
        override fun getFilesDir(): File {
            dir.mkdirs()
            return dir
        }

        override fun getApplicationContext(): Context = this
    }

    @Before
    fun setUp() {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @After
    fun tearDown() {
        SecureSyncConfigStore.deleteAll(context)
        dir.deleteRecursively()
    }

    @Test
    fun sealedConfigRoundTripsAndDeleteRemovesFileKeyAndSidecars() {
        val config = SecureSyncConfig(
            handle = "#configalpha",
            readReceipts = true,
            peers = listOf("#configpeer" to "a".repeat(64)),
            muted = listOf("#configpeer", "group:" + "ab".repeat(32))
        )
        assertTrue(SecureSyncConfigStore.save(context, config))
        val file = File(dir, SecureSyncConfigStore.FILE_NAME)
        assertTrue(file.isFile)
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse("config leaked handle", raw.contains("#configalpha"))
        assertFalse("config leaked peer", raw.contains("#configpeer"))
        assertEquals(config, SecureSyncConfigStore.load(context))

        val notified = "e".repeat(64)
        SecureSyncConfigStore.markNotified(context, listOf(notified))
        assertEquals(setOf(notified), SecureSyncConfigStore.notifiedIds(context))

        File(file.path + ".bak").writeText("stale")
        assertTrue(SecureSyncConfigStore.deleteAll(context))
        assertFalse(file.exists())
        assertFalse(File(file.path + ".bak").exists())
        assertFalse(File(file.path + ".new").exists())
        assertNull(SecureSyncConfigStore.load(context))
        assertTrue(SecureSyncConfigStore.notifiedIds(context).isEmpty())
    }
}
