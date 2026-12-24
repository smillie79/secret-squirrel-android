package au.com.whiterabbit.secretsquirrels.mlsdev.transparency

import android.content.Context
import android.content.DialogInterface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransparencyInstrumentedTest {
    private fun allViews(root: View): List<View> {
        val result = ArrayList<View>()
        fun walk(view: View) {
            result.add(view)
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(root)
        return result
    }

    private fun texts(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun findTagged(root: View, tag: String): View? =
        allViews(root).firstOrNull { it.tag == tag }

    private fun clearPrefs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(
            "au.com.whiterabbit.secretsquirrels.mlsdev.transparency.TransparencyActivity",
            Context.MODE_PRIVATE
        ).edit().clear().commit()
    }

    @Test
    fun allFeaturesHaveShortDisclosureInfoAndAccessibleControls() {
        clearPrefs()
        val scenario = ActivityScenario.launch(TransparencyActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val labels = texts(root)
                assertTrue(labels.contains("Safety & privacy"))
                assertTrue(labels.any {
                    it.contains("Nothing is enabled until you confirm its disclosure")
                })
                val disclosures = Transparency.all(Transparency.InstalledBuild.TOR_LAB)
                assertTrue(disclosures.size == 8)
                for (disclosure in disclosures) {
                    assertTrue("feature label ${disclosure.label}", labels.contains(disclosure.label))
                    val info = findTagged(root, "info:${disclosure.feature.name}")
                    val enable = findTagged(root, "enable:${disclosure.feature.name}")
                    assertNotNull("info button ${disclosure.feature}", info)
                    assertNotNull("enable button ${disclosure.feature}", enable)
                    assertTrue("info accessible ${disclosure.feature}",
                        info!!.contentDescription.toString().contains(disclosure.label))
                    assertTrue("info touch target ${disclosure.feature}",
                        info.minimumHeight >= (48 * activity.resources.displayMetrics.density).toInt())
                    assertTrue("enable labelled ${disclosure.feature}",
                        enable!!.contentDescription.toString().contains(disclosure.label))
                    if (!disclosure.enablingAvailable()) {
                        assertFalse("not-included feature disabled ${disclosure.feature}",
                            enable.isEnabled)
                    }
                }
                // Info remains available and shows the exact plain-English claim.
                findTagged(root, "info:EMERGENCY_ASSISTANCE")!!.performClick()
                assertNotNull(activity.lastDialog)
                val expected = Transparency.info(
                    Transparency.Feature.EMERGENCY_ASSISTANCE,
                    Transparency.InstalledBuild.TOR_LAB
                )
                assertTrue(activity.lastDialogText!!.startsWith(expected.text))
                assertTrue(activity.lastDialogText!!.contains(expected.capabilityNote))
                assertTrue(activity.lastDialog!!.isShowing)
                activity.lastDialog!!.dismiss()
            }
        } finally {
            clearPrefs()
            scenario.close()
        }
    }

    @Test
    fun enableRequiresDisclosureConfirmationAndPersistsOnlyAfterConfirmation() {
        clearPrefs()
        val scenario = ActivityScenario.launch(TransparencyActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val enable = findTagged(root, "enable:EMERGENCY_ASSISTANCE") as Button
                assertTrue(enable.isEnabled)
                assertFalse(activity.isFeatureEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE))
                enable.performClick()
                assertNotNull(activity.lastDialog)
                val expected = Transparency.info(
                    Transparency.Feature.EMERGENCY_ASSISTANCE,
                    Transparency.InstalledBuild.TOR_LAB
                )
                assertTrue(activity.lastDialogText!!.contains(expected.text))
                assertTrue(activity.lastDialogText!!.contains(expected.capabilityNote))
                assertFalse(activity.isFeatureEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE))
                activity.lastDialog!!.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            }
            scenario.onActivity { activity ->
                assertFalse("cancel must not enable",
                    activity.isFeatureEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE))
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val enable = findTagged(root, "enable:EMERGENCY_ASSISTANCE") as Button
                enable.performClick()
                assertNotNull(activity.lastDialog)
                activity.lastDialog!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            }
            scenario.onActivity { activity ->
                assertTrue(activity.isFeatureEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE))
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val enable = findTagged(root, "enable:EMERGENCY_ASSISTANCE") as Button
                assertTrue(enable.text.toString() == "Enabled")
                assertFalse(enable.isEnabled)
                // Not-included feature cannot be enabled; info still explains why.
                val satelliteInfo = findTagged(root, "info:SATELLITE_AND_LORA")!!
                satelliteInfo.performClick()
                assertTrue(activity.lastDialogText!!.contains(
                    Transparency.info(Transparency.Feature.SATELLITE_AND_LORA,
                        Transparency.InstalledBuild.TOR_LAB).text))
                assertTrue(activity.lastDialogText!!.contains("Not included in this build"))
                activity.lastDialog!!.dismiss()
            }
        } finally {
            scenario.close()
        }
        // Consent persists across a fresh Activity instance; reset for other tests.
        val second = ActivityScenario.launch(TransparencyActivity::class.java)
        try {
            second.onActivity { activity ->
                assertTrue(activity.isFeatureEnabled(Transparency.Feature.EMERGENCY_ASSISTANCE))
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val enable = findTagged(root, "enable:EMERGENCY_ASSISTANCE") as Button
                assertTrue(enable.text.toString() == "Enabled")
                assertFalse(enable.isEnabled)
            }
        } finally {
            clearPrefs()
            second.close()
        }
    }

    @Test
    fun textLabAndAssistLabExposeSafetyPrivacyInformationButton() {
        val textScenario = ActivityScenario.launch(
            au.com.whiterabbit.secretsquirrels.mlsdev.TextLab::class.java
        )
        try {
            textScenario.onActivity { activity ->
                val texts = texts(activity.findViewById(android.R.id.content))
                assertTrue("TextLab transparency button",
                    texts.contains("Safety & privacy information…"))
            }
        } finally {
            textScenario.close()
        }
        val assistScenario = ActivityScenario.launch(
            au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistLabActivity::class.java
        )
        try {
            assistScenario.onActivity { activity ->
                val texts = texts(activity.findViewById(android.R.id.content))
                assertTrue("AssistLab transparency button",
                    texts.contains("Safety & privacy information"))
            }
        } finally {
            assistScenario.close()
        }
    }
}
