package com.gradescan.local.domain.training

import java.io.File
import java.security.MessageDigest

/** One ROI snapshot captured in learning mode: only the crop the red-pen pipeline saw. */
data class TrainingCapture(
    val id: String,
    val file: File,
    val width: Int,
    val height: Int,
    val roiNorm: FloatArray,
    val capturedAtUtc: Long,
)

/** Pure naming/hashing helpers for training samples (JVM-testable). */
object TrainingSampleNaming {
    fun sampleId(capturedAtUtc: Long, seq: Long): String = "sample_${capturedAtUtc}_$seq"

    /**
     * Stable, non-reversible group key so samples can later be split by student/workspace
     * without storing names or student numbers in training metadata.
     */
    fun groupKey(workspaceId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("gradescan-training-v1:$workspaceId".toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
