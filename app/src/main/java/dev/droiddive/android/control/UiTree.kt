package dev.droiddive.android.control

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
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
    val id: String = "",
    val window: String = "app",
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val scrollable: Boolean = false,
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

/** One visible node copied out of the accessibility tree. Bounds are display pixels. */
data class RawUiNode(
    /** Index of the parent in the same list, or -1 for a window root. Parents come first. */
    val parent: Int,
    val window: WindowKind,
    val windowId: Int,
    val packageName: String?,
    val text: String?,
    val description: String?,
    val className: String?,
    val viewId: String?,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val password: Boolean = false,
    /** [text] is only the hint of an empty field. */
    val showsHint: Boolean = false,
) {
    val interactive: Boolean get() = clickable || longClickable || editable || scrollable || checkable
    val hasArea: Boolean get() = right > left && bottom > top
    val ownLabel: String? get() = text?.takeIf { it.isNotBlank() } ?: description?.takeIf { it.isNotBlank() }
}

/** Elements chosen for the model, plus what is needed to find each of them again. */
data class UiSelection(
    val nodes: List<UiNode>,
    val signatures: Map<String, ElementSignature>,
    /** True when more elements matched than are listed, or the walk itself was cut short. */
    val truncated: Boolean,
    val total: Int,
)

/**
 * A full walk of the visible windows as plain data. Selection, labels and matching work on this,
 * so they run on the JVM without Android.
 */
