package dev.droiddive.android.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for [TapSnapper] geometry and target preference rules. */
class TapSnapperTest {

    private fun node(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        label: String? = null,
        clickable: Boolean = false,
        longClickable: Boolean = false,
        editable: Boolean = false,
        checkable: Boolean = false,
        enabled: Boolean = true,
        visible: Boolean = true,
        index: Int = 0,
    ): SnapNode = SnapNode(
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        label = label,
        clickable = clickable,
        longClickable = longClickable,
        editable = editable,
        checkable = checkable,
        enabled = enabled,
        visible = visible,
        index = index,
    )

    @Test
    fun containingNodeSnapsToCenterWithExactContain() {
        val button = node(100, 200, 300, 260, label = "Send", clickable = true, index = 7)
        val choice = TapSnapper.chooseTarget(180, 230, listOf(button), tolerancePx = 0)

        assertNotNull(choice)
        choice!!
        assertEquals(7, choice.node.index)
        assertEquals(200, choice.centerX)
        assertEquals(230, choice.centerY)
        assertTrue(choice.snapped)
        assertTrue(choice.exactContain)
        assertEquals(0, choice.distancePx)
    }

    @Test
    fun containingPicksSmallestAreaAmongNestedNodes() {
        val row = node(0, 0, 1000, 300, clickable = true, index = 1)
        val button = node(800, 100, 950, 200, label = "Go", clickable = true, index = 2)
        val choice = TapSnapper.chooseTarget(875, 150, listOf(row, button), tolerancePx = 28)

        assertEquals(2, choice!!.node.index)
        assertEquals(875, choice.centerX)
        assertEquals(150, choice.centerY)
        assertTrue(choice.exactContain)
    }

    @Test
    fun containingPrefersSmallerEditableFieldInsideClickableRow() {
        val row = node(0, 100, 1000, 300, clickable = true, index = 0)
        val input = node(100, 150, 900, 250, editable = true, index = 1)
        val choice = TapSnapper.chooseTarget(500, 200, listOf(row, input), tolerancePx = 28)

        assertEquals(1, choice!!.node.index)
        assertEquals(500, choice.centerX)
        assertEquals(200, choice.centerY)
        assertTrue(choice.exactContain)
    }

    @Test
    fun containingOverlappingSiblingsPickSmallestArea() {
        val big = node(0, 0, 100, 100, clickable = true, index = 0)
        val small = node(50, 50, 120, 120, clickable = true, index = 1)
        val choice = TapSnapper.chooseTarget(60, 60, listOf(big, small), tolerancePx = 28)

        assertEquals(1, choice!!.node.index)
        assertTrue(choice.exactContain)
    }

    @Test
    fun equalBoundsTapPreferenceIsClickableOverCheckableOverEditable() {
        val bounds = listOf(
            node(100, 100, 200, 200, editable = true, index = 1),
            node(100, 100, 200, 200, checkable = true, index = 2),
            node(100, 100, 200, 200, clickable = true, index = 3),
        )
        val tap = TapSnapper.chooseTarget(150, 150, bounds, tolerancePx = 28, longPress = false)
        assertEquals(3, tap!!.node.index)

        val noClickable = listOf(
            node(100, 100, 200, 200, editable = true, index = 1),
            node(100, 100, 200, 200, checkable = true, index = 2),
        )
        val tap2 = TapSnapper.chooseTarget(150, 150, noClickable, tolerancePx = 28)
        assertEquals(2, tap2!!.node.index)
    }

    @Test
    fun equalBoundsLongPressPreferenceIsLongClickableFirst() {
        val nodes = listOf(
            node(100, 100, 200, 200, editable = true, index = 1),
            node(100, 100, 200, 200, checkable = true, index = 2),
            node(100, 100, 200, 200, clickable = true, index = 3),
            node(100, 100, 200, 200, longClickable = true, index = 4),
        )
        val longPress = TapSnapper.chooseTarget(150, 150, nodes, tolerancePx = 28, longPress = true)
        assertEquals(4, longPress!!.node.index)

        // Normal taps exclude the long-clickable-only node and pick clickable.
        val tap = TapSnapper.chooseTarget(150, 150, nodes, tolerancePx = 28, longPress = false)
        assertEquals(3, tap!!.node.index)
    }

