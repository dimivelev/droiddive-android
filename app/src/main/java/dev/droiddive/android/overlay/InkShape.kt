package dev.droiddive.android.overlay

/**
 * Vector ink primitives drawn by the click-through overlay.
 *
 * All coordinates, sizes and radii are normalized to `0..1000` on each screen axis so annotations
 * survive rotation and resolution changes. See [InkGeometry] for the pure conversion helpers.
 *
 * Semantics:
 * - [Box]: `(x, y)` is the top-left corner, `(w, h)` its extent.
 * - [Circle]: `(x, y)` is the center, `radius` is relative to the smaller screen extent.
 * - [Arrow]: starts at `(x1, y1)` and points at `(x2, y2)`.
 * - [TextLabel]: its point touches `(x, y)`; the text sits below, or above when there is no room.
 * - [Ripple]: DroidDive's own tap or long press at `(x, y)`. It leaves by itself; never persisted.
 */
sealed interface InkShape {
    data class Box(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val label: String? = null,
    ) : InkShape

    data class Circle(
        val x: Float,
        val y: Float,
        val radius: Float,
        val label: String? = null,
    ) : InkShape

    data class Arrow(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val label: String? = null,
    ) : InkShape

    data class TextLabel(
        val x: Float,
        val y: Float,
        val text: String,
    ) : InkShape

    data class Ripple(
        val x: Float,
        val y: Float,
        val longPress: Boolean = false,
    ) : InkShape
}
