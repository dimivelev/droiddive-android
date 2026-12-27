package dev.droiddive.android.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BarPlaceTest {
    private val phone = OverlayScreenBounds(width = 390, height = 800, left = 0, top = 30, right = 0, bottom = 20)
    private val lying = OverlayScreenBounds(width = 900, height = 400, left = 40, top = 0, right = 20, bottom = 24)

    @Test
    fun `the open bar is 12dp from the edges, at the top and at the bottom`() {
        val bar = BarGeometry(phone, density = 1f)
        assertEquals(366, bar.width)
        assertEquals(BarPlace(12, 42), bar.open(atTop = true))
        assertEquals(BarPlace(12, 32, fromBottom = true), bar.open(atTop = false))
        assertEquals(800 - 30 - 20 - 24, bar.maxHeight)
    }

    @Test
    fun `the bar is not wider than reads well and stands in the middle of a wide screen`() {
        val bar = BarGeometry(lying, density = 1f)
        assertEquals(560, bar.width)
        assertEquals(40 + (840 - 560) / 2, bar.open(atTop = true).x)
    }

    @Test
    fun `a narrow screen gives a narrow bar`() {
        assertEquals(296, BarGeometry(phone.copy(width = 320), density = 1f).width)
        assertEquals(592, BarGeometry(phone.copy(width = 640, height = 1280), density = 2f).width)
    }

    @Test
    fun `a keyboard lifts the bar at the bottom`() {
        val bar = BarGeometry(phone.copy(bottom = 300), density = 1f)
        assertEquals(312, bar.open(atTop = false).y)
        assertTrue(bar.folded(right = true, y = 700, size = 76, height = 159).y + 159 <= 500 - 12)
    }

    @Test
    fun `the folded bar rests at a side with Stop task on the screen`() {
        val bar = BarGeometry(phone, density = 1f)
        assertEquals(BarPlace(302, 300), bar.folded(right = true, y = 300, size = 76, height = 76))
        assertEquals(BarPlace(12, 42), bar.folded(right = false, y = -50, size = 76, height = 76))
        assertEquals(800 - 20 - 12 - 159, bar.folded(right = false, y = 760, size = 76, height = 159).y)
        assertEquals(40 + 12, BarGeometry(lying, density = 1f).folded(right = false, y = 0, size = 76, height = 76).x)
    }

    @Test
    fun `dragging stays inside the safe area and ends at the nearer side`() {
        val bar = BarGeometry(phone, density = 1f)
        assertEquals(BarPlace(12, 42), bar.dragged(-500, -500, size = 76, height = 76))
        assertEquals(BarPlace(302, 692), bar.dragged(5000, 5000, size = 76, height = 76))
        assertFalse(bar.isRight(100, size = 76))
        assertTrue(bar.isRight(200, size = 76))
    }

    @Test
    fun `the open bar stays where it was left, as far as it fits`() {
        val bar = BarGeometry(phone, density = 1f)
        assertEquals(BarPlace(12, 142), bar.open(atTop = true, away = 100, height = 76))
        assertEquals(BarPlace(12, 132, fromBottom = true), bar.open(atTop = false, away = 100, height = 76))
        assertEquals("Not over the edge", bar.open(atTop = true), bar.open(atTop = true, away = -50, height = 76))
        assertEquals("It ends above the lower edge", 800 - 20 - 12, bar.open(atTop = true, away = 5000, height = 300).y + 300)
        assertEquals("A bar as high as the screen has one place", bar.open(atTop = true), bar.open(atTop = true, away = 100, height = 726))
        assertTrue(bar.isUpper(100, height = 76))
        assertFalse(bar.isUpper(500, height = 76))
    }

    @Test
    fun `a place can be counted from the other edge without moving`() {
        val top = BarPlace(12, 42)
        val bottom = top.countedFrom(bottom = true, screenHeight = 800, windowHeight = 76)
        assertEquals(BarPlace(12, 682, fromBottom = true), bottom)
        assertEquals(top, bottom.countedFrom(bottom = false, screenHeight = 800, windowHeight = 76))
        assertEquals(top, top.countedFrom(bottom = false, screenHeight = 800, windowHeight = 76))
    }

    @Test
    fun `a slide ends exactly at its goal and may pass it like a spring`() {
        val goal = BarPlace(302, 100)
        assertEquals(goal, BarPlace(12, 42).towards(goal, 1f))
        assertEquals(331, BarPlace(12, 42).towards(goal, 1.1f).x)
    }
}
