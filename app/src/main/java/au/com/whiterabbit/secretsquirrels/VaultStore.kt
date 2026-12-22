package au.com.whiterabbit.secretsquirrels

import au.com.whiterabbit.secretsquirrels.deletion.CleanupPendingRecord
import au.com.whiterabbit.secretsquirrels.deletion.LocalWipeResult
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted local store on the phone.
 *
 * Files live in the app's private files directory (not the cache directory, which
 * Android may empty on its own when storage runs low). "Clear storage" in Android
 * settings or uninstalling still removes the history and identity together.
 *
 * On-disk vault format v2: [0x02] + KeystoreSeal(VaultCrypto envelope).
 * Media format v2:        [0x02] + KeystoreSeal(AES-GCM(dataKey, bytes, aad=media id)).
 * Format v1 (0.2.0 and earlier) is read once and migrated.
 *
 * Thread-safety: public methods are synchronized; PIN derivation (slow) can run on a
 * background thread while the UI thread waits for the result.
 */
class VaultStore(context: Context) {
    private val appContext = context.applicationContext
    private val cacheDir: File = appContext.cacheDir
    private val filesDir: File = appContext.filesDir
    private val vaultFile = File(filesDir, "ss_vault.bin")
    private val atomicVault = AtomicFile(vaultFile)
    private val mediaDir = File(filesDir, "ss_media")
    private val attemptsFile = File(filesDir, "ss_pin_attempts.json")
    /** Kept outside the vault because it must be readable before the PIN is entered. */
    private val lockPrefsFile = File(filesDir, "ss_lock_prefs.json")
    private val cleanupPendingFile = File(filesDir, "ss_cleanup_pending.json")
    private val unreadableVault = File(filesDir, "ss_vault.unreadable.bin")
    private val unreadableMedia = File(filesDir, "ss_media.unreadable")

    /** Data key for vault and media; null until the vault is open or created. */
    private var dataKey: ByteArray? = null
    /** PIN key and its wrap parameters while app lock is on and the vault is open. */
    private var pinKey: ByteArray? = null
    private var pinSalt: ByteArray? = null
    private var pinIterations: Int = VaultCrypto.PIN_ITERATIONS
    /** Set while a PIN-locked vault has been read but not yet unlocked. */
    private var locked: LockedVault? = null

    private sealed class LockedVault {
        class Legacy(val data: VaultData) : LockedVault()
        class Wrapped(val envelope: VaultCrypto.Envelope) : LockedVault()
    }

    sealed class OpenResult {
        /** No vault on this phone: start onboarding. */
        object Empty : OpenResult()
        /** Vault is open. [needsSave] means it was migrated and should be re-saved now. */
        class Ready(val data: VaultData, val needsSave: Boolean) : OpenResult()
        /** App lock is on: call [unlock] with the PIN. */
        object Locked : OpenResult()
        /** A vault exists but could not be opened; it was moved aside, not deleted. */
        object Unreadable : OpenResult()
    }

    class UnlockOutcome(val ok: Boolean, val data: VaultData? = null, val needsSave: Boolean = false)

    data class PinLockState(val failures: Int, val lockedUntil: Long, val lastFailureAt: Long)

    init {
        migrateFromCacheDir()
    }

    // ------------------------------------------------------------------ vault

    @Synchronized
    fun open(): OpenResult {
        dataKey = null
        pinKey = null
        pinSalt = null
        locked = null
        val blob = try {
            atomicVault.readFully()
        } catch (e: FileNotFoundException) {
            return OpenResult.Empty
        } catch (e: Exception) {
            setAside()
            return OpenResult.Unreadable
        }
        if (blob.isEmpty()) return OpenResult.Empty
        return try {
            when (blob[0].toInt()) {
                1 -> openLegacy(blob)
                2 -> openV2(blob)
                else -> throw IllegalStateException("unknown vault version")
            }
        } catch (e: Exception) {
            // Keystore key invalidated, file corrupted, etc. Never overwrite it silently.
            dataKey = null
            locked = null
            setAside()
            OpenResult.Unreadable
        }
    }

