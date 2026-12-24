package dev.droiddive.android.worker.model

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** Draws a random five-digit code, so that a model cannot pass by guessing. */
fun drawTestPicture(): TestPicture {
    val code = Random.nextInt(10_000, 100_000).toString()
    val bitmap = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 110f
                textAlign = Paint.Align.CENTER
            }
        canvas.drawText(code, 240f, 160f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return TestPicture(code, out.toByteArray())
    } finally {
        bitmap.recycle()
    }
}
