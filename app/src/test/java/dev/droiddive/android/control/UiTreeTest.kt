package dev.droiddive.android.control

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for the Android-free parts of [UiTree]: [UiTree.normalizeBounds],
 * [UiTree.matches], [UiTree.capLabel], [UiNode.bounds] and [UiTree.toJson]/[UiTree.describe].
 *
 * [UiTree.capture] touches [android.view.accessibility.AccessibilityNodeInfo] and is intentionally
 * not exercised on the JVM.
 */
class UiTreeTest {

    // ---------------------------------------------------------------- normalizeBounds

    @Test
    fun normalizeBoundsMapsFullScreenToUnitRange() {
        val b = UiTree.normalizeBounds(0, 0, 1080, 2400, 1080, 2400)
        assertEquals(NormalizedBounds(0, 0, 1000, 1000, 500, 500), b)
    }

    @Test
    fun normalizeBoundsMapsCenteredBoxToCenterPoint() {
        val b = UiTree.normalizeBounds(270, 600, 810, 1800, 1080, 2400)
        assertEquals(250, b.left)
        assertEquals(250, b.top)
        assertEquals(750, b.right)
        assertEquals(750, b.bottom)
        assertEquals(500, b.centerX)
        assertEquals(500, b.centerY)
    }

    @Test
    fun normalizeBoundsScalesAxesIndependently() {
        val b = UiTree.normalizeBounds(500, 250, 1500, 750, 2000, 1000)
        assertEquals(NormalizedBounds(250, 250, 750, 750, 500, 500), b)
    }

    @Test
    fun normalizeBoundsClampsNegativeEdges() {
        val b = UiTree.normalizeBounds(-100, -50, 200, 100, 1000, 1000)
        assertEquals(0, b.left)
        assertEquals(0, b.top)
        assertEquals(200, b.right)
        assertEquals(100, b.bottom)
        assertEquals(100, b.centerX)
        assertEquals(50, b.centerY)
    }

    @Test
    fun normalizeBoundsClampsBeyondScreenEdges() {
        val b = UiTree.normalizeBounds(800, 900, 1500, 1300, 1000, 1000)
        assertEquals(800, b.left)
        assertEquals(900, b.top)
        assertEquals(1000, b.right)
        assertEquals(1000, b.bottom)
        assertEquals(900, b.centerX)
        assertEquals(950, b.centerY)
    }

    @Test
    fun normalizeBoundsSwapsInvertedCoordinates() {
        val b = UiTree.normalizeBounds(400, 300, 100, 50, 1000, 1000)
        assertEquals(NormalizedBounds(100, 50, 400, 300, 250, 175), b)
    }

    @Test
    fun normalizeBoundsReturnsZerosForInvalidScreenSize() {
        assertEquals(NormalizedBounds(0, 0, 0, 0, 0, 0), UiTree.normalizeBounds(10, 20, 100, 200, 0, 1080))
        assertEquals(NormalizedBounds(0, 0, 0, 0, 0, 0), UiTree.normalizeBounds(10, 20, 100, 200, 1080, 0))
        assertEquals(NormalizedBounds(0, 0, 0, 0, 0, 0), UiTree.normalizeBounds(10, 20, 100, 200, -1, 1080))
    }

    @Test
    fun normalizeBoundsRoundsToNearestUnit() {
        val b = UiTree.normalizeBounds(1, 2, 2, 3, 3, 3)
        assertEquals(333, b.left)
        assertEquals(667, b.right)
        assertEquals(667, b.top)
        assertEquals(1000, b.bottom)
    }

    @Test
    fun normalizeBoundsZeroSizePointKeepsCenter() {
        val b = UiTree.normalizeBounds(500, 500, 500, 500, 1000, 1000)
        assertEquals(NormalizedBounds(500, 500, 500, 500, 500, 500), b)
    }

    // ---------------------------------------------------------------- matches

