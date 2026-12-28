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
import android.view.Window
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** Draws every state of DroidDive's own page into PNG files, as [LookPicturesTest] does for the bar. A person has to look. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TalkPicturesTest {
    private val out = File(checkNotNull(System.getProperty("droiddive.look")) { "No folder given" })

    @After
    fun restore() {
        LookStage.setAnimations(true)
    }

    /** One test for all screens, because Compose's clock does not outlive a Robolectric test. */
    @Test
    fun everyPage() {
        everyScene("talk-normal", "w412dp-h915dp-port-hdpi", columns = 8)
        everyScene("talk-large-text", "w412dp-h915dp-port-hdpi", columns = 8, fontScale = 2f)
        everyScene("talk-small", "w360dp-h640dp-port-hdpi", columns = 8)
        everyScene("talk-small-large-text", "w360dp-h640dp-port-hdpi", columns = 8, fontScale = 2f)
        everyScene("talk-landscape", "w915dp-h412dp-land-hdpi", columns = 4)
    }

    private fun everyScene(name: String, screen: String, columns: Int, fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers(screen)
        RuntimeEnvironment.setFontScale(fontScale)
        LookStage.setAnimations(false)
        (TalkScenes.all.chunked(18) + SetupScenes.all.chunked(12) + SettingsScenes.all.chunked(16)).forEachIndexed { index, scenes ->
            val shots =
                scenes.map { scene ->
                    val controller = Robolectric.buildActivity(TalkLookActivity::class.java).setup()
                    controller.get().show(scene)
                    ShadowLooper.idleMainLooper(1_000, TimeUnit.MILLISECONDS)
                    val picture = picture(controller.get(), scene.sheet != null)
                    controller.pause().stop().destroy()
                    scene.name to picture
                }
            sheet(shots, columns, File(out, "sheets/$name-${index + 1}.png"))
        }
    }

    private fun picture(activity: Activity, sheet: Boolean): Bitmap {
        val page = copy(activity.window)
        if (sheet) {
            val over = copy(checkNotNull(ShadowDialog.getLatestDialog()?.window) { "No sheet" })
            Canvas(page).apply { drawColor(0x8C14161F.toInt()) }.drawBitmap(over, 0f, 0f, null)
        }
        return page
    }

    private fun copy(window: Window): Bitmap {
        val view = window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, result)
        return bitmap
    }

    private fun sheet(shots: List<Pair<String, Bitmap>>, columns: Int, file: File) {
        val w = shots[0].second.width / 2
        val h = shots[0].second.height / 2
        val rows = (shots.size + columns - 1) / columns
        val page = Bitmap.createBitmap(columns * (w + 10), rows * (h + 34), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page).apply { drawColor(Color.LTGRAY) }
        val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
        shots.forEachIndexed { index, (name, bitmap) ->
            val x = index % columns * (w + 10)
            val y = index / columns * (h + 34)
            canvas.drawText(name, x + 4f, y + 18f, letters)
            canvas.drawBitmap(bitmap, null, Rect(x, y + 24, x + w, y + 24 + h), Paint(Paint.FILTER_BITMAP_FLAG))
            bitmap.recycle()
        }
        file.parentFile?.mkdirs()
        file.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        page.recycle()
    }
}
