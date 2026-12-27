package dev.droiddive.android.overlay

import dev.droiddive.android.ui.design.SpringCurve
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure geometry and animation math for the ink overlay.
 *
 * This file intentionally references **no Android framework types** so every function can be
 * exercised by plain JVM JUnit tests (see `InkShapeTest`). The Android views convert the returned
 * pixel values into `RectF` / `Path` / `Canvas` primitives.
 */
object InkGeometry {

    /** Maximum value of a normalized coordinate on either axis. */
    const val NORMALIZED_MAX: Float = 1000f

    /** A stone flies from the bar's signal to its mark. */
    const val FLY_MS: Long = 550L

    /** After the flight, the line of a mark draws itself. */
    const val DRAW_MS: Long = 700L

    /** A mark that is cleared shrinks and fades. */
    const val LEAVE_MS: Long = 220L

    /** After landing, a tap sends out its ring and a long press fills its ring. Then it leaves. */
    const val TOUCH_MS: Long = 900L

    /** A drawing that could not be shown at once, for example during a screenshot, starts at most this late. */
    const val MAX_WAIT_MS: Long = 1000L

    /** The dark casing around every line, in dp. */
    const val CASING_DP: Float = 11f

    /** From the target's edge to the middle of the line, in dp. It leaves the casing clear of the target. */
    const val OUTSET_DP: Float = 10f

    /** From the tip of a label to the near edge of its pill, in dp. */
    const val LABEL_POINT_DP: Float = 14f

    private const val BOX_RADIUS_DP = 20f
    private const val ARROW_GAP_DP = 12f
    private const val ARROW_MIN_DP = 48f
    private const val ARROW_HEAD_DP = 27f
    private const val ARROW_HEAD_RATIO = 0.8f
    private const val ARROW_BOW = 0.16f
    private const val LABEL_MARGIN_DP = 6f
    private const val LABEL_TIP_INSET_DP = 30f
    private const val SQUEEZE_MS = 120L
    private const val SWELL_MS = 800L

    /** Axis-aligned rectangle in pixels. */
    data class FloatRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f

        fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
    }

    /** Pixel-space circle: center plus radius relative to the smaller screen extent. */
    data class CircleGeometry(
        val cx: Float,
        val cy: Float,
        val radiusPx: Float,
    )

    data class Point(val x: Float, val y: Float)

    /** The middle of the line around a box or circle. The line starts at [start] and runs clockwise. */
    data class RoundMark(val rect: FloatRect, val radius: Float) {
        val start: Point get() = Point(rect.left + radius, rect.top)
    }

    /** A bowed shaft from [start] to [tip] and the two ends of its open head. */
    data class ArrowMark(
        val start: Point,
        val control: Point,
        val tip: Point,
        val headLeft: Point,
        val headRight: Point,
    )

    /** Top left corner of a label's pill, and the point with which it touches its target. */
    data class LabelPlace(val left: Float, val top: Float, val tip: Point, val above: Boolean)

    // ---------------------------------------------------------------------------------------------
    // Normalized coordinates
    // ---------------------------------------------------------------------------------------------

    /** Clamps [value] into `0..1000`; `NaN` maps to `0`, infinities clamp to the nearest bound. */
    fun clampNorm(value: Float): Float = when {
        value.isNaN() -> 0f
        value < 0f -> 0f
        value > NORMALIZED_MAX -> NORMALIZED_MAX
        else -> value
    }

    /** Alias for [clampNorm]. */
    fun clampNormalized(value: Float): Float = clampNorm(value)

    /**
     * Converts a normalized `0..1000` coordinate to pixels for an axis of [extent] pixels.
     * Out-of-range input is clamped first and non-positive extents produce `0`.
     */
    fun toPx(normalized: Float, extent: Int): Float {
        if (extent <= 0) return 0f
        return clampNorm(normalized) / NORMALIZED_MAX * extent.toFloat()
    }

    /** Alias for [toPx]. */
    fun normalizedToPx(value: Float, extent: Int): Float = toPx(value, extent)

    // ---------------------------------------------------------------------------------------------
    // Shapes
    // ---------------------------------------------------------------------------------------------

    fun boxRect(shape: InkShape.Box, widthPx: Int, heightPx: Int): FloatRect =
        boxRect(shape.x, shape.y, shape.w, shape.h, widthPx, heightPx)

    /**
     * Pixel rect for a normalized box. The box is clamped to the screen; negative extents flip the
     * rectangle around `(x, y)` instead of disappearing, and NaN extents collapse to zero size.
     */
    fun boxRect(x: Float, y: Float, w: Float, h: Float, widthPx: Int, heightPx: Int): FloatRect {
        val x1 = clampNorm(x)
        val y1 = clampNorm(y)
        val x2 = clampNorm(x + finiteOrZero(w))
        val y2 = clampNorm(y + finiteOrZero(h))
        val leftNorm = minOf(x1, x2)
        val rightNorm = maxOf(x1, x2)
        val topNorm = minOf(y1, y2)
        val bottomNorm = maxOf(y1, y2)
        val left = toPx(leftNorm, widthPx)
        val top = toPx(topNorm, heightPx)
        val right = maxOf(left, toPx(rightNorm, widthPx))
        val bottom = maxOf(top, toPx(bottomNorm, heightPx))
        return FloatRect(left, top, right, bottom)
    }

    fun circleCenter(shape: InkShape.Circle, widthPx: Int, heightPx: Int): Pair<Float, Float> =
        toPx(shape.x, widthPx) to toPx(shape.y, heightPx)

    /** Radius in pixels, scaled by the smaller screen extent so circles stay circular. */
    fun circleRadiusPx(radiusNorm: Float, widthPx: Int, heightPx: Int): Float {
        val minExtent = minOf(widthPx, heightPx).coerceAtLeast(0)
        return toPx(radiusNorm, minExtent)
    }

    fun circleGeometry(shape: InkShape.Circle, widthPx: Int, heightPx: Int): CircleGeometry {
        val (cx, cy) = circleCenter(shape, widthPx, heightPx)
        return CircleGeometry(cx, cy, circleRadiusPx(shape.radius, widthPx, heightPx))
    }

    // ---------------------------------------------------------------------------------------------
    // Marks
    // ---------------------------------------------------------------------------------------------

    /**
     * The line around [target]. It stays outside the target, corners included, except where the target
     * itself reaches the edge of the screen: there the line stays visible instead.
     */
    fun boxMark(target: FloatRect, widthPx: Int, heightPx: Int, density: Float): RoundMark {
        val outset = OUTSET_DP * density
        val edge = CASING_DP / 2f * density
        val (left, right) = outside(target.left, target.right, outset, edge, widthPx.toFloat())
        val (top, bottom) = outside(target.top, target.bottom, outset, edge, heightPx.toFloat())
        val rect = FloatRect(left, top, right, bottom)
        return RoundMark(rect, min(BOX_RADIUS_DP * density, min(rect.width, rect.height) / 2f))
    }

    private fun outside(from: Float, to: Float, outset: Float, edge: Float, extent: Float): Pair<Float, Float> {
        val low = max(edge, from - outset)
        val high = min(extent - edge, to + outset)
        // A target at the very edge of the screen still gets a mark of a visible size.
        val smallest = 2f * outset
        return when {
            high - low >= smallest -> low to high
            low > edge -> high - smallest to high
            else -> low to low + smallest
        }
    }

    /** The ring around a target circle. */
    fun circleMark(target: CircleGeometry, density: Float): RoundMark {
        val radius = target.radiusPx + OUTSET_DP * density
        val rect = FloatRect(target.cx - radius, target.cy - radius, target.cx + radius, target.cy + radius)
        return RoundMark(rect, radius)
    }

    /**
     * An arrow that stops just before its target. An arrow that is too short to read is made longer at
     * its tail, or comes from the other side when there is no room.
     */
    fun arrowMark(shape: InkShape.Arrow, widthPx: Int, heightPx: Int, density: Float): ArrowMark {
        val edge = CASING_DP / 2f * density
        fun onScreen(p: Point) = Point(inside(p.x, edge, widthPx - edge), inside(p.y, edge, heightPx - edge))

        val target = Point(toPx(shape.x2, widthPx), toPx(shape.y2, heightPx))
        var tail = Point(toPx(shape.x1, widthPx), toPx(shape.y1, heightPx))
        val asked = hypot(target.x - tail.x, target.y - tail.y)
        // No direction: point up from below.
        var ux = if (asked < 1f) 0f else (target.x - tail.x) / asked
        var uy = if (asked < 1f) -1f else (target.y - tail.y) / asked
        val gap = ARROW_GAP_DP * density
        val shortest = ARROW_MIN_DP * density
        fun behind(distance: Float) = Point(target.x - ux * distance, target.y - uy * distance)

        if (asked < gap + shortest) {
            tail = behind(gap + shortest)
            if (onScreen(tail) != tail) {
                ux = -ux
                uy = -uy
                tail = behind(gap + shortest)
            }
        }
        val start = onScreen(tail)
        val tip = onScreen(behind(gap))
        val length = hypot(tip.x - start.x, tip.y - start.y)
        val control = onScreen(
            Point(
                (start.x + tip.x) / 2f - uy * length * ARROW_BOW,
                (start.y + tip.y) / 2f + ux * length * ARROW_BOW,
            )
        )
        // The head follows the end of the curve.
        val end = hypot(tip.x - control.x, tip.y - control.y)
        val tx = if (end < 1f) ux else (tip.x - control.x) / end
        val ty = if (end < 1f) uy else (tip.y - control.y) / end
        val head = min(ARROW_HEAD_DP * density, length * 0.6f)
        val half = head * ARROW_HEAD_RATIO
        val baseX = tip.x - tx * head
        val baseY = tip.y - ty * head
        return ArrowMark(
            start = start,
            control = control,
            tip = tip,
            headLeft = Point(baseX - ty * half, baseY + tx * half),
            headRight = Point(baseX + ty * half, baseY - tx * half),
        )
    }

    /**
     * Places a label of [width] x [height] so that its point touches [belowY] from below or [aboveY] from
     * above. It takes the preferred side if there is room, then the other one, then the larger one. The
     * pill always stays on the screen.
     */
    fun labelPlace(
        anchorX: Float,
        aboveY: Float,
        belowY: Float,
        width: Float,
        height: Float,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        preferAbove: Boolean = false,
    ): LabelPlace {
        val margin = LABEL_MARGIN_DP * density
        val point = LABEL_POINT_DP * density
        val roomAbove = aboveY - point - margin
        val roomBelow = heightPx - margin - belowY - point
        val above = when {
            preferAbove && roomAbove >= height -> true
            !preferAbove && roomBelow >= height -> false
            roomAbove >= height -> true
            roomBelow >= height -> false
            else -> roomAbove > roomBelow
        }
        val left = inside(anchorX - width / 2f, margin, widthPx - margin - width)
        val top = if (above) aboveY - point - height else belowY + point
        val inset = min(LABEL_TIP_INSET_DP * density, width / 2f)
        return LabelPlace(
            left = left,
            top = inside(top, margin, heightPx - margin - height),
            tip = Point(inside(anchorX, left + inset, left + width - inset), if (above) aboveY else belowY),
            above = above,
        )
    }

    /** Like coerceIn, but the lower bound wins when there is no room. */
    private fun inside(value: Float, low: Float, high: Float): Float = max(low, min(value, high))

    // ---------------------------------------------------------------------------------------------
    // Motion
    // ---------------------------------------------------------------------------------------------

    /** Progress `0..1` of a part that begins at [beginMs] and takes [durationMs]. */
    fun progress(elapsedMs: Long, beginMs: Long, durationMs: Long): Float = when {
        elapsedMs < beginMs -> 0f
        elapsedMs - beginMs >= durationMs -> 1f
        else -> (elapsedMs - beginMs).toFloat() / durationMs
    }

    fun easeIn(p: Float): Float = p * p * p

    fun easeOut(p: Float): Float = 1f - easeIn(1f - p)

    fun easeInOut(p: Float): Float = if (p < 0.5f) 4f * easeIn(p) else 1f - 4f * easeIn(1f - p)

    /** Where a stone is on its arc from [from] to [to]. */
    fun flight(from: Point, to: Point, p: Float, density: Float): Point {
        val controlX = (from.x + to.x) / 2f + (to.y - from.y) * 0.22f
        val controlY = (from.y + to.y) / 2f - 60f * density
        val t = easeInOut(p)
        val u = 1f - t
        return Point(
            u * u * from.x + 2f * u * t * controlX + t * t * to.x,
            u * u * from.y + 2f * u * t * controlY + t * t * to.y,
        )
    }

    /** Size of the touch stone after landing: a short squeeze, then it swells with the arrival spring. */
    fun touchScale(sinceLandingMs: Long): Float {
        if (sinceLandingMs < SQUEEZE_MS) return 1f - 0.38f * progress(sinceLandingMs, 0L, SQUEEZE_MS)
        return 0.62f + 0.73f * SpringCurve.Arrive.at(progress(sinceLandingMs, SQUEEZE_MS, SWELL_MS))
    }

    /**
     * When a drawing starts: on its first frame, so that nobody misses the flight. A drawing that waited
     * longer than [MAX_WAIT_MS] counts from then, so an old touch does not play late.
     */
    fun startTime(addedMs: Long, firstFrameMs: Long): Long = min(firstFrameMs, addedMs + MAX_WAIT_MS)

    /**
     * For each shape of [next], the index of the same shape in [current], or -1 if it is new. Each current
     * shape is used once. Marks that stay must not fly in again when another one is added.
     */
    fun matchShapes(current: List<InkShape>, next: List<InkShape>): List<Int> {
        val used = BooleanArray(current.size)
        return next.map { shape ->
            val index = current.indices.firstOrNull { !used[it] && current[it] == shape } ?: -1
            if (index >= 0) used[index] = true
            index
        }
    }

    private fun finiteOrZero(value: Float): Float = if (value.isNaN()) 0f else value
}
