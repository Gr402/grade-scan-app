package com.gradescan.local.domain.grade

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DigitPrediction(
    val digit: Int,
    val probability: Float,
    val secondProbability: Float,
    val probabilities: FloatArray,
) {
    val margin: Float get() = probability - secondProbability
}

/**
 * Pure-Kotlin inference for the compact 1024-96-48-10 ReLU MLP exported by the local training
 * script. No native library, no download, no network: weights are a ~0.4 MB APK asset.
 * The returned probabilities are synthetic-training softmax outputs, not calibrated real-pen odds.
 */
class DigitClassifier(modelBytes: ByteArray) {
    private val w1: FloatArray // [96][1024]
    private val b1: FloatArray // [96]
    private val w2: FloatArray // [48][96]
    private val b2: FloatArray // [48]
    private val w3: FloatArray // [10][48]
    private val b3: FloatArray // [10]

    init {
        val buf = ByteBuffer.wrap(modelBytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(MAGIC.size)
        require(modelBytes.size >= HEADER_BYTES) { "digit model too short" }
        buf.get(magic)
        require(magic.contentEquals(MAGIC)) { "digit model bad magic" }
        val version = buf.int
        val input = buf.int
        val h1 = buf.int
        val h2 = buf.int
        val outputs = buf.int
        require(version == 1 && input == INPUT && h1 == HIDDEN1 && h2 == HIDDEN2 && outputs == 10) {
            "digit model shape mismatch"
        }
        val expectedFloats = input * h1 + h1 + h1 * h2 + h2 + h2 * outputs + outputs
        require(buf.remaining() == expectedFloats * 4) { "digit model size mismatch" }
        val raw = FloatArray(expectedFloats)
        for (i in raw.indices) raw[i] = buf.float
        // Export order is all weight matrices first (W1, W2, W3), then biases (b1, b2, b3).
        var o = 0
        w1 = FloatArray(h1 * input)
        for (i in 0 until input) for (j in 0 until h1) w1[j * input + i] = raw[o++]
        w2 = FloatArray(h2 * h1)
        for (i in 0 until h1) for (j in 0 until h2) w2[j * h1 + i] = raw[o++]
        w3 = FloatArray(outputs * h2)
        for (i in 0 until h2) for (j in 0 until outputs) w3[j * h2 + i] = raw[o++]
        b1 = raw.copyOfRange(o, o + h1); o += h1
        b2 = raw.copyOfRange(o, o + h2); o += h2
        b3 = raw.copyOfRange(o, o + outputs)
    }

    fun classify(input: FloatArray): DigitPrediction {
        require(input.size == INPUT) { "expected $INPUT normalized pixels" }
        val hid1 = FloatArray(HIDDEN1)
        for (j in 0 until HIDDEN1) {
            val off = j * INPUT
            var sum = b1[j]
            for (k in 0 until INPUT) sum += input[k] * w1[off + k]
            hid1[j] = if (sum > 0f) sum else 0f
        }
        val hid2 = FloatArray(HIDDEN2)
        for (j in 0 until HIDDEN2) {
            val off = j * HIDDEN1
            var sum = b2[j]
            for (k in 0 until HIDDEN1) sum += hid1[k] * w2[off + k]
            hid2[j] = if (sum > 0f) sum else 0f
        }
        val logits = FloatArray(10)
        var maxLogit = Float.NEGATIVE_INFINITY
        for (j in 0..9) {
            val off = j * HIDDEN2
            var sum = b3[j]
            for (k in 0 until HIDDEN2) sum += hid2[k] * w3[off + k]
            logits[j] = sum
            if (sum > maxLogit) maxLogit = sum
        }
        val probs = FloatArray(10)
        var denom = 0f
        for (j in 0..9) {
            val e = kotlin.math.exp((logits[j] - maxLogit).toDouble()).toFloat()
            probs[j] = e
            denom += e
        }
        for (j in 0..9) probs[j] /= denom
        var first = 0
        var second = -1
        for (j in 1..9) {
            if (probs[j] > probs[first]) {
                second = first
                first = j
            } else if (second < 0 || probs[j] > probs[second]) {
                second = j
            }
        }
        return DigitPrediction(first, probs[first], probs[second], probs)
    }

    companion object {
        val MAGIC = byteArrayOf('G'.code.toByte(), 'S'.code.toByte(), 'M'.code.toByte(), 'L'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte(), 0, 0)
        const val HEADER_BYTES = 28
        const val INPUT = 1024
        const val HIDDEN1 = 96
        const val HIDDEN2 = 48
    }
}
