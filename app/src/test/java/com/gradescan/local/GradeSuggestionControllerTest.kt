package com.gradescan.local

import com.gradescan.local.domain.grade.GradeConfidenceLevel
import com.gradescan.local.domain.grade.GradeFrameObservation
import com.gradescan.local.domain.grade.GradeRegion
import com.gradescan.local.domain.grade.GradeRegionReason
import com.gradescan.local.domain.grade.GradeSuggestionConfig
import com.gradescan.local.domain.grade.GradeSuggestionController
import com.gradescan.local.domain.grade.GradeSuggestionMode
import com.gradescan.local.domain.grade.NormBox
import com.gradescan.local.domain.model.DecisionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GradeSuggestionControllerTest {
    private val topRight = NormBox(0.70f, 0.12f, 0.85f, 0.21f)
    private val lowerLeft = NormBox(0.16f, 0.72f, 0.32f, 0.81f)

    private fun region(
        value: Int?, box: NormBox = topRight, confidence: Float = 0.95f,
        score: Float = confidence, glyphs: Int = 2,
        reason: GradeRegionReason = if (value == null) GradeRegionReason.LOW_CONFIDENCE else GradeRegionReason.ACCEPTED,
    ) = GradeRegion(
        box = box, glyphCount = glyphs, value = value, confidence = value?.let { confidence },
        reason = reason, digits = emptyList(), digitConfidences = emptyList(), rankScore = score,
    )

    private fun frame(
        mono: Long, regions: List<GradeRegion>, red: Int = 42, glyphs: Int = 2,
    ) = GradeFrameObservation(
        frameSeq = mono / 320, atMonoMs = mono, atUtcMs = mono, latencyMs = 18,
        frameWidth = 960, frameHeight = 1280, workingWidth = 480, workingHeight = 640,
        redInkPixels = red, glyphCount = glyphs, regions = regions,
        modelVersionId = "grade-digits-mlp-v1",
    )

    private fun activated(): GradeSuggestionController {
        val c = GradeSuggestionController(GradeSuggestionConfig())
        c.onActivated("ws-A", 7, DecisionSource.AUTO, 1000)
        return c
    }

    @Test fun oneFrameOnlyReadsAndNeverEmitsSuggestion() {
        val c = activated()
        val snap = c.onRecognitionFrame(frame(1100, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READING, snap.mode)
        assertTrue(snap.working)
        assertTrue(snap.suggestions.isEmpty())
    }

    @Test fun twoConsistentFramesEmitOneRelativeConfidenceSuggestion() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85))))
        val snap = c.onRecognitionFrame(frame(1420, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READY, snap.mode)
        assertEquals(1, snap.suggestions.size)
        val s = snap.suggestions[0]
        assertEquals(85, s.value)
        assertEquals(2, s.stableFrames)
        assertEquals(GradeConfidenceLevel.MEDIUM, s.level)
        assertEquals("grade-digits-mlp-v1", s.modelVersionId)
    }

    @Test fun threeStableFramesWithHighScoreBecomeHighButLowScoreStaysWeak() {
        val high = activated()
        repeat(3) { i -> high.onRecognitionFrame(frame(1100L + i * 320, listOf(region(91, confidence = .93f)))) }
        assertEquals(GradeConfidenceLevel.HIGH, high.snapshot().suggestions.single().level)

        val low = activated()
        repeat(4) { i -> low.onRecognitionFrame(frame(1100L + i * 320, listOf(region(74, confidence = .56f)))) }
        val weak = low.snapshot()
        assertEquals(GradeSuggestionMode.READY, weak.mode)
        assertEquals(GradeConfidenceLevel.LOW, weak.suggestions.single().level)
        assertEquals(74, weak.suggestions.single().value)
    }

    @Test fun severalDistinctStableCandidatesAreAllShownWithoutChoosingOne() {
        val c = activated()
        val regions = listOf(region(85, topRight, .91f, .96f), region(92, lowerLeft, .88f, .91f))
        c.onRecognitionFrame(frame(1100, regions))
        val snap = c.onRecognitionFrame(frame(1420, regions))
        assertEquals(GradeSuggestionMode.MULTIPLE, snap.mode)
        assertEquals(listOf(85, 92), snap.suggestions.map { it.value })
        assertEquals(listOf(1, 2), snap.suggestions.map { it.rank })
    }

    @Test fun oneRecognizedValuePlusUnresolvedRedRegionIsUncertainNotALoneSuggestion() {
        val c = activated()
        val regions = listOf(
            region(85), region(null, lowerLeft, glyphs = 2, reason = GradeRegionReason.INVALID_3_DIGIT_FORMAT),
        )
        c.onRecognitionFrame(frame(1100, regions))
        val snap = c.onRecognitionFrame(frame(1420, regions))
        assertEquals(GradeSuggestionMode.UNCERTAIN, snap.mode)
        assertTrue(snap.suggestions.isEmpty())
    }

    @Test fun flickeringValuesDoNotStabilizeAndTooManyStableValuesFallBackToUncertain() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85))))
        var snap = c.onRecognitionFrame(frame(1420, listOf(region(86))))
        assertTrue(snap.suggestions.isEmpty())
        snap = c.onRecognitionFrame(frame(1740, listOf(region(85))))
        // 2/3 is consistent enough for the same value but still only two leading votes are stable.
        assertEquals(85, snap.suggestions.single().value)

        val many = activated()
        val boxes = listOf(
            topRight,
            NormBox(0.1f, 0.7f, 0.25f, 0.79f), NormBox(0.4f, 0.7f, 0.55f, 0.79f),
            NormBox(0.7f, 0.7f, 0.85f, 0.79f),
        )
        val regions = listOf(81, 82, 83, 84).mapIndexed { i, v -> region(v, boxes[i]) }
        many.onRecognitionFrame(frame(1100, regions))
        val tooMany = many.onRecognitionFrame(frame(1420, regions))
        assertEquals(GradeSuggestionMode.UNCERTAIN, tooMany.mode)
        assertTrue(tooMany.suggestions.isEmpty())
    }

    @Test fun sharedRoiHeaderDepartureKeepsGradeWindowOpenForJustConfirmedStudent() {
        val c = activated()
        val first = c.onRecognitionFrame(frame(1100, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READING, first.mode)
        // Identity OCR stops seeing the header because the teacher moved the SAME ROI to the score.
        val departed = c.onHeaderDeparted()
        assertTrue(c.isGateOpen)
        assertTrue(departed.suggestions.isEmpty())
        val ready = c.onRecognitionFrame(frame(1420, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READY, ready.mode)
        assertEquals(85, c.snapshot().suggestions.single().value)
    }

    @Test fun sharedRoiWindowExpiryLatchesStableValueAndDropsNewFrames() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85))))
        c.onRecognitionFrame(frame(1420, listOf(region(85))))
        c.onHeaderDeparted()
        // Default window 8000ms after last identity support at 1000ms -> expires after 9000ms.
        val latched = c.onTime(9001)
        assertFalse(c.isGateOpen)
        assertEquals(GradeSuggestionMode.READY, latched.mode)
        assertEquals(85, latched.suggestions.single().value)
        // A red result captured outside the window cannot replace or extend the latched value.
        val late = c.onRecognitionFrame(frame(9300, listOf(region(66))))
        assertEquals(latched, late)
        assertEquals(85, c.snapshot().suggestions.single().value)
    }

    @Test fun expiryWithoutStableVerdictIsExpiredAndLeavesNothingToTap() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85)))) // only one hit, not stable yet
        c.onHeaderDeparted()
        val expired = c.onTime(9001)
        assertEquals(GradeSuggestionMode.EXPIRED, expired.mode)
        assertTrue(expired.suggestions.isEmpty())
        assertTrue(c.onRecognitionFrame(frame(9300, listOf(region(85)))).suggestions.isEmpty())
        assertEquals(GradeSuggestionMode.EXPIRED, c.snapshot().mode)
    }

    @Test fun lateFrameOutsideWindowTriggersLatchWithoutBeingIngested() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85))))
        c.onRecognitionFrame(frame(1420, listOf(region(85))))
        c.onHeaderDeparted()
        val late = c.onRecognitionFrame(frame(9100, listOf(region(66))))
        assertFalse(c.isGateOpen)
        assertEquals(GradeSuggestionMode.READY, late.mode)
        assertEquals(85, late.suggestions.single().value)
    }

    @Test fun supportingIdentityObservationRefreshesBoundedCaptureWindow() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85))))
        val same = c.onIdentitySupports("ws-A", 5000) // refreshes lease until 13000
        assertEquals(GradeSuggestionMode.READING, same.mode)
        c.onHeaderDeparted()
        assertEquals(GradeSuggestionMode.READING, c.onRecognitionFrame(frame(12000, listOf(region(85)))).mode)
        val ready = c.onRecognitionFrame(frame(12320, listOf(region(85))))
        assertEquals(GradeSuggestionMode.READY, ready.mode)
        assertEquals(85, ready.suggestions.single().value)
        assertEquals(GradeSuggestionMode.READY, c.onTime(12900).mode)
        val expired = c.onTime(13001)
        assertFalse(c.isGateOpen)
        assertEquals(GradeSuggestionMode.READY, expired.mode) // stable value remains latched
        assertEquals(85, expired.suggestions.single().value)
    }

    @Test fun unsupportedNewHeaderRetractsOldWorkspaceSuggestionsAndReopensCleanly() {
        val c = activated()
        repeat(2) { i -> c.onRecognitionFrame(frame(1100L + i * 320, listOf(region(85)))) }
        assertEquals(85, c.snapshot().suggestions.single().value)
        val retract = c.onIdentityUnsupportedHeader()
        assertEquals(GradeSuggestionMode.BLOCKED, retract.mode)
        assertTrue(retract.suggestions.isEmpty())
        assertFalse(c.isGateOpen)
        assertTrue(c.onRecognitionFrame(frame(2000, listOf(region(92)))).suggestions.isEmpty())
        // Same active student is reliably re-observed: previous value is not quoted again.
        val reopened = c.onIdentitySupports("ws-A", 2400)
        assertEquals(GradeSuggestionMode.IDLE, reopened.mode)
        assertTrue(c.isGateOpen)
        assertTrue(c.onRecognitionFrame(frame(2500, listOf(region(92)))).suggestions.isEmpty())
        val next = c.onRecognitionFrame(frame(2820, listOf(region(92))))
        assertEquals(92, next.suggestions.single().value)
    }

    @Test fun newWorkspaceActivationCannotInheritOldBindingOrValue() {
        val c = activated()
        repeat(2) { i -> c.onRecognitionFrame(frame(1100L + i * 320, listOf(region(85)))) }
        c.onActivated("ws-B", 8, DecisionSource.AUTO, 3000)
        assertTrue(c.snapshot().suggestions.isEmpty())
        assertEquals("ws-B", c.currentBindingWorkspaceId)
        assertEquals(8L, c.boundGeneration)
        // Old-track pre-activation capture is ignored even if geometry/value are identical.
        assertTrue(c.onRecognitionFrame(frame(2900, listOf(region(85)))).suggestions.isEmpty())
        // And a new binding cannot expose the prior value after one frame.
        val reading = c.onRecognitionFrame(frame(3100, listOf(region(85))))
        assertTrue(reading.suggestions.isEmpty())
        assertEquals(85, c.onRecognitionFrame(frame(3420, listOf(region(85)))).suggestions.single().value)
        c.onIdentitySupports("ws-A", 3600) // stale workspace callback is ignored
        assertEquals("ws-B", c.currentBindingWorkspaceId)
    }

    @Test fun manualKeypadInputRejectsAndMutesSuggestionsForEpisode() {
        val c = activated()
        repeat(2) { i -> c.onRecognitionFrame(frame(1100L + i * 320, listOf(region(85)))) }
        val muted = c.onManualInput()
        assertEquals(GradeSuggestionMode.MUTED, muted.mode)
        assertTrue(muted.suggestions.isEmpty())
        repeat(4) { i -> c.onRecognitionFrame(frame(1000, listOf(region(66)))) }
        assertEquals(GradeSuggestionMode.MUTED, c.snapshot().mode)
        assertTrue(c.snapshot().suggestions.isEmpty())
    }

    @Test fun acceptingSuggestionMutesButStaysOpenUntilFreshEpisode() {
        val c = activated()
        repeat(2) { i -> c.onRecognitionFrame(frame(1100L + i * 320, listOf(region(85)))) }
        val accepted = c.onAccepted()
        assertEquals(GradeSuggestionMode.MUTED, accepted.mode)
        assertTrue(accepted.suggestions.isEmpty())
        c.onIdentitySupports("ws-A", 2000) // still the same active episode/gate stays open
        assertTrue(c.onRecognitionFrame(frame(2100, listOf(region(85)))).suggestions.isEmpty())
        // Departure + capture-window expiry ends this episode; re-entry is a fresh observation
        // episode for the same student and may recommend again.
        c.onHeaderDeparted()
        c.onTime(10001)
        c.onIdentitySupports("ws-A", 11000)
        assertTrue(c.onRecognitionFrame(frame(11100, listOf(region(85)))).suggestions.isEmpty())
        assertEquals(85, c.onRecognitionFrame(frame(11420, listOf(region(85)))).suggestions.single().value)
    }

    @Test fun cameraStopRestoreAndFreshSupportGate() {
        val c = GradeSuggestionController()
        c.onRestored("ws-A", 3, DecisionSource.AUTO, 500)
        assertFalse(c.isGateOpen)
        assertTrue(c.onRecognitionFrame(frame(600, listOf(region(88)))).suggestions.isEmpty())
        c.onIdentitySupports("ws-A", 700)
        c.onRecognitionFrame(frame(800, listOf(region(88))))
        assertTrue(c.onRecognitionFrame(frame(1120, listOf(region(88)))).suggestions.isNotEmpty())
        val stopped = c.onCameraStopped()
        assertTrue(stopped.suggestions.isEmpty())
        assertFalse(c.isGateOpen)
        assertTrue(c.onRecognitionFrame(frame(1200, listOf(region(88)))).suggestions.isEmpty())
    }

    @Test fun tracksExpireWhenRedInkDisappears() {
        val c = activated()
        c.onRecognitionFrame(frame(1100, listOf(region(85))))
        val vanished = c.onRecognitionFrame(frame(1500, emptyList(), red = 0, glyphs = 0))
        assertEquals(GradeSuggestionMode.READING, vanished.mode) // within short evidence TTL, no value yet
        val later = c.onRecognitionFrame(frame(4300, emptyList(), red = 0, glyphs = 0))
        assertEquals(GradeSuggestionMode.IDLE, later.mode)
        assertTrue(later.suggestions.isEmpty())
    }

    @Test fun disjointRedMarksDoNotShareATrackAndSameValueIsDedupedFromMultiplePositions() {
        val c = activated()
        val both85 = listOf(region(85, topRight, .93f, .98f), region(85, lowerLeft, .93f, .98f))
        c.onRecognitionFrame(frame(1100, both85))
        val snap = c.onRecognitionFrame(frame(1420, both85))
        assertEquals(GradeSuggestionMode.READY, snap.mode)
        assertEquals(85, snap.suggestions.single().value)
        // A different value at the other position needs re-stabilisation (it cannot instantly
        // rewrite a track's earlier votes), then both distinct stable values are exposed.
        var other = c.snapshot()
        for (i in 1..4) {
            other = c.onRecognitionFrame(
                frame(1740L + i * 320, listOf(region(85, topRight, .93f, .98f), region(86, lowerLeft, .93f, .98f)))
            )
        }
        assertEquals(GradeSuggestionMode.MULTIPLE, other.mode)
        assertEquals(setOf(85, 86), other.suggestions.map { it.value }.toSet())
    }
}
