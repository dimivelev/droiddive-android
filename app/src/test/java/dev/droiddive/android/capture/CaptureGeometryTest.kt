package dev.droiddive.android.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Pure-JVM tests for [CaptureGeometry]: display scaling, window destination rects, normalized
 * round-trip consistency with full-display coordinates, and JPEG quality clamping.
 */
class CaptureGeometryTest {

    private fun assertRect(
        expectedLeft: Int,
        expectedTop: Int,
        expectedRight: Int,
        expectedBottom: Int,
        actual: IntArray,
    ) {
        assertEquals("rect length", 4, actual.size)
        assertArrayEquals(
            intArrayOf(expectedLeft, expectedTop, expectedRight, expectedBottom),
            actual,
        )
    }

    private fun assertEmpty(actual: IntArray) {
        assertArrayEquals(intArrayOf(0, 0, 0, 0), actual)
    }

    // ----- constants -------------------------------------------------------------------------

    @Test
    fun constantsMatchSupportedRanges() {
        assertEquals(512, CaptureGeometry.MIN_LONG_SIDE)
        assertEquals(1280, CaptureGeometry.MAX_LONG_SIDE)
        assertEquals(40, CaptureGeometry.MIN_JPEG_QUALITY)
        assertEquals(85, CaptureGeometry.MAX_JPEG_QUALITY)
    }

    // ----- scaledSize ------------------------------------------------------------------------

    @Test
    fun scaledSizePortraitUsesLongSideAsHeight() {
        val (w, h) = CaptureGeometry.scaledSize(1080, 2400, 1280)
        assertEquals(576, w)
        assertEquals(1280, h)
    }

    @Test
    fun scaledSizeLandscapeUsesLongSideAsWidth() {
        val (w, h) = CaptureGeometry.scaledSize(2400, 1080, 1280)
        assertEquals(1280, w)
        assertEquals(576, h)
    }

    @Test
    fun scaledSizeTabletPreservesAspectRatio() {
        val (w, h) = CaptureGeometry.scaledSize(1600, 2560, 1280)
        assertEquals(800, w)
        assertEquals(1280, h)

        val (w2, h2) = CaptureGeometry.scaledSize(2560, 1600, 1280)
        assertEquals(1280, w2)
        assertEquals(800, h2)
    }

    @Test
    fun scaledSizeClampsLowMaxLongSideTo512() {
        val (w, h) = CaptureGeometry.scaledSize(1000, 2000, 100)
        assertEquals(256, w)
        assertEquals(512, h)

        val (w2, h2) = CaptureGeometry.scaledSize(1000, 2000, 0)
        assertEquals(256, w2)
        assertEquals(512, h2)

        val (w3, h3) = CaptureGeometry.scaledSize(1000, 2000, -50)
        assertEquals(256, w3)
        assertEquals(512, h3)
    }

    @Test
    fun scaledSizeClampsHighMaxLongSideTo1280() {
        val (w, h) = CaptureGeometry.scaledSize(1000, 2000, 9999)
        assertEquals(640, w)
        assertEquals(1280, h)

        val (w2, h2) = CaptureGeometry.scaledSize(1000, 2000, 1281)
        assertEquals(640, w2)
        assertEquals(1280, h2)
    }

    @Test
    fun scaledSizeNeverUpscalesSmallDisplays() {
        assertEquals(400 to 800, CaptureGeometry.scaledSize(400, 800, 1280))
        assertEquals(800 to 400, CaptureGeometry.scaledSize(800, 400, 1280))
        assertEquals(512 to 512, CaptureGeometry.scaledSize(512, 512, 1280))
        assertEquals(100 to 200, CaptureGeometry.scaledSize(100, 200, 512))
        assertEquals(10 to 20, CaptureGeometry.scaledSize(10, 20, 1280))
    }

    @Test
    fun scaledSizeLeavesLongSideExactlyAtLimitUnchanged() {
        assertEquals(1280 to 720, CaptureGeometry.scaledSize(1280, 720, 1280))
        assertEquals(720 to 1280, CaptureGeometry.scaledSize(720, 1280, 1280))
    }

    @Test
    fun scaledSizeInvalidDimensionsFallBackToAtLeastOne() {
        assertEquals(1 to 1, CaptureGeometry.scaledSize(0, 0, 1280))
        assertEquals(1 to 1, CaptureGeometry.scaledSize(-100, -50, 1280))
        assertEquals(1 to 512, CaptureGeometry.scaledSize(0, 2000, 512))
        assertEquals(512 to 1, CaptureGeometry.scaledSize(5000, 0, 512))
    }

