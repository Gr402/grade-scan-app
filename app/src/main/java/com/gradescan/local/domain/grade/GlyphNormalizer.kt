package com.gradescan.local.domain.grade

import kotlin.math.floor

/**
 * Mirrors tools/train_grade_digit_model.py normalize_mask(): tight binary glyph is scaled so
 * its longer side is 24 px, centred in a 32x32 canvas and sampled bilinearly (0..1 coverage).
 */
object GlyphNormalizer {
    const val CANVAS = 32
    const val INNER = 24f
    const val INPUT_SIZE = CANVAS * CANVAS

    fun normalize(mask: ByteArray, width: Int, height: Int): FloatArray {
        val out = FloatArray(INPUT_SIZE)
        if (width <= 0 || height <= 0 || mask.size < width * height) return out
        val scale = INNER / maxOf(width, height)
        val drawnW = width * scale
        val drawnH = height * scale
        val offX = (CANVAS - drawnW) / 2f
        val offY = (CANVAS - drawnH) / 2f
        for (ty in 0 until CANVAS) {
            for (tx in 0 until CANVAS) {
                val sx = (tx + 0.5f - offX) / scale - 0.5f
                val sy = (ty + 0.5f - offY) / scale - 0.5f
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                val fx = sx - x0
                val fy = sy - y0
                val v00 = at(mask, width, height, x0, y0)
                val v10 = at(mask, width, height, x0 + 1, y0)
                val v01 = at(mask, width, height, x0, y0 + 1)
                val v11 = at(mask, width, height, x0 + 1, y0 + 1)
                val top = v00 * (1f - fx) + v10 * fx
                val bottom = v01 * (1f - fx) + v11 * fx
                out[ty * CANVAS + tx] = top * (1f - fy) + bottom * fy
            }
        }
        return out
    }

    private fun at(mask: ByteArray, w: Int, h: Int, x: Int, y: Int): Float =
        if (x in 0 until w && y in 0 until h) mask[y * w + x].toFloat() else 0f
}
