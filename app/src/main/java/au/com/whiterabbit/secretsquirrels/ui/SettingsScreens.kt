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


internal fun MainActivity.renderSettings(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(12), dp(6))
        }
        bar.addView(Ui.title(this, "Settings", 28f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(bar)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(28))
        }

        val profile = Ui.card(this, 14).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { navigate(Dest.EditProfile) }
        }
        val profileRow = Ui.row(this)
        profileRow.addView(avatarView(data.identity.avatar, data.identity.avatarMediaId, 56, "Your avatar"))
        val profInfo = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        profInfo.addView(Ui.text(this, data.identity.displayName.ifBlank { data.identity.handle }, 17f, Ui.color(this, R.color.ss_text), bold = true))
        if (data.identity.displayName.isNotBlank()) {
            profInfo.addView(Ui.muted(this, data.identity.handle, 14f))
        }
        profileRow.addView(profInfo)
        profileRow.addView(Ui.text(this, "Edit", 14f, Ui.color(this, R.color.ss_outgoing), bold = true))
        profile.addView(profileRow)
        col.addView(profile)

        val posture = securityPosture
        if (posture != null && posture.hasWarnings()) {
            val warn = Ui.card(this, 12).apply {
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val details = buildString {
                        append("Root indicators: ${if (posture.rooted) "yes" else "no"}\n")
                        append("Hooking/tracing indicators: ${if (posture.hooked) "yes" else "no"}\n")
                        append("Debugger attached: ${if (posture.debugger) "yes" else "no"}\n")
                        append("Emulator indicators: ${if (posture.emulator) "yes" else "no"}\n")
                        append("Release signature verified: ${if (posture.signatureValid) "yes" else "no"}\n")
                        append("Hardware-backed key attestation: ${posture.hardwareBackedKey?.let { if (it) "yes" else "no" } ?: "not available"}\n\n")
                        append("These checks are advisory. A compromised device can read anything shown in the app.")
                    }
                    Ui.alert(self, "Device security notice", details)
                }
            }
            warn.addView(Ui.text(this, "Device security notice", 15f, Ui.color(this, R.color.ss_text), bold = true))
            warn.addView(Ui.muted(this, posture.summary() + " Tap for details.", 12f))
            col.addView(warn)
        }

        col.addView(Ui.sectionLabel(this, "Privacy & security"))
        val privacy = Ui.card(this, 8)
        privacy.addView(settingRow("App lock", if (data.settings.appLockEnabled) "On · PIN" else "Off", null) {
            showAppLockDialog()
        })
        if (data.settings.appLockEnabled) {
            privacy.addView(settingSwitchRow(
                "Erase after $MainActivity.WIPE_AFTER_FAILED_PINS wrong PINs",
                "Deletes your identity and every chat on this phone after $MainActivity.WIPE_AFTER_FAILED_PINS incorrect PINs in a row at the lock screen. There is no undo.",
                store.wipeAfterFailures() > 0
            ) { checked ->
                store.setWipeAfterFailures(if (checked) MainActivity.WIPE_AFTER_FAILED_PINS else 0)
                render()
            })
        }
        privacy.addView(settingSwitchRow(
            "Screen capture protection",
            "Blocks screenshots, screen recording and the recent-apps preview.",
            data.settings.screenCaptureProtection
        ) { checked ->
            data.settings.screenCaptureProtection = checked
            save()
            applySecureFlag()
            if (!checked) Ui.toast(this, "Screenshots and recent-app previews may now expose content.")
            render()
        })
        privacy.addView(settingSwitchRow(
            "Friends only",
            "Only people you've added as friends or invited can start a chat or call with you. Discovery only makes you findable; it does not let strangers connect. On by default.",
            data.settings.friendsOnly
        ) { checked ->
            data.settings.friendsOnly = checked
            save()
            Ui.toast(
                this,
                if (checked) "Only friends and invited people can connect."
                else "Anyone who finds your #handle can connect when the message relay is connected."
            )
            render()
        })
        privacy.addView(settingSwitchRow(
            "Discoverable by name",
            "Let people find you by searching your display name in the Secret Squirrel directory. Off by default.",
            data.settings.discoverName
        ) { checked ->
            data.settings.discoverName = checked
            save()
            syncDirectoryProfile()
        })
        if (data.identity.phone.isNotBlank()) {
            privacy.addView(settingSwitchRow(
                "Discoverable by phone",
                "Exact phone number lookup only. The directory stores a keyed hash, never the raw number. Off by default.",
                data.settings.discoverPhone
            ) { checked ->
                data.settings.discoverPhone = checked
                save()
                syncDirectoryProfile()
            })
        }
        if (data.identity.email.isNotBlank()) {
            privacy.addView(settingSwitchRow(
                "Discoverable by email",
                "Exact email lookup only. The directory stores a keyed hash, never the raw address. Off by default.",
                data.settings.discoverEmail
            ) { checked ->
                data.settings.discoverEmail = checked
                save()
                syncDirectoryProfile()
            })
        }
        privacy.addView(settingSwitchRow(
            "Discoverable nearby",
            "Answer nearby searches with a one-time random ID while the app is open. Your #handle, display name and key fingerprint are shared only after you approve a specific request. Off by default.",
            data.settings.discoverNearby
        ) { checked ->
            data.settings.discoverNearby = checked
            save()
            updateNearbyDiscovery()
            if (checked) Ui.toast(this, "Nearby discovery is on while Secret Squirrel is open.")
        })
        privacy.addView(settingSwitchRow(
            "Discoverable to Comsend users",
            ComsendDisclosure.WARNING + " Off by default. Lets opt-in Comsend users find your #handle for mixed chats when the Comsend bridge is connected.",
            data.settings.discoverComsend
        ) { checked ->
            if (checked) {
                confirmComsendMixedChat(onCancel = { render() }) {
                    data.settings.discoverComsend = true
                    save()
                    render()
                }
            } else {
                data.settings.discoverComsend = false
                save()
            }
        })
        privacy.addView(settingRow("Default disappearing messages", Formatting.disappearingLabel(data.settings.defaultDisappearing), null) {
            chooseDisappearing(data.settings.defaultDisappearing) { seconds ->
                data.settings.defaultDisappearing = seconds
                save()
                render()
            }
        })
        privacy.addView(settingRow("Notification previews", Formatting.previewLabel(data.settings.previews), null) {
            choosePreview(data.settings.previews) { value ->
                data.settings.previews = value
                save()
                render()
            }
        })
        privacy.addView(settingRow("Blocked contacts", data.contacts.count { it.blocked }.toString(), null) {
            navigate(Dest.Blocked)
        })
        privacy.addView(settingSwitchRow(
            "Read receipts",
            "Off by default. Turning on lets contacts know when you read their messages.",
            data.settings.readReceipts
        ) { checked ->
            data.settings.readReceipts = checked
            save()
        })
        col.addView(privacy)
        col.addView(Ui.muted(this, "Discovery switches are saved on this phone and synced to the Secret Squirrel directory. Only the fields you turn on are shared; searches are not logged. Discoverable nearby also answers same-Wi-Fi searches while the app is open.", 12f).apply {
            setPadding(dp(4), 0, dp(4), dp(8))
        })

        col.addView(Ui.sectionLabel(this, "Chats & media"))
        val chatsMedia = Ui.card(this, 8)
        chatsMedia.addView(settingRow("Auto-download media", Formatting.autoDownloadLabel(data.settings.autoDownload), null) {
            chooseAutoDownload(data.settings.autoDownload) { value ->
                data.settings.autoDownload = value
                save()
                render()
            }
        })
        chatsMedia.addView(settingRow("Voice note length", "Up to 5 minutes per note", null) {
            Ui.alert(this, "Voice notes", "Voice notes can be up to 5 minutes long. They are encrypted on this phone before they are stored, and there is no transcription or archive.")
        })
        chatsMedia.addView(settingRow("Contacts", data.contacts.size.toString(), null) { navigate(Dest.Contacts) })
        chatsMedia.addView(settingRow("Save a copy", "Export chats, media or contacts yourself", null) { navigate(Dest.SaveCopy) })
        chatsMedia.addView(settingRow("Storage", formatSize(store.sizeBytes()), null) {
            Ui.alert(
                this,
                "Local storage",
                "Messages and media are cached encrypted on this phone only.\n\nClearing Secret Squirrel's storage in Android settings, uninstalling the app, or wiping the phone deletes your chat history and identity. There is no server copy and no recovery."
            )
        })
        col.addView(chatsMedia)

        col.addView(Ui.sectionLabel(this, "About"))
        val about = Ui.card(this, 8)
        about.addView(settingRow("How Secret Squirrel protects you", "", null) { navigate(Dest.SecurityExplainer) })
        about.addView(settingRow("All policies on comsend.com.au", "Terms, privacy, security, threat model and Comsend mixed-chat notice", null) {
            openPolicyUrl(ComsendDisclosure.POLICY_HUB)
        })
        about.addView(settingRow("Privacy policy", "", null) {
            showPolicyDialog(
                "Privacy policy",
                "Secret Squirrel keeps your identity, messages, media and contacts encrypted on this phone. No phone number, email or contact upload is required. Optional profile phone/email and local contacts stay on the phone. If you turn on a discovery switch, the Secret Squirrel directory stores your handle, public key fingerprint and only that opted-in field (display name, or a keyed hash for phone/email); no raw phone or email is stored. Nearby discovery answers same-Wi-Fi probes with only a one-time random ID; your handle, display name, public key and key fingerprint are shared only after you approve a reveal request, encrypted and signed in v3.\n\nFriends only is on by default: only contacts you add as friends or people who accept your active invite link can start a chat or call with you. Invite links carry a random token, expire after 7 days and can be revoked and replaced. Discovery switches only make you findable and do not override Friends only.\n\nThere is no account recovery or app cloud backup. Directory searches are not logged; operational directory snapshots are root-only, kept at most 30 days, and expired rows are purged on restore. Report transmission is not connected in this preview, so reports stay on this phone.\n\nMixed Comsend chats: ${ComsendDisclosure.WARNING} ${ComsendDisclosure.WITHHELD} What you send can identify you, your #handle is the same across chats, and the bridge sees network details needed to deliver messages.",
                ComsendDisclosure.PRIVACY_URL
            )
        })
        about.addView(settingRow("Terms & conditions", "", null) {
            showPolicyDialog(
                "Terms & conditions",
                "Secret Squirrel is for private conversations. Do not use it for unlawful threats, harassment or illegal content. You are responsible for files you save or share outside the app. This build has the Secret Squirrel directory connected for people search; the message relay, Comsend bridge and calls are not connected.\n\nFriends only is on by default: only friends or people you invite can start a chat or call with you. Invite links expire after 7 days and can be revoked and replaced. Discovery switches make you findable in directory search only when you turn them on; you can turn them off at any time.\n\nEnd-to-end encrypted messaging is designed for the future 0.3.0 transport; in this 0.2.8 preview messages stay on this phone and the relay is not connected, so do not treat it as operational E2EE or Signal-equivalent security. ${ComsendDisclosure.WARNING} ${ComsendDisclosure.WITHHELD} What you send can identify you, your #handle is the same across chats, and the Comsend bridge sees network details needed to deliver messages. Mixed Comsend chats are opt-in, and the app warns you before you add a Comsend contact, accept a mixed chat or turn on Comsend discovery. By opting in you accept that Comsend records the mixed chat.",
                ComsendDisclosure.TERMS_URL
            )
        })
        about.addView(settingRow("Open-source licences / security policy", "", null) {
            showPolicyDialog(
                "Open-source licences and security policy",
                "Built with AndroidX Core, AppCompat, Material Components and ConstraintLayout under the Apache License 2.0.\n\nReport security issues privately to ian@white-rabbit.com.au. Do not include live secrets or production data.\n\nSecurity policy, threat model and the Comsend mixed-chat notice are published on comsend.com.au.\n\nDirectory lookups use HTTPS to comsend.com.au with certificate pinning. The message relay and calls are not connected yet.",
                ComsendDisclosure.SECURITY_URL
            )
        })
        about.addView(settingRow("Comsend mixed chats notice", "Not end-to-end encrypted · recorded by Comsend", null) {
            showPolicyDialog(
                "Comsend mixed chats",
                ComsendDisclosure.WARNING + "\n\n" + ComsendDisclosure.WITHHELD + "\n\nWhat you send can identify you. Your #handle is the same across chats, and the Comsend bridge sees network details needed to deliver messages. Comsend and Secret Squirrel are operated by White Rabbit Project (trading as Comsend).",
                ComsendDisclosure.MIXED_CHAT_URL
            )
        })
        about.addView(settingRow(
            "Directory sync",
            if (data.settings.directorySyncPending) "Pending — retrying automatically" else "Confirmed",
            null
        ) {
            if (data.settings.directorySyncPending) {
                Ui.toast(this, "Retrying directory sync…")
                syncDirectoryProfile()
            }
        })
        about.addView(settingRow("App version", "0.2.8 (10) · local preview", null) {
            Ui.alert(this, "Secret Squirrel", "Version 0.2.8 (10)\nPackage au.com.whiterabbit.secretsquirrels\n\nLocal-first preview. The Secret Squirrel directory is connected for people search; the message relay, Comsend bridge and calls are not connected yet.")
        })
        col.addView(about)

        col.addView(Ui.sectionLabel(this, "Danger zone"))
        val danger = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { navigate(Dest.DeleteIdentity) }
        }
        danger.addView(Ui.text(this, "Delete identity and local history", 15f, Color.rgb(184, 59, 50), bold = true))
        danger.addView(Ui.muted(this, "Erase this phone's identity, keys, messages and media. No server copy exists.", 12f))
        col.addView(danger)

        scroll.addView(col, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll)
        addBottomNav(root, "settings")
        return root
    }

