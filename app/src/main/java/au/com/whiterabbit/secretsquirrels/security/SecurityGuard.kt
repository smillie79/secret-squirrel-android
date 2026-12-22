package au.com.whiterabbit.secretsquirrels.security

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.security.keystore.KeyInfo
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.util.Locale

data class SecurityPosture(
    val rooted: Boolean,
    val hooked: Boolean,
    val debugger: Boolean,
    val emulator: Boolean,
    val signatureValid: Boolean,
    val hardwareBackedKey: Boolean?
) {
    fun hasWarnings(): Boolean = rooted || hooked || debugger || emulator || !signatureValid

    fun summary(): String {
        val issues = mutableListOf<String>()
        if (rooted) issues.add("rooted device indicators")
        if (hooked) issues.add("hooking or tracing indicators")
        if (debugger) issues.add("attached debugger")
        if (emulator) issues.add("emulator indicators")
        if (!signatureValid) issues.add("signing certificate does not match the release certificate")
        return if (issues.isEmpty()) "No tamper indicators found." else "Found: " + issues.joinToString(", ") + "."
    }
}

object AppIntegrityVerifier {
    /** SHA-256 of the White Rabbit release signing certificate (public). */
    const val RELEASE_CERT_SHA256 = "b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94"

    fun signingCertSha256(context: Context): String? {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo ?: return null
            val signers = signingInfo.apkContentsSigners
            val cert = signers?.firstOrNull()?.toByteArray() ?: return null
            MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            null
        }
    }

    fun verifyAppSignature(context: Context): Boolean {
        val actual = signingCertSha256(context) ?: return false
        return actual.equals(RELEASE_CERT_SHA256, ignoreCase = true)
    }
}

object SecurityGuard {
    private val SU_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/su",
        "/data/local/bin/su", "/data/local/xbin/su", "/data/local/su",
        "/system/bin/failsafe/su", "/system/sd/xbin/su"
    )
    private val ROOT_MARKERS = listOf("/system/xbin/daemonsu", "/system/app/Superuser.apk", "/sbin/magisk")

    fun isDeviceRooted(): Boolean {
        try {
            if (Build.TAGS != null && Build.TAGS.contains("test-keys")) return true
            if (SU_PATHS.any { File(it).exists() }) return true
            if (ROOT_MARKERS.any { File(it).exists() }) return true
        } catch (e: Exception) {
            // Treat an inspection failure as not determined.
        }
        return false
    }

    fun hasHookingArtifacts(): Boolean {
        return try {
            if (File("/data/local/tmp/frida-server").exists()) return true
            val maps = File("/proc/self/maps")
            if (maps.exists()) {
                val text = maps.readText()
                val lower = text.lowercase(Locale.US)
                if (lower.contains("frida") || lower.contains("lsposed") || lower.contains("xposed")) return true
            }
            // TracerPid in /proc/self/status is non-zero when a tracer is attached.
            val status = File("/proc/self/status")
            if (status.exists()) {
                val tracerLine = status.readLines().firstOrNull { it.startsWith("TracerPid:") }
                val tracer = tracerLine?.substringAfter(":")?.trim()?.toIntOrNull()
                if (tracer != null && tracer > 0) return true
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    fun isDebuggerOrTracerAttached(): Boolean {
        return try {
            Debug.isDebuggerConnected() || Debug.waitingForDebugger() || hasHookingArtifacts()
        } catch (e: Exception) {
            false
        }
    }

    fun isEmulator(): Boolean {
        return try {
            val fp = Build.FINGERPRINT.lowercase(Locale.US)
            val model = Build.MODEL.lowercase(Locale.US)
            val hardware = Build.HARDWARE.lowercase(Locale.US)
            val product = Build.PRODUCT.lowercase(Locale.US)
            val manufacturer = Build.MANUFACTURER.lowercase(Locale.US)
            fp.startsWith("generic") || fp.contains("emulator") || fp.contains("goldfish") ||
                model.contains("sdk_gphone") || model.contains("emulator") ||
                hardware.contains("goldfish") || hardware.contains("ranchu") ||
                (product.contains("sdk") && manufacturer.contains("google")) ||
                isQemuKernel()
        } catch (e: Exception) {
            false
        }
    }

    /**
     * ro.kernel.qemu is an Android system property, not a Java one, so
     * System.getProperty() could never see it. Read it with getprop (no hidden API
     * needed), and also look for the emulator's pipe devices. Runs off the main thread.
     */
    private fun isQemuKernel(): Boolean {
        if (QEMU_DEVICES.any { File(it).exists() }) return true
        return try {
            val proc = ProcessBuilder("getprop", "ro.kernel.qemu").redirectErrorStream(true).start()
            val finished = proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                proc.destroy()
                false
            } else {
                proc.inputStream.bufferedReader().use { it.readText() }.trim() == "1"
            }
        } catch (e: Exception) {
            false
        }
    }

    private val QEMU_DEVICES = listOf("/dev/qemu_pipe", "/dev/goldfish_pipe", "/dev/socket/qemud")

    /**
     * Reads Android Keystore attestation information for the identity key. Returns
     * true when the key reports hardware backing, false when it exists but is
     * software-only, and null when no key or attestation information is available.
     */
    @Suppress("DEPRECATION")
    fun checkKeyAttestation(alias: String = "ss_identity_key"): Boolean? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val privateKey = ks.getKey(alias, null) as? PrivateKey ?: return null
            val factory = KeyFactory.getInstance(privateKey.algorithm, "AndroidKeyStore")
            val info = factory.getKeySpec(privateKey, KeyInfo::class.java) as KeyInfo
            info.isInsideSecureHardware
        } catch (e: Exception) {
            null
        }
    }

    fun evaluate(context: Context): SecurityPosture {
        val hooked = hasHookingArtifacts()
        return SecurityPosture(
            rooted = isDeviceRooted(),
            hooked = hooked,
            debugger = isDebuggerOrTracerAttached(),
            emulator = isEmulator(),
            signatureValid = AppIntegrityVerifier.verifyAppSignature(context),
            hardwareBackedKey = checkKeyAttestation()
        )
    }
}
