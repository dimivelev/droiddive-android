package dev.droiddive.android.look

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewGroup
import android.view.WindowManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/**
 * Draws the real bar, cards and drawings into PNG files, without a phone. It runs only on request:
 * `./gradlew :app:testDebugUnitTest --tests '*LookPicturesTest' -Pdroiddive.look=/some/folder`
 *
 * It checks nothing about the look: a person has to look at the pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LookPicturesTest {
    private val out = File(checkNotNull(System.getProperty("droiddive.look")) { "No folder given" })

    @Before
    fun holdTheClock() {
        // Otherwise a frame moves the clock on by itself, and a movement is over within one step.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
    }

    @After
    fun restore() {
        LookStage.setAnimations(true)
    }

    @Test
    fun normal() = everyScene("normal", PORTRAIT)

    @Test
    fun barAtBottom() = everyScene("bar-at-bottom", PORTRAIT, barAtTop = false)

    @Test
    fun largeText() = everyScene("large-text", PORTRAIT, fontScale = 2f)

    @Test
    fun smallPhone() = everyScene("small-phone", SMALL)

    @Test
    fun smallPhoneLargeText() = everyScene("small-phone-large-text", SMALL, fontScale = 2f)

    @Test
    fun landscape() = everyScene("landscape", LANDSCAPE)

    @Test
    fun landscapeLargeText() = everyScene("landscape-large-text", LANDSCAPE, fontScale = 2f)

    /** With animations off, the first frame must be the final one. */
    @Test
    fun animationsOff() {
        val stage = stage(PORTRAIT, animations = false)
        val moving = ArrayList<String>()
        save("animations-off") { scene ->
            stage.fresh()
            stage.view.show(scene)
            stage.pass(FRAME_MS)
            val first = stage.picture()
            stage.pass(SETTLE_MS)
            val later = stage.picture()
            if (scene.name !in CHANGES_WITH_TIME && !first.sameAs(later)) moving += scene.name
            later.recycle()
            first
        }
        assertEquals("Still moving", emptyList<String>(), moving)
    }

    @Test
    fun movements() {
        val stage = stage(PORTRAIT)
        val moves =
            listOf(
                Move("listening-to-speaking", "voice-listening", "voice-speaking"),
                Move("speaking-to-thinking", "voice-speaking", "voice-thinking"),
                Move("listening-to-mic-off", "voice-listening", "voice-mic-off"),
                Move("connecting-to-no-voice", "voice-connecting", "voice-no-voice"),
                Move("task-arrives", "voice-listening", "task-working"),
                Move("card-opens", "task-working", "card-approve"),
                Move("card-answered", "card-approve", "task-working"),
                Move("task-ends", "task-working", "task-done"),
                Move("task-leaves", "task-done", "voice-listening"),
                Move("menu-opens", "voice-listening", "bar-menu"),
                Move("menu-closes", "bar-menu", "voice-listening"),
                Move("bar-moves-down", "voice-listening", "bar-moved"),
                Move("bar-folds", "voice-listening", "bar-folded"),
                Move("bar-unfolds", "bar-folded", "voice-listening"),
                Move("bar-folds-with-task", "task-working", "bar-folded-task"),
                Move("card-unfolds-bar", "bar-folded-task", "card-approve"),
                Move("ink-box", "voice-listening", "ink-box-label"),
                Move("ink-arrow", "voice-listening", "ink-arrow-label"),
                Move("ink-tap", "voice-listening", "ink-tap"),
                Move("ink-long-press", "voice-listening", "ink-long-press"),
                Move("ink-clears", "ink-box-label", "voice-listening"),
                Move("interrupted", "voice-listening", "voice-speaking", interruptedBy = "voice-mic-off"),
                Move("card-interrupted", "task-working", "card-approve", interruptedBy = "task-stopping"),
            )
        for (move in moves) {
            stage.view.show(LookScenes.named(move.from))
            stage.pass(SETTLE_MS)
            stage.view.show(LookScenes.named(move.to))
            var now = 0L
            val shots =
                MOMENTS_MS.map { moment ->
                    if (move.interruptedBy != null && moment >= INTERRUPT_MS && now < INTERRUPT_MS) {
                        stage.pass(INTERRUPT_MS - now)
                        now = INTERRUPT_MS
                        stage.view.show(LookScenes.named(move.interruptedBy))
                    }
                    stage.pass(moment - now)
                    now = moment
                    "$moment ms" to stage.picture()
                }
            writeSheet(shots, columns = MOMENTS_MS.size / 2, File(out, "movements/${move.name}.png"))
        }
    }

    /** The bar's window must be no larger than what is drawn once a movement is over, or it swallows touches. */
    @Test
    fun windowFitsTheBarAtRest() {
        val stage = stage(PORTRAIT)
        val sizes = LinkedHashMap<String, Pair<Int, Int>>()
        for (scene in LookScenes.all) {
            stage.fresh()
            stage.view.show(scene)
            stage.pass(SETTLE_MS)
            sizes[scene.name] = stage.view.hud.width to stage.view.hud.height
        }
        val calm = stage(PORTRAIT, animations = false)
        for (scene in LookScenes.all) {
            calm.fresh()
            calm.view.show(scene)
            calm.pass(SETTLE_MS)
            assertEquals(scene.name, calm.view.hud.width to calm.view.hud.height, sizes[scene.name])
        }
    }

    private class Move(val name: String, val from: String, val to: String, val interruptedBy: String? = null)

    private fun everyScene(name: String, screen: String, fontScale: Float = 1f, barAtTop: Boolean = true) {
        val stage = stage(screen, fontScale)
        stage.barAtTop = barAtTop
        save(name) { scene ->
            stage.fresh()
            stage.view.show(scene)
            // A touch is over soon, so its picture is taken while it is there.
            stage.pass(if (scene.name in TOUCHES) TOUCH_MS else SETTLE_MS)
            stage.picture()
        }
    }

    // ---- A phone without a phone ------------------------------------------------------------------

    private inner class Shown(val activity: Activity, private val fontScale: Float) {
        private val nowhere = Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        lateinit var view: LookStage
        var barAtTop = true

        /** A new stage, so that no scene depends on the one before it. */
        fun fresh() {
            view = LookStage(LookStage.context(activity, fontScale)) {}
            view.barAtTop = barAtTop
            activity.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val density = activity.resources.displayMetrics.density
            view.bars = Rect(0, (STATUS_DP * density).toInt(), 0, (NAVIGATION_DP * density).toInt())
            pass(FRAME_MS)
            view.show(LookScenes.start)
            pass(SETTLE_MS)
        }

        /** Lets time go by frame by frame. Robolectric draws only for a picture, but some movements begin with a drawing. */
        fun pass(ms: Long) {
            var left = ms
            while (left > 0) {
                val step = minOf(left, FRAME_MS)
                ShadowLooper.idleMainLooper(step, TimeUnit.MILLISECONDS)
                view.draw(nowhere)
                left -= step
            }
        }

        fun picture(): Bitmap {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            var result = -1
            PixelCopy.request(activity.window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
            ShadowLooper.idleMainLooper()
            assertEquals(PixelCopy.SUCCESS, result)
            return bitmap
        }
    }

    private fun stage(screen: String, fontScale: Float = 1f, animations: Boolean = true): Shown {
        RuntimeEnvironment.setQualifiers(screen)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        assertTrue(LookStage.setAnimations(animations))
        return Shown(activity, fontScale).apply { fresh() }
    }

    // ---- Files ------------------------------------------------------------------------------------

    private fun save(folder: String, picture: (LookScene) -> Bitmap) {
        LookScenes.all.chunked(SHEET).forEachIndexed { index, scenes ->
            val shots = scenes.map { scene -> scene.name to picture(scene).also { it.write(File(out, "$folder/${scene.name}.png")) } }
            val wide = shots[0].second.run { width > height }
            writeSheet(shots, columns = if (wide) 3 else 6, File(out, "sheets/$folder-${index + 1}.png"))
        }
    }

    /** All pictures on one page, half as large, with their names. The pictures are gone after it. */
    private fun writeSheet(shots: List<Pair<String, Bitmap>>, columns: Int, file: File) {
        val w = shots[0].second.width / 2
        val h = shots[0].second.height / 2
        val rows = ceil(shots.size / columns.toDouble()).toInt()
        val page = Bitmap.createBitmap(columns * (w + GAP), rows * (h + TITLE + GAP), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.drawColor(Color.WHITE)
        val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        shots.forEachIndexed { index, (name, bitmap) ->
            val x = index % columns * (w + GAP)
            val y = index / columns * (h + TITLE + GAP)
            canvas.drawText(name, x + 4f, y + 22f, letters)
            canvas.drawBitmap(bitmap, null, Rect(x, y + TITLE, x + w, y + TITLE + h), smooth)
        }
        page.write(file)
        page.recycle()
        shots.forEach { it.second.recycle() }
    }

    private fun Bitmap.write(file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val PORTRAIT = "w412dp-h915dp-port-xhdpi"
        const val SMALL = "w360dp-h640dp-port-xhdpi"
        const val LANDSCAPE = "w915dp-h412dp-land-xhdpi"
        const val STATUS_DP = 28f
        const val NAVIGATION_DP = 20f
        const val FRAME_MS = 16L
        const val SETTLE_MS = 2_500L
        const val TOUCH_MS = 1_000L
        const val INTERRUPT_MS = 200L
        const val SHEET = 12
        const val GAP = 12
        const val TITLE = 30
        val TOUCHES = setOf("ink-tap", "ink-long-press")

        /** Cards count seconds, and their answers and "Continue task" show for 0.7 s that they do not take a press yet. */
        val CHANGES_WITH_TIME = TOUCHES + LookScenes.cards.map { it.name } + "task-paused"
        val MOMENTS_MS = listOf(16L, 80L, 160L, 240L, 320L, 480L, 640L, 800L, 1_000L, 1_200L, 1_500L, 2_200L)
    }
}
