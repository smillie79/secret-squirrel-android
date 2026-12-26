package au.com.whiterabbit.secretsquirrels.contacts

import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.*
import java.util.Locale

/** Contact creation and key-change rules shared by directory, Nearby and invite flows. */
object ContactPolicy {
    /**
     * Apply a fingerprint observed from a directory, Nearby exchange or invite.
     * Returns true when an existing saved key changed; the caller must already have
     * asked the user to confirm that change before calling this.
     */
    fun applyFingerprint(contact: Contact, fingerprint: String, profileSigned: Boolean): Boolean {
        val clean = fingerprint.trim().lowercase(Locale.US)
        if (clean.isBlank()) return false
        val changed = contact.fingerprint.isNotBlank() && !contact.fingerprint.equals(clean, ignoreCase = true)
        if (changed) {
            contact.keyChanged = true
            contact.verified = false
        }
        contact.fingerprint = clean
        contact.profileSigned = profileSigned
        return changed
    }

    /**
     * Apply the MLS fingerprint observed when pairing or receiving a Welcome.
     * Any change from a previously saved MLS key, or arrival of a new MLS key after
     * the contact was verified against an earlier/profile key, invalidates the
     * Verified shield until the user checks the new safety number.
     * Returns true when the change should mark the contact as key-changed.
     */
    fun applySecureTextFingerprint(contact: Contact, fingerprint: String): Boolean {
        val clean = fingerprint.trim().lowercase(Locale.US)
        if (!SECURE_FINGERPRINT.matches(clean)) return false
        val oldMls = contact.secureTextFingerprint.trim().lowercase(Locale.US)
        val profile = contact.fingerprint.trim().lowercase(Locale.US)
        val changedMls = oldMls.isNotBlank() && oldMls != clean
        val changedAfterVerify = oldMls.isBlank() &&
            contact.verified &&
            (profile.isBlank() || profile != clean)
        if (changedMls || changedAfterVerify) {
            contact.keyChanged = true
            contact.verified = false
        }
        contact.secureTextFingerprint = clean
        contact.secureTextPaired = true
        return changedMls || changedAfterVerify
    }

    private val SECURE_FINGERPRINT = Regex("[0-9a-f]{64}")

    /** True when an incoming fingerprint differs from a saved non-blank fingerprint. */
    fun changesSavedKey(contact: Contact, incomingFingerprint: String): Boolean {
        val clean = incomingFingerprint.trim().lowercase(Locale.US)
        return clean.isNotBlank() &&
            contact.fingerprint.isNotBlank() &&
            !contact.fingerprint.equals(clean, ignoreCase = true)
    }

    /**
     * Create a contact discovered via directory, Nearby or a bare handle. Discovery
     * never grants friend status; Friends only requires the user to add them explicitly
     * or admit them through their own invite.
     */
    fun newDiscoveredContact(
        handle: String,
        displayName: String,
        avatar: String,
        fingerprint: String,
        discoveredVia: String,
        invited: Boolean = false,
    ): Contact = Contact(
        handle = handle,
        displayName = displayName,
        avatar = avatar,
        fingerprint = fingerprint.trim().lowercase(Locale.US),
        discoveredVia = discoveredVia,
        localOnly = true,
        isFriend = false,
        invited = invited,
    )
}
