package dev.droiddive.android.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    // arrowGeometry
    // ---------------------------------------------------------------------------------------------

    @Test
    fun arrowGeometryTrimsShaftAndBuildsHead() {
        val g = InkGeometry.arrowGeometry(
            shape = InkShape.Arrow(100f, 500f, 900f, 500f),
            widthPx = 1000,
            heightPx = 1000,
            headLengthPx = 100f,
            headHalfWidthPx = 50f,
        )
        assertEquals(100f, g.startX, 0.0001f)
        assertEquals(500f, g.startY, 0.0001f)
        assertEquals(900f, g.tipX, 0.0001f)
        assertEquals(500f, g.tipY, 0.0001f)
        assertEquals(800f, g.shaftEndX, 0.0001f)
        assertEquals(500f, g.shaftEndY, 0.0001f)
        // Screen coordinates (y grows downward): left/right are +y / -y from the shaft base.
        assertEquals(800f, g.headLeftX, 0.0001f)
        assertEquals(550f, g.headLeftY, 0.0001f)
        assertEquals(800f, g.headRightX, 0.0001f)
        assertEquals(450f, g.headRightY, 0.0001f)
        assertEquals(500f, g.labelX, 0.0001f)
        assertEquals(500f, g.labelY, 0.0001f)
        assertEquals(800f, g.lengthPx, 0.0001f)
    }

    @Test
    fun arrowGeometryShortArrowScalesHeadDown() {
        val g = InkGeometry.arrowGeometry(
            shape = InkShape.Arrow(0f, 0f, 100f, 0f),
            widthPx = 1000,
            heightPx = 1000,
            headLengthPx = 40f,
            headHalfWidthPx = 20f,
        )
        // length 100 -> head capped at 60% = 40 (same as requested), half width 20.
        assertEquals(100f, g.lengthPx, 0.001f)
        assertEquals(60f, g.shaftEndX, 0.001f)
        assertEquals(0f, g.shaftEndY, 0.001f)
        assertEquals(60f, g.headLeftX, 0.001f)
        assertEquals(20f, g.headLeftY, 0.001f)
        assertEquals(60f, g.headRightX, 0.001f)
        assertEquals(-20f, g.headRightY, 0.001f)
        assertEquals(50f, g.labelX, 0.001f)
        assertEquals(0f, g.labelY, 0.001f)

        // Much shorter arrow: 50px long with a 100px requested head -> head is 30px, half width 15.
        val tiny = InkGeometry.arrowGeometry(
            shape = InkShape.Arrow(0f, 0f, 50f, 0f),
            widthPx = 1000,
            heightPx = 1000,
            headLengthPx = 100f,
            headHalfWidthPx = 50f,
        )
        assertEquals(50f, tiny.lengthPx, 0.001f)
        assertEquals(20f, tiny.shaftEndX, 0.001f)
        assertEquals(15f, tiny.headLeftY, 0.001f)
    }

    @Test
    fun arrowGeometryDiagonalHeadIsPerpendicularAndCorrectSize() {
        val g = InkGeometry.arrowGeometry(
            shape = InkShape.Arrow(0f, 0f, 1000f, 1000f),
            widthPx = 1000,
            heightPx = 1000,
            headLengthPx = 100f,
            headHalfWidthPx = 50f,
        )
        assertEquals(1414.2136f, g.lengthPx, 0.01f)
        assertEquals(1000f, g.tipX, 0.01f)
        assertEquals(1000f, g.tipY, 0.01f)

        val baseDx = g.tipX - g.shaftEndX
        val baseDy = g.tipY - g.shaftEndY
        assertEquals(100f, kotlin.math.hypot(baseDx, baseDy), 0.01f)

        val leftDx = g.headLeftX - g.shaftEndX
        val leftDy = g.headLeftY - g.shaftEndY
        assertEquals(50f, kotlin.math.hypot(leftDx, leftDy), 0.01f)
        // Head base is perpendicular to the shaft direction.
        assertEquals(0f, baseDx * leftDx + baseDy * leftDy, 0.01f)

        val rightDx = g.headRightX - g.shaftEndX
        val rightDy = g.headRightY - g.shaftEndY
        assertEquals(50f, kotlin.math.hypot(rightDx, rightDy), 0.01f)
        // left and right head corners sit on opposite sides of the shaft.
        assertEquals(leftDx, -rightDx, 0.01f)
        assertEquals(leftDy, -rightDy, 0.01f)

        assertEquals(500f, g.labelX, 0.001f)
        assertEquals(500f, g.labelY, 0.001f)
    }

    @Test
    fun arrowGeometryDegenerateAndClamped() {
        val degenerate = InkGeometry.arrowGeometry(
            shape = InkShape.Arrow(300f, 400f, 300f, 400f),
            widthPx = 1000,
            heightPx = 1000,
        )
        assertEquals(0f, degenerate.lengthPx, 0f)
        assertEquals(300f, degenerate.startX, 0f)
        assertEquals(400f, degenerate.startY, 0f)
        assertEquals(degenerate.startX, degenerate.tipX, 0f)
        assertEquals(degenerate.startY, degenerate.tipY, 0f)
        assertEquals(degenerate.startX, degenerate.shaftEndX, 0f)
        assertEquals(degenerate.startY, degenerate.labelY, 0f)

        val clamped = InkGeometry.arrowGeometry(
            shape = InkShape.Arrow(-100f, 2000f, 1500f, -500f),
            widthPx = 1000,
            heightPx = 2000,
        )
        assertEquals(0f, clamped.startX, 0f)
        assertEquals(2000f, clamped.startY, 0f)
        assertEquals(1000f, clamped.tipX, 0f)
        assertEquals(0f, clamped.tipY, 0f)

        val anchor = InkGeometry.arrowLabelAnchor(InkShape.Arrow(100f, 500f, 900f, 500f), 1000, 1000)
        assertEquals(500f, anchor.first, 0.001f)
        assertEquals(500f, anchor.second, 0.001f)
    }

    // ---------------------------------------------------------------------------------------------
    // labelPosition
    // ---------------------------------------------------------------------------------------------

    @Test
    fun labelPositionAboveAndBelow() {
        val above = InkGeometry.labelPosition(
            anchorX = 500f,
            anchorY = 500f,
            labelWidth = 200f,
            labelHeight = 100f,
            containerWidth = 1000f,
            containerHeight = 1000f,
            placeAbove = true,
            gapPx = 10f,
        )
        assertEquals(400f, above.first, 0.0001f)
        assertEquals(390f, above.second, 0.0001f)

        val below = InkGeometry.labelPosition(
            anchorX = 500f,
            anchorY = 500f,
            labelWidth = 200f,
            labelHeight = 100f,
            containerWidth = 1000f,
            containerHeight = 1000f,
            placeAbove = false,
            gapPx = 10f,
        )
        assertEquals(400f, below.first, 0.0001f)
        assertEquals(510f, below.second, 0.0001f)
    }

    @Test
    fun labelPositionClampsToContainerWithEdgeMargin() {
        // Left edge: raw left = 50 - 100 = -50 -> clamped to margin 20.
        val left = InkGeometry.labelPosition(
            anchorX = 50f,
            anchorY = 500f,
            labelWidth = 200f,
            labelHeight = 100f,
            containerWidth = 1000f,
            containerHeight = 1000f,
            placeAbove = true,
            gapPx = 0f,
            edgeMarginPx = 20f,
        )
        assertEquals(20f, left.first, 0.0001f)
        assertEquals(400f, left.second, 0.0001f)

        // Right edge: max left = 1000 - 20 - 200 = 780.
        val right = InkGeometry.labelPosition(
            anchorX = 990f,
            anchorY = 100f,
            labelWidth = 200f,
            labelHeight = 100f,
            containerWidth = 1000f,
            containerHeight = 1000f,
            placeAbove = true,
            gapPx = 10f,
            edgeMarginPx = 20f,
        )
        assertEquals(780f, right.first, 0.0001f)
        // Above would be -10 -> clamped to 20.
        assertEquals(20f, right.second, 0.0001f)

        // Below near the bottom: raw top = 950 + 10 = 960 -> max top = 1000 - 20 - 100 = 880.
        val bottom = InkGeometry.labelPosition(
            anchorX = 500f,
            anchorY = 950f,
            labelWidth = 200f,
            labelHeight = 100f,
            containerWidth = 1000f,
            containerHeight = 1000f,
            placeAbove = false,
            gapPx = 10f,
            edgeMarginPx = 20f,
        )
        assertEquals(400f, bottom.first, 0.0001f)
        assertEquals(880f, bottom.second, 0.0001f)
    }

    @Test
    fun labelPositionHandlesOversizedLabelAndDegenerateContainer() {
        val oversized = InkGeometry.labelPosition(
            anchorX = 50f,
            anchorY = 50f,
            labelWidth = 300f,
            labelHeight = 200f,
            containerWidth = 100f,
            containerHeight = 100f,
            placeAbove = true,
            gapPx = 0f,
            edgeMarginPx = 10f,
        )
        assertEquals(10f, oversized.first, 0.0001f)
        assertEquals(10f, oversized.second, 0.0001f)

        val zeroContainer = InkGeometry.labelPosition(
            anchorX = 50f,
            anchorY = 50f,
            labelWidth = 100f,
            labelHeight = 40f,
            containerWidth = 0f,
            containerHeight = 0f,
        )
        assertEquals(0f, zeroContainer.first, 0f)
        assertEquals(0f, zeroContainer.second, 0f)

        val nanAnchors = InkGeometry.labelPosition(
            anchorX = Float.NaN,
            anchorY = Float.NaN,
            labelWidth = 100f,
            labelHeight = 40f,
            containerWidth = 1000f,
            containerHeight = 1000f,
        )
        assertEquals(0f, nanAnchors.first, 0f)
        assertEquals(0f, nanAnchors.second, 0f)
    }

    // ---------------------------------------------------------------------------------------------
    // Ripples
    // ---------------------------------------------------------------------------------------------

    @Test
    fun rippleProgressIsLinearAndClamped() {
        assertEquals(0f, InkGeometry.rippleProgress(-5L), 0f)
        assertEquals(0f, InkGeometry.rippleProgress(0L), 0f)
        assertEquals(0.5f, InkGeometry.rippleProgress(325L), 0.0001f)
        assertEquals(1f, InkGeometry.rippleProgress(650L), 0f)
        assertEquals(1f, InkGeometry.rippleProgress(10_000L), 0f)
        // Custom duration.
        assertEquals(0.25f, InkGeometry.rippleProgress(250L, 1000L), 0.0001f)
        // Non-positive duration completes immediately.
        assertEquals(1f, InkGeometry.rippleProgress(0L, 0L), 0f)
        assertEquals(1f, InkGeometry.rippleProgress(100L, -10L), 0f)
    }

    @Test
    fun rippleAlphaFadesFromOneToZero() {
        assertEquals(1f, InkGeometry.rippleAlpha(-10L), 0f)
        assertEquals(1f, InkGeometry.rippleAlpha(0L), 0f)
        assertEquals(0.5f, InkGeometry.rippleAlpha(325L), 0.0001f)
        assertEquals(0f, InkGeometry.rippleAlpha(650L), 0f)
        assertEquals(0f, InkGeometry.rippleAlpha(5000L), 0f)
        assertEquals(0.75f, InkGeometry.rippleAlpha(250L, 1000L), 0.0001f)
        assertEquals(0f, InkGeometry.rippleAlpha(1L, 0L), 0f)
    }

    @Test
    fun rippleLongPressUsesLongerDuration() {
        assertEquals(650L, InkGeometry.rippleDuration(false))
        assertEquals(800L, InkGeometry.rippleDuration(true))
        assertEquals(0.5f, InkGeometry.rippleProgress(400L, true), 0.0001f)
        assertEquals(0.5f, InkGeometry.rippleAlpha(400L, true), 0.0001f)
        assertEquals(0.125f, InkGeometry.rippleAlpha(700L, true), 0.0001f)
        assertEquals(0.8125f, InkGeometry.rippleProgress(650L, true), 0.0001f)
    }

    @Test
    fun rippleExpiryUsesDuration() {
        assertFalse(InkGeometry.isRippleExpired(0L))
        assertFalse(InkGeometry.isRippleExpired(649L))
        assertTrue(InkGeometry.isRippleExpired(650L))
        assertTrue(InkGeometry.isRippleExpired(900L))
        assertFalse(InkGeometry.isRippleExpired(650L, longPress = true))
        assertFalse(InkGeometry.isRippleExpired(799L, longPress = true))
        assertTrue(InkGeometry.isRippleExpired(800L, longPress = true))
    }

    @Test
    fun rippleRadiusEasesOut() {
        // Cubic ease-out: at p=0.5, eased = 1 - 0.5^3 = 0.875 -> 10 + 40*0.875 = 45.
        assertEquals(10f, InkGeometry.rippleRadius(0L, 50f, 650L, 10f), 0.0001f)
        assertEquals(45f, InkGeometry.rippleRadius(325L, 50f, 650L, 10f), 0.0001f)
        assertEquals(50f, InkGeometry.rippleRadius(650L, 50f, 650L, 10f), 0.0001f)
        assertEquals(50f, InkGeometry.rippleRadius(5000L, 50f, 650L, 10f), 0.0001f)

        // Defaults: start 0, duration 650.
        assertEquals(0f, InkGeometry.rippleRadius(0L, 100f), 0f)
        assertEquals(87.5f, InkGeometry.rippleRadius(325L, 100f), 0.001f)
        assertEquals(100f, InkGeometry.rippleRadius(650L, 100f), 0.0001f)

        // Negative / NaN max radius collapses safely.
        assertEquals(0f, InkGeometry.rippleRadius(100L, -20f), 0f)
        assertEquals(0f, InkGeometry.rippleRadius(100L, Float.NaN), 0f)
    }
}
