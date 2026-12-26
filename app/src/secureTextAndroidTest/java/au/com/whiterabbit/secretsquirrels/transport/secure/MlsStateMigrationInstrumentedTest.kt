package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import au.com.whiterabbit.secretsquirrels.mls.MlsFfiClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

private class MigrationTestContext(base: Context, private val dir: File) : ContextWrapper(base) {
    override fun getFilesDir(): File {
        dir.mkdirs()
        return dir
    }

    override fun getApplicationContext(): Context = this

    override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
}

/**
 * Stage B (0.4.1) migration tests on a real device/emulator: a 0.4.0-style
 * Keystore-sealed state blob becomes a SQLCipher database + wrapped key, the
 * legacy blob is deleted, and the migrated identity reopens and wipes cleanly.
 */
@RunWith(AndroidJUnit4::class)
class MlsStateMigrationInstrumentedTest {
    private val baseContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val suffix = System.nanoTime().toString()
    private val rootDir = File(baseContext.filesDir, "ss_migration_test_$suffix")
    private val context = MigrationTestContext(baseContext, rootDir)
    private val handle = "#migrate$suffix"
    private val keyAlias = "ss_migration_test_key_$suffix"

    private fun legacyStateFile() =
        File(context.filesDir, MlsStateStore.DEFAULT_FILE_NAME)

    private fun databaseFile() =
        File(context.filesDir, MlsStateStore.databaseFileName(MlsStateStore.DEFAULT_FILE_NAME))

    private fun keyFile() =
        File(context.filesDir, MlsStateStore.keyFileName(MlsStateStore.DEFAULT_FILE_NAME))

    private fun writeLegacyBlob(): String {
        val legacy = MlsFfiClient(handle)
        try {
            val fingerprint = legacy.identity().fingerprint
            val plain = legacy.exportState()
            val keystore = MlsKeystore(keyAlias)
            val aad = "ss-secure-text-state-v1:$handle".toByteArray(Charsets.UTF_8)
            val sealed = keystore.seal(plain, aad)
            plain.fill(0)
            legacyStateFile().writeBytes(sealed)
            return fingerprint
        } finally {
            legacy.close()
        }
    }

    @Before
    fun setUp() {
        rootDir.deleteRecursively()
        rootDir.mkdirs()
        MlsKeystore(keyAlias).deleteKey()
    }

    @After
    fun tearDown() {
        runCatching {
            MlsMessaging.wipeIdentity(
                context = context,
                handle = handle,
                keyAlias = keyAlias
            )
        }
        runCatching { MlsKeystore(keyAlias).deleteKey() }
        rootDir.deleteRecursively()
    }

    @Test
    fun legacy040SealedBlobMigratesToSqlCipherAndSurvivesReopen() {
        val fingerprint = writeLegacyBlob()
        val store = MlsStateStore(context, handle, keyAlias = keyAlias)
        assertTrue(store.legacyExists())
        assertFalse(store.hasDatabase())

        val migrated = store.loadOrCreate()
        try {
            assertEquals(fingerprint, migrated.identity().fingerprint)
            assertEquals(handle, migrated.identity().handle)
        } finally {
            migrated.close()
        }

        assertTrue("SQLCipher database was not created", store.hasDatabase())
        assertTrue("database file missing", databaseFile().isFile)
        assertTrue("wrapped key file missing", keyFile().isFile)
        assertFalse("legacy sealed blob must be deleted", legacyStateFile().exists())
        assertTrue(store.remainingFiles().none { it.name.endsWith(".journal") })

        // The database is encrypted at rest: the handle must not appear in it.
        val rawDb = databaseFile().readBytes()
        val handleBytes = handle.toByteArray(Charsets.UTF_8)
        assertFalse(
            "encrypted database leaked handle plaintext",
            rawDb.containsSubsequence(handleBytes)
        )
        val rawKey = keyFile().readBytes()
        assertFalse(
            "wrapped key file leaked handle plaintext",
            rawKey.containsSubsequence(handleBytes)
        )

        // A fresh store instance reopens the same identity through ffi_open_engine.
        val reopened = MlsStateStore(context, handle, keyAlias = keyAlias).loadOrCreate()
        try {
            assertEquals(fingerprint, reopened.identity().fingerprint)
            assertEquals(handle, reopened.identity().handle)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun freshIdentityUsesSqlCipherAndFailsClosedIfDatabaseDisappears() {
        val store = MlsStateStore(context, handle, keyAlias = keyAlias)
        assertFalse(store.hasDatabase())
        assertFalse(store.legacyExists())

        val first = store.loadOrCreate()
        val fingerprint = first.identity().fingerprint
        first.close()

        assertTrue(store.hasDatabase())
        assertTrue(databaseFile().isFile)
        assertTrue(keyFile().isFile)
        assertTrue(store.remainingFiles().contains(databaseFile()))
        assertTrue(store.remainingFiles().contains(keyFile()))

        val reopened = store.loadOrCreate()
        try {
            assertEquals(fingerprint, reopened.identity().fingerprint)
        } finally {
            reopened.close()
        }

        // Deleting the database while the wrapped key / Keystore key remain must
        // fail closed, not quietly mint a new identity.
        assertTrue(databaseFile().delete())
        try {
            store.loadOrCreate()
            fail("missing database with key material must fail closed")
        } catch (_: MlsStateMissingException) {
            // expected
        }

        MlsMessaging.wipeIdentity(context, handle, keyAlias = keyAlias)
        assertTrue(store.remainingFiles().isEmpty())
        assertFalse(MlsKeystore(keyAlias).hasKey())
    }
}

private fun ByteArray.containsSubsequence(needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > size) return false
    outer@ for (start in 0..(size - needle.size)) {
        for (index in needle.indices) {
            if (this[start + index] != needle[index]) continue@outer
        }
        return true
    }
    return false
}
