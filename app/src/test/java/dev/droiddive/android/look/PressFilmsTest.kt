package dev.droiddive.android.look

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoboVideoOptions
import com.github.takahirom.roborazzi.recordScreenRoboVideo
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Presses the real buttons of the settings with Roborazzi and films what happens. The clock is a test clock, not a phone's. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h1500dp-port-mdpi")
class PressFilmsTest {
    @get:Rule
    val rule = createAndroidComposeRule<TalkLookActivity>()

    private val out = File(checkNotNull(System.getProperty("droiddive.look")) { "No folder given" }, "films")

    @Before
    fun animate() {
        LookStage.setAnimations(true)
        out.mkdirs()
    }

    private fun show(name: String) {
        // The circle on the page breathes for ever, so the page never becomes still by itself.
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { rule.activity.show(SettingsScenes.all.first { it.name == name }) }
        rule.mainClock.advanceTimeBy(1_500)
    }

    private fun press(words: String) = rule.onNode(hasClickAction() and hasText(words, substring = true)).performClick()

    @Test
    fun choosingNeverTakesASecondYes() {
        show("settings-home")
        var ran = false
        recordScreenRoboVideo(rule, File(out, "ask-first.gif").path, videoOptions = RoboVideoOptions(fps = 20, settleTimeoutMillis = 200)) {
            press("before important steps")
            delay(1_200)
            press("It does the whole task")
            delay(1_000)
            rule.onNode(hasText("Never ask you first?")).assertIsDisplayed()
            press("Never ask me")
            delay(1_000)
            ran = true
        }
        assertTrue("Nothing was filmed", ran)
        rule.onNode(
            hasText("It does the whole task", substring = true) and
                SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
        ).assertExists()
    }

    @Test
    fun aPageOpensAtOnceAndTakesPressesWhileItsColorStillMoves() {
        show("settings-home")
        var ran = false
        recordScreenRoboVideo(rule, File(out, "pages.gif").path, videoOptions = RoboVideoOptions(fps = 50, settleTimeoutMillis = 700)) {
            press("Fine tuning")
            delay(160)
            // Would not be found if the old page were still there.
            rule.onNode(hasText("Fine tuning") and hasClickAction()).assertDoesNotExist()
            press("Settings")
            delay(400)
            rule.onNode(hasText("Fine tuning") and hasClickAction()).assertExists()
            ran = true
        }
        assertTrue("Nothing was filmed", ran)
    }
}
