package com.gradescan.local

import com.gradescan.local.ui.RoiGeometry
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the RoiOverlayView.clampRoiToVisible startup crash:
 * IllegalArgumentException "Cannot coerce value to an empty range" caused by
 * maxX - w rounding just below minX.
 */
class RoiGeometryTest {

    private fun assertValidRect(r: FloatArray, minX: Float, minY: Float, maxX: Float, maxY: Float) {
        assertEquals(4, r.size)
        assertTrue("left ${r[0]} < minX $minX", r[0] >= minX)
        assertTrue("top ${r[1]} < minY $minY", r[1] >= minY)
        assertTrue("right ${r[2]} < left ${r[0]}", r[2] >= r[0])
        assertTrue("bottom ${r[3]} < top ${r[1]}", r[3] >= r[1])
        assertTrue("right ${r[2]} > maxX $maxX", r[2] <= maxX + 1e-5f)
        assertTrue("bottom ${r[3]} > maxY $maxY", r[3] <= maxY + 1e-5f)
        assertTrue("NaN in $r", r.none { it.isNaN() })
    }

    @Test
    fun crashingFloatBoundsDoNotThrowAndStayOrdered() {
        // Numbers from the recorded crash: maximum 0.035256386 is less than minimum 0.035256412.
        val minX = 0.035256412f
        val maxX = 0.9352564f
        val w = maxX - minX
        val crashedUpper = maxX - w
        assertTrue("repro requires rounded upper < lower", crashedUpper < minX)

        val out = RoiGeometry.clampToBounds(
            left = minX, top = 0.1f, right = maxX, bottom = 0.42f,
            minX = minX, minY = 0.1f, maxX = maxX, maxY = 0.42f,
            minWidth = 0.20f, minHeight = 0.08f,
        )
        assertValidRect(out, minX, 0.1f, maxX, 0.42f)
    }

    @Test
    fun wideSurfaceWithRoundedNearEqualBoundsIsHandledAcrossManyValues() {
        var foundRoundedCase = false
        var k = 0
        while (k < 200_000) {
            val minX = 0.035256412f + k * 1.1e-8f
            val maxX = 0.9352564f
            val span = maxX - minX
            if (span > 0f && (maxX - span) < minX) {
                foundRoundedCase = true
                val out = RoiGeometry.clampToBounds(
                    left = minX, top = 0.1f, right = maxX, bottom = 0.42f,
                    minX = minX, minY = 0.1f, maxX = maxX, maxY = 0.42f,
                    minWidth = 0.20f, minHeight = 0.08f,
                )
                assertValidRect(out, minX, 0.1f, maxX, 0.42f)
                assertEquals(minX, out[0], 0f)
                assertTrue("width ${out[2] - out[0]} should be ~span", out[2] - out[0] >= span - 1e-5f)
            }
            k++
        }
        assertTrue("expected at least one float-rounded boundary case", foundRoundedCase)
    }

    @Test
    fun visibleRegionSmallerThanMinimumUsesWholeVisibleSpan() {
        val out = RoiGeometry.clampToBounds(
            left = 0.1f, top = 0.2f, right = 0.6f, bottom = 0.5f,
            minX = 0.4f, minY = 0.1f, maxX = 0.45f, maxY = 0.14f,
            minWidth = 0.20f, minHeight = 0.08f,
        )
        assertValidRect(out, 0.4f, 0.1f, 0.45f, 0.14f)
        assertEquals(0.4f, out[0], 1e-6f)
        assertEquals(0.1f, out[1], 1e-6f)
        assertEquals(0.45f, out[2], 1e-5f)
        assertEquals(0.14f, out[3], 1e-5f)
    }

    @Test
    fun degenerateZeroSpanDoesNotThrow() {
        val out = RoiGeometry.clampToBounds(
            left = 0.1f, top = 0.2f, right = 0.6f, bottom = 0.5f,
            minX = 0.3f, minY = 0.3f, maxX = 0.3f, maxY = 0.3f,
            minWidth = 0.20f, minHeight = 0.08f,
        )
        assertValidRect(out, 0.3f, 0.3f, 0.3f, 0.3f)
        assertEquals(0.3f, out[0], 0f)
        assertEquals(0.3f, out[2], 0f)
    }