class UiSnapshot(
    val raw: List<RawUiNode>,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val walkCut: Boolean = false,
) {
    private val children: List<List<Int>> =
        List(raw.size) { ArrayList<Int>() }.also { lists ->
            raw.forEachIndexed { index, node -> if (node.parent >= 0) lists[node.parent].add(index) }
        }

    /** Indices in reading order: each window in turn, parents before children. */
    private val order: List<Int> =
        ArrayList<Int>(raw.size).also { out ->
            val stack = ArrayDeque<Int>()
            for (index in raw.indices.reversed()) if (raw[index].parent < 0) stack.addLast(index)
            while (stack.isNotEmpty()) {
                val index = stack.removeLast()
                out.add(index)
                for (child in children[index].asReversed()) stack.addLast(child)
            }
        }

    private val byIdentity: Map<ElementSignature.Identity, List<Int>> by lazy {
        order.filter { raw[it].hasArea }.groupBy { identity(it) }
    }

    fun bounds(index: Int): NormalizedBounds =
        raw[index].let { UiTree.normalizeBounds(it.left, it.top, it.right, it.bottom, screenWidth, screenHeight) }

    /**
     * Own text or description. A control without either takes the text inside it, because a
     * clickable row usually keeps its words in child views.
     */
    fun label(index: Int): String? {
        val node = raw[index]
        node.ownLabel?.let { return UiTree.capLabel(it) }
        if (!node.interactive || node.scrollable) return null
        return textInside(index, skip = -1, throughControls = false)
    }

    /** Text of the closest surrounding container that has any, used to tell equal rows apart. */
    fun context(index: Int): String? {
        var skip = index
        var parent = raw[index].parent
        var level = 0
        while (parent >= 0 && level < MAX_CONTEXT_LEVELS) {
            val text = textInside(parent, skip, throughControls = true)
            if (text != null) return text
            skip = parent
            parent = raw[parent].parent
            level++
        }
        return null
    }

    fun identity(index: Int): ElementSignature.Identity =
        raw[index].let { ElementSignature.Identity(it.windowId, it.packageName, it.className, it.viewId, label(index)) }

    fun peers(identity: ElementSignature.Identity): List<Int> = byIdentity[identity].orEmpty()

    /**
     * Picks elements in reading order. [interactiveOnly] keeps controls only; otherwise labelled
     * text is included too. Keyboard keys come last and never count as missing, so an open
     * keyboard does not make every listing look cut.
     */
    fun select(maxElements: Int, interactiveOnly: Boolean): UiSelection {
        val matching = order.filter { index ->
            val node = raw[index]
            node.hasArea && (node.interactive || (!interactiveOnly && node.ownLabel != null))
        }
        val (keys, content) = matching.partition { raw[it].window == WindowKind.KEYBOARD }
        val chosen = (content + keys).take(maxElements.coerceAtLeast(0))

        val nodes = ArrayList<UiNode>(chosen.size)
        val signatures = LinkedHashMap<String, ElementSignature>()
        chosen.forEachIndexed { position, index ->
            val id = "e${position + 1}"
            nodes.add(toUiNode(index, id))
            signatures[id] = signature(index)
        }
        return UiSelection(
            nodes = nodes,
            signatures = signatures,
            truncated = walkCut || content.size > maxElements,
            total = content.size,
        )
    }

    fun signature(index: Int): ElementSignature {
        val identity = identity(index)
        val peers = peers(identity)
        return ElementSignature(
            identity = identity,
            context = context(index),
            peerContexts = peers.map { context(it) },
            ordinal = peers.indexOf(index),
            bounds = bounds(index),
            title = title(raw[index].windowId),
        )
    }

    /**
     * First plain text near the top of a window, outside anything that scrolls: usually the
     * screen or chat name.
     */
    fun title(windowId: Int): String? = titles.getOrPut(windowId) { findTitle(windowId).orEmpty() }.ifEmpty { null }

    private val titles = HashMap<Int, String>()

    private fun findTitle(windowId: Int): String? {
        val limit = screenHeight * TITLE_ZONE_PERCENT / 100
        val index = order.firstOrNull {
            val node = raw[it]
            node.windowId == windowId && node.hasArea && !node.interactive && node.ownLabel != null &&
                node.top < limit && !isInsideScrollable(it)
        } ?: return null
        return UiTree.capLabel(raw[index].ownLabel)
    }

    private fun isInsideScrollable(index: Int): Boolean {
        var parent = raw[index].parent
        while (parent >= 0) {
            if (raw[parent].scrollable) return true
            parent = raw[parent].parent
        }
        return false
    }

    private fun toUiNode(index: Int, id: String): UiNode {
        val node = raw[index]
        val box = bounds(index)
        return UiNode(
            text = node.text?.takeIf { it.isNotBlank() } ?: if (node.ownLabel == null) label(index) else null,
            description = node.description,
            className = node.className,
            clickable = node.clickable,
            editable = node.editable,
            focused = node.focused,
            x = box.left,
            y = box.top,
            width = box.right - box.left,
            height = box.bottom - box.top,
            id = id,
            window = node.window.name.lowercase(Locale.ROOT),
            checked = node.checked,
            enabled = node.enabled,
            scrollable = node.scrollable,
        )
    }

    /**
     * The whole texts in [windowId], or only those inside the element at [root], in reading order.
     * Without text fields and password fields. A text that its container already says is left out.
     */
    fun readable(windowId: Int?, root: Int?): List<String> {
        val texts = ArrayList<String>()
        val stack = ArrayDeque<Pair<Int, String>>()
        val top = if (root != null) children[root] else raw.indices.filter { raw[it].parent < 0 && raw[it].windowId == windowId }
        for (index in top.asReversed()) stack.addLast(index to "")
        while (stack.isNotEmpty()) {
            val (index, said) = stack.removeLast()
            val node = raw[index]
            if (node.window != WindowKind.APP || node.editable || node.password) continue
            val text = node.ownLabel?.takeIf { node.hasArea }?.let { UiTree.capLabel(it, MAX_READ_TEXT) }
            if (text != null && text !in said) texts.add(text)
            for (child in children[index].asReversed()) stack.addLast(child to (text ?: said))
        }
        return texts
    }

    /** Joins the first few texts below [root], leaving out the subtree at [skip]. */
    private fun textInside(root: Int, skip: Int, throughControls: Boolean): String? {
        val pieces = ArrayList<String>(MAX_LABEL_PIECES)
        val stack = ArrayDeque<Int>()
        for (child in children[root].asReversed()) stack.addLast(child)
        var visited = 0
        while (stack.isNotEmpty() && pieces.size < MAX_LABEL_PIECES && visited < MAX_LABEL_VISITS) {
            val index = stack.removeLast()
            visited++
            if (index == skip) continue
            val node = raw[index]
            // A control inside a row has its own meaning ("Delete") and must not name the row.
            if (!throughControls && node.interactive) continue
            node.ownLabel?.let { pieces.add(it.trim()) }
            for (child in children[index].asReversed()) stack.addLast(child)
        }
        return UiTree.capLabel(pieces.joinToString(" ")).ifBlank { null }
    }

    private companion object {
        const val MAX_READ_TEXT = 4_000
        const val MAX_LABEL_PIECES = 4
        const val MAX_LABEL_VISITS = 40
        const val MAX_CONTEXT_LEVELS = 4
        const val TITLE_ZONE_PERCENT = 10
    }
}

/**
 * Snapshot plus the live nodes behind it, index for index. Close it to recycle the nodes.
 */
class UiCapture(val snapshot: UiSnapshot, val infos: List<AccessibilityNodeInfo>) : AutoCloseable {
    override fun close() {
        for (info in infos) UiTree.recycleQuietly(info)
    }
}

/** One window to walk. [UiTree.capture] takes ownership of [root]. */
class WindowRoot(val root: AccessibilityNodeInfo, val kind: WindowKind, val windowId: Int)

