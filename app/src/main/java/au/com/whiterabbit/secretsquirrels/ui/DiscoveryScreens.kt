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


internal fun MainActivity.syncDirectoryProfile() {
        if (!data.settings.onboardingDone || data.identity.handle.isBlank() || data.identity.fingerprint.isBlank()) return
        val identity = data.identity.copy()
        val settings = data.settings.copy()
        val request = directorySync.begin()
        directorySyncRetryScheduled = false
        if (!data.settings.directorySyncPending) {
            data.settings.directorySyncPending = true
            save()
        }
        io.execute {
            if (!directorySync.isCurrent(request)) return@execute
            val result = try {
                DirectoryClient.register(identity, settings)
            } catch (_: Exception) {
                DirectoryRegisterResult.FAILED
            }
            if (!directorySync.isIdentityCurrent(request)) {
                // The identity was deleted while this request was in flight; remove the
                // stale directory row it may just have created.
                if (result == DirectoryRegisterResult.REGISTERED) {
                    try {
                        DirectoryClient.unregister(identity.handle, identity.fingerprint)
                    } catch (_: Exception) {
                    }
                }
                return@execute
            }
            if (!directorySync.isCurrent(request)) {
                // A newer profile/discovery state is already queued on this executor.
                return@execute
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // Revalidate epoch + generation on the UI thread immediately before touching
                // pending state: a privacy change may have happened while this callback was queued.
                if (!directorySync.isCurrent(request)) return@runOnUiThread
                when (result) {
                    DirectoryRegisterResult.REGISTERED -> {
                        directoryHandleRetryCount = 0
                        if (directorySync.shouldClearPending(request, data.settings.directorySyncPending)) {
                            data.settings.directorySyncPending = false
                            save()
                        }
                    }
                    DirectoryRegisterResult.HANDLE_TAKEN -> handleDirectoryHandleClash()
                    DirectoryRegisterResult.FAILED -> if (!directorySyncRetryScheduled) {
                        directorySyncRetryScheduled = true
                        uiHandler.postDelayed({
                            directorySyncRetryScheduled = false
                            if (directorySync.isCurrent(request) &&
                                data.settings.directorySyncPending &&
                                data.settings.onboardingDone &&
                                hasIdentity && sessionUnlocked
                            ) {
                                syncDirectoryProfile()
                            }
                        }, MainActivity.DIRECTORY_SYNC_RETRY_MS)
                    }
                }
            }
        }
    }

internal fun MainActivity.handleDirectoryHandleClash() {
        if (!hasIdentity || !sessionUnlocked || data.identity.handle.isBlank()) return
        val previous = data.identity.handle
        val candidate = HandleClaimPolicy.nextHandle(previous, directoryHandleRetryCount)
        if (candidate == null) {
            directorySyncRetryScheduled = false
            Ui.alert(
                this,
                "Handle unavailable",
                "Secret Squirrel could not claim $previous in the directory after several attempts. Choose another handle when you next edit your profile, or try again later."
            )
            return
        }
        directoryHandleRetryCount++
        data.identity.handle = candidate
        save()
        updateNearbyDiscovery()
        Ui.toast(this, "That handle was already taken. Your new handle is $candidate")
        syncDirectoryProfile()
    }

internal fun MainActivity.updateNearbyDiscovery() {
        if (cleanupBlocked != null) {
            NearbyDiscovery.localProfile = null
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.onRevealRequested = null
            return
        }
        val peer = if (hasIdentity && data.identity.handle.isNotBlank() && data.identity.fingerprint.isNotBlank()) {
            val showName = data.settings.discoverName && data.identity.displayName.isNotBlank()
            NearbyPeer(
                handle = data.identity.handle,
                displayName = if (showName) data.identity.displayName.trim() else "",
                fingerprint = data.identity.fingerprint.lowercase(),
                avatar = if (data.identity.avatarMediaId.isBlank()) data.identity.avatar else "",
                publicKey = IdentityKeyStore.publicKeyBase64().orEmpty(),
            )
        } else {
            null
        }
        NearbyDiscovery.localProfile = peer
        val active = data.settings.onboardingDone && sessionUnlocked && hasIdentity &&
            data.settings.discoverNearby && peer != null
        if (active) {
            NearbyDiscovery.onRevealRequested = { request -> handleNearbyRevealRequest(request) }
            NearbyDiscovery.startResponder(this)
        } else {
            NearbyDiscovery.stopResponder()
            NearbyDiscovery.onRevealRequested = null
        }
    }

