package dev.droiddive.android.look

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.droiddive.android.overlay.CardPressGuard
import dev.droiddive.android.overlay.HudOverlayView
import dev.droiddive.android.overlay.OverlayController
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Presses on the real bar. Needs the app's fonts, so it runs only together with [LookPicturesTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-420dpi")
class CardPressTest {
    private val calls = ArrayList<String>()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val bar =
        HudOverlayView(
            activity,
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(OverlayController.Callbacks::class.java)) { _, method, _ ->
                calls += method.name
                null
            } as OverlayController.Callbacks,
        )

    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun find(view: View, text: String): View? =
        when (view) {
            is TextView -> view.takeIf { it.text.toString() == text }
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), text) }
            else -> null
        }

    private fun press(text: String) = checkNotNull(find(bar, text)) { "Not there: $text" }.performClick()

    private fun state(phase: TaskPhase, pending: PendingRequest? = null) =
        AgentUiState(AgentPhase.LIVE, taskModel = true, task = TaskState("t", 1, "x", phase, pending = pending))

    private fun comesBack(state: AgentUiState, button: String, call: String) {
        activity.setContentView(bar)
        pass(1_000)
        bar.visibility = View.INVISIBLE
        pass(100)
        bar.render(state)
        pass(5_000)
        press(button)
        bar.visibility = View.VISIBLE
        press(button)
        // Only the clock: running the looper would play whole animations and pass more time.
        ShadowSystemClock.advanceBy(Duration.ofMillis(CardPressGuard.ARM_DELAY_MS - 1))
        press(button)
        assertEquals("Pressed before the user could see it for long enough", emptyList<String>(), calls)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        press(button)
        assertEquals(listOf(call), calls)
    }

    @Test
    fun anAnswerWaitsUntilTheCardWasSeen() =
        comesBack(state(TaskPhase.WAITING_CONFIRMATION, PendingRequest("r", RequestKind.CONFIRMATION, "?")), "Yes, do it", "onCardAction")

    @Test
    fun continueWaitsUntilItWasSeen() = comesBack(state(TaskPhase.PAUSED), "Continue task", "onContinueTask")

    @Test
    fun stopTaskNeverWaits() {
        activity.setContentView(bar)
        bar.visibility = View.INVISIBLE
        bar.render(state(TaskPhase.PAUSED))
        pass(100)
        bar.visibility = View.VISIBLE
        press("Stop task")
        assertEquals(listOf("onStopTask"), calls)
    }
}