    @Test
    fun longClickableOnlyNodeRejectedForNormalTap() {
        val item = node(100, 100, 300, 300, longClickable = true, index = 1)
        assertNull(TapSnapper.chooseTarget(200, 200, listOf(item), tolerancePx = 28, longPress = false))
        val longPress = TapSnapper.chooseTarget(200, 200, listOf(item), tolerancePx = 28, longPress = true)
        assertNotNull(longPress)
        assertEquals(1, longPress!!.node.index)
    }

    @Test
    fun nearbyWithinToleranceSnapsToNearestNode() {
        val near = node(60, 60, 100, 100, clickable = true, index = 1)
        val far = node(75, 75, 140, 140, clickable = true, index = 2)
        val choice = TapSnapper.chooseTarget(50, 50, listOf(far, near), tolerancePx = 28)

        assertEquals(1, choice!!.node.index)
        assertFalse(choice.exactContain)
        assertTrue(choice.snapped)
        assertEquals(80, choice.centerX)
        assertEquals(80, choice.centerY)
        assertEquals(14, choice.distancePx) // sqrt(10^2 + 10^2) = 14.14
    }

    @Test
    fun nearbyTieOnDistancePrefersSmallerArea() {
        val larger = node(10, 0, 20, 10, clickable = true, index = 1) // distance 10, area 100
        val smaller = node(0, 10, 5, 20, clickable = true, index = 2) // distance 10, area 50
        val choice = TapSnapper.chooseTarget(0, 0, listOf(larger, smaller), tolerancePx = 20)

        assertEquals(2, choice!!.node.index)
        assertFalse(choice.exactContain)
        assertEquals(10, choice.distancePx)
    }

    @Test
    fun nearbyTieOnDistanceAndAreaPrefersHigherPriority() {
        val editable = node(0, 0, 20, 10, editable = true, index = 0) // distance 10, area 200
        val clickable = node(0, 0, 20, 10, clickable = true, index = 1) // same bounds
        // Shift point above both so they are near, not containing.
        val choice = TapSnapper.chooseTarget(10, -10, listOf(editable, clickable), tolerancePx = 20)
        assertEquals(1, choice!!.node.index)
        assertFalse(choice.exactContain)
        assertEquals(10, choice.distancePx)
    }

    @Test
    fun nearbyTiePrefersCloserCenterAfterPreference() {
        // Same edge distance (10), area (100), and priority (clickable); B's center is closer.
        val wide = node(10, 0, 30, 5, clickable = true, index = 10) // center (20, 2)
        val tall = node(0, 10, 10, 20, clickable = true, index = 11) // center (5, 15)
        val choice = TapSnapper.chooseTarget(0, 0, listOf(wide, tall), tolerancePx = 10)
        assertEquals(11, choice!!.node.index)
        assertFalse(choice.exactContain)
    }

    @Test
    fun outsideToleranceReturnsNull() {
        val node = node(100, 100, 200, 200, clickable = true)
        assertNull(TapSnapper.chooseTarget(71, 150, listOf(node), tolerancePx = 28))
        assertNotNull(TapSnapper.chooseTarget(72, 150, listOf(node), tolerancePx = 28))
    }

    @Test
    fun diagonalDistanceUsesEuclideanNotManhattan() {
        val node = node(20, 20, 60, 60, clickable = true) // dx=20, dy=20 => 28.28
        assertNull(TapSnapper.chooseTarget(0, 0, listOf(node), tolerancePx = 28))
        val choice = TapSnapper.chooseTarget(0, 0, listOf(node), tolerancePx = 29)
        assertNotNull(choice)
        assertEquals(28, choice!!.distancePx)
    }

    @Test
    fun zeroOrNegativeToleranceOnlyAllowsContainingNodes() {
        val node = node(100, 100, 200, 200, clickable = true)
        assertNull(TapSnapper.chooseTarget(99, 150, listOf(node), tolerancePx = 0))
        assertNull(TapSnapper.chooseTarget(99, 150, listOf(node), tolerancePx = -5))
        val edge = TapSnapper.chooseTarget(100, 100, listOf(node), tolerancePx = 0)
        assertNotNull(edge)
        assertTrue(edge!!.exactContain)
    }