    @Test
    fun matchesExactIsCaseInsensitive() {
        assertTrue(UiTree.matches("Continue", "Continue", exact = true))
        assertTrue(UiTree.matches("CONTINUE", "continue", exact = true))
        assertTrue(UiTree.matches("  Continue  ", " continue ", exact = true))
    }

    @Test
    fun matchesExactRejectsSubstring() {
        assertFalse(UiTree.matches("Continue now", "Continue", exact = true))
        assertFalse(UiTree.matches("Continue", "Cont", exact = true))
    }

    @Test
    fun matchesContainsIsCaseInsensitive() {
        assertTrue(UiTree.matches("Continue now", "tinue", exact = false))
        assertTrue(UiTree.matches("Continue now", "CONTINUE", exact = false))
        assertTrue(UiTree.matches("Continue", "Continue", exact = false))
        assertFalse(UiTree.matches("Continue now", "Cancel", exact = false))
    }

    @Test
    fun matchesBlankQueryNeverMatches() {
        assertFalse(UiTree.matches("Continue", "", exact = false))
        assertFalse(UiTree.matches("Continue", "   ", exact = false))
        assertFalse(UiTree.matches("Continue", "", exact = true))
        assertFalse(UiTree.matches("Continue", "   ", exact = true))
    }

    @Test
    fun matchesNullAndBlankTextNeverMatch() {
        assertFalse(UiTree.matches(null, "Continue", exact = false))
        assertFalse(UiTree.matches(null, "Continue", exact = true))
        assertFalse(UiTree.matches("   ", "Continue", exact = false))
        assertFalse(UiTree.matches("", "", exact = false))
    }

    // ---------------------------------------------------------------- capLabel

    @Test
    fun capLabelTrimsCollapsesAndTruncates() {
        assertEquals("Tap me", UiTree.capLabel("  Tap   \n me "))
        assertEquals("", UiTree.capLabel(null))
        assertEquals("", UiTree.capLabel("   "))
        assertEquals("", UiTree.capLabel("abc", maxLength = 0))
        assertEquals("ab…", UiTree.capLabel("abcdef", maxLength = 3))
        assertEquals("a", UiTree.capLabel("abcdef", maxLength = 1))
    }

    @Test
    fun capLabelDefaultMaxLengthIs160() {
        val longText = "x".repeat(300)
        val capped = UiTree.capLabel(longText)
        assertEquals(UiTree.MAX_LABEL_LENGTH, capped.length)
        assertTrue(capped.endsWith("…"))
    }

    // ---------------------------------------------------------------- UiNode bounds/centers

    @Test
    fun uiNodeBoundsAndCentersDeriveFromPositionAndSize() {
        val node = node(x = 100, y = 200, width = 300, height = 100)
        assertEquals(NormalizedBounds(100, 200, 400, 300, 250, 250), node.bounds)
        assertEquals(250, node.centerX)
        assertEquals(250, node.centerY)
    }

    @Test
    fun uiNodeBoundsClampToCoordinateSpace() {
        val overflow = node(x = 900, y = 950, width = 300, height = 300)
        assertEquals(NormalizedBounds(900, 950, 1000, 1000, 950, 975), overflow.bounds)

        val negative = node(x = -50, y = -20, width = 100, height = 50)
        assertEquals(0, negative.bounds.left)
        assertEquals(0, negative.bounds.top)
        assertEquals(50, negative.bounds.right)
        assertEquals(30, negative.bounds.bottom)
        assertEquals(25, negative.centerX)
        assertEquals(15, negative.centerY)
    }

    // ---------------------------------------------------------------- toJson / describe

    @Test
    fun toJsonEmptyListProducesEmptyArray() {
        val json = UiTree.toJson(emptyList())
        assertEquals(0, json.size)
    }

