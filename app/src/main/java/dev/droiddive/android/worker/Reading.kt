package dev.droiddive.android.worker

import dev.droiddive.android.control.ForegroundResolver
import dev.droiddive.android.control.NormalizedBounds
import dev.droiddive.android.control.PhoneAction
import dev.droiddive.android.control.RawUiNode
import dev.droiddive.android.control.ScreenFacts
import dev.droiddive.android.control.WindowKind
import java.util.Collections

/** The texts of one list, put together from the screens seen while it was scrolled down. */
class Reading(val app: String?) {
    private val lines = ArrayList<String>()

    /** How many of the last [lines] were on the latest screen. */
    private var onScreen = 0

    val texts: List<String> get() = lines
    val chars: Int get() = lines.sumOf { it.length }

    /** Two screens had nothing in common, so something between them may have been skipped. */
    var hasGaps = false
        private set

    /** How the reading ended, for the model. This is what stays if the task is interrupted. */
    var outcome = "Reading was interrupted, so this is not everything."

    /** True when [screen] shows a part of what was on the latest screen. */
    fun continues(screen: List<String>): Boolean = overlap(screen) != null

    /** Adds what [screen] shows further down. False when that is nothing. */
    fun add(screen: List<String>): Boolean {
        if (screen.isEmpty()) return false
        val before = lines.size
        val overlap = overlap(screen)
        if (overlap == null) {
            if (before > 0) hasGaps = true
            lines.addAll(screen)
            onScreen = screen.size
            return true
        }
        if (overlap.chars < MIN_OVERLAP_CHARS) hasGaps = true
        // From the first equal text on, the newer screen counts: it shows a row whole that was cut
        // off at the bottom before. Only a sticky heading can stand above that text.
        val start = before - onScreen + overlap.shift
        val beyond = lines.drop(start + screen.size)
        val kept = lines.take(start + overlap.first)
        lines.clear()
        lines += kept
        lines += screen.drop(overlap.first)
        lines += beyond
        onScreen = lines.size - start
        return lines.size > before
    }

    fun contains(other: Reading): Boolean = Collections.indexOfSubList(lines, other.lines) >= 0

    /** The latest screen from [shift] on equals the new one, first at [first], with [chars] equal characters. */
    private class Overlap(val shift: Int, val first: Int, val chars: Int)

    /**
     * Compares whole stretches and not single texts, because two people may write the same words.
     * Long texts count more, so a like count or a time that changed does not matter. A difference
     * counts more than an equal text: "Great video!" under other names is not the same stretch.
     * In doubt nothing overlaps, because a text that stands there twice is better than a lost one.
     */
    private fun overlap(screen: List<String>): Overlap? {
        val latest = lines.takeLast(onScreen)
        return latest.indices.mapNotNull { shift ->
            val pairs = latest.drop(shift).zip(screen)
            val first = pairs.indexOfFirst { (old, new) -> old == new }
            if (first < 0) return@mapNotNull null
            // The last row may have been cut off, so that its pieces do not line up.
            val cutRow = pairs.takeLastWhile { (old, new) -> old != new }.takeIf { it.size <= MAX_ROW_PIECES }.orEmpty()
            val equal = pairs.sumOf { (old, new) -> if (old == new) new.length else 0 }
            val different = pairs.dropLast(cutRow.size).sumOf { (old, new) -> if (old == new) 0 else maxOf(old.length, new.length, MIN_DIFFERENCE) }
            val score = equal - DIFFERENCE_WEIGHT * different - cutRow.sumOf { (old, new) -> minOf(old.length, new.length) }
            if (score <= 0) null else score to Overlap(shift, first, equal)
        }.maxByOrNull { it.first }?.second
    }

    private companion object {
        const val DIFFERENCE_WEIGHT = 3
        const val MIN_DIFFERENCE = 8
        const val MAX_ROW_PIECES = 4

        /** Less may be equal by chance, such as a button. */
        const val MIN_OVERLAP_CHARS = 20
    }
}