    @Test
    fun oversizedRoiShrinksInsideSafeBoundsStartingAtLowerEdge() {
        val out = RoiGeometry.clampToBounds(
            left = -0.5f, top = -0.2f, right = 1.5f, bottom = 1.2f,
            minX = 0.1f, minY = 0.05f, maxX = 0.9f, maxY = 0.55f,
            minWidth = 0.20f, minHeight = 0.08f,
        )
        assertValidRect(out, 0.1f, 0.05f, 0.9f, 0.55f)
        assertEquals(0.1f, out[0], 0f)
        assertEquals(0.05f, out[1], 0f)
        assertEquals(0.9f, out[2], 1e-6f)
        assertEquals(0.55f, out[3], 1e-6f)
    }

    @Test
    fun smallRoiGrowsToMinimumSizeAndStaysInsideBounds() {
        val out = RoiGeometry.clampToBounds(
            left = 0.88f, top = 0.50f, right = 0.90f, bottom = 0.52f,
            minX = 0.05f, minY = 0.05f, maxX = 0.95f, maxY = 0.55f,
            minWidth = 0.20f, minHeight = 0.08f,
        )
        assertValidRect(out, 0.05f, 0.05f, 0.95f, 0.55f)
        assertTrue(out[2] - out[0] >= 0.20f - 1e-5f)
        assertTrue(out[3] - out[1] >= 0.08f - 1e-5f)
        assertTrue(out[2] <= 0.95f)
        assertTrue(out[3] <= 0.55f)
    }

    @Test
    fun fuzzRandomRectsNeverThrowAndStayValid() {
        val rnd = Random(20261227)
        repeat(50_000) {
            val minX = rnd.nextFloat() * 0.6f
            val minY = rnd.nextFloat() * 0.6f
            val maxX = minX + rnd.nextFloat() * (1f - minX)
            val maxY = minY + rnd.nextFloat() * (1f - minY)
            val left = -0.2f + rnd.nextFloat() * 1.4f
            val top = -0.2f + rnd.nextFloat() * 1.4f
            val right = left + rnd.nextFloat() * 1.2f
            val bottom = top + rnd.nextFloat() * 1.2f
            val out = RoiGeometry.clampToBounds(
                left, top, right, bottom,
                minX, minY, maxX, maxY,
                minWidth = 0.20f, minHeight = 0.08f,
            )
            assertValidRect(out, minX, minY, maxX, maxY)
            val spanX = maxX - minX
            val spanY = maxY - minY
            val expectW = (right - left).coerceIn(min(0.20f, spanX), spanX)
            val expectH = (bottom - top).coerceIn(min(0.08f, spanY), spanY)
            assertTrue("width ${out[2] - out[0]} expected ~$expectW", out[2] - out[0] >= expectW - 1e-5f)
            assertTrue("height ${out[3] - out[1]} expected ~$expectH", out[3] - out[1] >= expectH - 1e-5f)
        }
    }

    @Test
    fun translateWithinBoundsNeverThrowsEvenWhenRectWiderThanSpan() {
        val out = RoiGeometry.translateWithinBounds(
            left = 0.1f, top = 0.1f, width = 0.9f, height = 0.5f,
            dx = 5f, dy = -3f,
            minX = 0.2f, minY = 0.2f, maxX = 0.5f, maxY = 0.4f,
        )
        assertValidRect(out, 0.2f, 0.2f, 0.5f, 0.4f)
        assertEquals(0.2f, out[0], 0f)
        assertEquals(0.2f, out[1], 0f)
    }

    @Test
    fun clampRangeStartPinsToLowerWhenUpperIsBelowItInsteadOfThrowing() {
        assertEquals(0.6f, RoiGeometry.clampRangeStart(0.5f, 0.6f, 0.5f), 0f)
        assertEquals(0.6f, RoiGeometry.clampRangeStart(0.9f, 0.6f, 0.5f), 0f)
        assertEquals(0.65f, RoiGeometry.clampRangeStart(0.65f, 0.6f, 0.7f), 0f)
    }
}
