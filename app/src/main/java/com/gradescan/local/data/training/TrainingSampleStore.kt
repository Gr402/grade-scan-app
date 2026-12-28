package com.gradescan.local.data.training

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local-only training sample storage under app-private `filesDir/training_samples/`.
 *
 * Each sample is an ROI crop PNG written by CameraScanner plus a JSON sidecar with dimensions,
 * normalized ROI, creation time, a non-reversible group key and the human-entered score label.
 * Samples are never written into the grade database/audit/export and contain no student names
 * or numbers. Label updates only replace the JSON label fields; the PNG is immutable.
 */
object TrainingSampleStore {
    const val DIR_NAME = "training_samples"
    const val SCHEMA = "gradescan-training-v1"

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun metaFileFor(imageFile: File): File =
        File(imageFile.parentFile, imageFile.nameWithoutExtension + ".json")

    fun writeNewMetadata(
        imageFile: File,
        id: String,
        width: Int,
        height: Int,
        roiNorm: FloatArray,
        capturedAtUtc: Long,
        groupKey: String,
    ): File {
        val meta = JSONObject().apply {
            put("schema", SCHEMA)
            put("id", id)
            put("image", imageFile.name)
            put("width", width)
            put("height", height)
            put("roiNorm", JSONArray(roiNorm.map { it.toDouble() }))
            put("capturedAtUtc", capturedAtUtc)
            put("groupKey", groupKey)
            put("label", JSONObject.NULL)
            put("labelSource", JSONObject.NULL)
            put("labelUpdatedAtUtc", JSONObject.NULL)
            put("source", "camera_shared_roi")
        }
        val file = metaFileFor(imageFile)
        file.writeText(meta.toString(2), Charsets.UTF_8)
        return file
    }

    fun updateLabel(metaFile: File, label: Int?, labelSource: String?, nowUtc: Long) {
        if (!metaFile.isFile) return
        val meta = JSONObject(metaFile.readText(Charsets.UTF_8))
        if (label == null) {
            meta.put("label", JSONObject.NULL)
            meta.put("labelSource", JSONObject.NULL)
        } else {
            meta.put("label", label)
            meta.put("labelSource", labelSource ?: JSONObject.NULL)
        }
        meta.put("labelUpdatedAtUtc", nowUtc)
        metaFile.writeText(meta.toString(2), Charsets.UTF_8)
    }
}