internal fun MainActivity.handleNearbyRevealRequest(request: NearbyRevealRequest) {
        uiHandler.post {
            if (isFinishing || isDestroyed || !sessionUnlocked || !hasIdentity || !data.settings.discoverNearby) {
                NearbyDiscovery.denyReveal(request.requestId)
                return@post
            }
            Ui.confirm(
                this,
                "Share your identity nearby?",
                "Someone on this Wi-Fi asked to see your #handle, display name and key fingerprint. Allow only if you are willing to be identified on this network. The request expires automatically.",
                "Allow",
                onCancel = { NearbyDiscovery.denyReveal(request.requestId) }
            ) {
                NearbyDiscovery.approveReveal(request.requestId)
            }
        }
    }

internal fun MainActivity.renderSearch(): LinearLayout {
        return screenScaffold("Find someone") { col ->
            val input = Ui.editText(this, "Name, #handle, phone or email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            col.addView(input)
            col.addView(Ui.muted(this, "Search saved contacts and the Secret Squirrel directory. Name, phone and email results only include people who turned on that discovery switch.", 12f))
            val results = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, dp(4))
            }
            col.addView(results)
            input.addTextChangedListener(simpleWatcher { updateSearchResults(results, it) })
            updateSearchResults(results, "")
            col.addView(Ui.muted(this, "Searches are not saved or logged by the directory.", 12f).apply { setPadding(0, dp(14), 0, 0) })

            col.addView(Ui.sectionLabel(this, "Nearby"))
            col.characterBanner(CharacterStyle.DASH)
            col.addView(Ui.muted(this, "Find nearby devices without sharing your identity. Each person confirms before their profile is revealed.", 12f))
            val nearbyResults = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            col.addView(nearbyResults)
            col.addView(Ui.secondaryButton(this, "Search nearby") {
                val generation = ++nearbyFlowGeneration
                nearbyResults.removeAllViews()
                nearbyResults.addView(Ui.muted(this, "Searching nearby…", 13f))
                nearbyIo.execute {
                    val advertisers = NearbyDiscovery.discover()
                    runOnUiThread {
                        if (generation != nearbyFlowGeneration || isFinishing || isDestroyed || current != Dest.Search) return@runOnUiThread
                        nearbyResults.removeAllViews()
                        if (advertisers.isEmpty()) {
                            nearbyResults.addView(Ui.muted(this, "No discoverable devices found. Ask them to turn on Discoverable nearby and join the same Wi-Fi.", 13f))
                        } else {
                            nearbyResults.addView(Ui.sectionLabel(this, "Nearby devices"))
                            for (advertiser in advertisers) {
                                nearbyResults.addView(nearbyAdvertiserRow(advertiser, nearbyResults))
                            }
                            nearbyResults.addView(Ui.muted(this, "Identity stays hidden until they approve your request.", 12f).apply { setPadding(0, dp(6), 0, 0) })
                        }
                    }
                }
            })
            syncDirectoryProfile()
        }
    }

