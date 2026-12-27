package dev.droiddive.android.overlay

/** The screen in pixels, and how much of each edge belongs to system bars, cutouts and the keyboard. */
internal data class OverlayScreenBounds(
    val width: Int,
    val height: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val usableWidth: Int get() = (width - left - right).coerceAtLeast(0)
    val usableHeight: Int get() = (height - top - bottom).coerceAtLeast(0)
}

/**
 * Where the bar's window is. [y] counts from the top of the screen to the top of the window or, with [fromBottom], from
 * the bottom of the screen to its bottom. So a bar at the bottom grows upward without being moved.
 */
internal data class BarPlace(val x: Int, val y: Int, val fromBottom: Boolean = false) {
    /** The same place, counted from the other edge if needed, for a window of [windowHeight]. */
    fun countedFrom(bottom: Boolean, screenHeight: Int, windowHeight: Int): BarPlace =
        if (bottom == fromBottom) this else BarPlace(x, screenHeight - windowHeight - y, bottom)

    fun towards(goal: BarPlace, share: Float): BarPlace =
        goal.copy(x = x + ((goal.x - x) * share).toInt(), y = y + ((goal.y - y) * share).toInt())
}

/** The places the bar can rest in, always inside the safe area. All sizes are pixels. */
internal class BarGeometry(val bounds: OverlayScreenBounds, density: Float) {
    private val margin = (MARGIN_DP * density).toInt()
    private val limit = ((if (bounds.width > bounds.height) WIDE_DP else NARROW_DP) * density).toInt()

    val width: Int = minOf(bounds.usableWidth - 2 * margin, limit).coerceAtLeast(1)
    val maxHeight: Int = (bounds.usableHeight - 2 * margin).coerceAtLeast(1)

    fun open(atTop: Boolean): BarPlace =
        BarPlace(
            x = bounds.left + (bounds.usableWidth - width) / 2,
            y = (if (atTop) bounds.top else bounds.bottom) + margin,
            fromBottom = !atTop,
        )

    /** The open bar [away] from its edge, or as far as it still fits with this [height]. */
    fun open(atTop: Boolean, away: Int, height: Int): BarPlace {
        val edge = open(atTop)
        return edge.copy(y = edge.y + away.coerceIn(0, (maxHeight - height).coerceAtLeast(0)))
    }

    /** If the middle of a bar that starts at [top] is in the upper half. From there it grows downward. */
    fun isUpper(top: Int, height: Int): Boolean = top + height / 2 <= bounds.top + bounds.usableHeight / 2

    /** The folded bar at one side, as near to [y] as fits. */
    fun folded(right: Boolean, y: Int, size: Int, height: Int): BarPlace =
        BarPlace(
            x = if (right) bounds.width - bounds.right - margin - size else bounds.left + margin,
            y = clampY(y, height),
        )

    fun dragged(x: Int, y: Int, size: Int, height: Int): BarPlace {
        val least = bounds.left + margin
        return BarPlace(x.coerceIn(least, maxOf(least, bounds.width - bounds.right - margin - size)), clampY(y, height))
    }

    fun isRight(x: Int, size: Int): Boolean = x + size / 2 >= bounds.left + bounds.usableWidth / 2

    private fun clampY(y: Int, height: Int): Int {
        val least = bounds.top + margin
        return y.coerceIn(least, maxOf(least, bounds.height - bounds.bottom - margin - height))
    }

    private companion object {
        const val MARGIN_DP = 12f
        const val NARROW_DP = 420f
        const val WIDE_DP = 560f
    }
}

/** The window the bar lives in. */
internal interface HudWindowHost {
    fun screenBounds(fresh: Boolean = false): OverlayScreenBounds

    fun place(place: BarPlace)
}
