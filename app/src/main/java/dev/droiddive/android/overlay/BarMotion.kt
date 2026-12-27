package dev.droiddive.android.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.View
import dev.droiddive.android.ui.design.SpringCurve
import dev.droiddive.android.ui.design.SpringInterpolator

internal val ARRIVE = SpringInterpolator(SpringCurve.Arrive)
internal val MOVE = SpringInterpolator(SpringCurve.Move)

/** A button or a stone that arrives in its place. */
internal fun View.popIn(fromScale: Float, delayMs: Long = 0L, fade: Boolean = false) {
    if (calmMotion()) return
    val parts =
        mutableListOf<Animator>(
            ObjectAnimator.ofFloat(this, View.SCALE_X, fromScale, 1f),
            ObjectAnimator.ofFloat(this, View.SCALE_Y, fromScale, 1f),
        )
    if (fade) {
        alpha = 0f
        parts += ObjectAnimator.ofFloat(this, View.ALPHA, 0f, 1f)
    }
    scaleX = fromScale
    scaleY = fromScale
    AnimatorSet().apply {
        playTogether(parts)
        duration = SpringInterpolator.DURATION_MS
        interpolator = ARRIVE
        startDelay = delayMs
        start()
    }
}

/** One number that moves, from wherever it is, to a new goal. Main thread only. */
internal class Glide(start: Float, private val onChange: (Float) -> Unit) {
    var value = start
        private set
    private var animator: ValueAnimator? = null

    val isMoving: Boolean get() = animator != null

    fun jump(next: Float) {
        stop()
        value = next
        onChange(next)
    }

    fun stop() {
        val old = animator
        // First, so that the end of the old movement is not taken for an arrival.
        animator = null
        old?.cancel()
    }

    fun to(
        goal: Float,
        durationMs: Long = SpringInterpolator.DURATION_MS,
        curve: TimeInterpolator = MOVE,
        onArrived: () -> Unit = {},
    ) {
        stop()
        val next =
            ValueAnimator.ofFloat(value, goal).apply {
                duration = durationMs
                interpolator = curve
                addUpdateListener {
                    if (animator !== it) return@addUpdateListener
                    value = it.animatedValue as Float
                    onChange(value)
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (animator !== animation) return
                            animator = null
                            value = goal
                            onChange(goal)
                            onArrived()
                        }
                    },
                )
            }
        animator = next
        next.start()
    }
}
