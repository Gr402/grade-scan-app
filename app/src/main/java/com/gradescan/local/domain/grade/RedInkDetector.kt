package com.gradescan.local.domain.grade

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class RedMask(
    val width: Int,
    val height: Int,
    val bits: ByteArray,
    val redPixels: Int,
)

internal data class RedComponent(
    val label: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val area: Int,
) {
    val width: Int get() = right - left + 1
    val height: Int get() = bottom - top + 1
}

/** A glyph-like cluster of one or more stacked red components (e.g. the two strokes of a 5). */
internal data class RedGlyph(
    val id: Int,
    val labels: IntArray,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val area: Int,
) {
    val width: Int get() = right - left + 1
    val height: Int get() = bottom - top + 1
}

/**
 * Red ink extraction on the pixels of the shared ROI crop (no second ROI, no full-screen scan).
 *
 * Every ROI pixel is colour-tested (red hue / saturation / dominance, tolerant of pen shade and
 * brightness), OR-pooled into a <=480 px wide working mask, small-gap closed, and labelled.
 * The same normalized rectangle is used for identity OCR and red grade OCR.
 */
internal class RedInkDetector(private val config: RedInkConfig = RedInkConfig()) {

    fun detect(pixels: IntArray, width: Int, height: Int): Pair<RedMask, List<RedComponent>> {
        require(width > 0 && height > 0 && pixels.size >= width * height) { "invalid frame pixels" }
        val step = max(1, ceil(width.toFloat() / config.workingMaxWidth).toInt())
        val ww = (width + step - 1) / step
        val wh = (height + step - 1) / step
        var bits = ByteArray(ww * wh)
        var redCount = 0
        for (wy in 0 until wh) {
            val y0 = wy * step
            val yEnd = min(height, y0 + step)
            for (wx in 0 until ww) {
                val x0 = wx * step
                val xEnd = min(width, x0 + step)
                var found = false
                loop@ for (y in y0 until yEnd) {
                    val row = y * width
                    for (x in x0 until xEnd) {
                        val p = pixels[row + x]
                        val r = (p ushr 16) and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = p and 0xFF
                        if (isRed(r, g, b)) {
                            found = true
                            break@loop
                        }
                    }
                }
                if (found) {
                    bits[wy * ww + wx] = 1
                    redCount++
                }
            }
        }
        if (config.closeMask && redCount > 0) {
            val dilated = morph(bits, ww, wh, dilate = true)
            bits = morph(dilated, ww, wh, dilate = false)
        }
        val (labels, comps) = labelComponents(bits, ww, wh)
        // Keep labels in a side channel by returning a tiny wrapper-free pair: the detector's
        // locateGlyphs method re-labels cheaply only if needed. See GradeVision for the call.
        lastLabels = labels
        return RedMask(ww, wh, bits, redCount) to comps
    }

    /**
     * Labels from the most recent [detect] call. The vision pipeline is single-threaded by design
     * (one red-frame executor, one frame in flight), so this avoids re-labelling 300k pixels.
     */
    private var lastLabels: IntArray = IntArray(0)

    fun labelsFromLastDetection(): IntArray = lastLabels

    fun isRed(r: Int, g: Int, b: Int): Boolean {
        if (r < config.minValue || r < g || r < b) return false
        val mx = max(r, max(g, b))
        if (mx != r) return false
        val mn = min(r, min(g, b))
        val chroma = mx - mn
        if (chroma < config.minChroma) return false
        if (chroma.toFloat() / mx < config.minSaturation) return false
        if ((r - g).toFloat() / (r + 1) < config.minDominance) return false
        if ((r - b).toFloat() / (r + 1) < config.minDominance) return false
        // max == r, so hue = 60 * (g - b) / chroma, in (-60, 60) degrees around red.
        val hue = 60f * (g - b).toFloat() / chroma
        return hue in config.hueMinDeg..config.hueMaxDeg
    }

