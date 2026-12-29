package dev.droiddive.android.worker

import dev.droiddive.android.control.UiSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTest {
    private fun read(vararg screens: List<String>) = Reading("app").apply { screens.forEach(::add) }

    private val first = listOf("Anna", "I like the part with the fish", "Reply", "Bob", "Where was this filmed?", "Reply")

    @Test
    fun aRowThatWasCutOffIsCompletedByTheNextScreen() {
        // The text of Carl was still below the edge, the button beside the name was not.
        val reading = read(first + listOf("Carl", "Like"), first.drop(3) + listOf("Carl", "A long answer to Bob", "Like", "Reply"))
        assertEquals(first + listOf("Carl", "A long answer to Bob", "Like", "Reply"), reading.texts)
        assertFalse(reading.hasGaps)
    }

    @Test
    fun aHeadingThatStaysOnTopIsKeptOnce() {
        val reading = read(listOf("Top") + first, listOf("Top") + first.drop(3) + listOf("Carl", "Me too"))
        assertEquals(listOf("Top") + first + listOf("Carl", "Me too"), reading.texts)
    }

    @Test
    fun equalButtonsAloneAreNoOverlap() {
        val other = listOf("Dora", "Something else entirely", "Reply", "Emil", "And one more thing here", "Reply")
        val reading = read(first, other)
        assertEquals(first + other, reading.texts)
        assertTrue(reading.hasGaps)
    }

    @Test
    fun aScreenThatShowsLessTakesNothingAway() {
        val reading = read(first)
        assertFalse(reading.add(first.dropLast(2)))
        assertEquals(first, reading.texts)
        assertTrue(reading.add(first.drop(3) + "Carl"))
        assertEquals(first + "Carl", reading.texts)
    }

    @Test
    fun aSnapshotIsReadInOrderWithoutFieldsAndRepeats() {
        val nodes = listOf(
            list(),
            words("Second").inside(0),
            words("Anna, Hello, 3 likes").inside(0),
            words("Hello").inside(2),
            field("draft").inside(0),
            words("Outside").copy(parent = -1),
            field("[password]", password = true).inside(0),
        ).mapIndexed { index, node -> if (index == 0) node.copy(parent = -1) else node }
        val ui = UiSnapshot(nodes, 1000, 1000)
        assertEquals(listOf("Second", "Anna, Hello, 3 likes"), ui.readable(1, 0))
        assertEquals(listOf("Second", "Anna, Hello, 3 likes", "Outside"), ui.readable(1, null))
        assertEquals(emptyList<String>(), ui.readable(9, null))
    }
}
