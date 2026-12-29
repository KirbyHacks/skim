package dev.rlow.slipstream.overlay

enum class Edge { LEFT, RIGHT }

data class RectI(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class Placement(val x: Int, val y: Int, val width: Int, val height: Int)

data class ReadingLayout(val maxHeightDp: Int, val showHeader: Boolean, val composerLines: Int)

object OverlayGeometry {
    fun readingLayout(availableDp: Int, landscape: Boolean, typing: Boolean, hasMedia: Boolean): ReadingLayout {
        val limit = when {
            typing && landscape -> 134
            typing -> 168
            hasMedia -> 308
            else -> 226
        }
        val height = availableDp.coerceIn(0, limit)
        val lines = when {
            !typing -> 3
            landscape || height < 150 -> 1
            else -> 2
        }
        return ReadingLayout(height, !typing || height >= 128, lines)
    }

    fun orientationFor(width: Int, height: Int): Int = if (width > height) 0 else 1

    fun safeBounds(
        screenWidth: Int,
        screenHeight: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
    ): RectI {
        val left = insetLeft.coerceAtLeast(0).coerceAtMost(screenWidth)
        val top = insetTop.coerceAtLeast(0).coerceAtMost(screenHeight)
        val right = (screenWidth - insetRight.coerceAtLeast(0)).coerceAtLeast(left)
        val bottom = (screenHeight - insetBottom.coerceAtLeast(0)).coerceAtLeast(top)
        return RectI(left, top, right, bottom)
    }

    fun clampBubbleX(safe: RectI, x: Int, bubbleWidth: Int, margin: Int): Int {
        val min = safe.left + margin
        val max = safe.right - margin - bubbleWidth
        return if (max < min) min else x.coerceIn(min, max)
    }

    fun clampBubbleY(safe: RectI, y: Int, bubbleHeight: Int, margin: Int): Int {
        val min = safe.top + margin
        val max = safe.bottom - margin - bubbleHeight
        return if (max < min) min else y.coerceIn(min, max)
    }

    fun placeBubble(
        safe: RectI,
        edge: Edge,
        anchor: Float,
        bubbleWidth: Int,
        bubbleHeight: Int,
        margin: Int,
    ): Placement {
        val x = if (edge == Edge.LEFT) safe.left + margin else safe.right - margin - bubbleWidth
        val minY = safe.top + margin
        val maxY = safe.bottom - margin - bubbleHeight
        val travel = (maxY - minY).coerceAtLeast(0)
        val clampedAnchor = if (anchor.isNaN()) 0f else anchor.coerceIn(0f, 1f)
        val y = minY + (travel * clampedAnchor).toInt()
        return Placement(
            x = clampBubbleX(safe, x, bubbleWidth, margin),
            y = clampBubbleY(safe, y, bubbleHeight, margin),
            width = bubbleWidth,
            height = bubbleHeight,
        )
    }

    fun snapEdge(safe: RectI, x: Int, bubbleWidth: Int): Edge {
        val center = x + bubbleWidth / 2
        return if (center < safe.left + safe.width / 2) Edge.LEFT else Edge.RIGHT
    }

    fun anchorFromY(safe: RectI, y: Int, bubbleHeight: Int, margin: Int): Float {
        val minY = safe.top + margin
        val maxY = safe.bottom - margin - bubbleHeight
        val travel = maxY - minY
        if (travel <= 0) return 0f
        return ((y - minY).toFloat() / travel.toFloat()).coerceIn(0f, 1f)
    }

    fun panelWidth(safe: RectI, desiredWidth: Int, margin: Int): Int {
        val available = (safe.width - margin * 2).coerceAtLeast(0)
        return minOf(desiredWidth.coerceAtLeast(0), available)
    }

    fun panelHeight(safe: RectI, heightFraction: Float, minHeight: Int, margin: Int): Int {
        val available = (safe.height - margin * 2).coerceAtLeast(0)
        if (available <= 0) return 0
        val fraction = if (heightFraction.isNaN()) 0f else heightFraction.coerceIn(0f, 1f)
        val desired = (available * fraction).toInt()
        val lower = minOf(minHeight.coerceAtLeast(0), available)
        return desired.coerceIn(lower, available)
    }

    fun placePanel(
        safe: RectI,
        edge: Edge,
        panelWidth: Int,
        panelHeight: Int,
        margin: Int,
    ): Placement {
        val width = panelWidth.coerceIn(0, (safe.width - margin * 2).coerceAtLeast(0))
        val height = panelHeight.coerceIn(0, (safe.height - margin * 2).coerceAtLeast(0))
        val x = if (edge == Edge.LEFT) safe.left + margin else safe.right - margin - width
        val y = safe.bottom - margin - height
        return Placement(
            x = x.coerceAtLeast(safe.left),
            y = y.coerceAtLeast(safe.top),
            width = width,
            height = height,
        )
    }
}
