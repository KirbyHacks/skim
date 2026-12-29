package dev.rlow.slipstream.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayGeometryTest {
    private val safe = RectI(0, 80, 1080, 2200)

    @Test
    fun safeBoundsClampsInsets() {
        val bounds = OverlayGeometry.safeBounds(1080, 2400, 10, 90, 20, 100)
        assertEquals(RectI(10, 90, 1060, 2300), bounds)
        val over = OverlayGeometry.safeBounds(100, 100, 200, 200, 200, 200)
        assertEquals(100, over.left)
        assertEquals(100, over.top)
        assertEquals(0, over.width)
        assertEquals(0, over.height)
    }

    @Test
    fun bubbleSnapsToEdgesAndClampsAnchor() {
        val right = OverlayGeometry.placeBubble(safe, Edge.RIGHT, 0f, 180, 140, 15)
        assertEquals(1080 - 15 - 180, right.x)
        assertEquals(80 + 15, right.y)
        val left = OverlayGeometry.placeBubble(safe, Edge.LEFT, 1f, 180, 140, 15)
        assertEquals(15, left.x)
        assertEquals(2200 - 15 - 140, left.y)
        val clamped = OverlayGeometry.placeBubble(safe, Edge.LEFT, 5f, 180, 140, 15)
        assertEquals(left.y, clamped.y)
    }

    @Test
    fun snapEdgeUsesCenter() {
        assertEquals(Edge.LEFT, OverlayGeometry.snapEdge(safe, 100, 180))
        assertEquals(Edge.RIGHT, OverlayGeometry.snapEdge(safe, 800, 180))
    }

    @Test
    fun anchorRoundTrips() {
        val margin = 15
        val placement = OverlayGeometry.placeBubble(safe, Edge.RIGHT, 0.4f, 180, 140, margin)
        val anchor = OverlayGeometry.anchorFromY(safe, placement.y, 140, margin)
        assertEquals(0.4f, anchor, 0.01f)
    }

    @Test
    fun dragClampStaysInsideSafeBounds() {
        assertEquals(15, OverlayGeometry.clampBubbleX(safe, -500, 180, 15))
        assertEquals(1080 - 15 - 180, OverlayGeometry.clampBubbleX(safe, 5000, 180, 15))
        assertEquals(80 + 15, OverlayGeometry.clampBubbleY(safe, -500, 140, 15))
        assertEquals(2200 - 15 - 140, OverlayGeometry.clampBubbleY(safe, 5000, 140, 15))
    }

    @Test
    fun panelFitsInsideSafeBounds() {
        val width = OverlayGeometry.panelWidth(safe, 1020, 36)
        assertEquals(1008, width)
        val height = OverlayGeometry.panelHeight(safe, 0.62f, 600, 36)
        assertEquals(((2200 - 80 - 72) * 0.62f).toInt(), height)
        val placement = OverlayGeometry.placePanel(safe, Edge.RIGHT, width, height, 36)
        assertEquals(1080 - 36 - width, placement.x)
        assertEquals(2200 - 36 - height, placement.y)
        assertTrue(placement.x >= safe.left + 36)
        assertTrue(placement.y >= safe.top + 36)
        assertTrue(placement.x + placement.width <= safe.right - 36)
        assertTrue(placement.y + placement.height <= safe.bottom - 36)
    }

    @Test
    fun panelHeightRespectsMinimumAndAvailableSpace() {
        val small = RectI(0, 0, 400, 300)
        assertEquals(200, OverlayGeometry.panelHeight(small, 0.1f, 200, 12))
        val tiny = RectI(0, 0, 400, 150)
        assertEquals(126, OverlayGeometry.panelHeight(tiny, 0.9f, 200, 12))
    }

    @Test
    fun keyboardCompactsFeedEvenWithGifAndRestoresItOnDismiss() {
        assertEquals(ReadingLayout(134, true, 1), OverlayGeometry.readingLayout(190, true, true, true))
        assertEquals(ReadingLayout(98, false, 1), OverlayGeometry.readingLayout(98, true, true, true))
        assertEquals(ReadingLayout(168, true, 2), OverlayGeometry.readingLayout(320, false, true, false))
        assertEquals(ReadingLayout(308, true, 3), OverlayGeometry.readingLayout(320, true, false, true))
        assertEquals(ReadingLayout(226, true, 3), OverlayGeometry.readingLayout(320, false, false, false))
    }

    @Test
    fun orientationUsesLongerSide() {
        assertEquals(0, OverlayGeometry.orientationFor(2400, 1080))
        assertEquals(1, OverlayGeometry.orientationFor(1080, 2400))
    }
}
