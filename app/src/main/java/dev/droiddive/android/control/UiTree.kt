package dev.droiddive.android.control

import android.content.res.Resources
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** Bounds and center normalized to the 0..1000 coordinate space used by tools and overlay ink. */
data class NormalizedBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val centerX: Int,
    val centerY: Int,
)

/**
 * Compact, immutable description of one visible UI element.
 * [x], [y], [width] and [height] are normalized 0..1000 (top-left origin + size).
 */
data class UiNode(
    val text: String?,
    val description: String?,
    val className: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    /** Normalized bounds derived from [x], [y], [width], [height]. */
    val bounds: NormalizedBounds
        get() {
            val l = x.coerceIn(0, UiTree.COORD_MAX)
            val t = y.coerceIn(0, UiTree.COORD_MAX)
            val r = (x + width).coerceIn(l, UiTree.COORD_MAX)
            val b = (y + height).coerceIn(t, UiTree.COORD_MAX)
            return NormalizedBounds(l, t, r, b, (l + r) / 2, (t + b) / 2)
        }

    val centerX: Int get() = bounds.centerX
    val centerY: Int get() = bounds.centerY
}

/**
 * Pure UI tree formatting/collection helpers shared by the screen controller and tool executor.
 * [normalizeBounds] and [matches] are pure JVM functions and unit-testable without Android.
 */
object UiTree {
    const val COORD_MAX = 1000
    const val MAX_LABEL_LENGTH = 160

    private const val MAX_DEPTH = 30
    private const val MAX_CHILDREN_PER_NODE = 200
    private const val MIN_VISITED_BUDGET = 1500
    private const val MAX_VISITED_BUDGET = 4000
    private val WHITESPACE = Regex("\\s+")

    /**
     * Normalizes pixel bounds into the 0..1000 coordinate space, clamping values to 0..1000.
     * Returns all zeros when screen dimensions are invalid.
     */
    fun normalizeBounds(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): NormalizedBounds {
        if (screenWidth <= 0 || screenHeight <= 0) {
            return NormalizedBounds(0, 0, 0, 0, 0, 0)
        }
        val l = normalizeCoord(left, screenWidth)
        val r = normalizeCoord(right, screenWidth)
        val t = normalizeCoord(top, screenHeight)
        val b = normalizeCoord(bottom, screenHeight)
        val leftN = minOf(l, r)
        val rightN = maxOf(l, r)
        val topN = minOf(t, b)
        val bottomN = maxOf(t, b)
        return NormalizedBounds(
            left = leftN,
            top = topN,
            right = rightN,
            bottom = bottomN,
            centerX = (leftN + rightN) / 2,
            centerY = (topN + bottomN) / 2,
        )
    }

    private fun normalizeCoord(value: Int, extent: Int): Int {
        if (extent <= 0) return 0
        val scaled = value.toDouble() * COORD_MAX.toDouble() / extent.toDouble()
        return scaled.roundToInt().coerceIn(0, COORD_MAX)
    }

    /** Case-insensitive text match: equals when [exact], contains otherwise. Blank query never matches. */
    fun matches(text: String?, query: String, exact: Boolean): Boolean {
        if (text.isNullOrBlank()) return false
        val q = query.trim()
        if (q.isEmpty()) return false
        val t = text.trim()
        return if (exact) t.equals(q, ignoreCase = true) else t.contains(q, ignoreCase = true)
    }

    /** Trims, collapses whitespace and caps a label at [maxLength] characters. */
    fun capLabel(value: String?, maxLength: Int = MAX_LABEL_LENGTH): String {
        if (value.isNullOrEmpty() || maxLength <= 0) return ""
        val normalized = value.trim().replace(WHITESPACE, " ")
        if (normalized.length <= maxLength) return normalized
        if (maxLength == 1) return normalized.take(1)
        return normalized.take(maxLength - 1) + "…"
    }

