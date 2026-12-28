package dev.droiddive.android.look

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.droiddive.android.overlay.BarMenu
import dev.droiddive.android.overlay.BarPlace
import dev.droiddive.android.overlay.HudOverlayView
import dev.droiddive.android.overlay.HudWindowHost
import dev.droiddive.android.overlay.OverlayController
import dev.droiddive.android.overlay.OverlayScreenBounds
import dev.droiddive.android.overlay.StoneLayout
import dev.droiddive.android.overlay.StonePillButton
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.TimeUnit

/** The real bar with real touches, in a frame that stands for its window. Runs with -Pdroiddive.look, which gives it the app's fonts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h700dp-port-160dpi")
class BarViewTest {
    private val calls = ArrayList<String>()
    private lateinit var bar: HudOverlayView
    private var screen = OverlayScreenBounds(390, 700, 0, 24, 0, 24)

    private val idle = AgentUiState(AgentPhase.LIVE)
    private val running = state(TaskPhase.RUNNING)
    private val asking = state(TaskPhase.WAITING_CONFIRMATION, PendingRequest("r", RequestKind.CONFIRMATION, "?"))

    private fun state(phase: TaskPhase, pending: PendingRequest? = null) =
        AgentUiState(AgentPhase.LIVE, task = TaskState("t", 1, "goal", phase, pending = pending))

    @Before
    fun showBar() {
        assumeTrue("Needs -Pdroiddive.look", System.getProperty("droiddive.look") != null)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val callbacks =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(OverlayController.Callbacks::class.java)) { _, method, _ ->
                calls += method.name
                null
            } as OverlayController.Callbacks
        bar = HudOverlayView(activity, callbacks)
        bar.host =
            object : HudWindowHost {
                override fun screenBounds(fresh: Boolean) = screen

                override fun place(place: BarPlace) {
                    val params = bar.layoutParams as? FrameLayout.LayoutParams ?: return
                    params.gravity = Gravity.LEFT or if (place.fromBottom) Gravity.BOTTOM else Gravity.TOP
                    params.setMargins(place.x, if (place.fromBottom) 0 else place.y, 0, if (place.fromBottom) place.y else 0)
                    bar.layoutParams = params
                }
            }
        val frame = FrameLayout(activity)
        frame.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        activity.window.setDecorFitsSystemWindows(false)
        activity.setContentView(frame)
        settle()
    }

    @After
    fun animationsOn() = setAnimations(1f)

    private fun setAnimations(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, scale)
    }

    /** Frame by frame, because one long step would skip the frames in between. */
    private fun pass(ms: Long) = repeat((ms / FRAME_MS).toInt()) { ShadowLooper.idleMainLooper(FRAME_MS, TimeUnit.MILLISECONDS) }

    private fun settle() = pass(1_500)

    private fun show(state: AgentUiState) {
        bar.render(state)
        settle()
    }

    private fun all(view: View = bar): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()

    private fun shown(text: String): View? = all().firstOrNull { it is TextView && it.isShown && it.text.toString() == text }

    private fun touch(x: Float, y: Float) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            bar.dispatchTouchEvent(event)
            event.recycle()
        }
        // A click is posted.
        pass(FRAME_MS)
    }

    /** Pulls the bar by [dy], from a place in the bar. */
    private fun pull(x: Float, y: Float, dy: Float) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, at: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, at, 0)
            bar.dispatchTouchEvent(event)
            event.recycle()
            pass(FRAME_MS)
        }
        send(MotionEvent.ACTION_DOWN, y)
        for (step in 1..10) send(MotionEvent.ACTION_MOVE, y + dy * step / 10)
        send(MotionEvent.ACTION_UP, y + dy)
        settle()
    }

    /** The top of the bar on the screen. */
    private fun topOfBar(): Int = bar.place.countedFrom(false, screen.height, bar.height).y

    @Test
    fun `the open bar stays where it was pulled, and a pull presses nothing`() {
        show(idle)
        val top = topOfBar()
        val mute = placeInBar(checkNotNull(shown("Mute")))
        pull(38f, 38f, 100f)
        assertEquals("from the signal, which is no button", top + 100, topOfBar())
        pull(mute.exactCenterX(), mute.exactCenterY(), 50f)
        assertEquals(top + 150, topOfBar())
        assertEquals("nothing was pressed", emptyList<String>(), calls)
        assertNull("the menu stayed closed", shown("Fold away"))

        touch(mute.exactCenterX(), mute.exactCenterY())
        assertEquals("a tap still presses", listOf("onToggleMute"), calls)

        pull(60f, 38f, 5_000f)
        assertEquals("it stops above the lower edge", 700 - 24 - 12, topOfBar() + bar.height)
        assertTrue("there it grows upward", bar.place.fromBottom)
    }

    @Test
    fun `a card has its place at the edge, and the bar goes back after the answer`() {
        show(idle)
        val top = topOfBar()
        pull(60f, 38f, 200f)
        bar.render(asking)
        assertEquals("at once, before anyone can press", top, topOfBar())
        settle()
        assertEquals(top, topOfBar())
        pull(60f, 38f, 200f)
        assertEquals("a card is not pulled away", top, topOfBar())
        show(running)
        assertEquals(top + 200, topOfBar())
    }

    @Test
    fun `a bar that grows stays on the screen`() {
        show(idle)
        pull(60f, 38f, 260f)
        val left = topOfBar()
        bar.setMenuOpen(true)
        settle()
        assertTrue("${topOfBar()} + ${bar.height}", topOfBar() + bar.height <= 700 - 24 - 12)
        bar.setMenuOpen(false)
        settle()
        assertEquals(left, topOfBar())
        bar.moveBar(toTop = false)
        settle()
        assertEquals("the menu still sends it to the edge", BarPlace(12, 24 + 12, fromBottom = true), bar.place)
    }

    private fun placeInBar(view: View): Rect {
        val window = IntArray(2).also(bar::getLocationInWindow)
        val at = IntArray(2).also(view::getLocationInWindow)
        val x = at[0] - window[0]
        val y = at[1] - window[1]
        return Rect(x, y, x + view.width, y + if (view is StoneLayout) view.shownHeightPx else view.height)
    }

    private fun assertWindowIsWhatIsDrawn(name: String) {
        val drawn = Rect()
        all().filter { it.isShown && (it is StoneLayout || it is StonePillButton) }.forEach { drawn.union(placeInBar(it)) }
        assertEquals(name, Rect(0, 0, bar.width, bar.height), drawn)
    }

    @Test
    fun `Stop task works from the row, while folding and folded`() {
        show(running)
        val row = placeInBar(checkNotNull(shown("Stop task")))
        touch(row.exactCenterX(), row.exactCenterY())
        assertEquals("from the row", listOf("onStopTask"), calls)

        calls.clear()
        bar.setFolded(true)
        pass(105)
        assertEquals("still folding", 366, bar.width)
        touch(bar.width - 38f, 76 + 7 + 38f)
        assertEquals("while folding", listOf("onStopTask"), calls)

        calls.clear()
        settle()
        assertEquals(76, bar.width)
        touch(38f, 76 + 7 + 38f)
        assertEquals("folded", listOf("onStopTask"), calls)
    }

    @Test
    fun `Stop task is hidden from services that are not accessibility tools, open and folded`() {
        show(running)
        assertTrue("open", checkNotNull(shown("Stop task")).isAccessibilityDataSensitive)
        bar.setFolded(true)
        settle()
        assertTrue("folded", checkNotNull(shown("Stop task")).isAccessibilityDataSensitive)
    }

    @Test
    fun `a card opens the folded bar and keeps it open`() {
        show(running)
        bar.setFolded(true)
        settle()
        assertEquals(76, bar.width)
        show(asking)
        assertEquals(366, bar.width)
        assertNotNull(shown("No, don’t"))
        bar.setFolded(true)
        settle()
        assertEquals("it must not fold while a card waits", 366, bar.width)
        assertNotNull(shown("No, don’t"))
    }

    @Test
    fun `a card closes the menu and keeps it closed`() {
        show(running)
        bar.setMenuOpen(true)
        settle()
        assertNotNull(shown("Fold away"))
        show(asking)
        assertNull(shown("Fold away"))
        bar.setMenuOpen(true)
        settle()
        assertNull(shown("Fold away"))
    }

    private val sending =
        PendingRequest("r", RequestKind.CONFIRMATION, "This may send something.", app = "Messages", target = "Send", text = "I am late")

    private fun ask(card: PendingRequest) = show(state(TaskPhase.WAITING_CONFIRMATION, card))

    private fun screenHeight(height: Int) {
        screen = screen.copy(height = height)
        bar.checkScreen()
        settle()
    }

    /** Makes the screen lower until the voice has to go, and returns the last height that had room for both. */
    private fun lowestForBoth(card: PendingRequest): Int {
        ask(card)
        assertNotNull("room for both", shown("Listening"))
        var height = screen.height
        while (shown("Listening") != null) {
            height -= 8
            assertTrue("the voice never makes way", height > 200)
            screenHeight(height)
        }
        return height + 8
    }

    @Test
    fun `the voice makes way for a card only while there is no room for both`() {
        val lowest = lowestForBoth(sending)
        assertNotNull(shown("Stop task"))
        assertNotNull(shown("No, don’t"))
        assertWindowIsWhatIsDrawn("card alone")
        show(running)
        assertNotNull("back after the answer", shown("Listening"))

        screenHeight(lowest)
        ask(sending)
        assertNotNull("room for both again", shown("Listening"))
        assertWindowIsWhatIsDrawn("card and voice")
    }

    @Test
    fun `the voice does not leave under the finger while a card waits`() {
        screenHeight(lowestForBoth(sending))
        assertNotNull(shown("Listening"))
        val taller = sending.copy(target = "Confirm the order and pay for all of it now")
        ask(taller)
        assertNotNull("the same card", shown("Listening"))
        ask(taller.copy(id = "s"))
        assertNull("a new card", shown("Listening"))
    }

    @Test
    fun `the time that comes later finds its room`() {
        screenHeight(lowestForBoth(sending))
        val timed = sending.copy(answerByMs = SystemClock.elapsedRealtime() + 50_000)
        ask(timed)
        assertNotNull("the same card", shown("Listening"))
        ask(timed.copy(id = "s"))
        assertNotNull("the room was kept for it", shown("Listening"))
    }

    @Test
    fun `a menu that is too long shows that it scrolls`() {
        show(running)
        screenHeight(300)
        bar.setMenuOpen(true)
        settle()
        val menu = all().filterIsInstance<BarMenu>().single()
        assertTrue("the menu fits, so this shows nothing", menu.canScrollVertically(1))
        assertTrue(menu.isVerticalScrollBarEnabled && !menu.isScrollbarFadingEnabled)
    }

    @Test
    fun `at rest the window is as big as what is drawn`() {
        for (atTop in listOf(true, false)) {
            val side = if (atTop) "top" else "bottom"
            bar.moveBar(toTop = atTop)
            show(idle)
            assertWindowIsWhatIsDrawn("voice, $side")
            bar.setMenuOpen(true)
            settle()
            assertWindowIsWhatIsDrawn("menu, $side")
            bar.setMenuOpen(false)
            settle()
            assertWindowIsWhatIsDrawn("menu closed, $side")
            show(running)
            assertWindowIsWhatIsDrawn("task, $side")
            show(asking)
            assertWindowIsWhatIsDrawn("card, $side")
            show(running)
            assertWindowIsWhatIsDrawn("card answered, $side")
            bar.setFolded(true)
            settle()
            assertWindowIsWhatIsDrawn("folded with a task, $side")
            show(idle)
            assertWindowIsWhatIsDrawn("folded, $side")
            bar.setFolded(false)
            settle()
            assertWindowIsWhatIsDrawn("opened, $side")
        }
    }

    @Test
    fun `with animations off a change is there in the next frame`() {
        show(running)
        bar.setFolded(true)
        pass(2 * FRAME_MS)
        assertNotEquals("with animations it is still on its way", 76, bar.width)
        settle()
        bar.setFolded(false)
        settle()

        setAnimations(0f)
        bar.setFolded(true)
        pass(2 * FRAME_MS)
        assertEquals(76, bar.width)
        assertWindowIsWhatIsDrawn("folded")
        bar.render(asking)
        pass(2 * FRAME_MS)
        assertEquals(366, bar.width)
        assertWindowIsWhatIsDrawn("card")
        bar.render(idle)
        pass(2 * FRAME_MS)
        assertEquals(76, bar.height)
        assertWindowIsWhatIsDrawn("voice")
    }

    private companion object {
        const val FRAME_MS = 15L
    }
}