    private fun morph(src: ByteArray, w: Int, h: Int, dilate: Boolean): ByteArray {
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                if (dilate) {
                    if (src[idx].toInt() != 0) {
                        out[idx] = 1
                        continue
                    }
                    var any = false
                    for (dy in -1..1) {
                        val yy = y + dy
                        if (yy !in 0 until h) continue
                        for (dx in -1..1) {
                            val xx = x + dx
                            if (xx in 0 until w && src[yy * w + xx].toInt() != 0) {
                                any = true
                                break
                            }
                        }
                        if (any) break
                    }
                    if (any) out[idx] = 1
                } else {
                    if (src[idx].toInt() == 0) continue
                    var all = true
                    for (dy in -1..1) {
                        val yy = y + dy
                        if (yy !in 0 until h) {
                            all = false
                            break
                        }
                        for (dx in -1..1) {
                            val xx = x + dx
                            if (xx !in 0 until w || src[yy * w + xx].toInt() == 0) {
                                all = false
                                break
                            }
                        }
                        if (!all) break
                    }
                    if (all) out[idx] = 1
                }
            }
        }
        return out
    }

    private fun labelComponents(mask: ByteArray, w: Int, h: Int): Pair<IntArray, List<RedComponent>> {
        val labels = IntArray(w * h)
        val queue = IntArray(w * h)
        val comps = ArrayList<RedComponent>()
        var next = 0
        for (start in labels.indices) {
            if (mask[start].toInt() == 0 || labels[start] != 0) continue
            next++
            var head = 0
            var tail = 0
            queue[tail++] = start
            labels[start] = next
            var left = w
            var top = h
            var right = 0
            var bottom = 0
            var area = 0
            while (head < tail) {
                val p = queue[head++]
                val px = p % w
                val py = p / w
                area++
                if (px < left) left = px
                if (px > right) right = px
                if (py < top) top = py
                if (py > bottom) bottom = py
                for (dy in -1..1) {
                    val yy = py + dy
                    if (yy !in 0 until h) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val xx = px + dx
                        if (xx !in 0 until w) continue
                        val q = yy * w + xx
                        if (mask[q].toInt() != 0 && labels[q] == 0) {
                            labels[q] = next
                            queue[tail++] = q
                        }
                    }
                }
            }
            comps.add(RedComponent(next, left, top, right, bottom, area))
        }
        return labels to comps
    }

    /**
     * Merges stacked strokes into one glyph (never horizontally merges distinct side-by-side
     * characters), then filters glyphs by size/fill/aspect. Returns glyphs sorted left-to-right.
     */
    fun locateGlyphs(
        mask: RedMask,
        comps: List<RedComponent>,
        labels: IntArray = lastLabels,
    ): List<RedGlyph> {
        val w = mask.width
        val h = mask.height
        val usable = comps.filter { c ->
            c.area >= config.minComponentArea &&
                c.width >= 2 && c.height >= 2 &&
                c.width <= w * config.maxComponentWidthFraction &&
                c.height <= h * config.maxComponentHeightFraction
        }
        if (usable.isEmpty()) return emptyList()
        val n = usable.size
        val parent = IntArray(n) { it }
        fun root(a: Int): Int {
            var x = a
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        fun union(a: Int, b: Int) {
            val ra = root(a)
            val rb = root(b)
            if (ra != rb) parent[rb] = ra
        }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (sameGlyph(usable[i], usable[j])) union(i, j)
            }
        }
        val groups = LinkedHashMap<Int, MutableList<RedComponent>>()
        for (i in 0 until n) groups.getOrPut(root(i)) { ArrayList() }.add(usable[i])
        val minH = h * config.minGlyphHeightFraction
        val maxH = h * config.maxGlyphHeightFraction
        val maxW = w * config.maxGlyphWidthFraction
        val out = ArrayList<RedGlyph>()
        for ((_, cs) in groups) {
            val left = cs.minOf { it.left }
            val top = cs.minOf { it.top }
            val right = cs.maxOf { it.right }
            val bottom = cs.maxOf { it.bottom }
            val area = cs.sumOf { it.area }
            val gw = right - left + 1
            val gh = bottom - top + 1
            if (gh < minH || gh > maxH || gw > maxW) continue
            if (gw.toFloat() / gh > config.maxGlyphAspect) continue
            val fill = area.toFloat() / (gw * gh)
            if (fill < config.minGlyphFill) continue
            out.add(RedGlyph(0, cs.map { it.label }.sorted().toIntArray(), left, top, right, bottom, area))
        }
        out.sortWith(compareBy<RedGlyph>({ it.left }, { it.top }))
        return out.mapIndexed { i, g -> g.copy(id = i) }
    }

    private fun sameGlyph(a: RedComponent, b: RedComponent): Boolean {
        val minW = min(a.width, b.width)
        val maxH = max(a.height, b.height)
        val overlapX = min(a.right, b.right) - max(a.left, b.left) + 1
        if (overlapX >= 0.55f * minW) {
            val gapY = max(a.top, b.top) - min(a.bottom, b.bottom)
            if (gapY <= max(2f, 0.14f * maxH)) return true
        }
        val small = if (a.area <= b.area) a else b
        val large = if (a.area <= b.area) b else a
        if (small.area <= large.area * 0.22f) {
            val gapX = max(a.left, b.left) - min(a.right, b.right)
            val gapY = max(a.top, b.top) - min(a.bottom, b.bottom)
            val tol = max(2f, 0.08f * maxH)
            if (gapX <= tol && gapY <= tol) return true
        }
        return false
    }

    /** Extracts only the labelled pixels of a glyph cluster from the shared working mask. */
    fun glyphMask(glyph: RedGlyph, mask: RedMask, labels: IntArray): ByteArray {
        val member = BooleanArray(glyph.labels.maxOrNull()?.plus(1) ?: 1)
        for (l in glyph.labels) member[l] = true
        val gw = glyph.width
        val gh = glyph.height
        val out = ByteArray(gw * gh)
        for (y in 0 until gh) {
            val sy = glyph.top + y
            for (x in 0 until gw) {
                val sx = glyph.left + x
                val label = labels[sy * mask.width + sx]
                if (label != 0 && label < member.size && member[label]) out[y * gw + x] = 1
            }
        }
        return out
    }
}
