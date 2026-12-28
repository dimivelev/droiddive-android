package dev.droiddive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.graphics.ColorUtils
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal
import dev.droiddive.android.ui.design.SignalMotion
import dev.droiddive.android.ui.design.StoneValue
import kotlin.math.min

/**
 * Draws a signal and morphs it when it changes. Hidden from screen readers: the word beside it says the state.
 * Inside a StoneLayout, that sets the colors. Main thread only.
 */
@SuppressLint("ViewConstructor")
internal class SignalMarkView(
    context: Context,
    signal: Signal,
    private val sizeDp: Float = 64f,
) : View(context) {
    private val motion = SignalMotion(signal)
    private val stones = FloatArray(StoneValue.COUNT * 3)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var screenOn = true
    private var shown = false

    val signal: Signal get() = motion.signal

    /** The surface behind the stones. Holes have this color. */
    var fillColor: Int = signal.ground.ints.fill
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var stoneColor: Int = signal.ground.ints.stones
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun to(next: Signal) {
        if (next == motion.signal) return
        motion.to(next, frameSeconds(), calmMotion())
        invalidate()
    }

    fun setGround(ground: Ground) {
        fillColor = ground.ints.fill
        stoneColor = ground.ints.stones
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = dpInt(sizeDp)
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val moving = motion.frame(frameSeconds(), calmMotion(), stones)
        val unit = min(width, height) / 64f
        for (i in 0..2) {
            val s = i * StoneValue.COUNT
            val w = stones[s + StoneValue.WIDTH] * unit
            val h = stones[s + StoneValue.HEIGHT] * unit
            if (w <= 0f || h <= 0f) continue
            val x = stones[s + StoneValue.X] * unit
            val y = stones[s + StoneValue.Y] * unit
            val radius = stones[s + StoneValue.RADIUS] * unit
            paint.color = ColorUtils.blendARGB(stoneColor, fillColor, stones[s + StoneValue.HOLE])
            canvas.save()
            canvas.rotate(stones[s + StoneValue.DEGREES], x, y)
            canvas.drawRoundRect(x - w / 2, y - h / 2, x + w / 2, y + h / 2, radius, radius, paint)
            canvas.restore()
        }
        if (moving && shown && screenOn) postInvalidateOnAnimation()
    }

    /** Also called when a parent or the window is hidden, and when the view is detached. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        shown = isVisible
        if (isVisible) invalidate()
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        screenOn = screenState == SCREEN_STATE_ON
        if (screenOn) invalidate()
    }
}
