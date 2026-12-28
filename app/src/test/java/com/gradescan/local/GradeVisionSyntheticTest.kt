package com.gradescan.local

import com.gradescan.local.domain.grade.DigitClassifier
import com.gradescan.local.domain.grade.GradeModelMetadata
import com.gradescan.local.domain.grade.GradeVision
import com.gradescan.local.domain.grade.GradeVisionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * End-to-end regression of the SAME pure red-mask -> glyph -> classifier pipeline used on device,
 * against anonymous synthetic font-rendered PNG frames. These numbers are a synthetic feasibility
 * check only and must never be presented as real teacher handwriting accuracy.
 */
class GradeVisionSyntheticTest {
    private data class Fixture(
        val id: String, val mode: String, val pen: String, val difficulty: String,
        val expected: List<Int>, val layout: String, val centerX: Float?, val centerY: Float?,
    )

    private fun loadModel(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("grade_digits_v1.bin")!!.use { it.readBytes() }

    private fun manifest(): List<Fixture> =
        javaClass.classLoader!!.getResourceAsStream("grade-fixtures/manifest.tsv")!!
            .bufferedReader(Charsets.UTF_8).readLines().drop(1).filter { it.isNotBlank() }.map { line ->
                val p = line.split('\t')
                Fixture(
                    id = p[0], mode = p[1], pen = p[2], difficulty = p[3],
                    expected = p.getOrElse(4) { "" }.split(',').filter { it.isNotBlank() }.map { it.toInt() },
                    layout = p.getOrElse(5) { "" },
                    centerX = p.getOrNull(6)?.toFloatOrNull(),
                    centerY = p.getOrNull(7)?.toFloatOrNull(),
                )
            }

    private fun pixels(id: String): IntArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("grade-fixtures/frames/$id.png")
            ?: error("missing synthetic fixture $id")
        val img: BufferedImage = stream.use { ImageIO.read(it) }
        val w = img.width
        val h = img.height
        return IntArray(w * h).also { img.getRGB(0, 0, w, h, it, 0, w) }
    }

