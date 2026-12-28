package com.gradescan.local.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.gradescan.local.domain.model.ScanFrameResult
import com.gradescan.local.domain.ocr.IdentityFieldParser
import com.gradescan.local.domain.grade.GradeFrameObservation
import com.gradescan.local.domain.grade.GradeVision
import com.gradescan.local.domain.training.TrainingCapture
import com.gradescan.local.domain.training.TrainingSampleNaming
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground-only CameraX + bundled ML Kit Chinese identity OCR.
 * - preview and analysis request ~720p / 16:9;
 * - KEEP_ONLY_LATEST + one in-flight OCR + submission throttle;
 * - only the normalized identity ROI is recognized (never full-screen text OCR);
 * - stale async results after stop/restart are dropped by generation token.
 */
class CameraScanner(
    private val context: Context,
    private val gradeVision: GradeVision? = null,
    private val onGradeFrame: ((GradeFrameObservation) -> Unit)? = null,
) {
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val generation = AtomicLong(0)
    private var recognizer: TextRecognizer? = null
    private var executor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var gradePipeline: GradeScanPipeline? = null
    @Volatile private var torchRequested = false
    private var lastSubmitRealtime = 0L
    private var lastLoggedSize = -1
    @Volatile private var active = false
    private val captureSeq = AtomicLong(0)
    @Volatile private var trainingCaptureRequested = false
    /** Set by the Activity; invoked on the main thread after a learning-mode ROI PNG is saved. */
    var onTrainingCapture: ((TrainingCapture) -> Unit)? = null

    val isActive: Boolean get() = active
    val hasFlashUnit: Boolean get() = camera?.cameraInfo?.hasFlashUnit() == true
    val isTorchRequested: Boolean get() = torchRequested

    /**
     * Learning mode: capture the next analyzed shared-ROI crop (the same pixels the red-pen
     * pipeline sees) into app-private files/training_samples/ as PNG. Returns false when the
     * camera is not active; the actual write happens on the analyzer thread for the next frame.
     */
    fun requestTrainingCapture(): Boolean {
        if (!active) return false
        trainingCaptureRequested = true
        return true
    }

    /**
     * "Torch always on" is a user setting, not a per-frame flash. It is reapplied after camera
     * rebinding on foreground resume, and switched off automatically when the camera unbinds.
     */
    fun setTorchEnabled(enabled: Boolean, onResult: (Boolean, String?) -> Unit) {
        val previous = torchRequested
        torchRequested = enabled
        val cam = camera
        if (cam == null) {
            torchRequested = previous
            onResult(false, "相机尚未就绪，请稍后再试")
            return
        }
        if (!cam.cameraInfo.hasFlashUnit()) {
            torchRequested = previous
            onResult(false, "当前设备没有可用闪光灯")
            return
        }
        try {
            cam.cameraControl.enableTorch(enabled).addListener(
                // Success is independent of whether the requested target state is ON or OFF.
                { onResult(true, null) },
                ContextCompat.getMainExecutor(context),
            )
        } catch (e: Exception) {
            torchRequested = previous
            onResult(false, "闪光灯切换失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        roiProvider: () -> FloatArray,
        onFrameSize: (Int, Int) -> Unit,
        onResult: (ScanFrameResult) -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        val gen = generation.incrementAndGet()
        val gp = gradePipeline ?: gradeVision?.let { vision ->
            GradeScanPipeline(vision) { result ->
                if (active) main.post { if (active) onGradeFrame?.invoke(result) }
            }.also { gradePipeline = it }
        }
        gp?.begin(gen)
        active = true
        busy.set(false)
        lastSubmitRealtime = 0L
        executor = executor ?: Executors.newSingleThreadExecutor()
        recognizer = recognizer ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        // Portrait phone: fill width and align to the top, cropping only the lower part of the
        // upright stream instead of leaving large pillarbox bars. RoiOverlayView maps with the
        // same scale (max) so the draggable normalized ROI and both OCR crops stay aligned.
        previewView.scaleType = PreviewView.ScaleType.FILL_START
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (gen != generation.get() || !active) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                val selector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        )
                    ).build()
                val preview = Preview.Builder().setResolutionSelector(selector).build()
                preview.surfaceProvider = previewView.surfaceProvider
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(selector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(executor!!) { proxy ->
                    analyzeFrame(proxy, gen, roiProvider, onFrameSize, onResult, onError, gp)
                }
                provider.unbindAll()
                val boundCamera = provider.bindToLifecycle(
                    lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )
                camera = boundCamera
                if (torchRequested && boundCamera.cameraInfo.hasFlashUnit()) {
                    runCatching { boundCamera.cameraControl.enableTorch(true) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "camera start failed: ${e.javaClass.simpleName}")
                active = false
                main.post { onError("相机启动失败：${e.message ?: e.javaClass.simpleName}") }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        active = false
        trainingCaptureRequested = false
        generation.incrementAndGet()
        gradePipeline?.invalidate()
        busy.set(false)
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        camera = null
    }

    fun release() {
        stop()
        torchRequested = false
        runCatching { recognizer?.close() }
        recognizer = null
        gradePipeline?.release()
        gradePipeline = null
        executor?.shutdownNow()
        executor = null
    }

    private fun analyzeFrame(
        proxy: ImageProxy,
        gen: Long,
        roiProvider: () -> FloatArray,
        onFrameSize: (Int, Int) -> Unit,
        onResult: (ScanFrameResult) -> Unit,
        onError: (String) -> Unit,
        gradePipeline: GradeScanPipeline?,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (!active || gen != generation.get() || now - lastSubmitRealtime < THROTTLE_MS ||
            !busy.compareAndSet(false, true)
        ) {
            proxy.close()
            return
        }
        lastSubmitRealtime = now
        var rotated: Bitmap? = null
        var crop: Bitmap? = null
        try {
            val raw = proxy.toBitmap()
            val degrees = proxy.imageInfo.rotationDegrees
            rotated = rotateBitmap(raw, degrees)
            if (rotated !== raw) raw.recycle()
            val width = rotated.width
            val height = rotated.height
            if (width * 1000 + height != lastLoggedSize) {
                lastLoggedSize = width * 1000 + height
                Log.i(TAG, "analysis upright frame=${width}x${height} rotation=$degrees")
            }
            main.post { onFrameSize(width, height) }
            val roi = roiProvider()
            val submittedMono = SystemClock.elapsedRealtime()
            val submittedUtc = System.currentTimeMillis()
            val seq = frameSeq.incrementAndGet()
            val left = (roi[0] * width).toInt().coerceIn(0, width - 1)
            val top = (roi[1] * height).toInt().coerceIn(0, height - 1)
            val right = (roi[2] * width).toInt().coerceIn(left + 2, width)
            val bottom = (roi[3] * height).toInt().coerceIn(top + 2, height)
            val cropWidth = right - left
            val cropHeight = bottom - top
            if (cropWidth < 8 || cropHeight < 8) {
                rotated.recycle()
                busy.set(false); proxy.close(); return
            }
            crop = Bitmap.createBitmap(rotated, left, top, cropWidth, cropHeight)
            if (crop !== rotated) rotated.recycle()
            rotated = null
            // Shared ROI: hand the red lane a private copy of exactly this identity crop. It has
            // its own thread/throttle/in-flight guard and may skip this frame; no full-frame scan.
            gradePipeline?.offer(crop, gen, seq, submittedMono, submittedUtc)
            if (trainingCaptureRequested) {
                trainingCaptureRequested = false
                try {
                    val dir = File(context.filesDir, "training_samples").apply { mkdirs() }
                    val id = TrainingSampleNaming.sampleId(submittedUtc, captureSeq.incrementAndGet())
                    val imageFile = File(dir, "$id.png")
                    FileOutputStream(imageFile).use { out ->
                        if (!crop.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            error("PNG encode failed")
                        }
                    }
                    val capture = TrainingCapture(
                        id = id, file = imageFile, width = cropWidth, height = cropHeight,
                        roiNorm = roi.copyOf(), capturedAtUtc = submittedUtc,
                    )
                    main.post { onTrainingCapture?.invoke(capture) }
                } catch (e: Exception) {
                    Log.w(TAG, "training capture failed: ${e.javaClass.simpleName}")
                }
            }
            val localCrop = crop
            val localGen = gen
            val submitNs = System.nanoTime()
            Log.i(TAG, "submit frame frameSeq=$seq crop=${cropWidth}x$cropHeight rotation=$degrees")
            recognizer!!.process(InputImage.fromBitmap(localCrop, 0))
                .addOnSuccessListener { text ->
                    val latency = (System.nanoTime() - submitNs) / 1_000_000L
                    val fields = IdentityFieldParser.parse(text.text)
                    Log.i(TAG, "ocr done frameSeq=$seq latencyMs=$latency")
                    val result = ScanFrameResult(
                        rawText = text.text, fields = fields, atMonoMs = submittedMono,
                        atUtcMs = submittedUtc, frameSeq = seq, latencyMs = latency,
                        imageWidth = width, imageHeight = height,
                    )
                    if (localGen == generation.get() && active) main.post { onResult(result) }
                }
                .addOnFailureListener { e ->
                    Log.w(TAG, "local OCR failed: ${e.javaClass.simpleName}")
                    if (localGen == generation.get() && active) {
                        main.post { onError("本机 OCR 本次失败，将继续尝试下一帧") }
                    }
                }
                .addOnCompleteListener {
                    runCatching { localCrop.recycle() }
                    busy.set(false)
                }
        } catch (e: Exception) {
            Log.w(TAG, "frame failed: ${e.javaClass.simpleName}")
            runCatching { crop?.recycle() }
            rotated?.let { runCatching { it.recycle() } }
            busy.set(false)
            if (gen == generation.get() && active) main.post { onError("帧处理失败，将继续尝试下一帧") }
        } finally {
            // The bitmap was copied/rotated; ML Kit works on our own Bitmap, so the proxy can close.
            proxy.close()
        }
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix()
        matrix.postRotate(degrees.toFloat())
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    companion object {
        private const val TAG = "GradeScanCamera"
        private const val THROTTLE_MS = 180L
        private val frameSeq = AtomicLong(0)
    }
}
