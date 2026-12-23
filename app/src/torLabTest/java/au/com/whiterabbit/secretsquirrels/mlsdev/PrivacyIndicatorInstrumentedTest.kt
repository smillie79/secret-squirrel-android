package au.com.whiterabbit.secretsquirrels.mlsdev

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivacyIndicatorInstrumentedTest {
    @Test
    fun privacyHeaderStartsOfflineAndIsPinnedAboveConversation() {
        val scenario = ActivityScenario.launch(TextLab::class.java)
        try {
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                assertEquals("singlelab content", 1, root.childCount)
                val stack = root.getChildAt(0) as LinearLayout
                assertEquals("header plus content", 2, stack.childCount)
                val bar = stack.getChildAt(0) as TextView
                assertTrue("content below header", stack.getChildAt(1) is ScrollView)
                assertTrue(
                    "initial state must be Offline, not green",
                    bar.text.toString().startsWith("○  Offline · waiting for connectivity")
                )
                assertEquals(Color.parseColor("#DEE7EA"), bar.currentTextColor)
                assertEquals(
                    Color.rgb(9, 48, 48),
                    (bar.background as ColorDrawable).color
                )
                assertTrue(bar.contentDescription.toString().contains("Tap for privacy details"))
                assertTrue(bar.isFocusable)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun directSelectionKeepsAmberWarningAcrossCredentialClearAndTorClearsIt() {
        val scenario = ActivityScenario.launch(TextLab::class.java)
        try {
            scenario.onActivity { activity ->
                val delegateField = TextLab::class.java.getDeclaredField("privacyBar\$delegate")
                delegateField.isAccessible = true
                val indicator = (delegateField.get(activity) as Lazy<*>).value as PrivacyIndicator
                val barField = PrivacyIndicator::class.java.getDeclaredField("bar")
                barField.isAccessible = true
                val bar = barField.get(indicator) as TextView

                indicator.routeSelected(true)
                assertEquals(Color.parseColor("#FFD082"), bar.currentTextColor)
                assertTrue(
                    bar.text.toString().startsWith(
                        "▲  Direct · relay can see your IP · no connection confirmed"
                    )
                )

                // Editing credentials calls clear(); the direct IP warning must remain.
                indicator.clear()
                assertEquals(Color.parseColor("#FFD082"), bar.currentTextColor)
                assertTrue(
                    bar.text.toString().startsWith(
                        "▲  Direct · relay can see your IP · no connection confirmed"
                    )
                )

                indicator.routeSelected(false)
                assertEquals(Color.parseColor("#DEE7EA"), bar.currentTextColor)
                assertTrue(
                    bar.text.toString().startsWith("○  Offline · waiting for connectivity")
                )
            }
        } finally {
            scenario.close()
        }
    }
}
