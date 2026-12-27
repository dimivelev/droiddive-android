package dev.droiddive.android.ui.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloodMotionTest {
    private fun FloodMotion.layers(): List<Pair<Ground, Float>> =
        buildList { forEach { ground, _, _, reach -> add(ground to reach) } }

    @Test
    fun aColorGrowsFromNothingUntilItCoversTheRest() {
        val flood = FloodMotion(Ground.BLUE)
        assertTrue(flood.to(Ground.YELLOW, 5f, 5f, 1.0, calm = false))
        assertEquals(Ground.YELLOW, flood.ground)
        assertTrue(flood.frame(1.0, calm = false))
        assertEquals(listOf(Ground.BLUE to 1f, Ground.YELLOW to 0f), flood.layers())
        assertTrue(flood.frame(1.3, calm = false))
        assertEquals(0.5f, flood.layers()[1].second, 0.001f)
        assertFalse(flood.frame(1.61, calm = false))
        assertEquals(listOf(Ground.YELLOW to 1f), flood.layers())
    }

    @Test
    fun anInterruptedFloodKeepsWhatWasThere() {
        val flood = FloodMotion(Ground.BLUE)
        flood.to(Ground.YELLOW, 5f, 5f, 1.0, calm = false)
        flood.frame(1.3, calm = false)
        val before = flood.layers()
        flood.to(Ground.BLUE, 5f, 5f, 1.3, calm = false)
        assertTrue(flood.frame(1.3, calm = false))
        assertEquals(before + (Ground.BLUE to 0f), flood.layers())
        assertTrue(flood.frame(1.65, calm = false))
        assertFalse(flood.frame(2.0, calm = false))
        assertEquals(listOf(Ground.BLUE to 1f), flood.layers())
    }

    @Test
    fun calmChangesAtOnceAlsoInTheMiddleOfAFlood() {
        val flood = FloodMotion(Ground.BLUE)
        flood.to(Ground.RED, 5f, 5f, 1.0, calm = true)
        assertFalse(flood.frame(1.0, calm = true))
        assertEquals(listOf(Ground.RED to 1f), flood.layers())
        flood.to(Ground.INK, 5f, 5f, 2.0, calm = false)
        flood.frame(2.1, calm = false)
        assertFalse(flood.frame(2.2, calm = true))
        assertEquals(listOf(Ground.INK to 1f), flood.layers())
    }

    @Test
    fun theSameColorDoesNotFloodAgain() {
        assertFalse(FloodMotion(Ground.BLUE).to(Ground.BLUE, 0f, 0f, 1.0, calm = false))
    }

    @Test
    fun arrivalIsWhenTheEdgeGetsThere() {
        for (share in listOf(0f, 0.2f, 0.5f, 0.9f, 1f)) {
            assertEquals(share, FloodMotion.reach(FloodMotion.arrival(share)), 0.001f)
        }
        assertEquals(FloodMotion.SECONDS, FloodMotion.arrival(4f), 0.001)
    }
}
