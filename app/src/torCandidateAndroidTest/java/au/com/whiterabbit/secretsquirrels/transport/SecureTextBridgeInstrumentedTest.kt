package au.com.whiterabbit.secretsquirrels.transport

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SecureTextBridgeInstrumentedTest {
    private val base: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(base.filesDir, "bridge_test_${System.nanoTime()}")
    private val context = object : ContextWrapper(base) {
        override fun getFilesDir(): File {
            dir.mkdirs()
            return dir
        }

        override fun getApplicationContext(): Context = this
    }

    @After
    fun tearDown() {
        runCatching { SecureTextBridge.wipeAll(context) }
        dir.deleteRecursively()
    }

    @Test
    fun candidateBuildLoadsTransportThroughBridgeAndWipesIt() {
        assertTrue("candidate build must expose the Tor secure-text transport", SecureTextBridge.available)
        val handle = "#bridgealpha"
        val token = "c".repeat(64)
        assertTrue(SecureTextBridge.saveToken(context, handle, token))
        assertTrue(SecureTextBridge.hasToken(context, handle))
        val fingerprint = SecureTextBridge.localFingerprint(context, handle)
        assertNotNull(fingerprint)
        assertTrue(Regex("[0-9a-f]{64}").matches(fingerprint!!))
        assertTrue(SecureTextBridge.wipeAll(context))
        assertFalse(SecureTextBridge.hasToken(context, handle))
        assertTrue(dir.walkTopDown().none { it.isFile && it.name.startsWith("ss_secure_text_") })
    }
}