    private fun openLegacy(blob: ByteArray): OpenResult {
        val plain = keystoreOpen(blob, 1)
        val data = VaultData.fromJson(JSONObject(String(plain, Charsets.UTF_8)))
        val s = data.settings
        if (s.appLockEnabled && s.pinHash.isNotBlank() && s.pinSalt.isNotBlank()) {
            locked = LockedVault.Legacy(data)
            return OpenResult.Locked
        }
        s.appLockEnabled = false
        s.pinHash = ""
        s.pinSalt = ""
        dataKey = VaultCrypto.newDataKey()
        return OpenResult.Ready(data, needsSave = true)
    }

    private fun openV2(blob: ByteArray): OpenResult {
        val envelope = VaultCrypto.decodeEnvelope(keystoreOpen(blob, 1))
        val plainKey = envelope.plainDataKey
        if (plainKey == null) {
            locked = LockedVault.Wrapped(envelope)
            return OpenResult.Locked
        }
        dataKey = plainKey
        val data = decodePayload(plainKey, envelope.payload)
        data.settings.appLockEnabled = false
        return OpenResult.Ready(data, needsSave = false)
    }

    private fun decodePayload(key: ByteArray, payload: ByteArray): VaultData {
        val json = VaultCrypto.open(key, payload, VaultCrypto.AAD_VAULT)
        return VaultData.fromJson(JSONObject(String(json, Charsets.UTF_8)))
    }

    /** True while a PIN-locked vault has not been unlocked yet; saving is refused. */
    @Synchronized
    fun isLocked(): Boolean = locked != null

    /**
     * Checks the PIN. Slow (PBKDF2): call it off the main thread.
     * If the vault was locked, it is opened and the data returned. If it was already
     * open, this only checks the PIN.
     */
    @Synchronized
    fun unlock(pin: String): UnlockOutcome {
        return when (val l = locked) {
            null -> UnlockOutcome(ok = checkPin(pin))
            is LockedVault.Legacy -> {
                val s = l.data.settings
                if (!PinHasher.verify(pin, s.pinSalt, s.pinHash)) return UnlockOutcome(false)
                dataKey = VaultCrypto.newDataKey()
                installPin(pin)
                s.pinHash = ""
                s.pinSalt = ""
                s.appLockEnabled = true
                locked = null
                UnlockOutcome(true, l.data, needsSave = true)
            }
            is LockedVault.Wrapped -> {
                val wrap = l.envelope.pinWrap!!
                val candidate = VaultCrypto.derivePinKey(pin, wrap.salt, wrap.iterations)
                val key = VaultCrypto.unwrapDataKey(wrap.wrappedKey, candidate)
                    ?: return UnlockOutcome(false)
                val data = decodePayload(key, l.envelope.payload)
                data.settings.appLockEnabled = true
                dataKey = key
                pinKey = candidate
                pinSalt = wrap.salt
                pinIterations = wrap.iterations
                locked = null
                // Raise the work factor on old vaults the next time they are saved.
                val upgrade = wrap.iterations < VaultCrypto.PIN_ITERATIONS
                if (upgrade) installPin(pin)
                UnlockOutcome(true, data, needsSave = upgrade)
            }
        }
    }

    /** Checks the PIN of an open vault. Slow: call it off the main thread. */
    @Synchronized
    fun checkPin(pin: String): Boolean {
        val key = pinKey ?: return false
        val salt = pinSalt ?: return false
        val candidate = VaultCrypto.derivePinKey(pin, salt, pinIterations)
        return MessageDigest.isEqual(candidate, key)
    }

    /** Sets (or changes) the PIN. Slow: call it off the main thread, then [save]. */
    @Synchronized
    fun setPin(pin: String) {
        check(locked == null) { "vault is locked" }
        if (dataKey == null) dataKey = VaultCrypto.newDataKey()
        installPin(pin)
    }

