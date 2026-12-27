package dev.droiddive.android.look

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.droiddive.android.overlay.InkOverlayView
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit

/** What the capture code relies on: [InkOverlayView.hasVisibleContent] is true as long as anything is drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xhdpi")
class InkViewTest {
    private lateinit var ink: InkOverlayView
    private val picture = Bitmap.createBitmap(824, 1830, Bitmap.Config.ARGB_8888)

    @Before
    fun attach() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        ink = InkOverlayView(activity)
        activity.setContentView(ink)
        pass(100)
    }

    @After
    fun restore() {
        LookStage.setAnimations(true)
    }

    @Test
    fun aLeavingMarkIsVisibleUntilItIsGone() {
        ink.setShapes(listOf(LookTargets.rowWithLabel))
        pass(2_000)
        assertTrue(ink.hasVisibleContent())
        ink.clearAll()
        pass(100)
        assertTrue("It is still drawn", drawsSomething())
        assertTrue(ink.hasVisibleContent())
        pass(400)
        assertFalse(drawsSomething())
        assertFalse(ink.hasVisibleContent())
    }

    @Test
    fun aTouchIsVisibleUntilItIsOver() {
        ink.addRipple(LookTargets.tap)
        var frames = 0
        while (ink.hasVisibleContent() && frames < 500) {
            pass(FRAME_MS)
            frames++
        }
        assertTrue("It was never shown", frames > 10)
        assertTrue("It never ends", frames < 500)
        assertFalse(drawsSomething())
    }

    @Test
    fun aMarkClearedWhileHiddenDoesNotComeBack() {
        ink.setShapes(listOf(LookTargets.row))
        pass(2_000)
        ink.visibility = View.INVISIBLE
        ink.clearAll()
        pass(FRAME_MS)
        ink.visibility = View.VISIBLE
        pass(FRAME_MS)
        assertFalse(ink.hasVisibleContent())
        assertFalse(drawsSomething())
    }

    @Test
    fun withAnimationsOffAMarkIsThereAndGoneAtOnce() {
        assertTrue(LookStage.setAnimations(false))
        ink.setShapes(listOf(LookTargets.row))
        pass(FRAME_MS)
        assertTrue(drawsSomething())
        ink.clearAll()
        assertFalse(ink.hasVisibleContent())
        assertFalse(drawsSomething())
    }

    private fun pass(ms: Long) {
        var left = ms
        while (left > 0) {
            ShadowLooper.idleMainLooper(FRAME_MS, TimeUnit.MILLISECONDS)
            ink.draw(Canvas(picture))
            left -= FRAME_MS
        }
    }

    private fun drawsSomething(): Boolean {
        picture.eraseColor(0)
        ink.draw(Canvas(picture))
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        return pixels.any { it != 0 }
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