internal fun MainActivity.settingRow(title: String, value: String, trailingIcon: Int?, onClick: (() -> Unit)?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(Ui.body(this, title, 15f))
        // Long values belong under the title as a subtitle. A long single-line
        // value on the right squeezes the title column until the title runs
        // vertically. Short values stay right-aligned with a width cap.
        val longValue = value.length > 30
        if (value.isNotBlank() && longValue) {
            texts.addView(Ui.muted(this, value, 13f).apply { setPadding(0, dp(2), 0, 0) })
        }
        row.addView(texts)
        if (value.isNotBlank() && !longValue) {
            row.addView(Ui.muted(this, value, 13f).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = dp(160)
                setPadding(dp(8), 0, dp(6), 0)
            })
        }
        if (onClick != null) {
            row.addView(Ui.icon(this, trailingIcon ?: R.drawable.ss_next, "", 18, Ui.color(this, R.color.ss_secondary)))
        }
        return row
    }

internal fun MainActivity.settingSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(Ui.body(this, title, 15f))
        if (subtitle.isNotBlank()) texts.addView(Ui.muted(this, subtitle, 12f))
        row.addView(texts)
        val sw = Ui.switch(this, checked) { value -> onChange(value) }
        sw.contentDescription = title
        row.addView(sw)
        return row
    }

internal fun MainActivity.formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