    @Test fun bundledModelBytesArePinnedAndShapeIsValid() {
        val bytes = loadModel()
        assertEquals(GradeModelMetadata.ARTIFACT_BYTES, bytes.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(GradeModelMetadata.ARTIFACT_SHA256, sha)
        // Constructing validates magic, version and exact tensor sizes.
        val classifier = DigitClassifier(bytes)
        val out = classifier.classify(FloatArray(1024))
        assertEquals(10, out.probabilities.size)
        assertEquals(1f, out.probabilities.sum(), 0.0001f)
    }

    @Test fun syntheticEndToEndDiagnostics() {
        val vision = GradeVision(DigitClassifier(loadModel()), GradeVisionConfig())
        val fixtures = manifest()
        assertEquals(140, fixtures.size)
        val roi = floatArrayOf(0.07f, 0.10f, 0.93f, 0.42f)
        val latencies = ArrayList<Long>()
        val roiLatencies = ArrayList<Long>()
        val modes = linkedMapOf<String, IntArray>() // [frames, expected values, found, full matches, false positives]
        val wrong = ArrayList<String>()
        var nonRedLeak = 0
        var multiBoth = 0
        var multiFrames = 0
        var positiveFrames = 0
        var localizedPositiveFrames = 0

        for (f in fixtures) {
            val fullPixels = pixels(f.id)
            // Shared-ROI production path: single-score positives are analysed ONLY inside a
            // 0.64x0.40 normalized ROI crop centred on the synthetic score. Multiple-score frames
            // stay full-frame as an engine-level multi-candidate stress check (a shared ROI can
            // only see what is inside it). Negatives run full-frame, a stricter false-positive test.
            val hasCenter = f.centerX != null && f.centerY != null
            val useRoi = f.expected.size == 1 && hasCenter
            var roiLeft = 0f; var roiTop = 0f; var roiWidth = 1f; var roiHeight = 1f
            val px: IntArray; val aw: Int; val ah: Int
            if (useRoi) {
                roiWidth = 0.64f; roiHeight = 0.40f
                roiLeft = (f.centerX!! - roiWidth / 2f).coerceIn(0f, 1f - roiWidth)
                roiTop = (f.centerY!! - roiHeight / 2f).coerceIn(0f, 1f - roiHeight)
                val l = (roiLeft * 960).toInt(); val t = (roiTop * 1280).toInt()
                aw = (roiWidth * 960).toInt(); ah = (roiHeight * 1280).toInt()
                px = IntArray(aw * ah)
                for (yy in 0 until ah) System.arraycopy(fullPixels, (t + yy) * 960 + l, px, yy * aw, aw)
            } else { px = fullPixels; aw = 960; ah = 1280 }
            val obs = vision.analyze(px, aw, ah, null, frameSeq = 1, atMonoMs = 1000, atUtcMs = 1000)
            latencies.add(obs.latencyMs)
            if (useRoi) roiLatencies.add(obs.latencyMs)
            val got = obs.candidates.sortedByDescending { it.rankScore }.map { it.value!! }
            val stat = modes.getOrPut(f.mode) { IntArray(5) }
            stat[0]++
            stat[1] += f.expected.size
            val found = f.expected.count { it in got }
            stat[2] += found
            val full = f.expected.isNotEmpty() && found == f.expected.size &&
                (f.expected.size > 1 || got.isNotEmpty()) && got.toSet().containsAll(f.expected)
            if (full) stat[3]++
            if (f.expected.isEmpty() && got.isNotEmpty()) stat[4]++
            if (f.negativeInk != null && f.negativeInk in setOf("empty", "blue_ink", "black_ink") && obs.redInkPixels > 2) nonRedLeak++
            if (f.expected.isNotEmpty() && !full) {
                wrong.add(
                    "${f.id}[${f.mode}/${f.pen}/${f.difficulty}/${f.layout}] expected=${f.expected} got=$got " +
                        "regions=" + obs.regions.joinToString("|") { r ->
                            "${r.value ?: r.reason}:${r.glyphCount}:${r.digits}:${"%.2f".format(r.confidence ?: 0f)}"
                        } + " red=${obs.redInkPixels} glyphs=${obs.glyphCount}"
                )
            }
            if (f.mode == "multiple") {
                multiFrames++
                if (f.expected.all { it in got }) multiBoth++
            }
            if (f.expected.isNotEmpty()) {
                positiveFrames++
                val localized = if (f.expected.size == 1) {
                    val cx = f.centerX
                    val cy = f.centerY
                    obs.regions.any { r ->
                        r.glyphCount == f.expected[0].toString().length && r.digits.isNotEmpty() &&
                            (cx == null || cy == null ||
                                (abs(r.box.centerX - (cx - roiLeft) / roiWidth) < 0.20f &&
                                    abs(r.box.centerY - (cy - roiTop) / roiHeight) < 0.20f))
                    }
                } else {
                    obs.regions.count { it.glyphCount == 2 && it.digits.size == 2 } >= 2
                }
                if (localized) localizedPositiveFrames++
            }
        }
        val sorted = latencies.sorted()
        fun pct(p: Double) = sorted[((sorted.size - 1) * p).roundToInt()]
        val roiSorted = roiLatencies.sorted()
        fun rpct(p: Double) = roiSorted[((roiSorted.size - 1) * p).roundToInt()]
        println("SYNTHETIC_BENCH frames=${fixtures.size} totalExpected=" + modes.values.sumOf { it[1] } +
            " found=" + modes.values.sumOf { it[2] } +
            " fullMatches=" + modes.values.sumOf { it[3] } +
            " latencyAllJvmMs p50=${pct(.5)} p95=${pct(.95)} max=${sorted.last()} mean=${"%.1f".format(sorted.average())}")
        println("ROI_ONLY n=${roiSorted.size} latencyJvmMs p50=${rpct(.5)} p95=${rpct(.95)} p99=${rpct(.99)} max=${roiSorted.last()} mean=${"%.1f".format(roiSorted.average())}")
        for ((mode, s) in modes) {
            println("MODE $mode frames=${s[0]} expected=${s[1]} found=${s[2]} fullMatches=${s[3]} falsePositiveFrames=${s[4]}")
        }
        println("MULTIPLE bothFound=$multiBoth/$multiFrames nonRedLeak=$nonRedLeak")
        println("LOCALIZATION positiveFrames=$positiveFrames localized=$localizedPositiveFrames")
        for (line in wrong.take(80)) println("MISS $line")
        val found = modes.values.sumOf { it[2] }
        val fullMatches = modes.values.sumOf { it[3] }
        val falsePositiveFrames = modes.filterKeys { it !in setOf("two", "single", "hundred", "multiple", "underline_plus_score", "check_plus_score") }
            .values.sumOf { it[4] }
        assertEquals("non-red inputs never produce red ink", 0, nonRedLeak)
        assertEquals("red checks/underlines/4-glyph text must not become grade suggestions", 0, falsePositiveFrames)
        assertEquals("two spatially distinct scores are both recognized", multiFrames, multiBoth)
        assertTrue("synthetic localization regressed: $localizedPositiveFrames/$positiveFrames", localizedPositiveFrames >= 100)
        assertTrue("synthetic expected-value recall regressed: $found", found >= 110)
        assertTrue("synthetic positive-frame accuracy regressed: $fullMatches/$positiveFrames", fullMatches >= 103)
    }

    @Test fun onlyPixelsInsideSharedRoiCanCreateSuggestion() {
        val vision = GradeVision(DigitClassifier(loadModel()), GradeVisionConfig())
        val full = pixels("syn001") // synthetic red 52 in the upper-right of the 960x1280 frame
        fun crop(l: Int, t: Int, w: Int, h: Int): IntArray {
            val out = IntArray(w * h)
            for (y in 0 until h) System.arraycopy(full, (t + y) * 960 + l, out, y * w, w)
            return out
        }
        // Shared ROI aimed at the red score: only this crop is handed to red/glyph/classifier.
        val onScore = vision.analyze(crop(500, 25, 440, 440), 440, 440, null)
        assertTrue("expected 52 inside ROI, got ${onScore.candidates.map { it.value }}", onScore.candidates.any { it.value == 52 })
        assertTrue(onScore.redInkPixels > 0)
        // Same full frame exists, but the user-positioned ROI is over a clean lower-left area:
        // red pixels outside the crop must be completely invisible to grade OCR.
        val outside = vision.analyze(crop(40, 820, 420, 380), 420, 380, null)
        assertEquals(0, outside.redInkPixels)
        assertTrue(outside.candidates.isEmpty())
        assertEquals(0, outside.glyphCount)
    }

    private val Fixture.negativeInk: String?
        get() = if (expected.isEmpty()) mode else null
}
