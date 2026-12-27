package dev.droiddive.android.look

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.droiddive.android.overlay.TaskCard
import dev.droiddive.android.task.RequestKind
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

/**
 * Nobody may be asked for a yes without seeing, without scrolling, what it is for. It checks where the real bar puts
 * the facts, the answers and Stop task on the screens that [LookPicturesTest] draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CardFitTest {
    private lateinit var stage: LookStage
    private val density get() = stage.resources.displayMetrics.density

    @Before
    fun holdTheClock() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        LookStage.setAnimations(true)
    }

    private fun show(screen: String, fontScale: Float, scene: LookScene, atTop: Boolean = true) {
        RuntimeEnvironment.setQualifiers(screen)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        stage = LookStage(LookStage.context(activity, fontScale)) {}
        stage.barAtTop = atTop
        activity.setContentView(stage, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stage.bars = Rect(0, (28 * density).toInt(), 0, (20 * density).toInt())
        settle()
        stage.show(LookScenes.start)
        settle()
        stage.show(scene)
        settle()
    }

    private fun settle() = repeat(160) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }

    private fun texts(view: View = stage.hud): List<TextView> =
        when {
            view.visibility != View.VISIBLE -> emptyList()
            view is TextView -> listOf(view)
            view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }

    /** How many pixels of [view], from its top, are not cut off by anything around it. */
    private fun seen(view: View): Int {
        val rect = Rect()
        if (!view.isShown || !view.getGlobalVisibleRect(rect)) return 0
        val at = IntArray(2).also(view::getLocationInWindow)
        return if (rect.top > at[1]) 0 else rect.height()
    }

    /** What is wrong with the card on the screen now. */
    private fun faults(scene: LookScene): List<String> {
        val state = scene.state()
        val request = state.task?.pending ?: state.directRequest!!
        val card = TaskCard.of(request)
        val shown = texts()
        val faults = ArrayList<String>()
        for ((label, value) in card.facts) {
            val view = shown.firstOrNull { it.text.toString() == value }
            val needed = if (view == null) 1 else if (label == "Text") view.layout.getLineBottom(minOf(1, view.lineCount - 1)) else view.height
            if (view == null || seen(view) < needed) faults += "$label: ${view?.let(::seen)} of $needed px"
        }
        if (card.facts.isEmpty()) {
            val view = shown.firstOrNull { it.text.toString() == card.explanation }
            if (view == null || seen(view) < view.height) faults += "The sentence: ${view?.let(::seen)} of ${view?.height} px"
        }
        val answers = card.actions.map(card::label) + listOfNotNull("Stop task".takeIf { state.task != null })
        for (label in answers) {
            val view = shown.firstOrNull { it.text.toString() == label && it.isClickable }
            if (view == null || seen(view) < view.height || view.height < 48 * density) faults += "$label: ${view?.let(::seen)} of ${view?.height} px"
        }
        return faults
    }

    @Test
    fun everyApprovalShowsItsFactsAndAnswersWithoutScrolling() {
        val problems = ArrayList<String>()
        for ((name, screen) in SCREENS) for (fontScale in listOf(1f, 1.3f, 2f)) for (scene in LookScenes.cards) {
            val state = scene.state()
            if ((state.task?.pending ?: state.directRequest)?.kind != RequestKind.CONFIRMATION) continue
            for (atTop in listOf(true, false)) {
                show(screen, fontScale, scene, atTop)
                faults(scene).forEach { problems += "$name at ${(fontScale * 100).toInt()}%, ${if (atTop) "top" else "bottom"}, ${scene.name}: $it" }
                if (atTop) picture("$name-${(fontScale * 100).toInt()}-${scene.name}")
            }
        }
        assertTrue(problems.joinToString("\n", prefix = "\n"), problems.isEmpty())
    }

    @Test
    fun aRequestWithoutATaskHasNoEmptyButton() {
        for (screen in SCREENS.values) for (fontScale in listOf(1f, 2f)) {
            show(screen, fontScale, LookScenes.named("card-direct"))
            assertEquals(emptyList<String>(), texts().filter { it.isClickable && it.text.isBlank() }.map { it.toString() })
            assertTrue(texts().none { it.text.toString() == "Stop task" })
        }
    }

    private fun picture(name: String) {
        val bitmap = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bitmap))
        val file = File(File(checkNotNull(System.getProperty("droiddive.look")), "card-fit").apply { mkdirs() }, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private companion object {
        val SCREENS =
            mapOf(
                "portrait" to "w412dp-h915dp-port-xhdpi",
                "small" to "w360dp-h640dp-port-xhdpi",
                "landscape" to "w915dp-h412dp-land-xhdpi",
            )
    }
}