internal fun MainActivity.updateSearchResults(container: LinearLayout, query: String) {
        val generation = ++directorySearchGeneration
        container.removeAllViews()
        val q = query.trim()
        if (q.isEmpty()) {
            if (data.contacts.isNotEmpty()) {
                container.addView(Ui.sectionLabel(this, "Saved contacts"))
                for (c in data.contacts.sortedBy { it.label().lowercase() }) container.addView(contactRow(c))
            } else {
                container.addView(Ui.muted(this, "Try a name, #handle, phone or email. You can also share your code and ask someone to send theirs.", 13f))
            }
            return
        }
        val qLower = q.lowercase()
        val matched = data.contacts.filter { c ->
            c.displayName.contains(q, ignoreCase = true) ||
                c.handle.contains(qLower, ignoreCase = true) ||
                (c.handle.isNotBlank() && c.handle.removePrefix("#") == qLower.removePrefix("#")) ||
                (c.phone.isNotBlank() && PhoneNumbers.matchesSaved(c.phone, q)) ||
                (c.email.isNotBlank() && c.email.equals(q, ignoreCase = true))
        }.sortedBy { it.label().lowercase() }
        if (matched.isNotEmpty()) {
            container.addView(Ui.sectionLabel(this, "Saved contacts"))
            for (c in matched) container.addView(contactRow(c))
        }
        if (q.length < 2) {
            container.addView(Ui.muted(this, "Type at least two characters to search the directory.", 13f).apply { setPadding(0, dp(8), 0, 0) })
            return
        }
        val status = Ui.muted(this, "Searching the directory…", 13f).apply { setPadding(0, dp(8), 0, 0) }
        container.addView(status)
        val handle = Handles.canonical(q)
        uiHandler.postDelayed({
            if (generation != directorySearchGeneration) return@postDelayed
            io.execute {
                val results: Result<List<DirectoryResult>> = try {
                    Result.success(DirectoryClient.search(q))
                } catch (e: Exception) {
                    Result.failure(e)
                }
                runOnUiThread {
                    if (generation != directorySearchGeneration || isFinishing || isDestroyed) return@runOnUiThread
                    container.removeView(status)
                    val remote = results.getOrNull()
                    if (remote == null) {
                        container.addView(Ui.muted(this, "Could not reach the directory. Check your connection and try again.", 13f).apply { setPadding(0, dp(6), 0, 0) })
                        return@runOnUiThread
                    }
                    val fresh = remote.filterNot { r -> data.contacts.any { it.handle.equals(r.handle, ignoreCase = true) && !it.blocked } }
                    if (fresh.isNotEmpty()) {
                        container.addView(Ui.sectionLabel(this, if (q.startsWith("#")) "Directory result" else "People on Secret Squirrel"))
                        for (r in fresh) container.addView(directoryResultRow(r))
                        container.addView(Ui.muted(this, "Check the #handle and verify the safety number before sharing anything private.", 12f).apply { setPadding(0, dp(6), 0, 0) })
                        return@runOnUiThread
                    }
                    if (matched.isNotEmpty()) return@runOnUiThread
                    if (handle != null) {
                        val card = Ui.card(this, 14)
                        card.addView(Ui.heading(this, handle, 20f))
                        card.addView(Ui.muted(this, "That #handle is not in the directory. You can still add it as a local contact and start a local conversation.", 13f).apply { setPadding(0, dp(6), 0, dp(8)) })
                        card.addView(Ui.compactButton(this, "Add as local contact") {
                            val contact = ContactPolicy.newDiscoveredContact(
                                handle = handle,
                                displayName = "",
                                avatar = "ss_pip",
                                fingerprint = "",
                                discoveredVia = "handle"
                            )
                            data.contacts.add(contact)
                            save()
                            navigate(Dest.FirstContact(contact.id))
                        })
                        container.addView(card)
                    } else {
                        container.addView(Ui.muted(this, "No discoverable person matched. They may have discovery off — search their exact #handle instead.", 13f).apply { setPadding(0, dp(6), 0, 0) })
                    }
                }
            }
        }, 350L)
    }

