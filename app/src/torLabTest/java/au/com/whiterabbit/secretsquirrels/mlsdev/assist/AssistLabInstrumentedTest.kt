package au.com.whiterabbit.secretsquirrels.mlsdev.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AssistLabInstrumentedTest {
    @get:Rule
    val coarseLocationOnly: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun allTexts(root: View): List<String> {
        val result = ArrayList<String>()
        fun walk(view: View) {
            if (view is TextView) result.add(view.text.toString())
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(root)
        return result
    }

    private fun findButton(root: View, label: String): Button? {
        if (root is Button && root.text.toString() == label) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findButton(root.getChildAt(i), label)
                if (found != null) return found
            }
        }
        return null
    }

    private fun findCheckBox(root: View, label: String): CheckBox? {
        if (root is CheckBox && root.text.toString() == label) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findCheckBox(root.getChildAt(i), label)
                if (found != null) return found
            }
        }
        return null
    }

    @Test
    fun profileStoreEncryptsReadsAndClearsSyntheticProfile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProfileStore(context)
        val file = File(context.noBackupFilesDir, "assist-lab.bin")
        store.clear()
        try {
            val profile = JSONObject()
                .put("c0", "SyntheticDad")
                .put("phone", "+61400000000")
                .put("voice", true)
                .put("manual", true)
            store.save(profile)
            assertTrue("profile file created", file.exists())
            val raw = file.readBytes()
            assertFalse(
                "encrypted profile must not contain synthetic alias in plaintext",
                String(raw, Charsets.ISO_8859_1).contains("SyntheticDad")
            )
            val read = ProfileStore(context).read()
            assertEquals("SyntheticDad", read.getString("c0"))
            assertEquals("+61400000000", read.getString("phone"))
            assertTrue(read.getBoolean("voice"))
            assertTrue(read.getBoolean("manual"))
        } finally {
            store.clear()
        }
        assertFalse("profile file removed", file.exists())
        assertEquals("empty profile after clear", 0, ProfileStore(context).read().length())
    }

    @Test
    fun activityStartsInDryRunModeWithNoDispatch() {
        val scenario = ActivityScenario.launch(AssistLabActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val texts = allTexts(activity.findViewById(android.R.id.content))
                assertTrue(
                    "lab banner visible",
                    texts.any { it.contains("SECRET SQUIRREL") }
                )
                assertTrue(
                    "dry-run warning visible",
                    texts.any { it.contains("No messages sent. No monitoring service.") }
                )
                assertTrue(
                    "public preview remains preview-only",
                    texts.contains("Public SOS · preview only")
                )
                assertTrue(
                    "contacts/settings remain available",
                    texts.contains("Trusted contacts & settings")
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun publicAlertPreviewPageRendersPreviewOnly() {
        val scenario = ActivityScenario.launch(AssistLabActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val publicPage = findButton(root, "Public SOS · preview only")
                assertTrue("public preview entry present", publicPage != null)
                publicPage!!.performClick()
                val pageTexts = allTexts(activity.findViewById(android.R.id.content))
                assertTrue(
                    "public alert simulator visible",
                    pageTexts.contains("Public alert simulator")
                )
                assertTrue(
                    "public warning visible",
                    pageTexts.any { it.contains("Unencrypted and unverified") }
                )
                val preview = findButton(
                    activity.findViewById(android.R.id.content), "Preview MEDICAL"
                )
                assertTrue("preview action present", preview != null)
                preview!!.performClick()
                val rendered = allTexts(activity.findViewById(android.R.id.content))
                assertTrue(
                    "preview shows TEST ONLY framing without dispatch",
                    rendered.any {
                        it.startsWith("TEST ONLY · SOS MED") &&
                            it.endsWith("ASCII bytes before link framing")
                    }
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun approximateLocationOnlyIsSafeAndDoesNotClaimPreciseFix() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(
            "coarse permission granted by rule",
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        )
        assertEquals(
            "fine permission remains denied",
            PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        )
        val scenario = ActivityScenario.launch(AssistLabActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val publicPage = findButton(root, "Public SOS · preview only")
                assertTrue("public preview entry present", publicPage != null)
                publicPage!!.performClick()
                val share = findCheckBox(
                    activity.findViewById(android.R.id.content),
                    "Include current coordinates in this preview"
                )
                assertTrue("location checkbox present", share != null)
                share!!.isChecked = true
                val preview = findButton(
                    activity.findViewById(android.R.id.content), "Preview MEDICAL"
                )
                assertTrue("preview action present", preview != null)
                preview!!.performClick()
                val denied = allTexts(activity.findViewById(android.R.id.content))
                assertTrue(
                    "coarse-only grant must not claim a precise GPS fix",
                    denied.any { it.contains("No fresh GPS") }
                )
                share.isChecked = false
                preview.performClick()
                val withoutLocation = allTexts(activity.findViewById(android.R.id.content))
                assertTrue(
                    "preview still works without location",
                    withoutLocation.any { it.startsWith("TEST ONLY · SOS MED") }
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun textLabExposesAssistanceLabLaunchAction() {
        val scenario = ActivityScenario.launch(
            au.com.whiterabbit.secretsquirrels.mlsdev.TextLab::class.java
        )
        try {
            scenario.onActivity { activity ->
                val texts = allTexts(activity.findViewById(android.R.id.content))
                assertTrue(
                    "TextLab launch action present",
                    texts.contains("Assistance lab (test only)…")
                )
            }
        } finally {
            scenario.close()
        }
    }
}