    /**
     * Bounded breadth-first collection of visible nodes from [root]. Includes nodes with non-blank
     * text/contentDescription, plus (when [interactiveOnly]) clickable, editable, scrollable or
     * checkable nodes. Takes ownership of [root] and recycles it and all visited children.
     * Password text is masked.
     *
     * When [screenWidth] and [screenHeight] are > 0 they are used as the full-display dimensions
     * for 0..1000 normalization (callers pass the unified controller geometry). Otherwise the
     * legacy system display metrics fallback is used per missing dimension.
     */
    fun collect(
        root: AccessibilityNodeInfo?,
        maxElements: Int = 40,
        interactiveOnly: Boolean = true,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
    ): List<UiNode> {
        if (root == null || maxElements <= 0) return emptyList()
        var resolvedWidth = screenWidth
        var resolvedHeight = screenHeight
        if (resolvedWidth <= 0 || resolvedHeight <= 0) {
            val dm = try {
                Resources.getSystem().displayMetrics
            } catch (_: Throwable) {
                null
            }
            if (resolvedWidth <= 0) resolvedWidth = dm?.widthPixels ?: 0
            if (resolvedHeight <= 0) resolvedHeight = dm?.heightPixels ?: 0
        }
        val result = ArrayList<UiNode>(minOf(maxElements, 40))
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        val visitedBudget = maxOf(MIN_VISITED_BUDGET, maxElements * 8).coerceAtMost(MAX_VISITED_BUDGET)
        val rect = Rect()

        try {
            while (queue.isNotEmpty() && result.size < maxElements && visited < visitedBudget) {
                val (node, depth) = queue.removeFirst()
                visited++
                try {
                    val visible = try {
                        node.isVisibleToUser
                    } catch (_: Throwable) {
                        false
                    }
                    if (!visible) continue

                    val isPassword = try {
                        node.isPassword
                    } catch (_: Throwable) {
                        false
                    }
                    val rawText = try {
                        node.text?.toString()
                    } catch (_: Throwable) {
                        null
                    }
                    val rawDesc = try {
                        node.contentDescription?.toString()
                    } catch (_: Throwable) {
                        null
                    }
                    val text = if (isPassword) "[password]" else rawText
                    val desc = if (isPassword) null else rawDesc
                    val className = try {
                        node.className?.toString()
                    } catch (_: Throwable) {
                        null
                    }
                    val clickable = try {
                        node.isClickable
                    } catch (_: Throwable) {
                        false
                    }
                    val editable = try {
                        node.isEditable
                    } catch (_: Throwable) {
                        false
                    }
                    val focused = try {
                        node.isFocused
                    } catch (_: Throwable) {
                        false
                    }
                    val scrollable = try {
                        node.isScrollable
                    } catch (_: Throwable) {
                        false
                    }
                    val checkable = try {
                        node.isCheckable
                    } catch (_: Throwable) {
                        false
                    }
                    val hasLabel = !text.isNullOrBlank() || !desc.isNullOrBlank()
                    val isInteractive = clickable || editable || scrollable || checkable
                    if (hasLabel || (interactiveOnly && isInteractive)) {
                        rect.setEmpty()
                        try {
                            node.getBoundsInScreen(rect)
                        } catch (_: Throwable) {
                            rect.setEmpty()
                        }
                        val nb = normalizeBounds(
                            rect.left,
                            rect.top,
                            rect.right,
                            rect.bottom,
                            resolvedWidth,
                            resolvedHeight,
                        )
                        result.add(
                            UiNode(
                                text = text,
                                description = desc,
                                className = className,
                                clickable = clickable,
                                editable = editable,
                                focused = focused,
                                x = nb.left,
                                y = nb.top,
                                width = nb.right - nb.left,
                                height = nb.bottom - nb.top,
                            ),
                        )
                    }
                    if (depth < MAX_DEPTH && result.size < maxElements) {
                        var childCount = 0
                        try {
                            childCount = node.childCount
                        } catch (_: Throwable) {
                            childCount = 0
                        }
                        val limit = minOf(childCount, MAX_CHILDREN_PER_NODE)
                        for (i in 0 until limit) {
                            if (visited + queue.size >= visitedBudget) break
                            val child = try {
                                node.getChild(i)
                            } catch (_: Throwable) {
                                null
                            }
                            if (child != null) queue.add(child to depth + 1)
                        }
                    }
                } finally {
                    recycleQuietly(node)
                }
            }
        } finally {
            while (queue.isNotEmpty()) recycleQuietly(queue.removeFirst().first)
        }
        return result
    }

    /**
     * Serializes nodes for the model: each entry has text, desc, cls, clickable, editable,
     * focused, normalized bounds [l,t,r,b] and normalized center [x,y]. Labels are capped.
     */
    fun toJson(nodes: List<UiNode>): JsonArray = buildJsonArray {
        for (node in nodes) {
            val l = node.x.coerceIn(0, COORD_MAX)
            val t = node.y.coerceIn(0, COORD_MAX)
            val r = (node.x + node.width).coerceIn(l, COORD_MAX)
            val b = (node.y + node.height).coerceIn(t, COORD_MAX)
            val cx = (l + r) / 2
            val cy = (t + b) / 2
            add(
                buildJsonObject {
                    put("text", capLabel(node.text))
                    put("desc", capLabel(node.description))
                    put("cls", capLabel(node.className))
                    put("clickable", node.clickable)
                    put("editable", node.editable)
                    put("focused", node.focused)
                    put(
                        "bounds",
                        buildJsonArray {
                            add(l)
                            add(t)
                            add(r)
                            add(b)
                        },
                    )
                    put(
                        "center",
                        buildJsonArray {
                            add(cx)
                            add(cy)
                        },
                    )
                },
            )
        }
    }

    /** Short human-readable listing of nodes, one per line, for logs and debugging. */
    fun describe(nodes: List<UiNode>): String {
        if (nodes.isEmpty()) return "No accessible UI elements."
        return nodes.mapIndexed { index, node ->
            val label = capLabel(node.text).ifBlank { capLabel(node.description) }
            val cls = node.className
                ?.substringAfterLast('.')
                ?.let { capLabel(it, 48) }
                .orEmpty()
            val bounds = node.bounds
            val parts = ArrayList<String>(5)
            parts.add("#$index")
            if (label.isNotEmpty()) parts.add("\"$label\"")
            if (cls.isNotEmpty()) parts.add(cls)
            parts.add("@${bounds.centerX},${bounds.centerY}")
            val flags = buildString {
                if (node.clickable) append(" clickable")
                if (node.editable) append(" editable")
                if (node.focused) append(" focused")
            }.trim()
            if (flags.isNotEmpty()) parts.add("[$flags]")
            parts.joinToString(" ")
        }.joinToString("\n")
    }

    @Suppress("DEPRECATION")
    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try {
            node.recycle()
        } catch (_: Throwable) {
        }
    }
}
