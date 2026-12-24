package dev.droiddive.android.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Selection, labels and element matching on plain data; screen is 1000x1000 so px == units. */
class UiSnapshotTest {
    private fun raw(
        parent: Int,
        text: String? = null,
        cls: String = "View",
        viewId: String? = null,
        clickable: Boolean = false,
        top: Int = 0,
        left: Int = 0,
        size: Int = 50,
        window: WindowKind = WindowKind.APP,
    ) = RawUiNode(
        parent, window, windowId = 1, packageName = "com.example", text = text, description = null,
        className = cls, viewId = viewId, clickable = clickable,
        left = left, top = top, right = left + size, bottom = top + size,
    )

    private fun snapshot(vararg nodes: RawUiNode, cut: Boolean = false) = UiSnapshot(nodes.toList(), 1000, 1000, cut)

    /** A list of rows, each a clickable row with a title and its own Delete button. */
    private fun rows(titles: List<String>, firstTop: Int = 100): UiSnapshot {
        val nodes = arrayListOf(raw(-1, size = 1000))
        titles.forEachIndexed { i, title ->
            val row = nodes.size
            val top = firstTop + i * 100
            nodes.add(raw(0, cls = "Row", clickable = true, top = top, size = 90))
            nodes.add(raw(row, text = title, cls = "Text", top = top))
            nodes.add(raw(row, text = "Delete", cls = "Button", viewId = "del", clickable = true, top = top, left = 900))
        }
        return UiSnapshot(nodes, 1000, 1000)
    }

    private fun UiSnapshot.deleteButton(row: Int) = signature(3 + row * 3)

    @Test
    fun interactiveOnlyKeepsControlsAndNamesRowsByTheirText() {
        val picked = rows(listOf("Alice", "Bob")).select(40, interactiveOnly = true)
        assertEquals(listOf("Alice", "Delete", "Bob", "Delete"), picked.nodes.map { it.text })
        assertEquals(listOf("e1", "e2", "e3", "e4"), picked.nodes.map { it.id })
        assertFalse(picked.truncated)
    }

    @Test
    fun allElementsKeepsUnlabelledControlsAndText() {
        val s = snapshot(raw(-1, size = 1000), raw(0, cls = "Icon", clickable = true), raw(0, text = "Hello"))
        val picked = s.select(40, interactiveOnly = false)
        assertEquals(listOf("Icon", "View"), picked.nodes.map { it.className })
        assertEquals(1, s.select(40, interactiveOnly = true).nodes.size)
    }

    @Test
    fun truncationIsReportedWithTotal() {
        val picked = rows(listOf("A", "B", "C")).select(4, interactiveOnly = true)
        assertEquals(4, picked.nodes.size)
        assertTrue(picked.truncated)
        assertEquals(6, picked.total)
        assertTrue(snapshot(raw(-1, text = "x"), cut = true).select(40, false).truncated)
    }

    @Test
    fun keyboardKeysComeLastAndDoNotCountAsCut() {
        val s = snapshot(
            raw(-1, text = "q", clickable = true, window = WindowKind.KEYBOARD),
            raw(-1, text = "w", clickable = true, window = WindowKind.KEYBOARD),
            raw(-1, text = "Send", clickable = true),
        )
        val picked = s.select(2, interactiveOnly = true)
        assertEquals(listOf("Send", "q"), picked.nodes.map { it.text })
        assertEquals("keyboard", picked.nodes[1].window)
        assertFalse(picked.truncated)
    }

    @Test
    fun zeroSizeNodesAreLeftOut() {
        assertTrue(snapshot(raw(-1, text = "x", clickable = true, size = 0)).select(40, false).nodes.isEmpty())
    }

    @Test
    fun movedElementIsFoundByItsRow() {
        val before = rows(listOf("Alice", "Bob"))
        val after = rows(listOf("Zoe", "Alice", "Bob"))
        assertEquals(ElementMatch.Found(9), ElementMatcher.find(before.deleteButton(1), after))
    }

    @Test
    fun deleteButtonOfARemovedRowIsNotReplacedByAnotherRow() {
        val before = rows(listOf("Alice", "Bob"))
        assertEquals(ElementMatch.Gone, ElementMatcher.find(before.deleteButton(0), rows(listOf("Bob", "Carol"))))
        assertEquals(ElementMatch.Gone, ElementMatcher.find(before.deleteButton(0), rows(listOf("Bob"))))
    }

