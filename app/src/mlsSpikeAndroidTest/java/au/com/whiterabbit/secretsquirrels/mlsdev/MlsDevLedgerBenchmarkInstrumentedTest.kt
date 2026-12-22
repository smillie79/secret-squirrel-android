package au.com.whiterabbit.secretsquirrels.mlsdev

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Whole-file encrypted message ledger scalability benchmark.
 *
 * Not part of the normal regression filter; run explicitly via
 * tools/torlab/test/run_ledger_benchmark.sh on an emulator/device. Measures
 * startup/load, single-message whole-file rewrite latency, journal save/load
 * and recovery rewrite, heap use, and storage amplification at 1k/10k/50k/100k
 * synthetic records (64-hex envelope ids, 32-byte plaintext payloads).
 */
@RunWith(AndroidJUnit4::class)
class MlsDevLedgerBenchmarkInstrumentedTest {
    private lateinit var context: Context
    private val base = System.nanoTime().toString()

    private fun usedHeapBytes(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun mb(bytes: Long): Double =
        Math.round(bytes / (1024.0 * 1024.0) * 100.0) / 100.0

    private fun ms(nanos: Long): Double =
        Math.round(nanos / 1_000_000.0 * 100.0) / 100.0

    private fun round2(value: Double): Double =
        Math.round(value * 100.0) / 100.0

    private fun ratio(numerator: Long, denominator: Long): Double =
        Math.round(numerator.toDouble() / denominator.toDouble() * 100.0) / 100.0

    private fun collectGarbage() {
        System.gc()
        System.runFinalization()
        System.gc()
        Thread.sleep(30)
    }

    private class HeapSampler {
        private val running = AtomicBoolean(true)
        private val peak = AtomicLong(0)
        private val thread = Thread {
            while (running.get()) {
                val used = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
                peak.updateAndGet { if (used > it) used else it }
                try {
                    Thread.sleep(2)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }

        fun start(): HeapSampler {
            peak.set(used())
            thread.isDaemon = true
            thread.start()
            return this
        }

        fun stop(): Long {
            running.set(false)
            thread.interrupt()
            thread.join(2000)
            val finalUsed = used()
            return if (finalUsed > peak.get()) finalUsed else peak.get()
        }

        private fun used(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    }

    private fun makeRecords(count: Int, payloadBytes: Int): ArrayList<MlsDevMessageRecord> {
        val records = ArrayList<MlsDevMessageRecord>(count)
        for (i in 0 until count) {
            val id = i.toString(16).padStart(64, '0')
            val payload = ByteArray(payloadBytes) { ((i + it) % 251).toByte() }
            records.add(
                MlsDevMessageRecord(
                    envelopeId = id,
                    direction = MlsDevMessageDirection.INBOUND,
                    peer = "#bench-peer",
                    route = "TOR",
                    state = MlsDevDeliveryState.DELIVERED,
                    relayId = "",
                    plaintext = payload
                )
            )
        }
        return records
    }

    private fun benchmarkSize(count: Int, payloadBytes: Int, keystore: MlsDevKeystore): JSONObject {
        val prefix = "ss_bench_${count}_$base"
        val messageFile = "$prefix.messages"
        val journalFile = "$prefix.journal"
        val store = MlsDevMessageStore(context, BENCH_HANDLE, messageFile, keystore)
        val journal = MlsDevStateJournal(context, BENCH_HANDLE, journalFile, keystore)
        try {
            val rawPayloadBytes = count.toLong() * payloadBytes
            var records: ArrayList<MlsDevMessageRecord>? = makeRecords(count, payloadBytes)
            collectGarbage()

            val seedSampler = HeapSampler().start()
            var t0 = System.nanoTime()
            store.save(EPOCH, records!!)
            val seedSaveMs = ms(System.nanoTime() - t0)
            val seedPeakBytes = seedSampler.stop()
            val ledgerFileBytesN = File(context.filesDir, messageFile).length()

            records = null
            collectGarbage()
            val baselineUsed = usedHeapBytes()

            val loadSampler = HeapSampler().start()
            t0 = System.nanoTime()
            var loaded: List<MlsDevMessageRecord>? = store.load(EPOCH)
            val startupLoadMs = ms(System.nanoTime() - t0)
            val loadPeakBytes = loadSampler.stop()
            val loadRetainedBytes = usedHeapBytes()
            assertEquals(count, loaded!!.size)

            val extra = MlsDevMessageRecord(
                envelopeId = "f".repeat(64),
                direction = MlsDevMessageDirection.INBOUND,
                peer = "#bench-peer",
                route = "TOR",
                state = MlsDevDeliveryState.DELIVERED,
                relayId = "",
                plaintext = ByteArray(payloadBytes) { 7 }
            )
            val writeSampler = HeapSampler().start()
            t0 = System.nanoTime()
            store.save(EPOCH, loaded + extra)
            val writeSaveMs = ms(System.nanoTime() - t0)
            val writePeakBytes = writeSampler.stop()
            val writeRetainedBytes = usedHeapBytes()
            val ledgerFileBytesN1 = File(context.filesDir, messageFile).length()
            // Restore N-record ledger for journal/recovery measurement.
            store.save(EPOCH, loaded)

            val loadedForJournal = loaded!!
            collectGarbage()
            val journalWriteSampler = HeapSampler().start()
            t0 = System.nanoTime()
            run {
                val entry = MlsDevStateJournal.Entry(
                    identityEpoch = EPOCH,
                    stateSealed = byteArrayOf(1, 2, 3),
                    outbox = emptyList(),
                    inbox = emptyList(),
                    messages = loadedForJournal
                )
                journal.save(entry)
            }
            val journalSaveMs = ms(System.nanoTime() - t0)
            val journalPeakBytes = journalWriteSampler.stop()
            val journalFileBytes = File(context.filesDir, journalFile).length()

            loaded = null
            collectGarbage()

            val recoverySampler = HeapSampler().start()
            t0 = System.nanoTime()
            val recoveredEntry = journal.load(EPOCH)
            val journalLoadMs = ms(System.nanoTime() - t0)
            assertTrue(recoveredEntry != null)
            assertEquals(count, recoveredEntry!!.messages.size)
            val recoveredMessages = recoveredEntry.messages
            t0 = System.nanoTime()
            store.save(EPOCH, recoveredMessages)
            val recoveryRewriteMs = ms(System.nanoTime() - t0)
            val recoveryPeakBytes = recoverySampler.stop()
            val recoveryTotalMs = round2(journalLoadMs + recoveryRewriteMs)

            val result = JSONObject()
                .put("messages", count)
                .put("payload_bytes", payloadBytes)
                .put("raw_payload_bytes", rawPayloadBytes)
                .put("ledger_file_bytes", ledgerFileBytesN)
                .put("ledger_file_bytes_after_write", ledgerFileBytesN1)
                .put("ledger_bytes_per_record", ratio(ledgerFileBytesN, count.toLong()))
                .put("journal_file_bytes", journalFileBytes)
                .put("journal_bytes_per_record", ratio(journalFileBytes, count.toLong()))
                .put("storage_amplification_ledger", ratio(ledgerFileBytesN, rawPayloadBytes))
                .put("storage_amplification_journal", ratio(journalFileBytes, rawPayloadBytes))
                .put("seed_save_ms", seedSaveMs)
                .put("startup_load_ms", startupLoadMs)
                .put("write_save_ms", writeSaveMs)
                .put("write_commit_load_plus_save_ms", round2(startupLoadMs + writeSaveMs))
                .put("journal_write_ms", journalSaveMs)
                .put("journal_load_ms", journalLoadMs)
                .put("recovery_ledger_rewrite_ms", recoveryRewriteMs)
                .put("recovery_total_ms", recoveryTotalMs)
                .put("baseline_heap_mb", mb(baselineUsed))
                .put("seed_peak_heap_mb", mb(seedPeakBytes))
                .put("load_peak_heap_mb", mb(loadPeakBytes))
                .put("load_retained_heap_delta_mb", mb(loadRetainedBytes - baselineUsed))
                .put("write_peak_heap_mb", mb(writePeakBytes))
                .put("write_retained_heap_delta_mb", mb(writeRetainedBytes - baselineUsed))
                .put("journal_peak_heap_mb", mb(journalPeakBytes))
                .put("recovery_peak_heap_mb", mb(recoveryPeakBytes))
            println("SS_LEDGER_BENCHMARK_RESULT ${result.toString()}")
            return result
        } finally {
            store.deleteFiles()
            journal.deleteFiles()
            File(context.filesDir, "$messageFile.bak").delete()
            File(context.filesDir, "$messageFile.new").delete()
            File(context.filesDir, "$journalFile.bak").delete()
            File(context.filesDir, "$journalFile.new").delete()
        }
    }

    @Test
    fun benchmarkLedgerScalability() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val keyAlias = "ss_bench_key_$base"
        val keystore = MlsDevKeystore(keyAlias)
        val results = JSONArray()
        try {
            for (count in SIZES) {
                val result = benchmarkSize(count, PAYLOAD_BYTES, keystore)
                results.put(result)
                collectGarbage()
            }
            val output = JSONObject()
                .put("schema", "secret-squirrel-ledger-benchmark-v1")
                .put("generated_at", System.currentTimeMillis())
                .put("device", android.os.Build.MODEL)
                .put("sdk", android.os.Build.VERSION.SDK_INT)
                .put("payload_bytes", PAYLOAD_BYTES)
                .put("sizes", JSONArray(SIZES.toList()))
                .put("notes", "Whole-file Android Keystore AES-GCM ledger; write_save_ms is one append/rewrite of N+1 records; startup_load_ms is load(N); recovery_total_ms is journal.load(N) + ledger.save(N). Heap values are approximate Runtime totals including GC noise.")
                .put("results", results)
            File(context.filesDir, BENCHMARK_OUTPUT_FILE).writeText(output.toString(2) + "\n")
            println("SS_LEDGER_BENCHMARK_OUTPUT $BENCHMARK_OUTPUT_FILE")
        } finally {
            keystore.deleteKey()
        }
    }

    private companion object {
        val SIZES = intArrayOf(1000, 10000, 50000, 100000)
        const val PAYLOAD_BYTES = 32
        const val EPOCH = 21L
        const val BENCH_HANDLE = "#bench-alice"
        const val BENCHMARK_OUTPUT_FILE = "ss-ledger-benchmark.json"
    }
}