/**
 * Pure UI tree formatting/collection helpers shared by the screen controller and tool executor.
 * [normalizeBounds] and [matches] are pure JVM functions and unit-testable without Android.
 */
object UiTree {
    const val COORD_MAX = 1000
    const val MAX_LABEL_LENGTH = 160

    private const val MAX_DEPTH = 30
    private const val MAX_CHILDREN_PER_NODE = 200
    private const val MAX_VISITED = 1500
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
     * Bounded breadth-first walk of the visible nodes in [windows], which should come in order of
     * importance: each window is walked in turn, so a large one cannot be starved by a later one.
     * Takes ownership of every root. The returned capture owns the nodes it kept.
     */
    fun capture(windows: List<WindowRoot>, screenWidth: Int, screenHeight: Int): UiCapture {
        val raw = ArrayList<RawUiNode>()
        val infos = ArrayList<AccessibilityNodeInfo>()
        var cut = false
        val queue = ArrayDeque<Triple<AccessibilityNodeInfo, Int, Int>>()
        val rect = Rect()
        try {
            for (window in windows) {
                queue.addLast(Triple(window.root, -1, 0))
                while (queue.isNotEmpty()) {
                    val (node, parent, depth) = queue.removeFirst()
                    if (raw.size >= MAX_VISITED) {
                        cut = true
                        recycleQuietly(node)
                        continue
                    }
                    val copy = read(false) { node.isVisibleToUser }.let { visible ->
                        if (visible) copyNode(node, parent, window, rect) else null
                    }
                    if (copy == null) {
                        recycleQuietly(node)
                        continue
                    }
                    val index = raw.size
                    raw.add(copy)
                    infos.add(node)
                    val childCount = read(0) { node.childCount }
                    if (childCount > 0 && depth >= MAX_DEPTH || childCount > MAX_CHILDREN_PER_NODE) cut = true
                    if (depth < MAX_DEPTH) {
                        for (i in 0 until minOf(childCount, MAX_CHILDREN_PER_NODE)) {
                            if (raw.size + queue.size >= MAX_VISITED) {
                                cut = true
                                break
                            }
                            val child = read(null) { node.getChild(i) }
                            if (child != null) queue.addLast(Triple(child, index, depth + 1))
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            for (info in infos) recycleQuietly(info)
            while (queue.isNotEmpty()) recycleQuietly(queue.removeFirst().first)
            throw t
        }
        return UiCapture(UiSnapshot(raw, screenWidth, screenHeight, cut), infos)
    }

    /** Password text is masked and its description dropped before it leaves this function. */
    private fun copyNode(node: AccessibilityNodeInfo, parent: Int, window: WindowRoot, rect: Rect): RawUiNode {
        val isPassword = read(false) { node.isPassword }
        rect.setEmpty()
        read(Unit) { node.getBoundsInScreen(rect) }
        return RawUiNode(
            parent = parent,
            window = window.kind,
            windowId = window.windowId,
            packageName = read(null) { node.packageName?.toString() },
            text = if (isPassword) "[password]" else read(null) { node.text?.toString() },
            description = if (isPassword) null else read(null) { node.contentDescription?.toString() },
            className = read(null) { node.className?.toString() },
            viewId = read(null) { node.viewIdResourceName },
            clickable = read(false) { node.isClickable },
            longClickable = read(false) { node.isLongClickable },
            editable = read(false) { node.isEditable },
            scrollable = read(false) { node.isScrollable },
            checkable = read(false) { node.isCheckable },
            checked = read(false) { isChecked(node) },
            enabled = read(true) { node.isEnabled },
            focused = read(false) { node.isFocused },
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
            password = isPassword,
            showsHint = read(false) { node.isShowingHintText },
        )
    }

    @Suppress("DEPRECATION")
    private fun isChecked(node: AccessibilityNodeInfo): Boolean = node.isChecked

    /** Nodes can go stale at any moment; a failed read means "unknown", not a failed walk. */
    private inline fun <T> read(default: T, block: () -> T): T =
        try {
            block()
        } catch (_: Exception) {
            default
        }

    /**
     * Serializes nodes for the model: id, window, text, desc, cls, state flags, normalized
     * bounds [l,t,r,b] and center [x,y]. Labels are capped.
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
                    put("id", node.id)
                    put("window", node.window)
                    put("text", capLabel(node.text))
                    put("desc", capLabel(node.description))
                    put("cls", capLabel(node.className))
                    put("clickable", node.clickable)
                    put("editable", node.editable)
                    put("focused", node.focused)
                    put("checked", node.checked)
                    put("enabled", node.enabled)
                    put("scrollable", node.scrollable)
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
    internal fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try {
            node.recycle()
        } catch (_: Throwable) {
        }
    }
}
