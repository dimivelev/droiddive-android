package dev.droiddive.android.control

import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Immutable snapshot of one accessibility node used for tap target selection. */
data class SnapNode(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val label: String? = null,
    val className: String? = null,
    val viewId: String? = null,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val checkable: Boolean = false,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val index: Int = 0, // opaque caller id (e.g., index into collected node list)
)

/** Result of choosing an accessibility target for a tap/long-press point. */
data class SnapChoice(
    val node: SnapNode,
    val centerX: Int, val centerY: Int,
    val snapped: Boolean,        // true if snap changed/selected a control
    val exactContain: Boolean,   // true if requested point was inside node bounds
    val distancePx: Int,
)

/**
 * Pure-Kotlin tap target selection. No Android imports so it is unit-testable on the JVM.
 *
 * Rules:
 * - Only enabled, visible, non-empty, interactive nodes are considered.
 * - Normal tap considers clickable/editable/checkable nodes; long-clickable-only nodes are
 *   excluded. Long press additionally considers long-clickable nodes.
 * - A point inside one or more nodes picks the smallest-area containing node; ties break by
 *   preference (tap: clickable > checkable > editable; long press: long-clickable > clickable >
 *   checkable > editable), then center distance, then list/BFS order.
 * - Otherwise the nearest node within [tolerancePx] (Euclidean point-to-rectangle distance) wins;
 *   ties break by area, preference, center distance, then list/BFS order. Containing always beats
 *   nearby.
 * - Area calculations use Long to avoid Int overflow. Coordinates/centers remain pure Int.
 */
object TapSnapper {
    const val NEAR_TOLERANCE_DP = 28f
    const val MAX_AREA_FRACTION = 0.35f

    /** Selects the best interactive target near/containing (xPx,yPx), or null for raw gesture. */
    fun chooseTarget(
        xPx: Int,
        yPx: Int,
        nodes: List<SnapNode>,
        tolerancePx: Int,
        longPress: Boolean = false,
    ): SnapChoice? {
        if (nodes.isEmpty()) return null

        var bestContain: SnapNode? = null
        var bestContainArea = 0L
        var bestContainPriority = -1
        var bestContainCenterDistSq = 0.0

        for (node in nodes) {
            if (!isEligible(node, longPress)) continue
            if (!containsPoint(node, xPx, yPx)) continue
            val area = areaOf(node)
            val priority = priorityOf(node, longPress)
            val centerDistSq = centerDistanceSquared(node, xPx, yPx)
            val better = bestContain == null ||
                area < bestContainArea ||
                (area == bestContainArea && (
                    priority > bestContainPriority ||
                        (priority == bestContainPriority && centerDistSq < bestContainCenterDistSq)
                    ))
            if (better) {
                bestContain = node
                bestContainArea = area
                bestContainPriority = priority
                bestContainCenterDistSq = centerDistSq
            }
        }

        if (bestContain != null) {
            return SnapChoice(
                node = bestContain,
                centerX = centerX(bestContain),
                centerY = centerY(bestContain),
                snapped = true,
                exactContain = true,
                distancePx = 0,
            )
        }

        val tolerance = tolerancePx.coerceAtLeast(0).toDouble()
        if (tolerance <= 0.0) return null
        val toleranceSq = tolerance * tolerance

        var bestNear: SnapNode? = null
        var bestDistSq = 0.0
        var bestArea = 0L
        var bestPriority = -1
        var bestCenterDistSq = 0.0

        for (node in nodes) {
            if (!isEligible(node, longPress)) continue
            val distSq = distanceSquaredToRect(node, xPx, yPx)
            if (distSq > toleranceSq) continue
            val area = areaOf(node)
            val priority = priorityOf(node, longPress)
            val centerDistSq = centerDistanceSquared(node, xPx, yPx)
            val better = bestNear == null ||
                distSq < bestDistSq ||
                (distSq == bestDistSq && (
                    area < bestArea ||
                        (area == bestArea && (
                            priority > bestPriority ||
                                (priority == bestPriority && centerDistSq < bestCenterDistSq)
                            ))
                    ))
            if (better) {
                bestNear = node
                bestDistSq = distSq
                bestArea = area
                bestPriority = priority
                bestCenterDistSq = centerDistSq
            }
        }

        val chosen = bestNear ?: return null
        return SnapChoice(
            node = chosen,
            centerX = centerX(chosen),
            centerY = centerY(chosen),
            snapped = true,
            exactContain = false,
            distancePx = sqrt(bestDistSq).roundToInt().coerceAtLeast(0),
        )
    }

    /** Horizontal center of [node], overflow-safe and clamped within its bounds. */
    fun centerX(node: SnapNode): Int {
        val lo = minOf(node.left, node.right)
        val hi = maxOf(node.left, node.right)
        val mid = ((node.left.toLong() + node.right.toLong()) / 2L).toInt()
        return mid.coerceIn(lo, hi)
    }

    /** Vertical center of [node], overflow-safe and clamped within its bounds. */
    fun centerY(node: SnapNode): Int {
        val lo = minOf(node.top, node.bottom)
        val hi = maxOf(node.top, node.bottom)
        val mid = ((node.top.toLong() + node.bottom.toLong()) / 2L).toInt()
        return mid.coerceIn(lo, hi)
    }

    private fun isEligible(node: SnapNode, longPress: Boolean): Boolean {
        if (!node.enabled || !node.visible) return false
        if (node.right <= node.left || node.bottom <= node.top) return false
        val interactive = if (longPress) {
            node.clickable || node.longClickable || node.editable || node.checkable
        } else {
            node.clickable || node.editable || node.checkable
        }
        return interactive
    }

    private fun containsPoint(node: SnapNode, xPx: Int, yPx: Int): Boolean =
        xPx >= node.left && xPx <= node.right && yPx >= node.top && yPx <= node.bottom

    /** Overflow-safe area using Long (width/height up to ~4.29e9 each for normal screen bounds). */
    private fun areaOf(node: SnapNode): Long {
        val width = node.right.toLong() - node.left.toLong()
        val height = node.bottom.toLong() - node.top.toLong()
        return width * height
    }

    private fun distanceSquaredToRect(node: SnapNode, xPx: Int, yPx: Int): Double {
        val dx = when {
            xPx < node.left -> node.left.toDouble() - xPx.toDouble()
            xPx > node.right -> xPx.toDouble() - node.right.toDouble()
            else -> 0.0
        }
        val dy = when {
            yPx < node.top -> node.top.toDouble() - yPx.toDouble()
            yPx > node.bottom -> yPx.toDouble() - node.bottom.toDouble()
            else -> 0.0
        }
        return dx * dx + dy * dy
    }

    private fun centerDistanceSquared(node: SnapNode, xPx: Int, yPx: Int): Double {
        val dx = centerX(node).toDouble() - xPx.toDouble()
        val dy = centerY(node).toDouble() - yPx.toDouble()
        return dx * dx + dy * dy
    }

    /**
     * Higher is preferred on equal area/distance: tap clickable > checkable > editable;
     * long press long-clickable > clickable > checkable > editable.
     */
    private fun priorityOf(node: SnapNode, longPress: Boolean): Int {
        var priority = 0
        if (node.editable) priority += 1
        if (node.checkable) priority += 2
        if (node.clickable) priority += 4
        if (longPress && node.longClickable) priority += 8
        return priority
    }
}