    /** Removes the PIN layer. Call [save] afterwards. */
    @Synchronized
    fun clearPin() {
        pinKey?.fill(0)
        pinKey = null
        pinSalt = null
    }

    private fun installPin(pin: String) {
        val salt = VaultCrypto.newSalt()
        pinKey?.fill(0)
        pinKey = VaultCrypto.derivePinKey(pin, salt, VaultCrypto.PIN_ITERATIONS)
        pinSalt = salt
        pinIterations = VaultCrypto.PIN_ITERATIONS
    }

    @Synchronized
    fun save(data: VaultData) {
        check(locked == null) { "vault is locked; refusing to overwrite it" }
        val key = dataKey ?: VaultCrypto.newDataKey().also { dataKey = it }
        val lockOn = data.settings.appLockEnabled
        val pk = pinKey
        val salt = pinSalt
        check(!lockOn || (pk != null && salt != null)) { "app lock is on but no PIN key is set" }
        // The PIN hash is no longer kept; the wrapped data key replaces it.
        data.settings.pinHash = ""
        data.settings.pinSalt = ""
        val payload = VaultCrypto.seal(key, data.toJson().toString().toByteArray(Charsets.UTF_8), VaultCrypto.AAD_VAULT)
        val envelope = if (lockOn) {
            VaultCrypto.Envelope(
                plainDataKey = null,
                pinWrap = VaultCrypto.PinWrap(salt!!, pinIterations, VaultCrypto.wrapDataKey(key, pk!!)),
                payload = payload
            )
        } else {
            VaultCrypto.Envelope(plainDataKey = key, pinWrap = null, payload = payload)
        }
        writeAtomic(atomicVault, byteArrayOf(2) + keystoreSeal(VaultCrypto.encodeEnvelope(envelope)))
    }

    private fun writeAtomic(file: AtomicFile, bytes: ByteArray) {
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out) // fsyncs, then renames over the old file
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    /** Moves an unreadable vault (and its media) aside so a fresh start cannot overwrite it. */
    private fun setAside() {
        try {
            unreadableVault.delete()
            unreadableMedia.deleteRecursively()
            if (vaultFile.exists()) vaultFile.renameTo(unreadableVault)
            File(vaultFile.path + ".bak").delete()
            File(vaultFile.path + ".new").delete()
            if (mediaDir.exists()) mediaDir.renameTo(unreadableMedia)
        } catch (e: Exception) {
            // Best effort.
        }
    }

    // ------------------------------------------------------------------ media

    @Synchronized
    fun saveMedia(bytes: ByteArray): String {
        check(locked == null) { "vault is locked" }
        val key = dataKey ?: VaultCrypto.newDataKey().also { dataKey = it }
        mediaDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val sealed = VaultCrypto.seal(key, bytes, VaultCrypto.aadMedia(id))
        writeAtomic(AtomicFile(File(mediaDir, "$id.bin")), byteArrayOf(2) + keystoreSeal(sealed))
        return id
    }

    @Synchronized
    fun readMedia(id: String): ByteArray? {
        if (!isValidMediaId(id)) return null
        val key = dataKey ?: return null
        val file = File(mediaDir, "$id.bin")
        if (!file.exists()) return null
        return try {
            val blob = file.readBytes()
            when (blob[0].toInt()) {
                1 -> keystoreOpen(blob, 1) // 0.2.0 media, not yet migrated
                2 -> VaultCrypto.open(key, keystoreOpen(blob, 1), VaultCrypto.aadMedia(id))
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Re-encrypts 0.2.0 media files under the data key so the PIN protects them too.
     * Safe to call repeatedly; run it on a background thread once the vault is open.
     */
    fun migrateLegacyMedia(): Int {
        var migrated = 0
        val files = mediaDir.listFiles() ?: return 0
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".bin")) continue
            val id = f.name.removeSuffix(".bin")
            if (!isValidMediaId(id)) continue
            synchronized(this) {
                val key = dataKey ?: return migrated
                try {
                    val blob = f.readBytes()
                    if (blob.isNotEmpty() && blob[0].toInt() == 1) {
                        val plain = keystoreOpen(blob, 1)
                        val sealed = VaultCrypto.seal(key, plain, VaultCrypto.aadMedia(id))
                        writeAtomic(AtomicFile(f), byteArrayOf(2) + keystoreSeal(sealed))
                        migrated++
                    }
                } catch (e: Exception) {
                    // Leave the file as it is; readMedia still handles v1.
                }
            }
        }
        return migrated
    }

