package dev.droiddive.android.overlay

import kotlin.math.hypot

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

    /** Lifetime of a tap ripple in milliseconds. */
    const val RIPPLE_DURATION_MS: Long = 650L

    /** Lifetime of a long-press ripple in milliseconds (~800ms, then removed). */
    const val LONG_PRESS_RIPPLE_DURATION_MS: Long = 800L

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

    /**
     * Pixel-space arrow. The shaft runs from `(startX, startY)` to `(shaftEndX, shaftEndY)` so it
     * stops at the base of the triangular head `(tip, headLeft, headRight)` and never pokes through
     * the point. `(labelX, labelY)` is the midpoint between tail and tip.
     */
    data class ArrowGeometry(
        val startX: Float,
        val startY: Float,
        val tipX: Float,
        val tipY: Float,
        val shaftEndX: Float,
        val shaftEndY: Float,
        val headLeftX: Float,
        val headLeftY: Float,
        val headRightX: Float,
        val headRightY: Float,
        val labelX: Float,
        val labelY: Float,
        val lengthPx: Float,
    )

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

    fun arrowGeometry(
        shape: InkShape.Arrow,
        widthPx: Int,
        heightPx: Int,
        headLengthPx: Float = 22f,
        headHalfWidthPx: Float = 11f,
    ): ArrowGeometry = arrowGeometry(
        shape.x1, shape.y1, shape.x2, shape.y2,
        widthPx, heightPx, headLengthPx, headHalfWidthPx,
    )

    /**
     * Pixel geometry for an arrow. The head length is reduced for short arrows (at most 60% of the
     * shaft) and the head width scales with it, so the arrowhead is always visible. A degenerate
     * arrow (tail == tip) returns a zero-length geometry at the clamped tail point.
     */
    fun arrowGeometry(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        widthPx: Int,
        heightPx: Int,
        headLengthPx: Float = 22f,
        headHalfWidthPx: Float = 11f,
    ): ArrowGeometry {
        val sx = toPx(x1, widthPx)
        val sy = toPx(y1, heightPx)
        val tx = toPx(x2, widthPx)
        val ty = toPx(y2, heightPx)
        val dx = tx - sx
        val dy = ty - sy
        val len = hypot(dx, dy)
        if (len < 0.0001f || !len.isFinite()) {
            return ArrowGeometry(sx, sy, sx, sy, sx, sy, sx, sy, sx, sy, sx, sy, 0f)
        }
        val ux = dx / len
        val uy = dy / len
        val requestedHead = if (headLengthPx.isNaN() || headLengthPx < 0f) 0f else headLengthPx
        val headLen = minOf(requestedHead, len * 0.6f)
        val requestedHalf = if (headHalfWidthPx.isNaN() || headHalfWidthPx < 0f) 0f else headHalfWidthPx
        val headHalf = if (requestedHead > 0f) requestedHalf * (headLen / requestedHead) else requestedHalf
        val baseX = tx - ux * headLen
        val baseY = ty - uy * headLen
        // Perpendicular unit vector.
        val px = -uy
        val py = ux
        val leftX = baseX + px * headHalf
        val leftY = baseY + py * headHalf
        val rightX = baseX - px * headHalf
        val rightY = baseY - py * headHalf
        return ArrowGeometry(
            startX = sx,
            startY = sy,
            tipX = tx,
            tipY = ty,
            shaftEndX = baseX,
            shaftEndY = baseY,
            headLeftX = leftX,
            headLeftY = leftY,
            headRightX = rightX,
            headRightY = rightY,
            labelX = (sx + tx) / 2f,
            labelY = (sy + ty) / 2f,
            lengthPx = len,
        )
    }

    /** Midpoint between an arrow's tail and tip, used as the default label anchor. */
    fun arrowLabelAnchor(shape: InkShape.Arrow, widthPx: Int, heightPx: Int): Pair<Float, Float> {
        val geometry = arrowGeometry(shape, widthPx, heightPx)
        return geometry.labelX to geometry.labelY
    }

    // ---------------------------------------------------------------------------------------------
    // Label placement
    // ---------------------------------------------------------------------------------------------

    /**
     * Computes the top-left pixel position of a label pill of size [labelWidth] x [labelHeight]
     * horizontally centered on [anchorX].
     *
     * When [placeAbove] is true the pill sits `gapPx` above [anchorY]; otherwise `gapPx` below it.
     * The result is clamped inside the container with at least [edgeMarginPx] margin on every side.
     * Labels larger than the container are pinned to the top/left margin instead of off-screen.
     */
    fun labelPosition(
        anchorX: Float,
        anchorY: Float,
        labelWidth: Float,
        labelHeight: Float,
        containerWidth: Float,
        containerHeight: Float,
        placeAbove: Boolean = true,
        gapPx: Float = 0f,
        edgeMarginPx: Float = 0f,
    ): Pair<Float, Float> {
        val safeW = if (labelWidth.isNaN() || labelWidth < 0f) 0f else labelWidth
        val safeH = if (labelHeight.isNaN() || labelHeight < 0f) 0f else labelHeight
        val cw = if (containerWidth.isNaN() || containerWidth < 0f) 0f else containerWidth
        val ch = if (containerHeight.isNaN() || containerHeight < 0f) 0f else containerHeight
        val ax = if (anchorX.isNaN()) 0f else anchorX
        val ay = if (anchorY.isNaN()) 0f else anchorY
        val gap = if (gapPx.isNaN()) 0f else gapPx
        val edge = if (edgeMarginPx.isNaN()) 0f else edgeMarginPx.coerceAtLeast(0f)
        val marginX = minOf(edge, cw / 2f)
        val marginY = minOf(edge, ch / 2f)
        val rawLeft = ax - safeW / 2f
        val rawTop = if (placeAbove) ay - gap - safeH else ay + gap
        val maxLeft = maxOf(marginX, cw - marginX - safeW)
        val maxTop = maxOf(marginY, ch - marginY - safeH)
        return rawLeft.coerceIn(marginX, maxLeft) to rawTop.coerceIn(marginY, maxTop)
    }

    // ---------------------------------------------------------------------------------------------
    // Ripples
    // ---------------------------------------------------------------------------------------------

    fun rippleDuration(longPress: Boolean): Long =
        if (longPress) LONG_PRESS_RIPPLE_DURATION_MS else RIPPLE_DURATION_MS

    /** Linear progress `0..1` of a ripple; non-positive durations complete immediately. */
    fun rippleProgress(elapsedMs: Long, durationMs: Long = RIPPLE_DURATION_MS): Float {
        if (durationMs <= 0L) return 1f
        if (elapsedMs <= 0L) return 0f
        if (elapsedMs >= durationMs) return 1f
        return elapsedMs.toFloat() / durationMs.toFloat()
    }

    fun rippleProgress(elapsedMs: Long, longPress: Boolean): Float =
        rippleProgress(elapsedMs, rippleDuration(longPress))

    /** Fades linearly from `1` at start to `0` at [durationMs]. */
    fun rippleAlpha(elapsedMs: Long, durationMs: Long = RIPPLE_DURATION_MS): Float =
        1f - rippleProgress(elapsedMs, durationMs)

    fun rippleAlpha(elapsedMs: Long, longPress: Boolean): Float =
        rippleAlpha(elapsedMs, rippleDuration(longPress))

    /** Expanding radius with a cubic ease-out curve from [startRadiusPx] to [maxRadiusPx]. */
    fun rippleRadius(
        elapsedMs: Long,
        maxRadiusPx: Float,
        durationMs: Long = RIPPLE_DURATION_MS,
        startRadiusPx: Float = 0f,
    ): Float {
        val progress = rippleProgress(elapsedMs, durationMs)
        val inverse = 1f - progress
        val eased = 1f - inverse * inverse * inverse
        val maxR = if (maxRadiusPx.isNaN() || maxRadiusPx < 0f) 0f else maxRadiusPx
        val startR = if (startRadiusPx.isNaN() || startRadiusPx < 0f) 0f else startRadiusPx
        return startR + (maxR - startR) * eased
    }

    fun isRippleExpired(elapsedMs: Long, longPress: Boolean = false): Boolean =
        elapsedMs >= rippleDuration(longPress)

    private fun finiteOrZero(value: Float): Float = if (value.isNaN()) 0f else value
}
