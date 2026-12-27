package dev.droiddive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.text.Layout
import android.text.TextPaint
import android.view.animation.AnimationUtils
import android.widget.TextView
import androidx.compose.ui.text.TextStyle
import dev.droiddive.android.ui.design.SpringCurve
import kotlin.math.min

/** A text whose letters rise into place when it changes. To Android and to screen readers it is a plain TextView. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class BarWordView(context: Context, style: TextStyle) : TextView(context) {
    private val letterPaint = TextPaint()
    private var saidAt = NEVER

    init {
        setStyle(style)
    }

    fun say(next: String) {
        if (text.toString() == next) return
        val animate = isLaidOut && isShown && next.isNotEmpty() && !calmMotion()
        text = next
        saidAt = if (animate) AnimationUtils.currentAnimationTimeMillis() else NEVER
    }

    override fun onDraw(canvas: Canvas) {
        val lines = layout
        val age = AnimationUtils.currentAnimationTimeMillis() - saidAt
        if (saidAt == NEVER || lines == null || calmMotion() || age >= RISE_MS + STAGGER_MS) {
            saidAt = NEVER
            super.onDraw(canvas)
            return
        }
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        drawLetters(canvas, lines, age.toFloat())
        canvas.restore()
        postInvalidateOnAnimation()
    }

    private fun drawLetters(canvas: Canvas, lines: Layout, age: Float) {
        val shown = lines.text
        val step = min(LETTER_MS, STAGGER_MS / shown.length.coerceAtLeast(1).toFloat())
        letterPaint.set(paint)
        for (line in 0 until lines.lineCount) {
            val base = lines.getLineBaseline(line).toFloat()
            var i = lines.getLineStart(line)
            while (i < lines.getLineEnd(line)) {
                val next = i + Character.charCount(Character.codePointAt(shown, i))
                if (!shown[i].isWhitespace()) {
                    val k = SpringCurve.Arrive.at((age - i * step) / RISE_MS)
                    val x = lines.getPrimaryHorizontal(i)
                    val scale = FROM_SCALE + (1 - FROM_SCALE) * k
                    letterPaint.color = currentTextColor
                    letterPaint.alpha = (k.coerceIn(0f, 1f) * 255).toInt()
                    canvas.save()
                    canvas.translate(0f, (1 - k) * RISE_EM * textSize)
                    canvas.scale(scale, scale, x + letterPaint.measureText(shown, i, next) / 2, base - textSize / 3)
                    canvas.drawText(shown, i, next, x, base, letterPaint)
                    canvas.restore()
                }
                i = next
            }
        }
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2
        const val RISE_MS = 600L
        const val STAGGER_MS = 250L
        const val LETTER_MS = 14f
        const val RISE_EM = 0.7f
        const val FROM_SCALE = 0.7f
    }
}
