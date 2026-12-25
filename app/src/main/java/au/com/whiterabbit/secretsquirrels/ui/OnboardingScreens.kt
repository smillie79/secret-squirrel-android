package au.com.whiterabbit.secretsquirrels.ui
import au.com.whiterabbit.secretsquirrels.attachments.*import au.com.whiterabbit.secretsquirrels.authentication.*import au.com.whiterabbit.secretsquirrels.calling.*import au.com.whiterabbit.secretsquirrels.messaging.*import au.com.whiterabbit.secretsquirrels.notifications.*import au.com.whiterabbit.secretsquirrels.privacy.*
import au.com.whiterabbit.secretsquirrels.contacts.*
import au.com.whiterabbit.secretsquirrels.discovery.*
import au.com.whiterabbit.secretsquirrels.identity.*
import au.com.whiterabbit.secretsquirrels.security.*
import au.com.whiterabbit.secretsquirrels.transport.*
import au.com.whiterabbit.secretsquirrels.vault.*
import au.com.whiterabbit.secretsquirrels.*
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.MainActivity.Dest
import au.com.whiterabbit.secretsquirrels.R

import android.Manifest
import au.com.whiterabbit.secretsquirrels.deletion.CleanupBlockState
import au.com.whiterabbit.secretsquirrels.deletion.DeletionCoordinator
import au.com.whiterabbit.secretsquirrels.deletion.DeletionRunOutcome
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionMessages
import au.com.whiterabbit.secretsquirrels.deletion.LocalDeletionOutcome
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream


internal fun MainActivity.renderTermsAcceptance(): LinearLayout {
        return centeredScroll { col ->
            col.addView(Ui.muted(this, "Before you start", 12f))
            col.addView(Ui.heading(this, "Terms and privacy", 24f).apply {
                setPadding(0, dp(4), 0, dp(10))
            })
            col.addView(Ui.body(this, "Please accept the current Terms and acknowledge the Privacy policy before using Secret Squirrel.", 15f))
            val summary = Ui.card(this)
            summary.addView(Ui.sectionLabel(this, "In short"))
            summary.addView(Ui.body(this, "Secret Squirrel is for private, lawful conversations. Do not use it for unlawful threats, harassment or illegal content.", 14f).apply { setPadding(0, dp(4), 0, dp(8)) })
            summary.addView(Ui.body(this, "Encrypted one-to-one text messaging works over the internet with OpenMLS. New-message pushes through Google Firebase Cloud Messaging carry only a content-free wake signal — never your message text, sender or handle — with a periodic ~15-minute background check as fallback.", 14f).apply { setPadding(0, 0, 0, dp(8)) })
            summary.addView(Ui.body(this, "This build supports one encrypted contact per identity, one-to-one text only; no groups, calls or encrypted attachments. Reports stay on this phone; blocks are saved locally and synced to the relay so blocked accounts cannot send new encrypted envelopes to you after the next sync. Server-side reports, IP restrictions and Friends-only relay enforcement are not connected yet. There is no account recovery or cloud backup, and no independent security review has been completed.", 14f).apply { setPadding(0, 0, 0, dp(4)) })
            col.addView(summary)
            col.addView(Ui.primaryButton(this, "I agree — continue") {
                data.settings.termsAccepted = true
                save()
                render()
            })
            col.addView(Ui.secondaryButton(this, "Read terms & conditions") {
                openPolicyUrl(ComsendDisclosure.TERMS_URL)
            })
            col.addView(Ui.textButton(this, "Read privacy policy") {
                openPolicyUrl(ComsendDisclosure.PRIVACY_URL)
            })
        }
    }