    @Synchronized
    fun deleteMedia(id: String) {
        if (isValidMediaId(id)) File(mediaDir, "$id.bin").delete()
    }

    /**
     * Deletes encrypted media not referenced by the open vault (for example a photo chosen
     * during onboarding but never attached to an identity or contact). Never runs while the
     * vault is PIN-locked because the references are not known yet.
     */
    @Synchronized
    fun sweepOrphanMedia(keep: Set<String>): Int {
        if (locked != null) return 0
        var removed = 0
        mediaDir.listFiles()?.forEach { f ->
            if (!f.isFile || !f.name.endsWith(".bin")) return@forEach
            val id = f.name.removeSuffix(".bin")
            if (isValidMediaId(id) && id !in keep && f.delete()) removed++
        }
        return removed
    }

    private fun isValidMediaId(id: String): Boolean = MEDIA_ID.matches(id)

    fun sizeBytes(): Long {
        var total = if (vaultFile.exists()) vaultFile.length() else 0L
        mediaDir.listFiles()?.forEach { if (it.isFile) total += it.length() }
        return total
    }

    /** Removes leftover camera captures and any temp files from older builds. */
    fun cleanupTemp() {
        cleanupTempVerified()
    }

    private fun cleanupTempVerified(): Boolean {
        val capture = File(cacheDir, CAPTURE_DIR)
        val legacyVault = File(cacheDir, "ss_vault.bin")
        val legacyTmp = File(cacheDir, "ss_vault.tmp")
        val legacyMedia = File(cacheDir, "ss_media")
        runCatching { capture.deleteRecursively() }
        runCatching { legacyVault.delete() }
        runCatching { legacyTmp.delete() }
        runCatching { legacyMedia.deleteRecursively() }
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("ss_tmp_")) runCatching { f.delete() }
        }
        val tempFilesLeft = cacheDir.listFiles()?.any { it.isFile && it.name.startsWith("ss_tmp_") } == true
        return !capture.exists() && !legacyVault.exists() && !legacyTmp.exists() &&
            !legacyMedia.exists() && !tempFilesLeft
    }

    // ------------------------------------------------------------ cleanup marker

    private fun cleanupMarkerFiles(): List<File> {
        val base = cleanupPendingFile.path
        return listOf(cleanupPendingFile, File("$base.bak"), File("$base.new"))
    }

    /**
     * AtomicFile only replaces the committed base with `.bak` after a previous marker
     * exists. A `.new` file is the write sidecar and is uncommitted until renamed to the
     * base, so it must never trigger deletion on its own.
     */
    private fun committedCleanupMarkerFiles(): List<File> {
        val base = cleanupPendingFile.path
        return listOf(cleanupPendingFile, File("$base.bak"))
    }

    private fun uncommittedCleanupMarkerFile(): File =
        File("${cleanupPendingFile.path}.new")

    /** True when a committed deletion marker (base or AtomicFile backup) remains. */
    @Synchronized
    fun hasPendingCleanup(): Boolean = committedCleanupMarkerFiles().any { it.exists() }

    @Synchronized
    fun readPendingCleanup(): CleanupPendingRecord? {
        for (file in committedCleanupMarkerFiles()) {
            if (!file.exists()) continue
            try {
                return CleanupPendingRecord.fromJson(JSONObject(file.readText()))
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * Delete a stale AtomicFile `.new` sidecar from an interrupted marker write. It is
     * never a committed deletion intent; removing it cannot discard cleanup state.
     */
    @Synchronized
    fun cleanupUncommittedCleanupMarker(): Boolean {
        val file = uncommittedCleanupMarkerFile()
        runCatching { if (file.exists()) file.delete() }
        return !file.exists()
    }

    /**
     * Persist the cleanup intent before directory removal or local wiping. The marker
     * survives process death and is only removed after every wipe check succeeds.
     */
    @Synchronized
    fun markCleanupPending(directoryStatus: String): Boolean {
        if (failNextMarkerWriteForTest) {
            failNextMarkerWriteForTest = false
            return false
        }
        val startedAt = readPendingCleanup()?.startedAt ?: System.currentTimeMillis()
        return try {
            writeAtomic(
                AtomicFile(cleanupPendingFile),
                CleanupPendingRecord(directoryStatus, startedAt).toJson().toString().toByteArray(Charsets.UTF_8)
            )
            cleanupPendingFile.exists()
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun updatePendingCleanup(directoryStatus: String): Boolean = markCleanupPending(directoryStatus)

    @Synchronized
    fun clearPendingCleanup(): Boolean {
        for (file in cleanupMarkerFiles()) {
            runCatching { if (file.exists()) file.delete() }
        }
        return cleanupMarkerFiles().none { it.exists() }
    }

    /**
     * Delete all local vault material and verify the result. Filesystem and Keystore
     * work is blocking: callers must invoke this on an IO thread. A failed wipe leaves
     * the cleanup marker in place so the next launch retries it.
     */
    @Synchronized
    fun wipe(): LocalWipeResult {
        if (failNextWipeForTest) {
            failNextWipeForTest = false
            // Deterministic instrumentation failure: leave all artifacts intact so
            // tests can verify deletion blocking, retry and startup recovery.
            return LocalWipeResult(
                vaultFilesRemoved = false,
                mediaRemoved = false,
                unreadableVaultRemoved = false,
                unreadableMediaRemoved = false,
                pinAttemptsRemoved = false,
                lockPrefsRemoved = false,
                tempRemoved = false,
                identityKeyAbsent = false,
                vaultKeyAbsent = false,
                pendingMarkerCleared = false,
            )
        }
        runCatching { atomicVault.delete() }
        val vaultBase = vaultFile.path
        val vaultCandidates = listOf(vaultFile, File("$vaultBase.bak"), File("$vaultBase.new"))
        for (file in vaultCandidates) {
            runCatching { if (file.exists()) file.delete() }
        }
        val vaultFilesRemoved = vaultCandidates.none { it.exists() }
        val mediaRemoved = deleteTreeVerified(mediaDir)
        val unreadableVaultRemoved = deleteFileVerified(unreadableVault)
        val unreadableMediaRemoved = deleteTreeVerified(unreadableMedia)
        val pinAttemptsRemoved = deleteFileVerified(attemptsFile)
        val lockPrefsRemoved = deleteFileVerified(lockPrefsFile)
        val tempRemoved = cleanupTempVerified()
        val identityKeyAbsent = IdentityKeyStore.deleteKey()
        val vaultKeyAbsent = deleteVaultKey()
        dataKey?.fill(0)
        dataKey = null
        clearPin()
        locked = null
        val coreSuccess = vaultFilesRemoved && mediaRemoved && unreadableVaultRemoved &&
            unreadableMediaRemoved && pinAttemptsRemoved && lockPrefsRemoved && tempRemoved &&
            identityKeyAbsent && vaultKeyAbsent
        // Keep the retry marker on failure; clear and verify it only after a clean wipe.
        val markerCleared = if (coreSuccess) clearPendingCleanup() else true
        return LocalWipeResult(
            vaultFilesRemoved = vaultFilesRemoved,
            mediaRemoved = mediaRemoved,
            unreadableVaultRemoved = unreadableVaultRemoved,
            unreadableMediaRemoved = unreadableMediaRemoved,
            pinAttemptsRemoved = pinAttemptsRemoved,
            lockPrefsRemoved = lockPrefsRemoved,
            tempRemoved = tempRemoved,
            identityKeyAbsent = identityKeyAbsent,
            vaultKeyAbsent = vaultKeyAbsent,
            pendingMarkerCleared = markerCleared,
        )
    }

    private fun deleteFileVerified(file: File): Boolean {
        runCatching { if (file.exists()) file.delete() }
        return !file.exists()
    }

    private fun deleteTreeVerified(file: File): Boolean {
        runCatching { if (file.exists()) file.deleteRecursively() }
        return !file.exists()
    }

    // ------------------------------------------------------- PIN attempt limit

    /** Current lockout state. Also repairs it if the clock was moved backwards. */
    @Synchronized
    fun pinLockState(now: Long): PinLockState {
        val state = readAttempts()
        if (state.lockedUntil > 0 && now < state.lastFailureAt) {
            // Clock went backwards: keep the remaining wait, measured from now.
            val repaired = PinLockState(state.failures, now + (state.lockedUntil - state.lastFailureAt), now)
            writeAttempts(repaired)
            return repaired
        }
        return state
    }

    @Synchronized
    fun recordPinFailure(now: Long): PinLockState {
        val failures = readAttempts().failures + 1
        val delay = PinAttempts.delayAfter(failures)
        val state = PinLockState(failures, if (delay > 0) now + delay else 0L, now)
        writeAttempts(state)
        return state
    }

    /** Wrong PINs in a row that erase everything; 0 means off (the default). */
    @Synchronized
    fun wipeAfterFailures(): Int = try {
        if (lockPrefsFile.exists()) JSONObject(lockPrefsFile.readText()).optInt("wipeAfterFailures").coerceAtLeast(0) else 0
    } catch (e: Exception) {
        0
    }

    @Synchronized
    fun setWipeAfterFailures(count: Int) {
        val json = JSONObject().put("wipeAfterFailures", count.coerceAtLeast(0))
        writeAtomic(AtomicFile(lockPrefsFile), json.toString().toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun recordPinSuccess() {
        attemptsFile.delete()
    }

    private fun readAttempts(): PinLockState = try {
        if (!attemptsFile.exists()) {
            PinLockState(0, 0L, 0L)
        } else {
            val o = JSONObject(attemptsFile.readText())
            PinLockState(o.optInt("failures"), o.optLong("lockedUntil"), o.optLong("lastFailureAt"))
        }
    } catch (e: Exception) {
        PinLockState(0, 0L, 0L)
    }

    private fun writeAttempts(state: PinLockState) {
        val json = JSONObject()
            .put("failures", state.failures)
            .put("lockedUntil", state.lockedUntil)
            .put("lastFailureAt", state.lastFailureAt)
        try {
            writeAtomic(AtomicFile(attemptsFile), json.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            // Best effort.
        }
    }

    // ------------------------------------------------------------ migration

    /** 0.2.0 kept everything in cacheDir; move it to filesDir once. */
    private fun migrateFromCacheDir() {
        try {
            val oldVault = File(cacheDir, "ss_vault.bin")
            val oldTmp = File(cacheDir, "ss_vault.tmp")
            val oldMedia = File(cacheDir, "ss_media")
            if (!vaultFile.exists()) {
                when {
                    oldVault.exists() && oldVault.length() > 0L -> oldVault.renameTo(vaultFile)
                    // 0.2.0 could crash between deleting the vault and renaming the temp file.
                    oldTmp.exists() && oldTmp.length() > 0L -> oldTmp.renameTo(vaultFile)
                }
            }
            oldTmp.delete()
            if (oldMedia.isDirectory) {
                mediaDir.mkdirs()
                oldMedia.listFiles()?.forEach { f -> f.renameTo(File(mediaDir, f.name)) }
                oldMedia.deleteRecursively()
            }
        } catch (e: Exception) {
            // Best effort; open() handles whatever is there.
        }
    }

    // -------------------------------------------------------------- keystore

    private fun getOrCreateVaultKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(VAULT_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            VAULT_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    /** Deletes the vault Keystore key and verifies the alias is gone. */
    private fun deleteVaultKey(): Boolean {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(VAULT_KEY_ALIAS)) ks.deleteEntry(VAULT_KEY_ALIAS)
            val verify = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            !verify.containsAlias(VAULT_KEY_ALIAS)
        } catch (_: Exception) {
            false
        }
    }

    /** Output: [ivLen][iv][ciphertext+tag] (Keystore chooses the IV). */
    private fun keystoreSeal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateVaultKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        val out = ByteArray(1 + iv.size + ciphertext.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ciphertext, 0, out, 1 + iv.size, ciphertext.size)
        return out
    }

    /** Reads [ivLen][iv][ciphertext+tag] starting at [offset] (after the version byte). */
    private fun keystoreOpen(blob: ByteArray, offset: Int): ByteArray {
        require(blob.size > offset + 1 + 12 + 16) { "sealed data too short" }
        val ivLen = blob[offset].toInt() and 0xFF
        require(ivLen == 12) { "bad iv" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateVaultKey(), GCMParameterSpec(128, blob, offset + 1, ivLen))
        val start = offset + 1 + ivLen
        return cipher.doFinal(blob, start, blob.size - start)
    }

    companion object {
        private const val VAULT_KEY_ALIAS = "ss_vault_key"
        private const val CAPTURE_DIR = "ss_capture"

        /** The only folder the FileProvider exposes: camera captures awaiting encryption. */
        fun captureDir(context: Context): File = File(context.cacheDir, CAPTURE_DIR)
        private val MEDIA_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /** Deterministic failure injection for instrumentation cleanup tests only. */
        @Volatile
        internal var failNextWipeForTest: Boolean = false

        /** Deterministic marker-write failure injection for instrumentation tests only. */
        @Volatile
        internal var failNextMarkerWriteForTest: Boolean = false
    }
}

/**
 * Local identity key pair held in Android Keystore. Only the public fingerprint is
 * stored in the vault; the private key never leaves the Keystore.
 */
object IdentityKeyStore {
    private const val IDENTITY_KEY_ALIAS = "ss_identity_key"

    fun createFresh(): String {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(IDENTITY_KEY_ALIAS)) ks.deleteEntry(IDENTITY_KEY_ALIAS)
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            IDENTITY_KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        generator.initialize(spec)
        val pair = generator.generateKeyPair()
        return sha256Hex(pair.public.encoded)
    }

    fun publicFingerprint(): String? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = ks.getCertificate(IDENTITY_KEY_ALIAS)?.publicKey ?: return null
            sha256Hex(key.encoded)
        } catch (e: Exception) {
            null
        }
    }

    /** Base64 DER SubjectPublicKeyInfo for directory registration (public key only). */
    fun publicKeyBase64(): String? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = ks.getCertificate(IDENTITY_KEY_ALIAS)?.publicKey ?: return null
            Base64.encodeToString(key.encoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    /** ECDSA SHA-256 signature over [data] using the Keystore-held identity key. */
    fun signSha256(data: ByteArray): String? {
        return try {
            val key = privateKey() ?: return null
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(key)
            signer.update(data)
            Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    fun hasKey(): Boolean = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.containsAlias(IDENTITY_KEY_ALIAS)
    } catch (e: Exception) {
        false
    }

    /** Deletes the identity key and verifies the alias is absent afterwards. */
    fun deleteKey(): Boolean {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(IDENTITY_KEY_ALIAS)) ks.deleteEntry(IDENTITY_KEY_ALIAS)
            val verify = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            !verify.containsAlias(IDENTITY_KEY_ALIAS)
        } catch (_: Exception) {
            false
        }
    }

    fun privateKey(): PrivateKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(IDENTITY_KEY_ALIAS, null) as? PrivateKey
    } catch (e: Exception) {
        null
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