    @Test
    fun disabledInvisibleEmptyAndNonInteractiveNodesAreIgnored() {
        val nodes = listOf(
            node(100, 100, 200, 200, clickable = true, enabled = false, index = 1),
            node(100, 100, 200, 200, clickable = true, visible = false, index = 2),
            node(100, 100, 100, 200, clickable = true, index = 3),
            node(100, 100, 200, 100, clickable = true, index = 4),
            node(100, 100, 200, 200, index = 5), // plain text, not interactive
        )
        assertNull(TapSnapper.chooseTarget(150, 150, nodes, tolerancePx = 28))
    }

    @Test
    fun containingBeatsNearbyEvenWhenNearbyIsMuchSmaller() {
        val container = node(100, 100, 400, 400, clickable = true, index = 1)
        val tinyNearby = node(405, 150, 415, 160, clickable = true, index = 2)
        val choice = TapSnapper.chooseTarget(150, 150, listOf(tinyNearby, container), tolerancePx = 28)

        assertEquals(1, choice!!.node.index)
        assertTrue(choice.exactContain)
        assertEquals(0, choice.distancePx)
    }

    @Test
    fun hugeContainerChosenOnlyWhenNoSmallerCandidateExists() {
        val screen = node(0, 0, 1080, 2400, clickable = true, index = 1)
        val button = node(400, 1000, 680, 1120, clickable = true, index = 2)

        val withButton = TapSnapper.chooseTarget(540, 1060, listOf(screen, button), tolerancePx = 28)
        assertEquals(2, withButton!!.node.index)

        // Controller/service pre-filters containers >35% of display area; the pure helper still
        // returns the only candidate when it is the sole interactive node.
        val onlyContainer = TapSnapper.chooseTarget(540, 1060, listOf(screen), tolerancePx = 28)
        assertEquals(1, onlyContainer!!.node.index)
    }

    @Test
    fun boundaryEdgesAreInclusive() {
        val node = node(100, 200, 300, 400, clickable = true)
        for ((x, y) in listOf(100 to 200, 300 to 400, 100 to 400, 300 to 200)) {
            val choice = TapSnapper.chooseTarget(x, y, listOf(node), tolerancePx = 0)
            assertNotNull("Expected edge ($x,$y) to be containing", choice)
            assertTrue(choice!!.exactContain)
            assertEquals(0, choice.distancePx)
        }
        assertNull(TapSnapper.chooseTarget(99, 200, listOf(node), tolerancePx = 0))
        assertNull(TapSnapper.chooseTarget(300, 401, listOf(node), tolerancePx = 0))
    }

    @Test
    fun centerRoundingAndClampingWithinBounds() {
        val odd = node(10, 5, 21, 10, clickable = true) // widths 11 and 5
        assertEquals(15, TapSnapper.centerX(odd)) // (10 + 21) / 2 = 15
        assertEquals(7, TapSnapper.centerY(odd)) // (5 + 10) / 2 = 7

        val negative = node(-10, -10, 1, 1, clickable = true)
        assertEquals(-4, TapSnapper.centerX(negative)) // (-9) / 2 = -4
        assertEquals(-4, TapSnapper.centerY(negative))

        val singlePixel = node(7, 9, 8, 10, clickable = true)
        assertEquals(7, TapSnapper.centerX(singlePixel))
        assertEquals(9, TapSnapper.centerY(singlePixel))

        val huge = SnapNode(left = Int.MAX_VALUE - 10, top = Int.MAX_VALUE - 10, right = Int.MAX_VALUE, bottom = Int.MAX_VALUE)
        val cx = TapSnapper.centerX(huge)
        val cy = TapSnapper.centerY(huge)
        assertTrue(cx in ((Int.MAX_VALUE - 10)..Int.MAX_VALUE))
        assertTrue(cy in ((Int.MAX_VALUE - 10)..Int.MAX_VALUE))
        assertEquals(Int.MAX_VALUE - 5, cx)
    }

    @Test
    fun listOrderBreaksExactTies() {
        val first = node(100, 100, 200, 200, clickable = true, index = 1)
        val second = node(100, 100, 200, 200, clickable = true, index = 2)
        val choice = TapSnapper.chooseTarget(150, 150, listOf(first, second), tolerancePx = 28)
        assertEquals(1, choice!!.node.index)
    }

    @Test
    fun emptyNodeListReturnsNull() {
        assertNull(TapSnapper.chooseTarget(10, 10, emptyList(), tolerancePx = 28))
        assertNull(TapSnapper.chooseTarget(10, 10, emptyList(), tolerancePx = 28, longPress = true))
    }
}
