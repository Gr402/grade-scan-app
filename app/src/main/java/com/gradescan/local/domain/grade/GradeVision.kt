package com.gradescan.local.domain.grade

import kotlin.math.max
import kotlin.math.min

data class GradeVisionConfig(
    val multiMinProbability: Float = 0.52f,
    val multiMinMargin: Float = 0.16f,
    val singleMinProbability: Float = 0.90f,
    val singleMinMargin: Float = 0.38f,
)

/**
 * Pure local grade vision: shared-ROI red mask -> glyph clusters -> short horizontal chains ->
 * local digit classifier -> 0..100 candidate hypotheses. It never writes a grade.
 *
 * ROI red detection is not OCR: only isolated/adjacent digit-like red glyphs
 * are classified; 4+ glyph chains are localised but never proposed as a score.
 */
class GradeVision(
    private val classifier: DigitClassifier,
    private val config: GradeVisionConfig = GradeVisionConfig(),
    private val redConfig: RedInkConfig = RedInkConfig(),
) {
    private val detector = RedInkDetector(redConfig)

    fun analyze(
        pixels: IntArray,
        width: Int,
        height: Int,
        roiNorm: FloatArray? = null,
        frameSeq: Long = 0,
        atMonoMs: Long = 0,
        atUtcMs: Long = 0,
        debugFrameId: String? = null,
    ): GradeFrameObservation {
        val started = System.nanoTime()
        val (mask, comps) = detector.detect(pixels, width, height)
        val labels = detector.labelsFromLastDetection()
        val glyphs = detector.locateGlyphs(mask, comps, labels)
        val regions = if (glyphs.isEmpty()) emptyList() else buildRegions(glyphs, mask, labels, roiNorm)
        val elapsed = (System.nanoTime() - started) / 1_000_000L
        return GradeFrameObservation(
            frameSeq = frameSeq, atMonoMs = atMonoMs, atUtcMs = atUtcMs, latencyMs = elapsed,
            frameWidth = width, frameHeight = height,
            workingWidth = mask.width, workingHeight = mask.height,
            redInkPixels = mask.redPixels, glyphCount = glyphs.size,
            regions = regions, modelVersionId = GRADE_MODEL_VERSION_ID, debugFrameId = debugFrameId,
        )
    }

    private fun buildRegions(
        glyphs: List<RedGlyph>,
        mask: RedMask,
        labels: IntArray,
        roiNorm: FloatArray?,
    ): List<GradeRegion> {
        val n = glyphs.size
        val parent = IntArray(n) { it }
        fun root(a: Int): Int {
            var x = a
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (adjacent(glyphs[i], glyphs[j])) {
                    val ra = root(i); val rb = root(j)
                    if (ra != rb) parent[rb] = ra
                }
            }
        }
        val chains = LinkedHashMap<Int, MutableList<RedGlyph>>()
        for (i in 0 until n) chains.getOrPut(root(i)) { ArrayList() }.add(glyphs[i])
        val regions = ArrayList<GradeRegion>()
        for ((_, chain) in chains) {
            chain.sortBy { it.left }
            val box = chainBox(chain, mask.width, mask.height)
            val count = chain.size
            when {
                count > 3 -> regions.add(
                    GradeRegion(box, count, reason = GradeRegionReason.TOO_MANY_GLYPHS)
                )
                count == 1 -> classifySingle(chain[0], box, mask, labels, roiNorm)?.let { regions.add(it) }
                else -> classifyChain(chain, box, mask, labels, count, roiNorm)?.let { regions.add(it) }
            }
        }
        return regions
    }

    private fun adjacent(a: RedGlyph, b: RedGlyph): Boolean {
        val first = if (a.left <= b.left) a else b
        val second = if (a.left <= b.left) b else a
        val avgH = (first.height + second.height) / 2f
        val maxH = max(first.height, second.height).toFloat()
        val minH = min(first.height, second.height).toFloat()
        val gap = second.left - first.right
        if (gap > avgH * redConfig.maxGlyphGapFraction) return false
        if (gap < -0.20f * min(first.width, second.width)) return false
        val heightRatio = minH / maxH
        if (heightRatio < redConfig.minHeightRatio) return false
        val overlap = min(first.bottom, second.bottom) - max(first.top, second.top) + 1
        if (overlap <= 0 || overlap / minH < redConfig.minVerticalOverlapRatio) return false
        val centerDelta = kotlin.math.abs(centerY(first) - centerY(second))
        if (centerDelta > redConfig.maxCenterYDeltaFraction * maxH) return false
        return true
    }

    private fun centerY(g: RedGlyph): Float = (g.top + g.bottom) / 2f

    private fun chainBox(chain: List<RedGlyph>, w: Int, h: Int): NormBox =
        NormBox(
            left = chain.minOf { it.left }.toFloat() / w,
            top = chain.minOf { it.top }.toFloat() / h,
            right = (chain.maxOf { it.right } + 1).toFloat() / w,
            bottom = (chain.maxOf { it.bottom } + 1).toFloat() / h,
        )

    private fun classifySingle(
        glyph: RedGlyph, box: NormBox, mask: RedMask, labels: IntArray, roi: FloatArray?,
    ): GradeRegion? {
        val pred = predict(glyph, mask, labels)
        if (pred.probability < config.singleMinProbability || pred.margin < config.singleMinMargin) {
            // Localized but rejected: keep the classifier's guess/probability in a null-value region
            // so stage-by-stage diagnostics (red mask -> glyph -> classifier/threshold) can tell
            // "classified wrong" apart from "never localized". It is never a candidate suggestion:
            // `candidates` requires a non-null value and `unresolvedRegions` only counts 2..3 glyphs.
            return GradeRegion(
                box = box, glyphCount = 1, digits = listOf(pred.digit),
                digitConfidences = listOf(pred.probability), reason = GradeRegionReason.LOW_CONFIDENCE,
            )
        }
        val conf = pred.probability
        val score = conf * 0.90f * positionPrior(box, roi)
        return GradeRegion(
            box = box, glyphCount = 1, value = pred.digit, confidence = conf,
            digits = listOf(pred.digit), digitConfidences = listOf(conf), rankScore = score,
        )
    }

    private fun classifyChain(
        chain: List<RedGlyph>, box: NormBox, mask: RedMask, labels: IntArray, count: Int, roi: FloatArray?,
    ): GradeRegion? {
        val preds = chain.map { predict(it, mask, labels) }
        val digits = preds.map { it.digit }
        val confs = preds.map { it.probability }
        val minConf = confs.minOrNull() ?: return null
        val minMargin = preds.minOf { it.margin }
        val weak = minConf < config.multiMinProbability || minMargin < config.multiMinMargin
        if (count == 2) {
            if (digits[0] == 0) {
                return GradeRegion(box, 2, digits = digits, digitConfidences = confs,
                    reason = if (weak) GradeRegionReason.LOW_CONFIDENCE else GradeRegionReason.INVALID_LEADING_ZERO)
            }
            if (weak) {
                return GradeRegion(box, 2, digits = digits, digitConfidences = confs, reason = GradeRegionReason.LOW_CONFIDENCE)
            }
            val value = digits[0] * 10 + digits[1]
            return GradeRegion(
                box = box, glyphCount = 2, value = value, confidence = minConf, reason = GradeRegionReason.ACCEPTED,
                digits = digits, digitConfidences = confs, rankScore = minConf * 1.04f * positionPrior(box, roi),
            )
        }
        // The only valid three-digit grade is exactly 100.
        if (digits == listOf(1, 0, 0)) {
            if (weak) {
                return GradeRegion(box, count, digits = digits, digitConfidences = confs, reason = GradeRegionReason.LOW_CONFIDENCE)
            }
            return GradeRegion(
                box = box, glyphCount = count, value = 100, confidence = minConf, reason = GradeRegionReason.ACCEPTED,
                digits = digits, digitConfidences = confs, rankScore = minConf * 1.10f * positionPrior(box, roi),
            )
        }
        return GradeRegion(box, count, digits = digits, digitConfidences = confs,
            reason = if (weak) GradeRegionReason.LOW_CONFIDENCE else GradeRegionReason.INVALID_3_DIGIT_FORMAT)
    }

    private fun predict(glyph: RedGlyph, mask: RedMask, labels: IntArray): DigitPrediction {
        val gm = detector.glyphMask(glyph, mask, labels)
        val input = GlyphNormalizer.normalize(gm, glyph.width, glyph.height)
        return classifier.classify(input)
    }

    /**
     * Intentionally weak: a small ranking bonus near the upper-right/top header region. Off-position
     * scores are still accepted and shown; this is never a filter or a hard second ROI.
     */
    private fun positionPrior(box: NormBox, roi: FloatArray?): Float {
        var prior = 1.0f
        val cx = box.centerX
        val cy = box.centerY
        if (roi != null && roi.size >= 4) {
            val roiCenter = (roi[0] + roi[2]) / 2f
            if (cx > roiCenter) prior += 0.035f
            if (cy < roi[3] + 0.10f) prior += 0.025f
        }
        if (cx > 0.5f) prior += 0.015f
        if (cy < 0.5f) prior += 0.015f
        return min(prior, 1.08f)
    }
}
