package au.com.whiterabbit.secretsquirrels.ui

import au.com.whiterabbit.secretsquirrels.town.Town
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import au.com.whiterabbit.secretsquirrels.Contact
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.contacts.SafetyCode
import au.com.whiterabbit.secretsquirrels.contacts.ScanCodes
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.client.android.Intents
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.ScanIntentResult
import com.journeyapps.barcodescanner.ScanOptions

private const val PIXELS_PER_MODULE = 8

/** Always black on white with a quiet border, so it scans in dark mode too. */
private fun qrBitmap(text: String): Bitmap {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 4
    )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val side = matrix.width * PIXELS_PER_MODULE
    val pixels = IntArray(side * side) { i ->
        val dark = matrix.get((i % side) / PIXELS_PER_MODULE, (i / side) / PIXELS_PER_MODULE)
        if (dark) Color.BLACK else Color.WHITE
    }
    return createBitmap(side, side).apply { setPixels(pixels, 0, side, 0, 0, side, side) }
}

internal fun MainActivity.qrView(text: String, description: String): ImageView =
    ImageView(this).apply {
        setImageBitmap(qrBitmap(text))
        contentDescription = description
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(240), dp(240)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(10)
            bottomMargin = dp(10)
        }
    }

/** This phone's safety number for [contact] and which keys it was made from. */
internal fun MainActivity.safetyCodeFor(contact: Contact): SafetyCode? =
    safetyNumberFor(contact)?.let { SafetyCode(it, contact.secureTextPaired) }

/** Opens the camera. [expectedHandle] is set when only one person's code makes sense. */
internal fun MainActivity.startCodeScan(expectedHandle: String? = null) {
    pendingScanHandle = expectedHandle
    suppressLockOnce = true
    try {
        scanCode.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Point the camera at their Secret Squirrel code")
                .setBeepEnabled(false)
                .setOrientationLocked(false)
        )
    } catch (_: Exception) {
        suppressLockOnce = false
        pendingScanHandle = null
        Ui.toast(this, "Could not open the camera.")
    }
}

internal fun MainActivity.handleScanResult(result: ScanIntentResult) {
    val expected = pendingScanHandle
    pendingScanHandle = null
    val raw = result.contents
    if (raw == null) {
        if (result.originalIntent?.hasExtra(Intents.Scan.MISSING_CAMERA_PERMISSION) == true) {
            Ui.toast(this, "Camera permission is needed to scan a code.")
        }
        return
    }
    if (!sessionUnlocked || !hasIdentity || cleanupBlocked != null) return
    if (Town.isLink(raw)) {
        offerTown(raw)
        return
    }
    fun contactFor(handle: String): Contact? =
        data.contacts.firstOrNull { !it.isComsend() && it.handle.equals(handle, ignoreCase = true) }
    val outcome = ScanCodes.evaluate(
        raw = raw,
        ownHandle = data.identity.handle,
        expectedHandle = expected,
        now = System.currentTimeMillis(),
        isContact = { contactFor(it) != null },
        safetyFor = { handle -> contactFor(handle)?.let { safetyCodeFor(it) } }
    )
    when (outcome) {
        ScanCodes.Result.NotOurs -> Ui.toast(this, "That is not a Secret Squirrel code.")
        ScanCodes.Result.OwnCode -> Ui.toast(this, "That is your own code. Scan the other person's.")
        ScanCodes.Result.ExpiredInvite ->
            Ui.toast(this, "That invite has expired. Ask them to open Invite again.")
        is ScanCodes.Result.OpenInvite -> openInviteContact(outcome.invite) { contact ->
            if (contact.verified && !contact.keyChanged) {
                navigate(Dest.ContactSettings(contact.id))
            } else {
                navigate(Dest.FirstContact(contact.id))
            }
        }
        is ScanCodes.Result.WrongPerson ->
            Ui.alert(this, "Different person", "That code belongs to ${outcome.handle}, not $expected. Nothing was changed.")
        is ScanCodes.Result.NotAContact ->
            Ui.alert(this, "Not in your contacts", "Add ${outcome.handle} first by scanning the code on their Invite screen, then verify them.")
        is ScanCodes.Result.NotReady ->
            Ui.alert(this, "Not ready to verify yet", "Send each other a message first so both phones have the encryption keys. Then open Verify on both phones and scan again.")
        is ScanCodes.Result.Match -> {
            val contact = contactFor(outcome.handle) ?: return
            contact.verified = true
            contact.keyChanged = false
            save()
            render()
            Ui.alert(this, "Verified", "The safety number for ${contact.label()} matches on both phones.")
        }
        is ScanCodes.Result.Mismatch -> {
            val contact = contactFor(outcome.handle) ?: return
            contact.verified = false
            save()
            render()
            Ui.alert(this, "Safety number does not match", "Do not share anything private with ${contact.label()} yet. Someone could be in the middle, or one of you may have an old key. Both open Secret Squirrel with internet, then scan again.")
        }
    }
}

/**
 * Taking a photo uses the phone's own camera app. Android refuses that while this app
 * declares the camera permission (needed for scanning) but has not been granted it.
 */
internal fun MainActivity.hasCameraPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
