package com.gradescan.local.camera

import android.graphics.Bitmap
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.gradescan.local.domain.grade.GradeFrameObservation
import com.gradescan.local.domain.grade.GradeVision
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Independent red-ink / grade-vision lane. It gets its own single thread, throttle, in-flight
 * guard and generation. CameraScanner hands it a private copy of the SAME ROI crop it sends to
 * identity OCR, so only pixels the user framed are inspected. ML Kit continues on its own
 * single-flight lane and never waits for digit classification. At most one copied ROI crop is
 * alive; it is recycled in finally.
 */
class GradeScanPipeline(
    private val vision: GradeVision,
    private val onResultOnMain: (GradeFrameObservation) -> Unit,
) {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "grade-red-vision").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)
    private val generation = AtomicLong(0)
    @Volatile private var lastSubmitRealtime = 0L

    fun begin(gen: Long) {
        generation.set(gen)
        lastSubmitRealtime = 0L
        // Do not force busy=false: an older task may still be finishing. It drops its callback by
        // generation and releases busy in finally; later frames then proceed on the fresh gen.
    }

    fun invalidate() {
        generation.incrementAndGet()
    }

    /**
     * Called on CameraScanner's analysis thread with the already-cropped shared ROI bitmap.
     * Returns immediately after copying that crop; no full upright frame is retained here.
     * Throttled independently (red lane default 320 ms vs identity 180 ms).
     */
    fun offer(
        roiCrop: Bitmap,
        gen: Long,
        frameSeq: Long,
        atMonoMs: Long,
        atUtcMs: Long,
    ) {
        if (gen != generation.get()) return
        if (!busy.compareAndSet(false, true)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSubmitRealtime < THROTTLE_MS) {
            busy.set(false)
            return
        }
        lastSubmitRealtime = now
        val copy: Bitmap? = try {
            roiCrop.copy(Bitmap.Config.ARGB_8888, false)
        } catch (e: Throwable) {
            Log.w(TAG, "grade frame copy failed: ${e.javaClass.simpleName}")
            null
        }
        if (copy == null) {
            busy.set(false)
            return
        }
        try {
            executor.execute {
                val startedNs = System.nanoTime()
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    val w = copy.width
                    val h = copy.height
                    val pixels = IntArray(w * h)
                    copy.getPixels(pixels, 0, w, 0, 0, w, h)
                    val raw = vision.analyze(
                        pixels, w, h, null, frameSeq = frameSeq,
                        atMonoMs = atMonoMs, atUtcMs = atUtcMs,
                    )
                    val totalMs = (System.nanoTime() - startedNs) / 1_000_000L
                    val observation = raw.copy(latencyMs = totalMs)
                    if (gen == generation.get() && totalMs < 10_000L) {
                        onResultOnMain(observation)
                    }
                } catch (e: Throwable) {
                    // Recoverable: one bad frame never kills camera/identity OCR or the executor.
                    Log.w(TAG, "grade frame failed: ${e.javaClass.simpleName}")
                } finally {
                    runCatching { copy.recycle() }
                    busy.set(false)
                }
            }
        } catch (e: Throwable) {
            // Executor rejected (release path); ownership of copy remains here.
            runCatching { copy.recycle() }
            busy.set(false)
        }
    }

    fun release() {
        generation.incrementAndGet()
        executor.shutdownNow()
    }

    companion object {
        private const val TAG = "GradeScanRedVision"
        const val THROTTLE_MS = 320L
    }
}