    @Test
    fun toJsonShapeIncludesLabelsFlagsBoundsAndCenter() {
        val node =
            UiNode(
                text = "  Tap   me ",
                description = null,
                className = "android.widget.Button",
                clickable = true,
                editable = false,
                focused = true,
                x = 100,
                y = 200,
                width = 300,
                height = 100,
            )
        val array = UiTree.toJson(listOf(node))
        assertEquals(1, array.size)
        val obj = array[0].jsonObject

        assertEquals("Tap me", obj["text"]!!.jsonPrimitive.content)
        assertEquals("", obj["desc"]!!.jsonPrimitive.content)
        assertEquals("android.widget.Button", obj["cls"]!!.jsonPrimitive.content)
        assertTrue(obj["clickable"]!!.jsonPrimitive.boolean)
        assertFalse(obj["editable"]!!.jsonPrimitive.boolean)
        assertTrue(obj["focused"]!!.jsonPrimitive.boolean)
        assertEquals("app", obj["window"]!!.jsonPrimitive.content)
        assertFalse(obj["checked"]!!.jsonPrimitive.boolean)
        assertTrue(obj["enabled"]!!.jsonPrimitive.boolean)
        assertFalse(obj["scrollable"]!!.jsonPrimitive.boolean)
        assertJsonInts(listOf(100, 200, 400, 300), obj["bounds"]!!.jsonArray)
        assertJsonInts(listOf(250, 250), obj["center"]!!.jsonArray)
    }

    @Test
    fun toJsonCapsLabelsAndClampsBounds() {
        val node =
            UiNode(
                text = "a".repeat(250),
                description = "  b  ".repeat(100),
                className = null,
                clickable = false,
                editable = true,
                focused = false,
                x = 900,
                y = 950,
                width = 400,
                height = 400,
            )
        val obj = UiTree.toJson(listOf(node))[0].jsonObject

        assertEquals(UiTree.MAX_LABEL_LENGTH, obj["text"]!!.jsonPrimitive.content.length)
        assertTrue(obj["text"]!!.jsonPrimitive.content.endsWith("…"))
        assertTrue(obj["desc"]!!.jsonPrimitive.content.length <= UiTree.MAX_LABEL_LENGTH)
        assertEquals("", obj["cls"]!!.jsonPrimitive.content)
        assertTrue(obj["editable"]!!.jsonPrimitive.boolean)
        assertJsonInts(listOf(900, 950, 1000, 1000), obj["bounds"]!!.jsonArray)
        assertJsonInts(listOf(950, 975), obj["center"]!!.jsonArray)
    }

    @Test
    fun toJsonPreservesOrderOfMultipleNodes() {
        val nodes =
            listOf(
                node(text = "first", x = 0, y = 0, width = 100, height = 100),
                node(text = "second", x = 200, y = 200, width = 100, height = 100),
            )
        val array = UiTree.toJson(nodes)
        assertEquals(2, array.size)
        assertEquals("first", array[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("second", array[1].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun describeEmptyListReturnsPlaceholder() {
        assertEquals("No accessible UI elements.", UiTree.describe(emptyList()))
    }

    @Test
    fun describeListsNodesWithCenterAndFlags() {
        val nodes =
            listOf(
                UiNode(
                    text = "Send",
                    description = null,
                    className = "android.widget.Button",
                    clickable = true,
                    editable = false,
                    focused = false,
                    x = 400,
                    y = 800,
                    width = 200,
                    height = 100,
                )
            )
        val described = UiTree.describe(nodes)
        assertEquals("#0 \"Send\" Button @500,850 [clickable]", described)
    }

    private fun node(
        text: String? = "label",
        x: Int = 0,
        y: Int = 0,
        width: Int = 100,
        height: Int = 50,
    ): UiNode =
        UiNode(
            text = text,
            description = null,
            className = "android.view.View",
            clickable = false,
            editable = false,
            focused = false,
            x = x,
            y = y,
            width = width,
            height = height,
        )

    private fun assertJsonInts(expected: List<Int>, actual: JsonArray) {
        assertEquals(expected, actual.map { it.jsonPrimitive.int })
    }
}