    /** A question with one Delete button, or a chat with one Send button. */
    private fun screen(windowId: Int, title: String?, question: String, button: String = "Delete", top: Int = 500) = UiSnapshot(
        listOf(
            raw(-1, size = 1000),
            raw(0, text = title, cls = "Text", top = 20),
            raw(0, cls = "Panel", top = 300, size = 400),
            raw(2, text = question, cls = "Text", top = 300),
            raw(2, text = button, cls = "Button", viewId = "button1", clickable = true, top = top),
        ).map { it.copy(windowId = windowId) },
        1000,
        1000,
    )

    @Test
    fun uniqueElementMayMoveWhenItsScreenIsTheSame() {
        val target = screen(5, "Albums", "Delete this photo?").signature(4)
        assertEquals(ElementMatch.Found(4), ElementMatcher.find(target, screen(5, "Albums", "Delete this photo?", top = 700)))
    }

    @Test
    fun sameButtonInAnotherDialogIsRefused() {
        val target = screen(5, null, "Delete this photo?").signature(4)
        assertEquals(ElementMatch.Gone, ElementMatcher.find(target, screen(9, null, "Delete this photo?")))
        // Dialogs drawn inside one window, as web pages do.
        assertEquals(ElementMatch.Gone, ElementMatcher.find(target, screen(5, null, "Delete all albums?")))
    }

    @Test
    fun sendInAnotherChatOfTheSameWindowIsRefused() {
        val target = screen(5, "Alice", "Message", button = "Send").signature(4)
        assertEquals(ElementMatch.Gone, ElementMatcher.find(target, screen(5, "Bob", "Message", button = "Send")))
    }

    @Test
    fun changedAmountBesideTheButtonIsRefused() {
        val target = screen(5, "Checkout", "Total 10", button = "Order").signature(4)
        assertEquals(ElementMatch.Gone, ElementMatcher.find(target, screen(5, "Checkout", "Total 1000", button = "Order")))
    }

    @Test
    fun titleIgnoresScrollingContent() {
        val s = snapshot(
            raw(-1, size = 1000).copy(scrollable = true),
            raw(0, text = "First row", top = 10),
            raw(-1, text = "Low text", top = 400),
        )
        assertNull(s.title(1))
        assertEquals("Alice", screen(5, "Alice", "x").title(5))
        assertNull(screen(5, "Alice", "x").title(6))
    }

    @Test
    fun identicalRowsNeedAnUnchangedScreen() {
        val before = rows(listOf("Same", "Same"))
        assertEquals(ElementMatch.Found(6), ElementMatcher.find(before.deleteButton(1), before))
        // Same list again but scrolled by half a row.
        val scrolled = rows(listOf("Same", "Same"), firstTop = 150)
        assertEquals(ElementMatch.Ambiguous, ElementMatcher.find(before.deleteButton(1), scrolled))
        assertEquals(ElementMatch.Ambiguous, ElementMatcher.find(before.deleteButton(1), rows(listOf("Same", "Same", "Same"))))
    }

    @Test
    fun rowThatBecameDuplicatedIsAmbiguous() {
        val before = rows(listOf("Alice", "Bob"))
        assertEquals(
            ElementMatch.Ambiguous,
            ElementMatcher.find(before.deleteButton(0), rows(listOf("Alice", "Alice"))),
        )
    }

    @Test
    fun anonymousIconMustStayInPlace() {
        val before = snapshot(raw(-1, size = 1000), raw(0, cls = "Icon", clickable = true, top = 100))
        val nudged = snapshot(raw(-1, size = 1000), raw(0, cls = "Icon", clickable = true, top = 110))
        val moved = snapshot(raw(-1, size = 1000), raw(0, cls = "Icon", clickable = true, top = 300))
        assertEquals(ElementMatch.Found(1), ElementMatcher.find(before.signature(1), nudged))
        assertEquals(ElementMatch.Gone, ElementMatcher.find(before.signature(1), moved))
    }

    @Test
    fun observationStoreForgetsOldOnes() {
        val store = ObservationStore(capacity = 2)
        val ids = List(3) { store.add(emptyMap()) }
        assertEquals(3, ids.toSet().size)
        assertNull(store.elements(ids[0]))
        assertEquals(emptyMap<String, ElementSignature>(), store.elements(" ${ids[2]} "))
    }
}
