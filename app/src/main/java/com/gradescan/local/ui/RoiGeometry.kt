package com.gradescan.local.ui

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-float geometry for the shared recognition ROI overlay.
 *
 * Kept free of android.graphics so that the dangerous edge cases — a visible region smaller
 * than the minimum ROI size, and float rounding making an upper bound a couple of ULPs smaller
 * than its lower bound — are exercised by plain JVM tests. Kotlin's [coerceIn] throws
 * IllegalArgumentException for an empty range, which previously crashed onSizeChanged.
 */
internal object RoiGeometry {

    /**
     * Clamp [value] into `[lo, hi]` and never throw when the range is empty/degenerate:
     * the upper bound is forced to be at least the lower bound.
     */
    fun clampRangeStart(value: Float, lo: Float, hi: Float): Float = value.coerceIn(lo, max(lo, hi))

    /**
     * Clamp a normalized ROI `(left, top, right, bottom)` inside the safe visible bounds
     * `[minX, maxX] x [minY, maxY]`, preserving its size where possible and enforcing at least
     * `minWidth`/`minHeight` — or the full available span when the visible area itself is
     * smaller than that minimum.
     *
     * Always returns a rect with `left <= right`, `top <= bottom`, and all four coordinates
     * inside the safe bounds. Never throws on float rounding.
     */
    fun clampToBounds(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        minWidth: Float,
        minHeight: Float,
    ): FloatArray {
        val safeMaxX = max(minX, maxX)
        val safeMaxY = max(minY, maxY)
        val spanX = (safeMaxX - minX).coerceAtLeast(0f)
        val spanY = (safeMaxY - minY).coerceAtLeast(0f)
        val effectiveMinW = min(minWidth, spanX)
        val effectiveMinH = min(minHeight, spanY)

        val rawW = right - left
        val rawH = bottom - top
        val w = (if (rawW.isNaN()) effectiveMinW else rawW).coerceIn(effectiveMinW, spanX)
        val h = (if (rawH.isNaN()) effectiveMinH else rawH).coerceIn(effectiveMinH, spanY)

        // maxX - w can round to just below minX; keep the upper bound >= lower bound.
        val maxLeft = max(minX, safeMaxX - w)
        val maxTop = max(minY, safeMaxY - h)
        val l = left.coerceIn(minX, maxLeft)
        val t = top.coerceIn(minY, maxTop)
        val r = min(safeMaxX, max(l, l + w))
        val b = min(safeMaxY, max(t, t + h))
        return floatArrayOf(l, t, r, b)
    }

    /**
     * Move a whole rect by `(dx, dy)` inside the safe bounds without changing its size.
     * If the rect is (unexpectedly) wider than the safe span it is pinned to the lower edge.
     */
    fun translateWithinBounds(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        dx: Float,
        dy: Float,
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
    ): FloatArray {
        val safeWidth = (maxX - minX).coerceAtLeast(0f)
        val safeHeight = (maxY - minY).coerceAtLeast(0f)
        val w = width.coerceIn(0f, safeWidth)
        val h = height.coerceIn(0f, safeHeight)
        val maxL = max(minX, maxX - w)
        val maxT = max(minY, maxY - h)
        val finalL = (left + dx).coerceIn(minX, maxL)
        val finalT = (top + dy).coerceIn(minY, maxT)
        return floatArrayOf(finalL, finalT, finalL + w, finalT + h)
    }
}
