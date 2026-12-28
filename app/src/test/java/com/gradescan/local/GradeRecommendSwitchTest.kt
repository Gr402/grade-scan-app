package com.gradescan.local

import com.gradescan.local.domain.grade.GradeAutoFillPolicy
import com.gradescan.local.domain.grade.GradeConfidenceLevel
import com.gradescan.local.domain.grade.GradeFrameObservation
import com.gradescan.local.domain.grade.GradeRegion
import com.gradescan.local.domain.grade.GradeRegionReason
import com.gradescan.local.domain.grade.GradeSuggestionConfig
import com.gradescan.local.domain.grade.GradeSuggestionController
import com.gradescan.local.domain.grade.GradeSuggestionMode
import com.gradescan.local.domain.grade.GradeSuggestionSnapshot
import com.gradescan.local.domain.grade.NormBox
import com.gradescan.local.domain.grade.StableGradeSuggestion
import com.gradescan.local.domain.model.DecisionSource
import com.gradescan.local.domain.model.GradeInputSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers the 2026-12-27 (round 2) camera-helper "红笔推荐" switch and auto-fill policy. */
class GradeRecommendSwitchTest {
    private val topRight = NormBox(0.70f, 0.12f, 0.85f, 0.21f)
    private val lowerLeft = NormBox(0.16f, 0.72f, 0.32f, 0.81f)

    private fun region(value: Int, box: NormBox = topRight, confidence: Float = 0.95f) = GradeRegion(
        box = box, glyphCount = 2, value = value, confidence = confidence,
        reason = GradeRegionReason.ACCEPTED, digits = emptyList(), digitConfidences = emptyList(),
        rankScore = confidence,
    )

    private fun frame(mono: Long, regions: List<GradeRegion>) = GradeFrameObservation(
        frameSeq = mono / 320, atMonoMs = mono, atUtcMs = mono, latencyMs = 18,
        frameWidth = 960, frameHeight = 1280, workingWidth = 480, workingHeight = 640,
        redInkPixels = 42, glyphCount = 2, regions = regions, modelVersionId = "grade-digits-mlp-v1",
    )

    private fun activated(workspace: String = "ws-A", generation: Long = 7): GradeSuggestionController {
        val c = GradeSuggestionController(GradeSuggestionConfig())
        c.onActivated(workspace, generation, DecisionSource.AUTO, 1000)
        return c
    }

    private fun ready(c: GradeSuggestionController, value: Int = 85): GradeSuggestionSnapshot {
        c.onRecognitionFrame(frame(1100, listOf(region(value))))
        return c.onRecognitionFrame(frame(1420, listOf(region(value))))
    }

    @Test
    fun switchOffSuppressesFramesAndClearsVisibleSuggestions() {
        val c = activated()
        assertEquals(GradeSuggestionMode.READY, ready(c).mode)
        val off = c.setRecommendationEnabled(false)
        assertEquals(GradeSuggestionMode.OFF, off.mode)
        assertTrue(off.suggestions.isEmpty())
        assertFalse(c.isRecommendationEnabled)
        // Later recognition frames must not resurrect suggestions while OFF.
        val later = c.onRecognitionFrame(frame(1740, listOf(region(85))))
        assertEquals(GradeSuggestionMode.OFF, later.mode)
        assertTrue(later.suggestions.isEmpty())
        // Time advancement also keeps the OFF snapshot.
        assertEquals(GradeSuggestionMode.OFF, c.onTime(20_000).mode)
    }

    @Test
    fun offAlsoWithdrawsMultipleCandidatesWithoutPickingOne() {
        val c = activated()
        val regions = listOf(region(85, topRight, .91f), region(92, lowerLeft, .88f))
        c.onRecognitionFrame(frame(1100, regions))
        assertEquals(GradeSuggestionMode.MULTIPLE, c.onRecognitionFrame(frame(1420, regions)).mode)
        val off = c.setRecommendationEnabled(false)
        assertEquals(GradeSuggestionMode.OFF, off.mode)
        assertTrue(off.suggestions.isEmpty())
    }

