package dev.droiddive.android.ui.design

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/**
 * The colors that pour over one surface. Each change is a circle that grows over the ones before it, so a change in the
 * middle of another one never jumps. Plain Kotlin, for Compose and Views.
 */
class FloodMotion(ground: Ground) {
    private class Pour(val ground: Ground, val x: Float, val y: Float, val startedAt: Double)

    private val pours = arrayListOf(Pour(ground, 0f, 0f, Double.NEGATIVE_INFINITY))
    private var now = 0.0

    /** The newest color, also while it is still growing. */
    val ground: Ground get() = pours.last().ground

    /** Starts [next] at a point of the surface. Returns false if that is the color already. */
    fun to(next: Ground, x: Float, y: Float, seconds: Double, calm: Boolean): Boolean {
        if (next == ground) return false
        now = seconds
        pours += Pour(next, x, y, if (calm) Double.NEGATIVE_INFINITY else seconds)
        return true
    }

    /** Call before drawing. Returns false when nothing grows any more. */
    fun frame(seconds: Double, calm: Boolean): Boolean {
        now = seconds
        val covering = if (calm) pours.lastIndex else pours.indexOfLast { seconds - it.startedAt >= SECONDS }
        if (covering > 0) pours.subList(0, covering).clear()
        if (calm && pours[0].startedAt != Double.NEGATIVE_INFINITY) {
            pours[0] = Pour(pours[0].ground, 0f, 0f, Double.NEGATIVE_INFINITY)
        }
        return pours.size > 1
    }

    /** From the lowest to the newest. A reach of 1 covers the whole surface. */
    fun forEach(draw: (ground: Ground, x: Float, y: Float, reach: Float) -> Unit) {
        for (i in pours.indices) pours[i].let { draw(it.ground, it.x, it.y, reach(now - it.startedAt)) }
    }

    companion object {
        const val SECONDS = 0.6

        /** Sine in and out. */
        fun reach(age: Double): Float {
            val p = (age / SECONDS).coerceIn(0.0, 1.0)
            return ((1 - cos(PI * p)) / 2).toFloat()
        }

        /** Seconds until the edge has covered [share] of its way. */
        fun arrival(share: Float): Double = SECONDS * acos(1 - 2 * share.toDouble().coerceIn(0.0, 1.0)) / PI

        /** The radius that covers a surface from (x, y), with a little to spare. */
        fun fullRadius(x: Float, y: Float, width: Float, height: Float): Float =
            hypot(max(x, width - x), max(y, height - y)) * 1.03f
    }
}
