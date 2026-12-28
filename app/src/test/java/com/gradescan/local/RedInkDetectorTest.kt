package com.gradescan.local

import com.gradescan.local.domain.grade.RedInkConfig
import com.gradescan.local.domain.grade.RedInkDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.max

class RedInkDetectorTest {
    private val detector = RedInkDetector(RedInkConfig())

    @Test fun acceptsDifferentRedPensAcrossBrightnessAndWarmRoseShades() {
        val reds = listOf(
            Triple(224, 36, 48), Triple(190, 28, 60), Triple(142, 24, 34), Triple(90, 18, 24),
            Triple(222, 64, 86), Triple(226, 78, 42), Triple(180, 48, 38), Triple(196, 34, 76),
            Triple(255, 130, 130), Triple(255, 140, 170), Triple(120, 42, 50),
        )
        for ((r, g, b) in reds) assertTrue("expected red for ($r,$g,$b)", detector.isRed(r, g, b))
    }

    @Test fun rejectsNonRedInkPaperShadowsOrangeBrownMagentaAndPurple() {
        val notRed = listOf(
            Triple(255, 140, 30), // orange
            Triple(230, 130, 20),
            Triple(120, 70, 40), // brown-ish shadow
            Triple(220, 50, 180), // magenta
            Triple(180, 70, 200), // purple
            Triple(40, 80, 200), // blue ink
            Triple(20, 22, 30), // black ink
            Triple(247, 247, 242), // white paper
            Triple(128, 128, 128), // neutral grey
            Triple(255, 220, 225), // very pale pink paper tint (low saturation)
            Triple(50, 12, 14), // too dark
        )
        for ((r, g, b) in notRed) assertFalse("unexpected red for ($r,$g,$b)", detector.isRed(r, g, b))
    }

    @Test fun fullFrameColorNegativeProducesNoRedMaskOrGlyphs() {
        val w = 320
        val h = 240
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                x in 40..130 && y in 60..140 -> 0xFF1E4C96.toInt() // blue strokes
                x in 180..260 && y in 80..150 -> 0xFF202020.toInt() // dark grey strokes
                else -> 0xFFF4F1E8.toInt()
            }
        }
        val (mask, comps) = detector.detect(px, w, h)
        assertEquals(0, mask.redPixels)
        assertEquals(0, comps.size)
        assertTrue(detector.locateGlyphs(mask, comps, detector.labelsFromLastDetection()).isEmpty())
    }

    @Test fun redSpecksAnywhereInTheWholeFrameArePooledToWorkingMaskWithoutASecondRoi() {
        val w = 960
        val h = 1280
        val px = IntArray(w * h) { 0xFFF3F0E8.toInt() }
        // Far outside the default identity ROI, near lower-left corner.
        for (y in 1080 until 1086) for (x in 77 until 84) px[y * w + x] = 0xFFD92E3C.toInt()
        val (mask, comps) = detector.detect(px, w, h)
        assertEquals(ceil(w / 2.0).toInt(), mask.width)
        assertEquals(ceil(h / 2.0).toInt(), mask.height)
        assertTrue(mask.redPixels in 8..20)
        assertTrue(comps.isNotEmpty())
        // Too small to be a plausible glyph/score, but the red mask proves full-frame search.
        assertTrue(detector.locateGlyphs(mask, comps, detector.labelsFromLastDetection()).isEmpty())
    }
}
