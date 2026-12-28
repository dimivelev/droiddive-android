package dev.droiddive.android.look

import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The "DroidDive states" screen of debug builds opens, and steps through all states. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xhdpi")
class LookActivityTest {
    private val controller = Robolectric.buildActivity(LookActivity::class.java).setup()

    @After
    fun restore() {
        LookStage.setAnimations(true)
    }

    @Test
    fun stepsThroughEveryState() {
        pass(1_500)
        LookScenes.all.forEachIndexed { index, scene ->
            assertTrue(scene.name, isShown("${index + 1} of ${LookScenes.all.size}: ${scene.name}"))
            press("Next")
        }
        assertTrue("It starts again", isShown("1 of ${LookScenes.all.size}: ${LookScenes.all[0].name}"))
    }

    @Test
    fun animationsAndLargeTextCanBeSwitched() {
        press("Animations: on")
        assertFalse(ValueAnimator.areAnimatorsEnabled())
        press("Text: normal")
        assertTrue(isShown("Text: 200%"))
        controller.pause().stop()
        assertTrue("The rest of the app keeps its animations", ValueAnimator.areAnimatorsEnabled())
    }

    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun press(text: String) {
        checkNotNull(find(controller.get().window.decorView, text)) { "Not there: $text" }.performClick()
        pass(100)
    }

    private fun isShown(text: String) = find(controller.get().window.decorView, text) != null

    private fun find(view: View, text: String): View? =
        when (view) {
            is TextView -> view.takeIf { it.text.toString() == text }
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), text) }
            else -> null
        }
}
