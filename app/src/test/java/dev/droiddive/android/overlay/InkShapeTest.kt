package dev.droiddive.android.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Pure JVM tests for the ink model and [InkGeometry] (no Android framework / Robolectric). */
class InkShapeTest {

    // ---------------------------------------------------------------------------------------------
    // InkShape contract
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inkShapeContractDefaults() {
        val box = InkShape.Box(10f, 20f, 300f, 200f)
        assertEquals(10f, box.x, 0f)
        assertEquals(20f, box.y, 0f)
        assertEquals(300f, box.w, 0f)
        assertEquals(200f, box.h, 0f)
        assertEquals(null, box.label)

        val circle = InkShape.Circle(500f, 500f, 100f)
        assertEquals(null, circle.label)
        assertEquals(100f, circle.radius, 0f)

        val arrow = InkShape.Arrow(0f, 0f, 1000f, 1000f)
        assertEquals(null, arrow.label)

        val label = InkShape.TextLabel(100f, 200f, "Tap here")
        assertEquals("Tap here", label.text)

        val ripple = InkShape.Ripple(250f, 750f)
        assertFalse(ripple.longPress)
        assertTrue(InkShape.Ripple(250f, 750f, longPress = true).longPress)

        // Data-class semantics.
        assertEquals(InkShape.Box(1f, 2f, 3f, 4f, "x"), InkShape.Box(1f, 2f, 3f, 4f, "x"))
        assertEquals(
            InkShape.Arrow(1f, 2f, 3f, 4f, "go"),
            InkShape.Arrow(1f, 2f, 3f, 4f).copy(label = "go"),
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Normalized coordinates
    // ---------------------------------------------------------------------------------------------

    @Test
    fun clampNormClampsToZeroThroughThousand() {
        assertEquals(0f, InkGeometry.clampNorm(-50f), 0f)
        assertEquals(0f, InkGeometry.clampNorm(0f), 0f)
        assertEquals(500f, InkGeometry.clampNorm(500f), 0f)
        assertEquals(1000f, InkGeometry.clampNorm(1000f), 0f)
        assertEquals(1000f, InkGeometry.clampNorm(1500f), 0f)
        assertEquals(0f, InkGeometry.clampNormalized(-1f), 0f)
        assertEquals(750f, InkGeometry.clampNormalized(750f), 0f)
    }

    @Test
    fun clampNormHandlesNonFiniteValues() {
        assertEquals(0f, InkGeometry.clampNorm(Float.NaN), 0f)
        assertEquals(1000f, InkGeometry.clampNorm(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, InkGeometry.clampNorm(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun toPxScalesLinearlyAndClamps() {
        assertEquals(0f, InkGeometry.toPx(0f, 1080), 0.0001f)
        assertEquals(540f, InkGeometry.toPx(500f, 1080), 0.0001f)
        assertEquals(1080f, InkGeometry.toPx(1000f, 1080), 0.0001f)
        assertEquals(200f, InkGeometry.toPx(250f, 800), 0.0001f)
        assertEquals(1080f, InkGeometry.toPx(2500f, 1080), 0.0001f)
        assertEquals(0f, InkGeometry.toPx(-10f, 1080), 0.0001f)
        assertEquals(300f, InkGeometry.toPx(500f, 600), 0.0001f)
        assertEquals(300f, InkGeometry.normalizedToPx(500f, 600), 0.0001f)
    }

    @Test
    fun toPxHandlesZeroAndNegativeExtent() {
        assertEquals(0f, InkGeometry.toPx(500f, 0), 0f)
        assertEquals(0f, InkGeometry.toPx(500f, -100), 0f)
    }

    // ---------------------------------------------------------------------------------------------
    // boxRect
    // ---------------------------------------------------------------------------------------------

    @Test
    fun boxRectScalesPerAxis() {
        val rect = InkGeometry.boxRect(InkShape.Box(100f, 200f, 300f, 200f), 1000, 2000)
        assertEquals(100f, rect.left, 0.0001f)
        assertEquals(400f, rect.top, 0.0001f)
        assertEquals(400f, rect.right, 0.0001f)
        assertEquals(800f, rect.bottom, 0.0001f)
        assertEquals(300f, rect.width, 0.0001f)
        assertEquals(400f, rect.height, 0.0001f)
        assertEquals(250f, rect.centerX, 0.0001f)
        assertEquals(600f, rect.centerY, 0.0001f)
    }

    @Test
    fun boxRectClampsToBounds() {
        val rect = InkGeometry.boxRect(InkShape.Box(900f, 900f, 300f, 300f), 1000, 1000)
        assertEquals(900f, rect.left, 0.0001f)
        assertEquals(900f, rect.top, 0.0001f)
        assertEquals(1000f, rect.right, 0.0001f)
        assertEquals(1000f, rect.bottom, 0.0001f)

        val clampedLow = InkGeometry.boxRect(InkShape.Box(-100f, -50f, 200f, 100f), 1000, 1000)
        assertEquals(0f, clampedLow.left, 0.0001f)
        assertEquals(0f, clampedLow.top, 0.0001f)
        assertEquals(100f, clampedLow.right, 0.0001f)
        assertEquals(50f, clampedLow.bottom, 0.0001f)
    }

    @Test
    fun boxRectHandlesNegativeAndDegenerateExtents() {
        val flipped = InkGeometry.boxRect(InkShape.Box(600f, 400f, -200f, -100f), 1000, 1000)
        assertEquals(400f, flipped.left, 0.0001f)
        assertEquals(300f, flipped.top, 0.0001f)
        assertEquals(600f, flipped.right, 0.0001f)
        assertEquals(400f, flipped.bottom, 0.0001f)

        val zero = InkGeometry.boxRect(InkShape.Box(500f, 500f, 0f, 0f), 1080, 2400)
        assertEquals(0f, zero.width, 0f)
        assertEquals(0f, zero.height, 0f)
        assertEquals(540f, zero.left, 0.0001f)
        assertEquals(1200f, zero.top, 0.0001f)

        val nan = InkGeometry.boxRect(InkShape.Box(Float.NaN, 100f, Float.NaN, 100f), 1000, 1000)
        assertEquals(0f, nan.left, 0f)
        assertEquals(0f, nan.width, 0f)
    }

    @Test
    fun floatRectContainsAndCenters() {
        val rect = InkGeometry.FloatRect(10f, 20f, 110f, 220f)
        assertEquals(100f, rect.width, 0f)
        assertEquals(200f, rect.height, 0f)
        assertEquals(60f, rect.centerX, 0f)
        assertEquals(120f, rect.centerY, 0f)
        assertTrue(rect.contains(10f, 20f))
        assertTrue(rect.contains(60f, 120f))
        assertFalse(rect.contains(9f, 20f))
        assertFalse(rect.contains(110.1f, 100f))
    }

    // ---------------------------------------------------------------------------------------------
    // circleGeometry
    // ---------------------------------------------------------------------------------------------

    @Test
    fun circleGeometryUsesMinExtentForRadius() {
        val geometry = InkGeometry.circleGeometry(InkShape.Circle(500f, 250f, 100f), 1080, 2000)
        assertEquals(540f, geometry.cx, 0.0001f)
        assertEquals(500f, geometry.cy, 0.0001f)
        // min(1080, 2000) = 1080 -> 100/1000 * 1080 = 108
        assertEquals(108f, geometry.radiusPx, 0.0001f)
    }

    @Test
    fun circleGeometryClampsAndHandlesZeroExtent() {
        val clamped = InkGeometry.circleGeometry(InkShape.Circle(2000f, -5f, 5000f), 1000, 1000)
        assertEquals(1000f, clamped.cx, 0.0001f)
        assertEquals(0f, clamped.cy, 0.0001f)
        assertEquals(1000f, clamped.radiusPx, 0.0001f)

        val zero = InkGeometry.circleGeometry(InkShape.Circle(500f, 500f, 100f), 0, 0)
        assertEquals(0f, zero.radiusPx, 0f)
    }

    // ---------------------------------------------------------------------------------------------
    // Marks stay outside their target
    // ---------------------------------------------------------------------------------------------

    private val casing = InkGeometry.CASING_DP / 2f

    @Test
    fun boxMarkLeavesTheWholeTargetClear() {
        for (density in listOf(1f, 2.75f)) {
            for (size in listOf(4f, 30f, 60f, 300f)) {
                val target = InkGeometry.FloatRect(200f, 300f, 200f + size * density, 300f + size * density)
                val mark = InkGeometry.boxMark(target, 2000, 3000, density)
                val inner = casing * density
                assertTrue(mark.rect.left + inner < target.left)
                assertTrue(mark.rect.top + inner < target.top)
                assertTrue(mark.rect.right - inner > target.right)
                assertTrue(mark.rect.bottom - inner > target.bottom)
                // The round corner does not cut across the corner of the target either.
                val fromCenterX = mark.rect.left + mark.radius - target.left
                val fromCenterY = mark.rect.top + mark.radius - target.top
                if (fromCenterX > 0f && fromCenterY > 0f) {
                    assertTrue(hypot(fromCenterX, fromCenterY) <= mark.radius - inner)
                }
            }
        }
    }

    @Test
    fun boxMarkAtTheScreenEdgeStaysVisible() {
        val full = InkGeometry.boxMark(InkGeometry.FloatRect(0f, 0f, 400f, 800f), 400, 800, 1f)
        assertEquals(InkGeometry.FloatRect(casing, casing, 400f - casing, 800f - casing), full.rect)

        for (target in listOf(
            InkGeometry.FloatRect(400f, 800f, 400f, 800f),
            InkGeometry.FloatRect(0f, 0f, 0f, 0f),
        )) {
            val mark = InkGeometry.boxMark(target, 400, 800, 1f)
            assertTrue(mark.rect.width >= 20f && mark.rect.height >= 20f)
            assertTrue(mark.rect.left >= casing && mark.rect.right <= 400f - casing)
            assertTrue(mark.rect.top >= casing && mark.rect.bottom <= 800f - casing)
        }
    }

    @Test
    fun circleMarkIsARingOutsideTheTarget() {
        val mark = InkGeometry.circleMark(InkGeometry.CircleGeometry(500f, 600f, 40f), 2f)
        assertEquals(60f, mark.radius, 0.001f)
        assertEquals(120f, mark.rect.width, 0.001f)
        assertTrue(mark.radius - casing * 2f > 40f)
        assertEquals(InkGeometry.Point(500f, 540f), mark.start)
    }

    // ---------------------------------------------------------------------------------------------
    // arrowMark
    // ---------------------------------------------------------------------------------------------

    private fun distance(a: InkGeometry.Point, b: InkGeometry.Point) = hypot(a.x - b.x, a.y - b.y)

    @Test
    fun arrowStopsBeforeItsTargetAndHasAnEvenHead() {
        val mark = InkGeometry.arrowMark(InkShape.Arrow(100f, 500f, 900f, 500f), 1000, 1000, 1f)
        assertEquals(InkGeometry.Point(100f, 500f), mark.start)
        assertEquals(888f, mark.tip.x, 0.01f)
        assertEquals(500f, mark.tip.y, 0.01f)
        assertTrue(mark.tip.x + casing < 900f)
        assertEquals(distance(mark.tip, mark.headLeft), distance(mark.tip, mark.headRight), 0.01f)
        assertTrue(mark.headLeft.x < mark.tip.x && mark.headRight.x < mark.tip.x)
        // The shaft is bowed.
        assertTrue(mark.control.y != 500f)
    }

    @Test
    fun shortArrowIsMadeLongEnoughToRead() {
        val short = InkGeometry.arrowMark(InkShape.Arrow(500f, 510f, 500f, 500f), 1000, 1000, 1f)
        assertEquals(48f, distance(short.start, short.tip), 0.01f)
        assertTrue(short.start.y > short.tip.y && short.tip.y > 500f)

        // No direction at all: from below.
        val none = InkGeometry.arrowMark(InkShape.Arrow(500f, 500f, 500f, 500f), 1000, 1000, 1f)
        assertEquals(48f, distance(none.start, none.tip), 0.01f)
        assertTrue(none.start.y > none.tip.y)

        // No room below: from above.
        val low = InkGeometry.arrowMark(InkShape.Arrow(500f, 990f, 500f, 980f), 1000, 1000, 1f)
        assertTrue(low.start.y < low.tip.y && low.tip.y < 980f)
        assertEquals(48f, distance(low.start, low.tip), 0.01f)
    }

    @Test
    fun arrowOutsideTheScreenIsBroughtBack() {
        val mark = InkGeometry.arrowMark(InkShape.Arrow(-100f, 2000f, 1500f, -500f), 1000, 2000, 1f)
        for (p in listOf(mark.start, mark.control, mark.tip)) {
            assertTrue(p.x in casing..(1000f - casing))
            assertTrue(p.y in casing..(2000f - casing))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // labelPlace
    // ---------------------------------------------------------------------------------------------

    private fun place(x: Float, above: Float, below: Float, preferAbove: Boolean = false, height: Float = 48f) =
        InkGeometry.labelPlace(x, above, below, 120f, height, 400, 800, 1f, preferAbove)

    @Test
    fun labelTouchesItsTargetFromBelowOrAbove() {
        val below = place(200f, 300f, 360f)
        assertEquals(InkGeometry.LabelPlace(140f, 374f, InkGeometry.Point(200f, 360f), above = false), below)
        val above = place(200f, 300f, 360f, preferAbove = true)
        assertEquals(InkGeometry.LabelPlace(140f, 238f, InkGeometry.Point(200f, 300f), above = true), above)
    }

    @Test
    fun labelTakesTheOtherSideWhenThereIsNoRoom() {
        val bottom = place(200f, 700f, 780f)
        assertTrue(bottom.above)
        assertTrue(bottom.top + 48f < 700f)
        val top = place(200f, 20f, 60f, preferAbove = true)
        assertFalse(top.above)
        assertTrue(top.top > 60f)
    }

    @Test
    fun labelStaysOnTheScreenWithItsPointOnThePill() {
        for (x in listOf(0f, 200f, 400f)) {
            val label = place(x, 300f, 360f)
            assertTrue(label.left >= 6f && label.left + 120f <= 394f)
            assertTrue(label.tip.x >= label.left && label.tip.x <= label.left + 120f)
        }
        // A target as tall as the screen leaves no side; the larger one is used.
        val full = place(200f, 5f, 790f)
        assertTrue(full.top >= 6f && full.top + 48f <= 794f)
        // Larger than the screen: pinned to the top.
        assertEquals(6f, place(200f, 300f, 360f, height = 900f).top, 0f)
    }

    // ---------------------------------------------------------------------------------------------
    // Motion
    // ---------------------------------------------------------------------------------------------

    @Test
    fun progressIsLinearAndClamped() {
        assertEquals(0f, InkGeometry.progress(-5L, 0L, 100L), 0f)
        assertEquals(0f, InkGeometry.progress(50L, 100L, 100L), 0f)
        assertEquals(0.5f, InkGeometry.progress(150L, 100L, 100L), 0.0001f)
        assertEquals(1f, InkGeometry.progress(200L, 100L, 100L), 0f)
        assertEquals(1f, InkGeometry.progress(Long.MAX_VALUE, 100L, 100L), 0f)
        assertEquals(1f, InkGeometry.progress(0L, 0L, 0L), 0f)
    }

    @Test
    fun easingStartsAndEndsExactly() {
        for (ease in listOf(InkGeometry::easeIn, InkGeometry::easeOut, InkGeometry::easeInOut)) {
            assertEquals(0f, ease(0f), 0f)
            assertEquals(1f, ease(1f), 0f)
        }
        assertEquals(0.5f, InkGeometry.easeInOut(0.5f), 0.0001f)
    }

    @Test
    fun stoneFliesAnArcFromTheSignalToTheMark() {
        val from = InkGeometry.Point(100f, 900f)
        val to = InkGeometry.Point(500f, 900f)
        assertEquals(from, InkGeometry.flight(from, to, 0f, 1f))
        assertEquals(to, InkGeometry.flight(from, to, 1f, 1f))
        val middle = InkGeometry.flight(from, to, 0.5f, 1f)
        assertEquals(300f, middle.x, 0.01f)
        assertEquals(870f, middle.y, 0.01f)
    }

    @Test
    fun touchStoneIsSqueezedThenSwells() {
        assertEquals(1f, InkGeometry.touchScale(0L), 0f)
        assertEquals(0.62f, InkGeometry.touchScale(120L), 0.0001f)
        assertEquals(1.35f, InkGeometry.touchScale(920L), 0.0001f)
    }

    @Test
    fun drawingStartsOnItsFirstFrameButNotLongAfterItWasAdded() {
        assertEquals(1_016L, InkGeometry.startTime(1_000L, 1_016L))
        assertEquals(2_000L, InkGeometry.startTime(1_000L, 9_000L))
    }

    @Test
    fun marksThatStayAreNotStartedAgain() {
        val a = InkShape.Box(1f, 2f, 3f, 4f)
        val b = InkShape.Circle(1f, 2f, 3f)
        assertEquals(listOf(0, 1, -1), InkGeometry.matchShapes(listOf(a, b), listOf(a.copy(), b, a)))
        assertEquals(listOf(1), InkGeometry.matchShapes(listOf(a, b), listOf(b)))
        assertEquals(emptyList<Int>(), InkGeometry.matchShapes(listOf(a), emptyList()))
    }
}
