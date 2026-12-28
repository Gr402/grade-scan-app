package com.gradescan.local.domain.grade

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Normalized rectangle in the upright image passed to the analyzer (shared ROI crop); 0..1. */
data class NormBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val area: Float get() = max(0f, width) * max(0f, height)

    fun iou(other: NormBox): Float {
        val ix = max(0f, min(right, other.right) - max(left, other.left))
        val iy = max(0f, min(bottom, other.bottom) - max(top, other.top))
        val inter = ix * iy
        val union = area + other.area - inter
        return if (union <= 1e-9f) 0f else inter / union
    }

    fun distanceTo(other: NormBox): Float {
        val dx = centerX - other.centerX
        val dy = centerY - other.centerY
        return sqrt(dx * dx + dy * dy)
    }
}

/** Tunable red-ink detection thresholds. Pure values keep the detector unit-testable on the JVM. */
data class RedInkConfig(
    /** The shared, user-positioned ROI crop is examined, OR-pooled to at most this working width. */
    val workingMaxWidth: Int = 480,
    val hueMinDeg: Float = -30f,
    val hueMaxDeg: Float = 20f,
    val minSaturation: Float = 0.28f,
    val minValue: Int = 55,
    val minChroma: Int = 22,
    val minDominance: Float = 0.15f,
    val closeMask: Boolean = true,
    val minComponentArea: Int = 6,
    /** Limits are relative to the ROI crop: a tight ROI can legitimately contain large digits. */
    val maxComponentWidthFraction: Float = 0.92f,
    val maxComponentHeightFraction: Float = 0.92f,
    val minGlyphHeightFraction: Float = 0.020f,
    val maxGlyphHeightFraction: Float = 0.88f,
    val maxGlyphWidthFraction: Float = 0.92f,
    val maxGlyphAspect: Float = 1.65f,
    val minGlyphFill: Float = 0.055f,
    val maxGlyphGapFraction: Float = 0.70f,
    val minHeightRatio: Float = 0.45f,
    val minVerticalOverlapRatio: Float = 0.25f,
    val maxCenterYDeltaFraction: Float = 0.38f,
)

enum class GradeRegionReason {
    ACCEPTED,
    LOW_CONFIDENCE,
    INVALID_LEADING_ZERO,
    INVALID_3_DIGIT_FORMAT,
    TOO_MANY_GLYPHS,
}

/** One localized red score candidate (or a localized but rejected/uncertain region). */
data class GradeRegion(
    val box: NormBox,
    val glyphCount: Int,
    val value: Int? = null,
    val confidence: Float? = null,
    val reason: GradeRegionReason = GradeRegionReason.ACCEPTED,
    val digits: List<Int> = emptyList(),
    val digitConfidences: List<Float> = emptyList(),
    val rankScore: Float = 0f,
)

/** Raw per-frame result from the local red-ink pipeline. It is a candidate, never a saved grade. */
data class GradeFrameObservation(
    val frameSeq: Long,
    val atMonoMs: Long,
    val atUtcMs: Long,
    val latencyMs: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val workingWidth: Int,
    val workingHeight: Int,
    val redInkPixels: Int,
    val glyphCount: Int,
    val regions: List<GradeRegion>,
    val modelVersionId: String,
    val debugFrameId: String? = null,
) {
    val candidates: List<GradeRegion> get() = regions.filter { it.value != null }
    val unresolvedRegions: List<GradeRegion>
        get() = regions.filter { it.value == null && it.glyphCount in 2..3 }
}

/** Relative UI feedback only. The score is not a calibrated probability on real pen handwriting. */
enum class GradeConfidenceLevel { HIGH, MEDIUM, LOW }

data class StableGradeSuggestion(
    val trackId: Long,
    val value: Int,
    /** Relative classifier/stability score, 0..1. Never presented as a percentage. */
    val confidence: Float,
    val level: GradeConfidenceLevel,
    val stableFrames: Int,
    val rank: Int,
    val box: NormBox,
    val modelVersionId: String,
)

enum class GradeSuggestionMode {
    IDLE,
    READING,
    READY,
    MULTIPLE,
    UNCERTAIN,
    MUTED,
    /** Identity gate closed by a new/unconfirmed header: never bind grade OCR to the old student. */
    BLOCKED,
    /** Camera/foreground stopped; volatile suggestions dropped until fresh identity support. */
    PAUSED,
    /** Shared-ROI grade capture time after the last identity support ended without a stable value. */
    EXPIRED,
    /** The 红笔推荐 switch in the camera-helper settings is OFF: nothing is proposed or filled. */
    OFF,
}

data class GradeSuggestionSnapshot(
    val mode: GradeSuggestionMode = GradeSuggestionMode.IDLE,
    val suggestions: List<StableGradeSuggestion> = emptyList(),
    val working: Boolean = false,
    val redSeen: Boolean = false,
    val message: String = "等待红笔成绩",
)

const val GRADE_MODEL_VERSION_ID = "grade-digits-mlp-v1"

/** Fixed provenance for the bundled weight artifact (verified against assets in JVM tests). */
object GradeModelMetadata {
    const val VERSION_ID = GRADE_MODEL_VERSION_ID
    const val NAME = "grade-digits-mlp-v1"
    const val VERSION = "1.0.0-synthetic"
    const val KIND = "GRADE_DIGIT_CLASSIFIER"
    const val SCOPE = "GENERAL_SYNTHETIC_BASELINE"
    const val ARTIFACT_REF = "assets/grade_digits_v1.bin"
    const val ARTIFACT_SHA256 = "a3b283364be38e89d4fd4e6be4dc353d18ec599da6cb433064d85cd4c8890e65"
    const val ARTIFACT_BYTES = 414212
    const val ARCHITECTURE = "MLP 1024-96-48-10 ReLU, pure Kotlin"
}