/** The list being read, or the whole window in front when no list is known, on one screen. */
class ReadingSpot private constructor(private val facts: ScreenFacts, private val index: Int?) {
    private val node: RawUiNode? = index?.let { facts.snapshot.raw[it] }
    private val box: NormalizedBounds = index?.let(facts.snapshot::bounds) ?: NormalizedBounds(0, 0, 1000, 1000, 500, 500)
    private val window: Int? = ForegroundResolver.topApp(facts.windows)?.id

    fun texts(): List<String> = facts.snapshot.readable(node?.windowId ?: window, index)

    /** A short way inside the list. The list glides on by itself, and the next screen must overlap this one. */
    fun scroll(): PhoneAction.Scroll {
        val keyboard = facts.windows.filter { it.kind == WindowKind.KEYBOARD && it.bottom > it.top }.minOfOrNull { it.top }
        val bottom = minOf(box.bottom, keyboard?.let { it * 1000 / facts.geometry.heightPx } ?: 1000).coerceAtLeast(box.top)
        return PhoneAction.Scroll("up", ((bottom - box.top) * SCROLL_PERCENT / 100).coerceAtLeast(MIN_SCROLL), box.centerX, (box.top + bottom) / 2)
    }

    /** The same list on a later screen, or null when it or its app is no longer in front. */
    fun on(later: ScreenFacts): ReadingSpot? {
        if (later.foreground != facts.foreground || ForegroundResolver.topApp(later.windows)?.id != window) return null
        if (node == null) return ReadingSpot(later, null)
        val ui = later.snapshot
        return ui.raw.indices
            .filter { ui.raw[it].let { new -> new.scrollable && new.windowId == node.windowId && new.viewId == node.viewId && new.className == node.className } }
            // A sheet may grow while it is scrolled, but it stays where it was.
            .filter { common(ui.bounds(it)) * 2 >= area(box) }
            .maxByOrNull { common(ui.bounds(it)) }
            ?.let { ReadingSpot(later, it) }
    }

    /** False when another list may have taken its place, such as the page under a sheet that closed. */
    fun isWhere(other: ReadingSpot): Boolean = common(other.box) * 2 >= maxOf(area(box), area(other.box))

    private fun common(other: NormalizedBounds): Int =
        (minOf(box.right, other.right) - maxOf(box.left, other.left)).coerceAtLeast(0) *
            (minOf(box.bottom, other.bottom) - maxOf(box.top, other.top)).coerceAtLeast(0)

    companion object {
        private const val SCROLL_PERCENT = 40
        private const val MIN_SCROLL = 100

        /** Lower than this is a bar or a row that scrolls sideways. */
        private const val MIN_LIST_HEIGHT = 200

        /** Below the middle, because comments often open as a sheet at the bottom. */
        private val USUAL_PLACE = 500 to 600

        /** [at] is the centre of the element that the model named: the list, or something in it. */
        fun find(facts: ScreenFacts, at: Pair<Int, Int>?): ReadingSpot {
            val (x, y) = at ?: USUAL_PLACE
            val ui = facts.snapshot
            val window = ForegroundResolver.topApp(facts.windows)?.id
            val lists = ui.raw.indices.filter { index ->
                val box = ui.bounds(index)
                ui.raw[index].let { it.scrollable && it.window == WindowKind.APP && (window == null || it.windowId == window) } &&
                    x in box.left..box.right && y in box.top..box.bottom
            }
            val named = lists.lastOrNull { at != null && ui.bounds(it).centerX == x && ui.bounds(it).centerY == y }
            // The smallest is the innermost, or the sheet over a page. Children come after their parents.
            val index = named ?: lists.filter { ui.bounds(it).let { box -> box.bottom - box.top >= MIN_LIST_HEIGHT } }.asReversed().minByOrNull { area(ui.bounds(it)) }
            return ReadingSpot(facts, index)
        }

        private fun area(box: NormalizedBounds): Int = (box.right - box.left) * (box.bottom - box.top)
    }
}