internal fun MainActivity.renderWelcome(): LinearLayout {
        return centeredScroll { col ->
            val mark = ImageView(this).apply {
                setImageResource(R.drawable.ss_shadow)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(190), dp(190)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(mark)
            col.addView(Ui.text(this, "Secret Squirrel", 30f, Ui.color(this, R.color.ss_text), bold = true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 8))
            col.addView(Ui.text(this, "Private chats, calls and voice notes.", 19f, Ui.color(this, R.color.ss_text), bold = true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            col.addView(Ui.spacer(this, 16))
            val proof = Ui.card(this)
            proof.addView(proofRow(R.drawable.ss_lock, "No phone or email needed. No contact upload."))
            proof.addView(proofRow(R.drawable.ss_person, "Just a unique #handle like #pinkelephant."))
            proof.addView(proofRow(R.drawable.ss_shield, "Encrypted on this phone. No server copy or account."))
            col.addView(proof)
            col.addView(Ui.primaryButton(this, "Get started") {
                draftHandle = Handles.generate()
                draftName = ""
                draftAvatar = "ss_shadow"
                discardDraftAvatarPhoto()
                navigate(Dest.CreateIdentity)
            })
            col.addView(Ui.secondaryButton(this, "I have an invite") {
                showInviteEntryDialog()
            })
            col.addView(Ui.textButton(this, "How it works") { navigate(Dest.SecurityExplainer) })
            col.addView(Ui.spacer(this, 12))
            col.addView(Ui.muted(this, "No account recovery or cloud backup. If you lose this phone, your chats are gone. Secret Squirrel is free of ads and trackers.", 12f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
    }

internal fun MainActivity.proofRow(iconRes: Int, text: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
            addView(Ui.icon(self, iconRes, "", 20, Ui.color(self, R.color.ss_outgoing)))
            addView(Ui.body(self, text, 14f).apply {
                setPadding(dp(10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
    }

internal fun MainActivity.showInviteEntryDialog() {
        val input = Ui.editText(this, "ss://invite?... or #handle")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("I have an invite")
            .setMessage("Paste an invite link or a #handle. You will create your own identity first.")
            .setView(wrap)
            .setPositiveButton("Continue") { _, _ ->
                val raw = input.text.toString().trim()
                if (Invites.parse(raw) == null) {
                    Ui.toast(this, "That invite does not look right.")
                } else {
                    pendingInvite = raw
                    draftHandle = Handles.generate()
                    draftName = ""
                    draftAvatar = "ss_shadow"
                    discardDraftAvatarPhoto()
                    navigate(Dest.CreateIdentity)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        Ui.secureDialog(this, dialog)
    }

internal fun MainActivity.renderCreateIdentity(): LinearLayout {
        if (draftHandle.isBlank()) draftHandle = Handles.generate()
        return centeredScroll { col ->
            col.addView(Ui.muted(this, "Step 1 of 2", 12f))
            col.addView(Ui.heading(this, "Choose your Secret Squirrel identity", 24f).apply { setPadding(0, dp(4), 0, dp(12)) })
            val avatar = avatarView(draftAvatar, draftAvatarMediaId, 104, if (draftAvatarMediaId.isNotBlank()) "Selected avatar: your photo" else "Selected avatar: ${Ui.avatarLabel(draftAvatar)}")
            avatar.layoutParams = LinearLayout.LayoutParams(dp(104), dp(104)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(avatar)
            col.addView(Ui.textButton(this, "Choose avatar or photo") {
                showAvatarPicker(draftAvatar, draftAvatarMediaId, "draft")
            })
            col.addView(Ui.muted(this, "Display name (optional)", 12f))
            val nameField = Ui.editText(this, "Name or nickname", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40, draftName)
            nameField.addTextChangedListener(simpleWatcher { draftName = it })
            col.addView(nameField)
            col.addView(Ui.muted(this, "People you message will see this. It does not have to be your real name, and you can change it later.", 12f))
            col.addView(Ui.spacer(this, 12))
            val handleCard = Ui.card(this)
            handleCard.addView(Ui.sectionLabel(this, "Your handle"))
            handleCard.addView(Ui.text(this, draftHandle, 26f, Ui.color(this, R.color.ss_outgoing), bold = true))
            handleCard.addView(Ui.muted(this, "This is how people find and add you. Handles are unique; your display name can be anything.", 13f))
            handleCard.addView(Ui.compactButton(this, "Give me another") {
                draftHandle = Handles.generate()
                render()
            }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) } })
            col.addView(handleCard)
            val reminder = Ui.card(this)
            reminder.addView(Ui.body(this, "This phone is your account. There is no recovery if you lose it — you can save a copy of anything you want to keep later.", 13f))
            col.addView(reminder)
            col.addView(Ui.primaryButton(this, "Continue") { createIdentityAndContinue(draftName) })
            col.addView(Ui.textButton(this, "Skip name for now") { createIdentityAndContinue("") })
        }
    }

internal fun MainActivity.createIdentityAndContinue(name: String) {
        val error = Handles.validateDisplayName(name)
        if (error != null) {
            Ui.alert(this, "Check that name", error)
            return
        }
        val handle = Handles.canonical(draftHandle)
        if (handle == null) {
            Ui.alert(this, "Check that handle", "Handles use lowercase letters and numbers.")
            return
        }
        val fingerprint = try {
            IdentityKeyStore.createFresh()
        } catch (e: Exception) {
            Ui.alert(this, "Identity key unavailable", "Secret Squirrel could not create a local identity key on this device.")
            return
        }
        data.identity = Identity(
            handle = handle,
            displayName = name.trim(),
            avatar = Handles.validAvatar(draftAvatar),
            fingerprint = fingerprint,
            phone = "",
            email = "",
            createdAt = System.currentTimeMillis(),
            avatarMediaId = draftAvatarMediaId
        )
        draftAvatarMediaId = ""
        hasIdentity = true
        save()
        pinStage = 0
        pinFirst = ""
        pinError = ""
        navigate(Dest.LockSetup)
    }

internal fun MainActivity.renderPinSetup(onboarding: Boolean, returnTo: Dest): LinearLayout {
        pinOnboarding = onboarding
        return centeredScroll { col ->
            if (onboarding) col.addView(Ui.muted(this, "Step 2 of 2", 12f))
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_professor)
                contentDescription = "Professor the Secret Squirrel"
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(130), dp(130)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            if (pinStage == 0) {
                col.addView(Ui.heading(this, "Lock Secret Squirrel", 24f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.body(this, "Use a 6-digit PIN so nobody else can open your chats.", 15f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.primaryButton(this, "Set a 6-digit PIN") {
                    pinStage = 1
                    pinFirst = ""
                    pinError = ""
                    render()
                })
                col.addView(Ui.secondaryButton(this, "Not now") {
                    if (onboarding) {
                        data.settings.appLockEnabled = false
                        store.clearPin()
                        save()
                        navigate(Dest.LocalOnlyNotice)
                    } else {
                        pinStage = 0
                        goBack()
                    }
                })
                col.addView(Ui.muted(this, "You can turn this on later in Settings. Messages on this phone are still encrypted at rest.", 12f).apply {
                    setPadding(0, dp(12), 0, 0)
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            } else {
                col.addView(Ui.heading(this, if (pinStage == 1) "Choose a 6-digit PIN" else "Confirm your PIN", 24f).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(Ui.spacer(this, 8))
                val pinField = Ui.editText(this, "6 digits", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6)
                pinField.gravity = Gravity.CENTER
                col.addView(pinField)
                if (pinError.isNotBlank()) {
                    col.addView(Ui.text(this, pinError, 13f, Color.rgb(184, 59, 50)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                }
                col.addView(Ui.muted(this, "No PIN hint and no recovery question. If you forget your PIN you must reset the app and lose local history.", 12f).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
                col.addView(Ui.primaryButton(this, "Continue") {
                    val pin = pinField.text.toString().trim()
                    if (!Regex("^\\d{6}$").matches(pin)) {
                        pinError = "Use exactly 6 digits."
                        render()
                    } else if (pinStage == 1) {
                        pinFirst = pin
                        pinStage = 2
                        pinError = ""
                        render()
                    } else if (pin != pinFirst) {
                        pinError = "PINs did not match. Try again."
                        pinStage = 1
                        pinFirst = ""
                        render()
                    } else {
                        if (pinBusy) return@primaryButton
                        pinBusy = true
                        // Deriving the PIN key is deliberately slow; keep it off the main thread.
                        io.execute {
                            val ok = try {
                                store.setPin(pin)
                                true
                            } catch (e: Exception) {
                                false
                            }
                            runOnUiThread {
                                pinBusy = false
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (!ok) {
                                    pinError = "Could not set the PIN. Try again."
                                    pinStage = 1
                                    pinFirst = ""
                                    render()
                                    return@runOnUiThread
                                }
                                data.settings.appLockEnabled = true
                                save()
                                store.recordPinSuccess()
                                pinStage = 0
                                pinFirst = ""
                                pinError = ""
                                if (onboarding) navigate(Dest.LocalOnlyNotice) else navigateRoot(returnTo)
                            }
                        }
                    }
                })
                col.addView(Ui.secondaryButton(this, "Back") {
                    pinStage = 0
                    pinFirst = ""
                    pinError = ""
                    render()
                })
            }
        }
    }

internal fun MainActivity.renderLocalOnlyNotice(): LinearLayout {
        return centeredScroll { col ->
            val image = ImageView(this).apply {
                setImageResource(R.drawable.ss_shadow)
                contentDescription = getString(R.string.mascot_content_description)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(160), dp(160)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(image)
            col.addView(Ui.heading(this, "This phone is your account.", 25f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "Secret Squirrel caches your messages, media and identity on this phone only. There is no account recovery, cloud backup or restore. If you clear Secret Squirrel's storage in Android settings, uninstall the app, or lose/reset this phone, your #handle and chat history are gone.", 15f))
            val card = Ui.card(this)
            card.addView(Ui.body(this, "Want to keep something? You can save a copy of chats, photos, voice notes or contacts from Settings whenever you choose.", 14f))
            col.addView(card)
            col.addView(Ui.primaryButton(this, "Start chatting") {
                data.settings.onboardingDone = true
                save()
                syncDirectoryProfile()
                if (SecureTextBridge.available) {
                    scheduleSecureSync()
                    updateSecureSync()
                    requestSecureNotificationPermissionIfNeeded()
                }
                consumePendingInviteOrChats()
            })
            col.addView(Ui.textButton(this, "How saving a copy works") {
                Ui.alert(
                    this,
                    "Save a copy",
                    "Go to Settings, then Save a copy. You can export your chats, media and contacts to files you choose. Saved files are not protected by Secret Squirrel's encryption, and there is no restore or import."
                )
            })
        }
    }

internal fun MainActivity.consumePendingInviteOrChats() {
        val raw = pendingInvite
        pendingInvite = null
        if (raw != null) {
            val invite = Invites.parse(raw)
            if (invite != null && !(invite.token.isNotBlank() && invite.isExpired())) {
                openInviteContact(invite) { contact ->
                    backStack.clear()
                    backStack.addLast(Dest.Chats)
                    current = Dest.FirstContact(contact.id)
                    render()
                }
                return
            }
        }
        navigateRoot(Dest.Chats)
    }

internal fun MainActivity.renderUnlock(): LinearLayout {
        return centeredScroll { col ->
            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ss_lock)
                imageTintList = android.content.res.ColorStateList.valueOf(Ui.color(self, R.color.ss_outgoing))
                contentDescription = "Locked"
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            }
            col.addView(icon)
            col.addView(Ui.heading(this, "Secret Squirrel", 26f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            col.addView(Ui.body(this, "Enter your 6-digit PIN", 15f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            val pinField = Ui.editText(this, "PIN", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6)
            pinField.gravity = Gravity.CENTER
            col.addView(pinField)
            val error = Ui.text(this, "", 13f, Color.rgb(184, 59, 50)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            col.addView(error)
            val initialWait = PinAttempts.remaining(store.pinLockState(System.currentTimeMillis()).lockedUntil, System.currentTimeMillis())
            if (initialWait > 0L) error.text = lockoutMessage(initialWait)
            col.addView(Ui.primaryButton(this, "Unlock") {
                if (pinBusy) return@primaryButton
                val now = System.currentTimeMillis()
                val wait = PinAttempts.remaining(store.pinLockState(now).lockedUntil, now)
                if (wait > 0L) {
                    error.text = lockoutMessage(wait)
                    pinField.setText("")
                    return@primaryButton
                }
                val pin = pinField.text.toString().trim()
                pinField.setText("")
                if (!Regex("^\\d{6}$").matches(pin)) {
                    error.text = self.getString(R.string.pin_enter_six)
                    return@primaryButton
                }
                pinBusy = true
                error.text = self.getString(R.string.pin_checking)
                // PIN key derivation is deliberately slow; keep it off the main thread.
                io.execute {
                    val outcome = try {
                        store.unlock(pin)
                    } catch (e: Exception) {
                        VaultStore.UnlockOutcome(false)
                    }
                    runOnUiThread {
                        pinBusy = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (outcome.ok) {
                            store.recordPinSuccess()
                            val unlocked = outcome.data
                            if (unlocked != null) {
                                data = unlocked
                                hasIdentity = data.identity.handle.isNotBlank()
                                if (outcome.needsSave) save()
                                startLegacyMediaMigration()
                            }
                            sessionUnlocked = true
                            backStack.clear()
                            current = when {
                                !data.settings.onboardingDone && hasIdentity -> Dest.LocalOnlyNotice
                                !data.settings.onboardingDone -> Dest.Welcome
                                else -> Dest.Chats
                            }
                            render()
                            if (data.settings.onboardingDone && hasIdentity) {
                                syncDirectoryProfile()
                                if (SecureTextBridge.available) {
                                    scheduleSecureSync()
                                    updateSecureSync()
                                    requestSecureNotificationPermissionIfNeeded()
                                }
                            }
                        } else {
                            val failedAt = System.currentTimeMillis()
                            val state = store.recordPinFailure(failedAt)
                            val limit = store.wipeAfterFailures()
                            if (limit > 0 && state.failures >= limit) {
                                beginIdentityDeletion { outcome ->
                                    Ui.alert(
                                        self,
                                        "Secret Squirrel erasure",
                                        "There were $limit incorrect PINs in a row, so Secret Squirrel started erasing your identity and all chats on this phone, as set in Settings.\n\n" +
                                            LocalDeletionMessages.complete(outcome)
                                    )
                                }
                                return@runOnUiThread
                            }
                            val nextWait = PinAttempts.remaining(state.lockedUntil, failedAt)
                            val base = if (nextWait > 0L) lockoutMessage(nextWait) else "Incorrect PIN. Try again."
                            val left = limit - state.failures
                            error.text = if (limit > 0 && left <= 3) {
                                "$base $left attempt${if (left == 1) "" else "s"} left before everything on this phone is erased."
                            } else {
                                base
                            }
                        }
                    }
                }
            })
            col.addView(Ui.textButton(this, "Forgot PIN?") {
                Ui.confirm(
                    this,
                    "No PIN recovery",
                    "There is no recovery. Resetting the app deletes your identity, keys and all chats on this phone.",
                    "Reset app"
                ) {
                    beginIdentityDeletion { outcome ->
                        Ui.alert(self, "App reset", LocalDeletionMessages.complete(outcome))
                    }
                }
            })
        }
    }