    @Test
    fun switchOnAgainResumesCleanRecognitionWhenNotMuted() {
        val c = activated()
        ready(c)
        c.setRecommendationEnabled(false)
        val on = c.setRecommendationEnabled(true)
        assertEquals(GradeSuggestionMode.IDLE, on.mode)
        assertTrue(on.suggestions.isEmpty())
        assertTrue(c.isRecommendationEnabled)
        // Tracks were reset on toggle, so the first new frame only reads, then two frames stabilize.
        val first = c.onRecognitionFrame(frame(2000, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READING, first.mode)
        val second = c.onRecognitionFrame(frame(2320, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READY, second.mode)
        assertEquals(85, second.suggestions.single().value)
    }

    @Test
    fun manualInputMuteSurvivesOffOnToggle() {
        val c = activated()
        ready(c)
        c.onManualInput()
        assertEquals(GradeSuggestionMode.MUTED, c.snapshot().mode)
        assertEquals(GradeSuggestionMode.OFF, c.setRecommendationEnabled(false).mode)
        val on = c.setRecommendationEnabled(true)
        assertEquals(GradeSuggestionMode.MUTED, on.mode)
        assertTrue(on.suggestions.isEmpty())
        // Still muted for this episode: frames do not produce a new suggestion.
        val later = c.onRecognitionFrame(frame(1740, listOf(region(85))))
        assertEquals(GradeSuggestionMode.MUTED, later.mode)
        assertTrue(later.suggestions.isEmpty())
    }

    @Test
    fun autoAcceptedMuteSurvivesOffOnToggleAndNewStudentResetsIt() {
        val c = activated()
        ready(c)
        c.onAutoAccepted()
        assertEquals(GradeSuggestionMode.MUTED, c.snapshot().mode)
        assertEquals("已自动填入红笔推荐 · 自动保存 / 仍可继续编辑", c.snapshot().message)
        c.setRecommendationEnabled(false)
        assertEquals(GradeSuggestionMode.MUTED, c.setRecommendationEnabled(true).mode)

        // New workspace activation starts a fresh episode even while the switch is ON.
        c.onActivated("ws-B", 8, DecisionSource.AUTO, 5000)
        assertEquals(GradeSuggestionMode.IDLE, c.snapshot().mode)
        c.onRecognitionFrame(frame(5100, listOf(region(73))))
        val readyB = c.onRecognitionFrame(frame(5420, listOf(region(73))))
        assertEquals(GradeSuggestionMode.READY, readyB.mode)
        assertEquals(73, readyB.suggestions.single().value)
    }

    @Test
    fun switchOffStatePersistsAcrossBindingUnbind() {
        val c = activated()
        c.setRecommendationEnabled(false)
        c.unbind()
        assertEquals(GradeSuggestionMode.OFF, c.snapshot().mode)
        c.onActivated("ws-B", 8, DecisionSource.AUTO, 5000)
        assertEquals(GradeSuggestionMode.OFF, c.snapshot().mode)
        assertTrue(c.snapshot().suggestions.isEmpty())
    }

    @Test
    fun autoFillPolicyOnlyAllowsSingleReadyWhenEnabledAndNotMuted() {
        val one = StableGradeSuggestion(
            trackId = 1, value = 85, confidence = 0.93f, level = GradeConfidenceLevel.HIGH,
            stableFrames = 3, rank = 1, box = topRight, modelVersionId = "grade-digits-mlp-v1",
        )
        val two = one.copy(trackId = 2, value = 92, rank = 2, box = lowerLeft)
        val singleReady = GradeSuggestionSnapshot(mode = GradeSuggestionMode.READY, suggestions = listOf(one))
        assertSame(one, GradeAutoFillPolicy.singleAutoFillCandidate(true, false, singleReady))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(false, false, singleReady))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, true, singleReady))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, false, singleReady.copy(mode = GradeSuggestionMode.MULTIPLE, suggestions = listOf(one, two))))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, false, GradeSuggestionSnapshot(mode = GradeSuggestionMode.READY)))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, false, singleReady.copy(mode = GradeSuggestionMode.OFF)))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, false, singleReady.copy(suggestions = listOf(one, two))))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, false, singleReady.copy(mode = GradeSuggestionMode.READING)))
        assertNull(GradeAutoFillPolicy.singleAutoFillCandidate(true, false, singleReady.copy(mode = GradeSuggestionMode.MUTED)))
    }

    @Test
    fun inputSourceHelperRecognizesBothOcrSources() {
        assertTrue(GradeInputSources.isOcr(GradeInputSources.OCR_ACCEPT))
        assertTrue(GradeInputSources.isOcr(GradeInputSources.OCR_AUTO))
        assertFalse(GradeInputSources.isOcr(GradeInputSources.MANUAL_KEYPAD))
        assertFalse(GradeInputSources.isOcr(GradeInputSources.RECOVERY))
        assertFalse(GradeInputSources.isOcr(null))
    }
}