internal fun MainActivity.directoryResultRow(result: DirectoryResult): LinearLayout {
        val card = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openDirectoryResult(result) }
        }
        val row = Ui.row(this)
        row.addView(avatarView(result.safeAvatar(), "", 42, "${result.label()} avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(Ui.text(this, result.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
        if (result.handle != result.label()) info.addView(Ui.muted(this, result.handle, 12f))
        val via = when (result.match) {
            "handle" -> "Exact #handle"
            "phone" -> "Phone match"
            "email" -> "Email match"
            else -> "Discoverable name"
        }
        val trust = if (result.cardVerified) "Signed profile" else "Unverified identity"
        info.addView(Ui.muted(this, "Directory · $via · $trust", 11f))
        row.addView(info)
        row.addView(Ui.icon(this, R.drawable.ss_next, "", 18, Ui.color(this, R.color.ss_secondary)))
        card.addView(row)
        return card
    }

internal fun MainActivity.openDirectoryResult(result: DirectoryResult) {
        val existing = data.contacts.firstOrNull { it.handle.equals(result.handle, ignoreCase = true) }
        if (existing != null && ContactPolicy.changesSavedKey(existing, result.fingerprint)) {
            Ui.confirm(
                this,
                "Identity changed — verification required",
                "The directory now lists a different identity key for ${result.handle}. Only continue if they reinstalled or replaced their phone. The contact will be marked as needing safety-number verification.",
                "Replace key and continue"
            ) {
                saveDirectoryContact(existing, result)
            }
            return
        }
        val contact = existing ?: ContactPolicy.newDiscoveredContact(
            handle = result.handle,
            displayName = result.displayName,
            avatar = result.safeAvatar(),
            fingerprint = result.fingerprint,
            discoveredVia = "directory"
        ).also { data.contacts.add(it) }
        saveDirectoryContact(contact, result)
    }

internal fun MainActivity.saveDirectoryContact(contact: Contact, result: DirectoryResult) {
        if (result.displayName.isNotBlank()) contact.displayName = result.displayName
        if (result.fingerprint.isNotBlank()) {
            ContactPolicy.applyFingerprint(contact, result.fingerprint, profileSigned = result.cardVerified)
        } else {
            contact.profileSigned = result.cardVerified
        }
        save()
        navigate(Dest.FirstContact(contact.id))
    }

internal fun MainActivity.nearbyAdvertiserRow(advertiser: NearbyAdvertiser, container: LinearLayout): LinearLayout {
        val card = Ui.card(this, 12)
        val row = Ui.row(this)
        row.addView(avatarView("ss_pip", "", 42, "Nearby device avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(Ui.text(this, "Nearby device", 15f, Ui.color(this, R.color.ss_text), bold = true))
        info.addView(Ui.muted(this, "ID ${advertiser.shortId()} · identity hidden", 12f))
        info.addView(Ui.muted(this, "Same Wi-Fi", 11f))
        row.addView(info)
        card.addView(row)
        card.addView(Ui.compactButton(this, "Ask to reveal") {
            if (nearbyRevealInFlight) {
                Ui.toast(this, "Wait for the current nearby request to finish.")
                return@compactButton
            }
            val generation = nearbyFlowGeneration
            nearbyRevealInFlight = true
            (card.parent as? LinearLayout)?.removeView(card)
            val waiting = Ui.muted(this, "Waiting for their confirmation…", 13f)
            container.addView(waiting)
            nearbyIo.execute {
                val outcome = NearbyDiscovery.requestReveal(advertiser)
                runOnUiThread {
                    nearbyRevealInFlight = false
                    if (generation != nearbyFlowGeneration || isFinishing || isDestroyed || current != Dest.Search) return@runOnUiThread
                    container.removeView(waiting)
                    when (outcome) {
                        is NearbyRevealOutcome.Revealed -> {
                            if (outcome.peer.fingerprint.equals(data.identity.fingerprint, ignoreCase = true)) {
                                container.addView(Ui.muted(this, "That is this device.", 13f))
                            } else {
                                container.addView(Ui.sectionLabel(this, "Signed profile revealed"))
                                container.addView(nearbyResultRow(outcome.peer))
                                container.addView(Ui.muted(this, "Ask them to confirm the safety number before sharing anything private.", 12f).apply {
                                    setPadding(0, dp(6), 0, 0)
                                })
                            }
                        }
                        NearbyRevealOutcome.Declined ->
                            container.addView(Ui.muted(this, "They declined to share their identity.", 13f))
                        NearbyRevealOutcome.TimedOut ->
                            container.addView(Ui.muted(this, "No response — the request expired.", 13f))
                        NearbyRevealOutcome.AuthenticationFailed ->
                            container.addView(Ui.muted(this, "The nearby response could not be authenticated.", 13f))
                    }
                }
            }
        })
        return card
    }

internal fun MainActivity.nearbyResultRow(peer: NearbyPeer): LinearLayout {
        val card = Ui.card(this, 12).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openNearbyResult(peer) }
        }
        val row = Ui.row(this)
        row.addView(avatarView(peer.safeAvatar(), "", 42, "${peer.label()} avatar"))
        val info = Ui.column(this).apply {
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(Ui.text(this, peer.label(), 15f, Ui.color(this, R.color.ss_text), bold = true))
        if (peer.handle != peer.label()) info.addView(Ui.muted(this, peer.handle, 12f))
        info.addView(Ui.muted(this, "Nearby · Signed profile · confirm safety number", 11f))
        row.addView(info)
        row.addView(Ui.icon(this, R.drawable.ss_next, "", 18, Ui.color(this, R.color.ss_secondary)))
        card.addView(row)
        return card
    }

internal fun MainActivity.openNearbyResult(peer: NearbyPeer) {
        val existing = data.contacts.firstOrNull { it.handle.equals(peer.handle, ignoreCase = true) }
        if (existing != null && ContactPolicy.changesSavedKey(existing, peer.fingerprint)) {
            Ui.confirm(
                this,
                "Identity changed — verification required",
                "The nearby device now presents a different identity key for ${peer.handle}. Only continue if they reinstalled or replaced their phone. The contact will be marked as needing safety-number verification.",
                "Replace key and continue"
            ) {
                saveNearbyContact(existing, peer)
            }
            return
        }
        val contact = existing ?: ContactPolicy.newDiscoveredContact(
            handle = peer.handle,
            displayName = peer.displayName,
            avatar = peer.safeAvatar(),
            fingerprint = peer.fingerprint,
            discoveredVia = "nearby"
        ).also { data.contacts.add(it) }
        saveNearbyContact(contact, peer)
    }

internal fun MainActivity.saveNearbyContact(contact: Contact, peer: NearbyPeer) {
        if (peer.displayName.isNotBlank()) contact.displayName = peer.displayName
        if (peer.fingerprint.isNotBlank()) {
            ContactPolicy.applyFingerprint(contact, peer.fingerprint, profileSigned = peer.publicKey.isNotBlank())
        } else {
            contact.profileSigned = peer.publicKey.isNotBlank()
        }
        save()
        navigate(Dest.FirstContact(contact.id))
    }
