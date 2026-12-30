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

    /** The same ledger as the next session would open it. */
    private fun again() = MlsMessageStore(context, handle, fileName, keystore)

    private fun record(n: Int, state: MlsDeliveryState = MlsDeliveryState.QUEUED, text: String? = "text $n") =
        MlsMessageRecord(
            envelopeId = n.toString(16).padStart(64, '0'), direction = MlsMessageDirection.OUTBOUND, peer = "#peer",
            route = "INTERNET", state = state, plaintext = text?.toByteArray()
        )

    private fun seen(from: MlsMessageStore) = from.load(1L).map {
        Triple(it.envelopeId.trimStart('0'), it.state, it.plaintext?.let(::String))
    }

    private fun <T> raw(action: (SQLiteDatabase) -> T): T {
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        return try {
            action(db)
        } finally {
            db.close()
        }
    }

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
                "ledger", tampered, "envelope_id=?", arrayOf(first.envelopeId)
            )
            assertEquals(1, updated)
        } finally {
            database.close()
        }
        try {
            again().load(1L)
            fail("expected MlsMessageStoreCorruptException")
        } catch (_: MlsMessageStoreCorruptException) {
            // expected: per-row AEAD tampering fails closed
        }

        store.deleteFiles()
        assertFalse(dbFile.exists())
        assertTrue(store.remainingFiles().isEmpty())
    }

    @Test
    fun everySavedChangeIsThereNextTimeInTheSameOrder() {
        val random = java.util.Random(7)
        var wanted = listOf<MlsMessageRecord>()
        var next = 1
        repeat(60) { round ->
            val list = wanted.toMutableList()
            repeat(random.nextInt(4)) { list.add(record(next++)) }
            if (list.isNotEmpty() && random.nextBoolean()) {
                val i = random.nextInt(list.size)
                list[i] = list[i].copy(state = MlsDeliveryState.READ, plaintext = null)
            }
            if (list.isNotEmpty() && random.nextInt(3) == 0) list.removeAt(random.nextInt(list.size))
            // Not something the app does, but it must not be got wrong.
            if (round % 13 == 12) list.reverse()
            store.save(1L, list)
            wanted = list
            val expected = wanted.map { Triple(it.envelopeId.trimStart('0'), it.state, it.plaintext?.let(::String)) }
            assertEquals("this session, round $round", expected, seen(store))
            assertEquals("next session, round $round", expected, seen(again()))
        }
    }

    @Test
    fun blankingWhatWasHandedOutDoesNotTouchTheLedger() {
        val mine = record(1)
        store.save(1L, listOf(mine))
        mine.plaintext!!.fill(0)
        store.load(1L).single().plaintext!!.fill(0)
        assertEquals("text 1", seen(store).single().third)
        store.save(1L, store.load(1L) + record(2))
        assertEquals(listOf("text 1", "text 2"), seen(again()).map { it.third })
    }

    @Test
    fun ledgersFromOlderVersionsMoveOverWholeOrNotAtAll() {
        fun oldRow(n: Int): ContentValues {
            val item = record(n)
            val root = org.json.JSONObject().put("schema", 2).put("handle", handle)
                .put("identity_epoch", 1L).put("record", item.toJson())
            return ContentValues().apply {
                put("envelope_id", item.envelopeId)
                put("sealed", keystore.seal(root.toString().toByteArray(), "ss-secure-text-message-v1:$handle:${item.envelopeId}".toByteArray()))
            }
        }
        val old = "CREATE TABLE messages (seq INTEGER PRIMARY KEY AUTOINCREMENT, envelope_id TEXT NOT NULL UNIQUE, sealed BLOB NOT NULL)"
        raw { db ->
            db.execSQL(old)
            for (n in 1..5) db.insertOrThrow("messages", null, oldRow(n))
            // Power goes part of the way through the move.
            db.execSQL("CREATE TABLE ledger (seq INTEGER PRIMARY KEY AUTOINCREMENT, envelope_id TEXT NOT NULL UNIQUE, sealed BLOB NOT NULL)")
            db.execSQL("CREATE TRIGGER stop BEFORE INSERT ON ledger WHEN NEW.envelope_id LIKE '%4' BEGIN SELECT RAISE(ABORT, 'power'); END")
        }
        try {
            again().load(1L)
            fail("expected the move to stop")
        } catch (_: MlsMessageStoreCorruptException) {
            // expected
        }
        raw { db ->
            assertFalse("half moved", db.rawQuery("SELECT envelope_id FROM ledger", null).use { it.moveToNext() })
            db.execSQL("DROP TRIGGER stop")
        }
        assertEquals((1..5).map { "text $it" }, seen(again()).map { it.third })
        assertFalse(raw { db -> db.rawQuery("SELECT name FROM sqlite_master WHERE name='messages'", null).use { it.moveToNext() } })

        // Someone went back to an older version for a while, then updated again.
        raw { db ->
            db.execSQL(old)
            db.insertOrThrow("messages", null, oldRow(5))
            db.insertOrThrow("messages", null, oldRow(6))
        }
        assertEquals((1..6).map { "text $it" }, seen(again()).map { it.third })
    }

    @Test
    fun aSaveThatFailsChangesNothingAndTheNextOneWorks() {
        store.save(1L, listOf(record(1), record(2)))
        raw { it.execSQL("CREATE TRIGGER stop BEFORE INSERT ON ledger BEGIN SELECT RAISE(ABORT, 'full'); END") }
        val changed = listOf(record(1, MlsDeliveryState.READ), record(3))
        try {
            store.save(1L, changed)
            fail("expected the save to fail")
        } catch (_: Exception) {
            // expected
        }
        assertEquals(listOf("text 1", "text 2"), seen(store).map { it.third })
        assertEquals(MlsDeliveryState.QUEUED, seen(again()).first().second)
        raw { it.execSQL("DROP TRIGGER stop") }
        store.save(1L, changed)
        assertEquals(listOf("text 1", "text 3"), seen(again()).map { it.third })
        assertEquals(MlsDeliveryState.READ, seen(again()).first().second)
    }

    @Test
    fun swappedRowsOrAMissingKeyFailClosed() {
        store.save(1L, listOf(record(1), record(2)))
        val one = record(1).envelopeId
        val two = record(2).envelopeId
        raw { db ->
            val blobs = db.rawQuery("SELECT sealed FROM ledger ORDER BY seq", null).use { c ->
                List(2) {
                    c.moveToNext()
                    c.getBlob(0)
                }
            }
            db.update("ledger", ContentValues().apply { put("sealed", blobs[1]) }, "envelope_id=?", arrayOf(one))
            db.update("ledger", ContentValues().apply { put("sealed", blobs[0]) }, "envelope_id=?", arrayOf(two))
        }
        fun refuses(why: String) = try {
            again().load(1L)
            fail(why)
        } catch (_: MlsMessageStoreCorruptException) {
            // expected
        }
        refuses("rows were swapped")
        raw { it.delete("ledger_key", null, null) }
        refuses("the key is gone")
    }
}
