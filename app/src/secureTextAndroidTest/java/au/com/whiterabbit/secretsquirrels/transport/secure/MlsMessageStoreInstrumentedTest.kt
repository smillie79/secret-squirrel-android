package au.com.whiterabbit.secretsquirrels.transport.secure

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MlsMessageStoreInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val suffix = System.nanoTime().toString()
    private val alias = "ss_secure_text_store_test_$suffix"
    private val fileName = "securetest_$suffix.db"
    private val handle = "#storetest"
    private val keystore = MlsKeystore(alias)
    private val store = MlsMessageStore(context, handle, fileName, keystore)
    private val dbFile = File(context.filesDir, fileName)

    @After
    fun tearDown() {
        store.deleteFiles()
        listOf("", "-journal", "-wal", "-shm").forEach {
            File(dbFile.path + it).delete()
        }
        keystore.deleteKey()
    }

    @Test
    fun encryptedRowsRoundTripFailClosedAndNeverStorePlaintextOnDisk() {
        val canary = "SS-STORE-CANARY-7b3d"
        val peer = "#storepeer"
        val first = MlsMessageRecord(
            envelopeId = "a".repeat(64),
            direction = MlsMessageDirection.OUTBOUND,
            peer = peer,
            route = "INTERNET",
            state = MlsDeliveryState.QUEUED,
            plaintext = canary.toByteArray()
        )
        val second = MlsMessageRecord(
            envelopeId = "b".repeat(64),
            direction = MlsMessageDirection.INBOUND,
            peer = peer,
            route = "INTERNET",
            state = MlsDeliveryState.DELIVERED,
            relayId = "0123456789abcdef0123456789abcdef",
            plaintext = "second $canary".toByteArray()
        )
        val lora = MlsMessageRecord(
            envelopeId = "c".repeat(64),
            direction = MlsMessageDirection.OUTBOUND,
            peer = peer,
            route = "LORA",
            state = MlsDeliveryState.LORA_SENT,
            plaintext = "lora $canary".toByteArray(),
            lastAttemptMs = 1_700_000_000_000L
        )
        store.save(1L, listOf(first, second, lora))
        assertTrue(dbFile.isFile)
        val raw = String(dbFile.readBytes(), Charsets.ISO_8859_1)
        assertFalse("database leaked plaintext", raw.contains(canary))
        assertFalse("database leaked handle", raw.contains(handle))
        assertFalse("database leaked peer", raw.contains(peer))
        assertFalse("database leaked record field", raw.contains("plaintext_b64"))

        val loaded = store.load(1L)
        assertEquals(3, loaded.size)
        assertEquals(first.envelopeId, loaded[0].envelopeId)
        assertEquals(MlsDeliveryState.QUEUED, loaded[0].state)
        assertArrayEquals(canary.toByteArray(), loaded[0].plaintext)
        assertEquals(second.envelopeId, loaded[1].envelopeId)
        assertEquals(MlsDeliveryState.DELIVERED, loaded[1].state)
        assertEquals(second.relayId, loaded[1].relayId)
        assertArrayEquals("second $canary".toByteArray(), loaded[1].plaintext)
        assertEquals(lora.envelopeId, loaded[2].envelopeId)
        assertEquals("LORA", loaded[2].route)
        assertEquals(MlsDeliveryState.LORA_SENT, loaded[2].state)
        assertEquals(lora.lastAttemptMs, loaded[2].lastAttemptMs)
        assertArrayEquals("lora $canary".toByteArray(), loaded[2].plaintext)

        try {
            store.load(2L)
            fail("expected StaleIdentityEpochException")
        } catch (_: StaleIdentityEpochException) {
            // expected: epoch mismatch cannot open another identity's ledger
        }

        try {
            store.save(1L, listOf(first, first.copy()))
            fail("expected duplicate id rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val database = SQLiteDatabase.openDatabase(
            dbFile.path, null, SQLiteDatabase.OPEN_READWRITE
        )
        try {
            val tampered = ContentValues().apply {
                put("sealed", ByteArray(48) { 7 })
            }
            val updated = database.update(
                "messages", tampered, "envelope_id=?", arrayOf(first.envelopeId)
            )
            assertEquals(1, updated)
        } finally {
            database.close()
        }
        try {
            store.load(1L)
            fail("expected MlsMessageStoreCorruptException")
        } catch (_: MlsMessageStoreCorruptException) {
            // expected: per-row AEAD tampering fails closed
        }

        store.deleteFiles()
        assertFalse(dbFile.exists())
        assertTrue(store.remainingFiles().isEmpty())
    }
}
