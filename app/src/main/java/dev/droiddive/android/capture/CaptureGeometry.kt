package dev.droiddive.android.capture

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure geometry helpers for window-based screen capture. Deliberately free of Android
 * dependencies so the math is JVM-testable.
 *
 * The output canvas preserves the full display's aspect ratio, so normalized coordinates derived
 * from an output frame (`x = px * 1000 / outWidth`, `y = py * 1000 / outHeight`) match
 * full-display tap coordinates.
 */
object CaptureGeometry {
    const val MIN_LONG_SIDE = 512
    const val MAX_LONG_SIDE = 1280
    const val MIN_JPEG_QUALITY = 40
    const val MAX_JPEG_QUALITY = 85

    /**
     * Scales a full-display size down so its long side is at most [maxLongSide] (clamped to
     * 512..1280), preserving aspect ratio. Never upscales; dimensions are at least 1.
     */
    fun scaledSize(fullWidth: Int, fullHeight: Int, maxLongSide: Int): Pair<Int, Int> {
        val safeWidth = fullWidth.coerceAtLeast(1)
        val safeHeight = fullHeight.coerceAtLeast(1)
        val targetLongSide = maxLongSide.coerceIn(MIN_LONG_SIDE, MAX_LONG_SIDE)
        val longSide = max(safeWidth, safeHeight)
        val scale = min(1.0, targetLongSide.toDouble() / longSide.toDouble())
        val outWidth = (safeWidth * scale).roundToInt().coerceAtLeast(1)
        val outHeight = (safeHeight * scale).roundToInt().coerceAtLeast(1)
        return outWidth to outHeight
    }

    /**
     * Maps window bounds in full-display pixels to output-canvas pixels as
     * `[left, top, right, bottom]`, rounding and clamping to `[0, outWidth]` / `[0, outHeight]`.
     * Returns `[0, 0, 0, 0]` for inverted/empty bounds, invalid dimensions, or a rectangle that
     * becomes empty after clamping.
     */
    fun windowDestRect(
        winLeft: Int,
        winTop: Int,
        winRight: Int,
        winBottom: Int,
        outWidth: Int,
        outHeight: Int,
        fullWidth: Int,
        fullHeight: Int,
    ): IntArray {
        val empty = intArrayOf(0, 0, 0, 0)
        if (winRight <= winLeft || winBottom <= winTop) return empty
        if (outWidth <= 0 || outHeight <= 0 || fullWidth <= 0 || fullHeight <= 0) return empty

        val scaleX = outWidth.toDouble() / fullWidth.toDouble()
        val scaleY = outHeight.toDouble() / fullHeight.toDouble()
        val left = (winLeft.toDouble() * scaleX)
            .coerceIn(0.0, outWidth.toDouble())
            .roundToInt()
        val top = (winTop.toDouble() * scaleY)
            .coerceIn(0.0, outHeight.toDouble())
            .roundToInt()
        val right = (winRight.toDouble() * scaleX)
            .coerceIn(0.0, outWidth.toDouble())
            .roundToInt()
        val bottom = (winBottom.toDouble() * scaleY)
            .coerceIn(0.0, outHeight.toDouble())
            .roundToInt()
        if (right <= left || bottom <= top) return empty
        return intArrayOf(left, top, right, bottom)
    }

    /** Clamps a requested JPEG quality to the supported 40..85 range. */
    fun jpegQuality(quality: Int): Int = quality.coerceIn(MIN_JPEG_QUALITY, MAX_JPEG_QUALITY)
}