    @Test
    fun scaledSizeMinimumDimensionIsOneForExtremeAspect() {
        assertEquals(512 to 1, CaptureGeometry.scaledSize(5000, 1, 512))
        assertEquals(1 to 512, CaptureGeometry.scaledSize(1, 5000, 512))
    }

    @Test
    fun scaledSizeDefault1280MatchesSettingsDefault() {
        val (w, h) = CaptureGeometry.scaledSize(1440, 3120, 1280)
        assertEquals(591, w)
        assertEquals(1280, h)
        assertTrue(w in 1..1280 && h == 1280)
    }

    // ----- windowDestRect: normal layouts ----------------------------------------------------

    @Test
    fun windowDestRectFullScreenFillsCanvas() {
        assertRect(
            0, 0, 576, 1280,
            CaptureGeometry.windowDestRect(0, 0, 1080, 2400, 576, 1280, 1080, 2400),
        )
        assertRect(
            0, 0, 1280, 576,
            CaptureGeometry.windowDestRect(0, 0, 2400, 1080, 1280, 576, 2400, 1080),
        )
        assertRect(
            0, 0, 800, 1280,
            CaptureGeometry.windowDestRect(0, 0, 1600, 2560, 800, 1280, 1600, 2560),
        )
    }

    @Test
    fun windowDestRectPortraitSplitScreenPanes() {
        val top = CaptureGeometry.windowDestRect(0, 0, 1080, 1200, 576, 1280, 1080, 2400)
        val bottom = CaptureGeometry.windowDestRect(0, 1200, 1080, 2400, 576, 1280, 1080, 2400)

        assertRect(0, 0, 576, 640, top)
        assertRect(0, 640, 576, 1280, bottom)
    }

    @Test
    fun windowDestRectLandscapeSplitScreenPanes() {
        val left = CaptureGeometry.windowDestRect(0, 0, 1200, 1080, 1280, 576, 2400, 1080)
        val right = CaptureGeometry.windowDestRect(1200, 0, 2400, 1080, 1280, 576, 2400, 1080)

        assertRect(0, 0, 640, 576, left)
        assertRect(640, 0, 1280, 576, right)
    }

    @Test
    fun windowDestRectInputMethodWindowAtBottom() {
        val ime = CaptureGeometry.windowDestRect(0, 1500, 1080, 2400, 576, 1280, 1080, 2400)
        assertRect(0, 800, 576, 1280, ime)
    }

    @Test
    fun windowDestRectStatusAndNavigationBars() {
        val status = CaptureGeometry.windowDestRect(0, 0, 1080, 80, 576, 1280, 1080, 2400)
        assertRect(0, 0, 576, 43, status)

        val nav = CaptureGeometry.windowDestRect(0, 2320, 1080, 2400, 576, 1280, 1080, 2400)
        assertRect(0, 1237, 576, 1280, nav)
    }

    @Test
    fun windowDestRectPartialWidthWindow() {
        val leftPane = CaptureGeometry.windowDestRect(0, 0, 540, 2400, 576, 1280, 1080, 2400)
        assertRect(0, 0, 288, 1280, leftPane)

        val floating = CaptureGeometry.windowDestRect(100, 200, 980, 1200, 576, 1280, 1080, 2400)
        assertRect(53, 107, 523, 640, floating)
    }

    // ----- windowDestRect: clipping, invalid, rounding --------------------------------------

    @Test
    fun windowDestRectClipsNegativeCoordinates() {
        val rect = CaptureGeometry.windowDestRect(-100, -200, 200, 300, 576, 1280, 1080, 2400)
        assertRect(0, 0, 107, 160, rect)
    }

    @Test
    fun windowDestRectClipsOverflowingCoordinates() {
        val rect = CaptureGeometry.windowDestRect(900, 2000, 2000, 3000, 576, 1280, 1080, 2400)
        assertRect(480, 1067, 576, 1280, rect)
    }

    @Test
    fun windowDestRectCompletelyOutsideBecomesEmpty() {
        assertEmpty(CaptureGeometry.windowDestRect(-500, -500, -100, -100, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(1500, 3000, 2000, 3500, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(0, -300, 1080, -10, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(0, 2500, 1080, 3000, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(-500, 0, -10, 2400, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(1200, 0, 1500, 2400, 576, 1280, 1080, 2400))
    }

    @Test
    fun windowDestRectRejectsInvertedOrEmptyInputBounds() {
        assertEmpty(CaptureGeometry.windowDestRect(500, 100, 500, 400, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(100, 400, 900, 400, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(900, 300, 100, 400, 576, 1280, 1080, 2400))
        assertEmpty(CaptureGeometry.windowDestRect(100, 500, 900, 200, 576, 1280, 1080, 2400))
    }

    @Test
    fun windowDestRectRejectsInvalidCanvasOrFullDisplayDimensions() {
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 0, 100, 100, 100))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 100, 0, 100, 100))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, -10, 100, 100, 100))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 100, -10, 100, 100))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 100, 100, 0, 100))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 100, 100, 100, 0))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 100, 100, -1, 100))
        assertEmpty(CaptureGeometry.windowDestRect(0, 0, 100, 100, 100, 100, 100, -1))
    }

    @Test
    fun windowDestRectRoundsHalfTowardPositiveInfinity() {
        // scale 0.5 on both axes: 0.5 -> 1, 1.5 -> 2.
        val rect = CaptureGeometry.windowDestRect(1, 1, 3, 3, 500, 500, 1000, 1000)
        assertRect(1, 1, 2, 2, rect)
    }

    @Test
    fun windowDestRectRoundsAndDropsRectThatCollapsesToEmpty() {
        // 100 * 1280/2400 = 53.33 -> 53; 101 * 1280/2400 = 53.87 -> 54.
        val thin = CaptureGeometry.windowDestRect(0, 100, 1080, 101, 576, 1280, 1080, 2400)
        assertRect(0, 53, 576, 54, thin)

        // 1..2 px maps inside a single output row after rounding -> empty rect.
        assertEmpty(CaptureGeometry.windowDestRect(0, 1, 1080, 2, 576, 1280, 1080, 2400))
    }

    // ----- normalized round-trip consistency -------------------------------------------------

    private fun assertRoundTrip(
        label: String,
        fullW: Int,
        fullH: Int,
        maxLongSide: Int,
        rects: List<IntArray>,
    ) {
        val (outW, outH) = CaptureGeometry.scaledSize(fullW, fullH, maxLongSide)
        // One output pixel of rounding maps to 1000/outDim normalized units; allow 1 unit minimum.
        val tolX = maxOf(1.0, 500.0 / outW)
        val tolY = maxOf(1.0, 500.0 / outH)
        for (r in rects) {
            val left = r[0]
            val top = r[1]
            val right = r[2]
            val bottom = r[3]
            val dest = CaptureGeometry.windowDestRect(left, top, right, bottom, outW, outH, fullW, fullH)
            assertEquals("$label non-empty dest for ${r.toList()}", 4, dest.size)
            assertTrue("$label dest has area", dest[2] > dest[0] && dest[3] > dest[1])

            val directLeft = left * 1000.0 / fullW
            val directRight = right * 1000.0 / fullW
            val directTop = top * 1000.0 / fullH
            val directBottom = bottom * 1000.0 / fullH

            val destLeft = dest[0] * 1000.0 / outW
            val destRight = dest[2] * 1000.0 / outW
            val destTop = dest[1] * 1000.0 / outH
            val destBottom = dest[3] * 1000.0 / outH

            assertTrue(
                "$label left round-trip: direct=$directLeft dest=$destLeft",
                abs(destLeft - directLeft) <= tolX,
            )
            assertTrue(
                "$label right round-trip: direct=$directRight dest=$destRight",
                abs(destRight - directRight) <= tolX,
            )
            assertTrue(
                "$label top round-trip: direct=$directTop dest=$destTop",
                abs(destTop - directTop) <= tolY,
            )
            assertTrue(
                "$label bottom round-trip: direct=$directBottom dest=$destBottom",
                abs(destBottom - directBottom) <= tolY,
            )

            // Normalized center of the destination maps back to the full-display center pixel.
            val destCx = (dest[0] + dest[2]) / 2.0
            val destCy = (dest[1] + dest[3]) / 2.0
            val pxFromDest = destCx * fullW / outW
            val pyFromDest = destCy * fullH / outH
            val directCx = (left + right) / 2.0
            val directCy = (top + bottom) / 2.0
            val cxTolerancePx = fullW.toDouble() / outW + 1.0
            val cyTolerancePx = fullH.toDouble() / outH + 1.0
            assertTrue(
                "$label center x round-trip: direct=$directCx dest=$pxFromDest",
                abs(pxFromDest - directCx) <= cxTolerancePx,
            )
            assertTrue(
                "$label center y round-trip: direct=$directCy dest=$pyFromDest",
                abs(pyFromDest - directCy) <= cyTolerancePx,
            )
        }
    }

    @Test
    fun roundTripPortraitWindowsMatchFullDisplayNormalizedCoordinates() {
        val rects = listOf(
            intArrayOf(0, 0, 1080, 2400),       // full screen
            intArrayOf(0, 0, 1080, 1200),       // top split pane
            intArrayOf(0, 1200, 1080, 2400),    // bottom split pane
            intArrayOf(0, 1500, 1080, 2400),    // IME
            intArrayOf(0, 0, 1080, 80),         // status bar
            intArrayOf(0, 2320, 1080, 2400),    // nav bar
            intArrayOf(100, 300, 980, 900),     // floating window
            intArrayOf(40, 20, 400, 500),       // inset/cutout-offset window
        )
        assertRoundTrip("portrait", 1080, 2400, 1280, rects)
    }

    @Test
    fun roundTripLandscapeWindowsMatchFullDisplayNormalizedCoordinates() {
        val rects = listOf(
            intArrayOf(0, 0, 2400, 1080),
            intArrayOf(0, 0, 1200, 1080),       // left split pane
            intArrayOf(1200, 0, 2400, 1080),    // right split pane
            intArrayOf(800, 600, 2400, 1080),   // IME
            intArrayOf(0, 0, 2400, 60),         // status bar
            intArrayOf(2200, 0, 2400, 1080),    // nav bar (rotated side)
            intArrayOf(300, 200, 1500, 700),    // floating window
        )
        assertRoundTrip("landscape", 2400, 1080, 1280, rects)
    }

    @Test
    fun roundTripTabletAndScaledLowLongSideRemainConsistent() {
        val tabletRects = listOf(
            intArrayOf(0, 0, 1600, 2560),
            intArrayOf(0, 0, 1600, 1280),
            intArrayOf(0, 1280, 1600, 2560),
            intArrayOf(0, 1700, 1600, 2560),
        )
        assertRoundTrip("tablet", 1600, 2560, 1280, tabletRects)
        // maxLongSide below MIN clamps to 512; the 0..1000 mapping stays aspect-consistent.
        assertRoundTrip("tablet512", 1600, 2560, 512, tabletRects)

        val tallRects = listOf(
            intArrayOf(0, 0, 1440, 3120),
            intArrayOf(0, 0, 1440, 1560),
            intArrayOf(0, 1560, 1440, 3120),
            intArrayOf(120, 400, 1300, 1400),
        )
        assertRoundTrip("tall", 1440, 3120, 1280, tallRects)
    }

    // ----- jpegQuality -----------------------------------------------------------------------

    @Test
    fun jpegQualityAcceptsInRangeValuesUnchanged() {
        assertEquals(40, CaptureGeometry.jpegQuality(40))
        assertEquals(70, CaptureGeometry.jpegQuality(70))
        assertEquals(85, CaptureGeometry.jpegQuality(85))
        for (q in 40..85) {
            assertEquals(q, CaptureGeometry.jpegQuality(q))
        }
    }

    @Test
    fun jpegQualityClampsBelow40() {
        assertEquals(40, CaptureGeometry.jpegQuality(39))
        assertEquals(40, CaptureGeometry.jpegQuality(0))
        assertEquals(40, CaptureGeometry.jpegQuality(-100))
        assertEquals(40, CaptureGeometry.jpegQuality(Int.MIN_VALUE))
    }

    @Test
    fun jpegQualityClampsAbove85() {
        assertEquals(85, CaptureGeometry.jpegQuality(86))
        assertEquals(85, CaptureGeometry.jpegQuality(100))
        assertEquals(85, CaptureGeometry.jpegQuality(1000))
        assertEquals(85, CaptureGeometry.jpegQuality(Int.MAX_VALUE))
    }

    @Test
    fun jpegQualityAlwaysWithinSupportedRange() {
        val samples = listOf(Int.MIN_VALUE, -1, 0, 39, 40, 60, 70, 85, 86, 100, 10_000, Int.MAX_VALUE)
        for (sample in samples) {
            val q = CaptureGeometry.jpegQuality(sample)
            assertNotNull(q)
            assertTrue("quality $q for input $sample", q in 40..85)
        }
    }
}
