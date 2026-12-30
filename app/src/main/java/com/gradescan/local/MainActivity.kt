package com.gradescan.local

import android.Manifest
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.drawerlayout.widget.DrawerLayout
import androidx.appcompat.widget.TooltipCompat
import com.gradescan.local.camera.CameraScanner
import com.gradescan.local.data.ExportShareStore
import com.gradescan.local.data.IncomingRosterStore
import com.gradescan.local.databinding.ActivityMainBinding
import com.gradescan.local.domain.ocr.IdentityFieldParser
import com.gradescan.local.domain.model.ScanFrameResult
import com.gradescan.local.domain.model.IdentityState
import com.gradescan.local.domain.grade.GradeConfidenceLevel
import com.gradescan.local.domain.grade.GradeFrameObservation
import com.gradescan.local.domain.grade.GradeSuggestionMode
import com.gradescan.local.domain.settlement.ExportPackage
import com.gradescan.local.domain.update.GitHubReleaseChecker
import com.gradescan.local.domain.update.UpdateCheckResult
import com.gradescan.local.ui.HistoryItem
import com.gradescan.local.ui.M3AlertDialog
import com.gradescan.local.ui.M3DialogAction
import com.gradescan.local.ui.M3DialogActionRole
import com.gradescan.local.ui.ScanUiState
import com.gradescan.local.ui.ScanViewModel
import com.gradescan.local.ui.StudentHistoryDialog
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val container: AppContainer get() = (application as GradeScanApp).container
    private val viewModel: ScanViewModel by viewModels()
    private val scanner by lazy {
        CameraScanner(this, container.gradeVision) { observation -> viewModel.onGradeFrame(observation) }
    }
    private var permissionRequested = false
    private var lastImportToast: String? = null
    private var lastImportErrorToast: String? = null
    private var historySignature: String? = null
    private var suppressCameraForDebug = false
    private var pendingExport: ExportPackage? = null
    private var debugExportNow = false
    private var debugExportStarted = false
    private var suggestionSignature: String? = null
    private var drawerTorchStatus: TextView? = null
    private var redRecommendRow: View? = null
    private var redRecommendSwitch: SwitchCompat? = null
    private var trainingRow: View? = null
    private var trainingSwitch: SwitchCompat? = null
    private var updateCheckInProgress = false
    private var dataMutationInProgress = false
    /** Debug-only GRADE: items are associated with the most recent injected identity frame. */
    private var lastDebugIdentityFrameSeq = 0L

    private val openRoster = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFromUri(uri)
    }

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else viewModel.onCameraError("未授予相机权限：无法扫描，可在系统设置中允许相机权限后重试")
    }

    private val createExportDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val pkg = pendingExport
        pendingExport = null
        if (uri == null || pkg?.zipBytes == null) return@registerForActivityResult
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(pkg.zipBytes) }
                        ?: error("无法打开保存位置")
                }
            }
            Toast.makeText(
                this@MainActivity,
                if (result.isSuccess) "ZIP 已保存到所选本地位置 · ${pkg.fileName}" else "保存 ZIP 失败：${result.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Predictive back on API 33+/targetSdk 36 bypasses the deprecated onBackPressed()
        // override in some flows; register explicitly so Back closes an open drawer first.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    closeSideDrawer()
                } else if (binding.drawerLayout.isDrawerOpen(GravityCompat.END)) {
                    closeRightDrawer()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        // Continuous camera scanning must not be interrupted by the system screen timeout.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // targetSdk 36 draws edge-to-edge; keep the fixed four regions inside the usable area and
        // make the top-right menu reachable below the status bar.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // DrawerLayout 1.0 does not apply parent padding to its content child reliably on
            // edge-to-edge API 36, so inset the main column and drawer panel's content directly.
            // The drawer also lifts above the IME so search results stay visible while typing.
            binding.mainColumn.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            findViewById<View>(R.id.drawerPanel)?.setPadding(
                dp(12), bars.top + dp(16), dp(12), maxOf(bars.bottom, ime.bottom) + dp(12)
            )
            findViewById<View>(R.id.rightDrawerPanel)?.setPadding(
                dp(12), bars.top + dp(16), dp(12), bars.bottom + dp(12)
            )
            WindowInsetsCompat.CONSUMED
        }
        configureClicks()
        scanner.onTrainingCapture = { capture ->
            val now = viewModel.ui.value
            if (now.trainingModeEnabled && now.activeWorkspaceId != null) {
                viewModel.onTrainingCapture(capture)
                Toast.makeText(this, "已拍下识别区 · 请输入真实成绩作为标签", Toast.LENGTH_SHORT).show()
            } else {
                runCatching { capture.file.delete() }
                Toast.makeText(this, "请先确认当前学生后再拍照", Toast.LENGTH_SHORT).show()
            }
        }
        loadSavedRoi()
        binding.roiOverlay.onRoiChanged = { rect ->
            container.prefs.identityRoi = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
        }
        buildRightDrawer()
        initDrawerSearch()
        binding.drawerLayout.setScrimColor(Color.argb(102, 7, 20, 18))
        binding.settingsButton.setOnClickListener { openRightDrawer() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.ui.collect { state -> render(state) }
            }
        }
        handleDebugImportIntent()
        handleIncomingRosterIntent(intent)
    }

    private fun configureClicks() {
        val digitKeys = mapOf(
            binding.key0 to '0', binding.key1 to '1', binding.key2 to '2', binding.key3 to '3', binding.key4 to '4',
            binding.key5 to '5', binding.key6 to '6', binding.key7 to '7', binding.key8 to '8', binding.key9 to '9',
        )
        for ((view, digit) in digitKeys) view.setOnClickListener { viewModel.onDigit(digit) }
        binding.keyHistory.setOnClickListener { openSideDrawer() }
        TooltipCompat.setTooltipText(binding.keyHistory, "搜索学生与历史记录")
        binding.keyCapture.setOnClickListener { captureTrainingSample() }
        TooltipCompat.setTooltipText(binding.keyCapture, "学习模式：拍下识别区成绩")
        binding.keyBackspace.setOnClickListener { viewModel.onBackspace() }
        binding.keyBackspace.setOnLongClickListener { v ->
            if (!v.isEnabled) return@setOnLongClickListener false
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            viewModel.onClear()
            Toast.makeText(this, "已清空当前成绩", Toast.LENGTH_SHORT).show()
            true
        }
        TooltipCompat.setTooltipText(binding.keyBackspace, "退格；长按清空")
        for (view in keyViews() + binding.keyHistory + binding.keyCapture) installPressFeedback(view)
    }

    /** Learning-mode exclusive "拍照" key: capture the next shared-ROI crop into local samples. */
    private fun captureTrainingSample() {
        if (!viewModel.ui.value.trainingModeEnabled) return
        if (!scanner.isActive || !scanner.requestTrainingCapture()) {
            Toast.makeText(this, "相机尚未就绪，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在拍下识别区，请保持对准成绩", Toast.LENGTH_SHORT).show()
    }

    private fun keyViews(): List<View> = listOf(
        binding.key0, binding.key1, binding.key2, binding.key3, binding.key4, binding.key5,
        binding.key6, binding.key7, binding.key8, binding.key9, binding.keyBackspace,
    )

    /** Short press-scale + the XML pressed background make every key clearly tactile. */
    private fun installPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            if (!v.isEnabled || !ValueAnimator.areAnimatorsEnabled()) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.955f).scaleY(0.955f).setDuration(55).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
            false
        }
    }

    private fun loadSavedRoi() {
        val stored = container.prefs.identityRoi
        if (stored != null) {
            val parts = stored.split(',').mapNotNull { it.trim().toFloatOrNull() }
            if (parts.size == 4) binding.roiOverlay.setNormalizedRoi(parts[0], parts[1], parts[2], parts[3])
        }
    }

    private fun handleDebugImportIntent() {
        if (!isDebuggable()) return
        suppressCameraForDebug = intent.getBooleanExtra("debug_no_camera", false)
        debugExportNow = intent.getBooleanExtra("debug_export_now", false)
        intent.getStringExtra("debug_roi_norm")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }
            ?.takeIf { it.size == 4 }?.let { p ->
                // Debug-only deterministic placement of the user-draggable shared ROI.
                binding.roiOverlay.setNormalizedRoi(p[0], p[1], p[2], p[3])
            }
        val debugName = intent.getStringExtra("debug_roster_file")
        if (!debugName.isNullOrBlank() && !debugName.contains('/') && !debugName.contains('\\')) {
            lifecycleScope.launch {
                val file = withContext(Dispatchers.IO) { File(getExternalFilesDir(null), debugName) }
                if (file.isFile) {
                    val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                    viewModel.importRoster(file.name, bytes)
                }
            }
        }
        val debugSeq = intent.getStringExtra("debug_ocr_images")
        if (!debugSeq.isNullOrBlank()) {
            val interval = intent.getLongExtra("debug_ocr_interval_ms", 300L).coerceIn(0L, 10_000L)
            runDebugOcrSequence(debugSeq.split(',').map { it.trim() }.filter { it.isNotEmpty() }, interval, 0)
        }
    }

    /**
     * Debug-only (debuggable build) harness: feeds real local ML Kit recognitions from synthetic/authorized
     * test images through the same parser -> ViewModel path. It is never compiled into release behavior.
     */
    private fun runDebugOcrSequence(items: List<String>, intervalMs: Long, index: Int) {
        if (index >= items.size) return
        val item = items[index]
        if (item.startsWith("GRADE:")) {
            runDebugGradeImage(item.removePrefix("GRADE:"), items, intervalMs, index)
            return
        }
        if (item.startsWith("WAIT")) {
            val waitMs = item.removePrefix("WAIT").toLongOrNull() ?: 0L
            Handler(Looper.getMainLooper()).postDelayed(
                { runDebugOcrSequence(items, intervalMs, index + 1) }, waitMs.coerceIn(0L, 30_000L)
            )
            return
        }
        if (item == "EMPTY") {
            val seq = 900_000L + index
            lastDebugIdentityFrameSeq = seq
            viewModel.onScanFrame(
                ScanFrameResult(
                    rawText = "", fields = com.gradescan.local.domain.model.ParsedFields(),
                    atMonoMs = SystemClock.elapsedRealtime(), atUtcMs = System.currentTimeMillis(),
                    frameSeq = seq, latencyMs = 0, imageWidth = 0, imageHeight = 0,
                )
            )
            Handler(Looper.getMainLooper()).postDelayed({ runDebugOcrSequence(items, intervalMs, index + 1) }, intervalMs)
            return
        }
        val file = File(getExternalFilesDir(null), item)
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (bitmap == null) {
            Handler(Looper.getMainLooper()).postDelayed({ runDebugOcrSequence(items, intervalMs, index + 1) }, intervalMs)
            return
        }
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        val started = SystemClock.elapsedRealtime()
        val startNs = System.nanoTime()
        val seq = 900_000L + index
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { text ->
                val fields = IdentityFieldParser.parse(text.text)
                lastDebugIdentityFrameSeq = seq
                viewModel.onScanFrame(
                    ScanFrameResult(
                        rawText = text.text, fields = fields, atMonoMs = started,
                        atUtcMs = System.currentTimeMillis(), frameSeq = seq,
                        latencyMs = (System.nanoTime() - startNs) / 1_000_000L,
                        imageWidth = bitmap.width, imageHeight = bitmap.height,
                    )
                )
            }
            .addOnCompleteListener {
                recognizer.close()
                bitmap.recycle()
                Handler(Looper.getMainLooper()).postDelayed(
                    { runDebugOcrSequence(items, intervalMs, index + 1) }, intervalMs
                )
            }
    }

    /**
     * Debug-only bridge: run a local picture through the same pure GradeVision analyzer as the
     * camera red lane (no network/mock classifier). Used with the identity image sequence to
     * deterministically verify tap-only saving, multi-candidate and stale-binding gates.
     */
    private fun runDebugGradeImage(fileName: String, items: List<String>, intervalMs: Long, index: Int) {
        val file = File(getExternalFilesDir(null), fileName)
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (bitmap == null) {
            Handler(Looper.getMainLooper()).postDelayed(
                { runDebugOcrSequence(items, intervalMs, index + 1) }, intervalMs
            )
            return
        }
        val roi = binding.roiOverlay.normalizedRoi()
        val seq = lastDebugIdentityFrameSeq
        lifecycleScope.launch {
            val observation = runCatching {
                withContext(Dispatchers.Default) {
                    val w = bitmap.width
                    val h = bitmap.height
                    // Mirror CameraScanner's shared-ROI crop exactly: only pixels inside the
                    // draggable rectangle reach the red/glyph/classifier pipeline.
                    val left = (roi[0] * w).toInt().coerceIn(0, w - 2)
                    val top = (roi[1] * h).toInt().coerceIn(0, h - 2)
                    val right = (roi[2] * w).toInt().coerceIn(left + 2, w)
                    val bottom = (roi[3] * h).toInt().coerceIn(top + 2, h)
                    val cw = right - left
                    val ch = bottom - top
                    val crop = Bitmap.createBitmap(bitmap, left, top, cw, ch)
                    if (crop !== bitmap) bitmap.recycle()
                    val pixels = IntArray(cw * ch)
                    crop.getPixels(pixels, 0, cw, 0, 0, cw, ch)
                    crop.recycle()
                    val started = SystemClock.elapsedRealtime()
                    container.gradeVision.analyze(
                        pixels, cw, ch, null, frameSeq = seq, atMonoMs = started,
                        atUtcMs = System.currentTimeMillis(), debugFrameId = "debug-grade-$index",
                    )
                }
            }.getOrNull()
            if (observation != null) viewModel.onGradeFrame(observation)
            Handler(Looper.getMainLooper()).postDelayed(
                { runDebugOcrSequence(items, intervalMs, index + 1) }, intervalMs
            )
        }
    }

    private fun isDebuggable(): Boolean = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun startCamera() {
        scanner.start(
            lifecycleOwner = this,
            previewView = binding.previewView,
            roiProvider = { binding.roiOverlay.normalizedRoi() },
            onFrameSize = { w, h ->
                binding.roiOverlay.setImageSize(w, h)
                if (w > 0 && h > 0) {
                    binding.cameraRegion.frameAspectRatio = w.toFloat() / h
                    binding.cameraRegion.requestLayout()
                }
                viewModel.onCameraFrameSize(w, h)
            },
            onResult = { result -> viewModel.onScanFrame(result) },
            onError = { message -> viewModel.onCameraError(message) },
        )
        viewModel.onCameraStarted()
    }

    private fun ensureCamera() {
        if (suppressCameraForDebug) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            if (!scanner.isActive) startCamera()
        } else if (!permissionRequested) {
            permissionRequested = true
            requestCamera.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onStart() {
        super.onStart()
        ensureCamera()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugImportIntent()
        handleIncomingRosterIntent(intent)
    }

    /**
     * A roster came via FileOpenActivity (WeChat "open with", Share, file manager). The file is
     * already copied to app-private cache; ask before switching the active roster/task.
     */
    private fun handleIncomingRosterIntent(source: Intent) {
        val path = source.getStringExtra(IncomingRosterStore.EXTRA_PATH) ?: return
        val pendingName = source.getStringExtra(IncomingRosterStore.EXTRA_NAME)
        // Clear extras immediately so process recreation cannot show the dialog twice.
        source.removeExtra(IncomingRosterStore.EXTRA_PATH)
        source.removeExtra(IncomingRosterStore.EXTRA_NAME)
        // Exported activity safety: only files inside our own incoming cache directory are read.
        // Never touch an arbitrary path supplied by another app.
        if (!IncomingRosterStore.isOwnedCacheFile(cacheDir, path)) return
        val name = pendingName?.takeIf { it.isNotBlank() }
            ?: File(path).name
        if (isFinishing || isDestroyed) return
        M3AlertDialog(
            host = this,
            title = "导入 Excel 名单",
            message = "是否将「$name」导入为名单任务？\n\n" +
                "导入后会切换到该名单任务；现有任务和成绩仍保留在本机。仅本机解析，不上传。",
            actions = listOf(
                M3DialogAction("取消") { File(path).delete() },
                M3DialogAction("导入名单", role = M3DialogActionRole.PRIMARY) {
                    importFromCachedIncoming(path, name)
                },
            ),
            onCancel = { File(path).delete() },
        ).show()
    }

    private fun importFromCachedIncoming(path: String, name: String) {
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val file = File(path)
                    val bytes = try {
                        file.readBytes()
                    } finally {
                        file.delete()
                    }
                    bytes
                }
            }
            result.onSuccess { bytes ->
                binding.drawerLayout.closeDrawers()
                viewModel.importRoster(name, bytes)
            }.onFailure { e ->
                Toast.makeText(
                    this@MainActivity,
                    "读取文件失败：${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    override fun onStop() {
        scanner.stop()
        viewModel.onScanningStopped()
        viewModel.flushNow()
        super.onStop()
    }

    override fun onDestroy() {
        scanner.release()
        super.onDestroy()
    }

    private fun importFromUri(uri: Uri) {
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val name = displayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "名单文件"
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readLimited(30 * 1024 * 1024) }
                        ?: error("无法打开所选文件")
                    name to bytes
                }
            }
            result.onSuccess { (name, bytes) -> viewModel.importRoster(name, bytes) }
                .onFailure { binding.scanStatus.text = "读取文件失败：${it.message ?: it.javaClass.simpleName}" }
        }
    }

    private fun render(state: ScanUiState) {
        // MD3 identity accent: the SAME role color drives the 5px camera frame, status chip and
        // identity status line. No need to look down to know whether the person is matched.
        val noRoster = !state.hasRoster && !state.loading
        binding.cameraStatusChip.text = when {
            noRoster -> "尚未导入名单"
            else -> state.cameraError ?: state.identityLabel
        }
        val accent = identityAccentColor(state)
        updateCameraStatusBorder(accent)
        binding.cameraStatusChip.backgroundTintList = ColorStateList.valueOf(
            if (state.cameraError != null) getColor(R.color.m3_error) else accent
        )
        binding.cameraStatusChip.setTextColor(getColor(R.color.m3_on_primary))
        val identityMs = state.lastOcrLatencyMs?.let { "${it}ms" } ?: "—"
        val gradeMs = state.lastGradeLatencyMs?.let { "${it}ms" } ?: "—"
        binding.frameInfo.text = "CameraX · ${state.actualFrame.ifEmpty { "等待帧" }} · 身份 $identityMs · 红笔 $gradeMs · 离线"

        // Current student full info. Name is the visual hero; identity feedback stays a separate cold line.
        val d = state.displayed
        binding.currentName.text = when {
            d != null -> d.name + if (state.activeWorkspaceId == null) "（只读）" else ""
            !state.hasRoster -> "尚未导入名单"
            else -> "等待扫描学生"
        }
        binding.currentClass.text = "班级  ${d?.className ?: "—"}"
        binding.currentNumber.text = "学号  ${d?.studentNumber ?: if (d != null) "名单未提供" else "—"}"
        binding.currentIdentityState.text = "身份 · " + state.identityLabel +
            if (state.evidenceText.isNotBlank() && state.activeWorkspaceId != null) " · ${state.evidenceText}" else ""
        binding.currentIdentityState.setTextColor(accent)

        // Grade value: mixed-size span keeps the row compact while making the number unmistakable.
        val gradeText = when {
            state.draftText.isNotEmpty() -> state.draftText
            state.gradeValue != null -> state.gradeValue.toString()
            else -> "—"
        }
        val gradeColor = when {
            state.activeWorkspaceId == null -> getColor(R.color.muted)
            gradeText == "—" -> getColor(R.color.muted)
            !state.saved -> getColor(R.color.brand_blue)
            else -> getColor(R.color.ink)
        }
        val prefix = "当前成绩  "
        val gradeSpan = SpannableStringBuilder(prefix + gradeText)
        gradeSpan.setSpan(RelativeSizeSpan(0.40f), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        gradeSpan.setSpan(ForegroundColorSpan(getColor(R.color.muted)), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        gradeSpan.setSpan(StyleSpan(Typeface.BOLD), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        gradeSpan.setSpan(ForegroundColorSpan(gradeColor), prefix.length, gradeSpan.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        binding.gradeDisplay.text = gradeSpan

        val saveText = when {
            state.saveError != null -> "保存失败"
            state.activeWorkspaceId == null && state.displayed != null -> "只读"
            state.activeWorkspaceId == null -> "—"
            state.saved -> "已保存"
            else -> "保存中…"
        }
        binding.saveStatus.text = saveText
        val saveBackground = when {
            state.saveError != null -> getColor(R.color.danger_bg)
            state.activeWorkspaceId == null -> getColor(R.color.m3_surface_container_high)
            state.saved -> getColor(R.color.saved_green_bg)
            else -> getColor(R.color.brand_blue_soft)
        }
        binding.saveStatus.backgroundTintList = ColorStateList.valueOf(saveBackground)
        binding.saveStatus.setTextColor(
            when {
                state.saveError != null -> getColor(R.color.danger_red)
                state.activeWorkspaceId == null -> getColor(R.color.muted)
                state.saved -> getColor(R.color.saved_green)
                else -> getColor(R.color.brand_blue)
            }
        )
        binding.scanStatus.text = state.saveError ?: state.statusMessage
        binding.scanStatus.setTextColor(if (state.saveError != null) getColor(R.color.danger_red) else getColor(R.color.muted))

        for (key in keyViews()) key.isEnabled = state.inputEnabled
        binding.keypad.alpha = if (state.inputEnabled) 1f else 0.50f
        // Learning mode swaps the bottom-left "历史" key for the exclusive "拍照" key.
        binding.keyHistory.visibility = if (state.trainingModeEnabled) View.GONE else View.VISIBLE
        binding.keyCapture.visibility = if (state.trainingModeEnabled) View.VISIBLE else View.GONE
        binding.keyCapture.isEnabled = state.trainingModeEnabled
        renderRedRecommendSetting(state)
        renderTrainingSetting(state)

        // Suggestion bar: OCR confidence is shown only as a relative word, never as identity status/probability.
        val suggestionSig = buildString {
            append(state.gradeSuggestionMode).append('|').append(state.hasRoster).append('|')
            append(state.trainingModeEnabled).append(':').append(state.trainingPendingCount).append(':')
            append(state.trainingLabel).append('|')
            for (s in state.gradeSuggestions) append(s.candidateId).append(':').append(s.value).append(':').append(s.level).append('|')
        }
        if (suggestionSig != suggestionSignature) {
            suggestionSignature = suggestionSig
            renderSuggestions(state)
        }
        // Message can change without a visual-chip change (e.g. departure latches same value).
        binding.suggestionScroll.contentDescription =
            if (state.trainingModeEnabled) trainingMessage(state) else state.gradeSuggestionMessage
        findViewById<TextView>(R.id.drawerTaskSummary)?.text = if (!state.hasRoster) {
            "本机保存 · 尚未导入名单"
        } else {
            "本机保存 · 已录 ${state.gradedCount}/${state.studentCount} 人"
        }

        // History list refreshes only when a grade/activation/name actually changes.
        val signature = state.history.joinToString("|") {
            "${it.workspaceId}:${it.gradeValue}:${it.updatedAt}:${it.activationCount}:${it.name}"
        }
        if (signature != historySignature) {
            historySignature = signature
            renderHistory(state.history)
        }

        // One-shot import feedback via Toast (does not occupy main layout).
        state.importError?.takeIf { it != lastImportErrorToast }?.let {
            lastImportErrorToast = it
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
        }
        state.importMessage?.takeIf { it != lastImportToast }?.let {
            lastImportToast = it
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
        }
        maybeRunDebugExport(state)
    }

    private fun identityAccentColor(state: ScanUiState): Int = when {
        state.cameraError != null -> getColor(R.color.m3_error)
        state.identityState == IdentityState.TENTATIVE ||
            state.identityState == IdentityState.CONFLICT ||
            state.identityState == IdentityState.UNMATCHED -> getColor(R.color.identity_caution)
        state.identityState == IdentityState.READY -> getColor(R.color.identity_ready)
        state.activeWorkspaceId != null -> getColor(R.color.identity_pending)
        else -> getColor(R.color.identity_neutral)
    }

    /** 5 physical px stroke, color = same semantic role as the identity status text/chip. */
    private fun updateCameraStatusBorder(color: Int) {
        val border = binding.cameraRegion.foreground as? GradientDrawable ?: return
        border.mutate()
        border.setStroke(5, color)
    }

    private fun confidenceWord(level: GradeConfidenceLevel): String = when (level) {
        GradeConfidenceLevel.HIGH -> "较稳"
        GradeConfidenceLevel.MEDIUM -> "一般"
        GradeConfidenceLevel.LOW -> "待核对"
    }

    /**
     * Camera-helper switch "红笔推荐" in the right settings drawer. The whole row is the touch
     * target; the switch only mirrors state so TalkBack sees one switch-like control.
     */
    private fun renderRedRecommendSetting(state: ScanUiState) {
        val row = redRecommendRow ?: return
        val sw = redRecommendSwitch ?: return
        val effectiveOn = state.redRecommendEnabled && !state.trainingModeEnabled
        sw.isChecked = effectiveOn
        row.isEnabled = !state.trainingModeEnabled
        row.alpha = if (state.trainingModeEnabled) 0.5f else 1f
        row.contentDescription = when {
            state.trainingModeEnabled ->
                "红笔推荐，训练模式下暂停推荐与自动填入；关闭训练模式后按原开关设置恢复"
            state.redRecommendEnabled ->
                "红笔推荐，已开启。开启后自动推荐并填入成绩，手动输入后本轮不再自动填"
            else ->
                "红笔推荐，已关闭。开启后自动推荐并填入成绩，手动输入后本轮不再自动填"
        }
        row.isActivated = effectiveOn
    }

    private fun renderTrainingSetting(state: ScanUiState) {
        val row = trainingRow ?: return
        val sw = trainingSwitch ?: return
        sw.isChecked = state.trainingModeEnabled
        val stateWord = if (state.trainingModeEnabled) "已开启" else "已关闭"
        row.contentDescription = "训练模式，$stateWord。开启后键盘左下变为拍照键，" +
            "拍下识别区后输入真实成绩保存为本地训练样本，不会自动推荐或填入；仅本机保存"
        row.isActivated = state.trainingModeEnabled
    }

    private fun trainingMessage(state: ScanUiState): String = when {
        state.trainingPendingCount > 0 && state.trainingLabel != null ->
            "学习模式 · 标签 ${state.trainingLabel} 已记录"
        state.trainingPendingCount > 0 ->
            "学习模式 · 已拍照，请输入真实成绩"
        else -> "学习模式 · 按“拍照”采集成绩"
    }

    private fun renderSuggestions(state: ScanUiState) {
        binding.suggestionRow.removeAllViews()
        binding.suggestionRow.addView(binding.suggestionLabel)
        if (state.trainingModeEnabled) {
            val label = trainingMessage(state)
            binding.suggestionLabel.text = label
            binding.suggestionLabel.setTextColor(getColor(R.color.m3_on_tertiary_container))
            binding.suggestionScroll.backgroundTintList =
                ColorStateList.valueOf(getColor(R.color.m3_tertiary_container))
            binding.suggestionScroll.contentDescription = label
            return
        }
        val single = state.gradeSuggestions.singleOrNull()
        val label = when (state.gradeSuggestionMode) {
            GradeSuggestionMode.READY -> if (single != null) "红笔推荐已就绪 · ${confidenceWord(single.level)}" else "红笔推荐已就绪"
            GradeSuggestionMode.MULTIPLE -> "多候选 · 点上方数字"
            GradeSuggestionMode.READING -> "正在核对红迹…"
            GradeSuggestionMode.UNCERTAIN -> "不确定 · 请用键盘"
            GradeSuggestionMode.MUTED -> "本轮不再推荐"
            GradeSuggestionMode.BLOCKED -> "身份未确认 · 暂不推荐"
            GradeSuggestionMode.PAUSED -> "扫描暂停 · 暂不推荐"
            GradeSuggestionMode.EXPIRED -> "识别窗口已结束 · 重新对准题头"
            GradeSuggestionMode.OFF -> "红笔推荐已关闭 · 可在右侧设置中开启"
            GradeSuggestionMode.IDLE -> if (state.hasRoster) "OCR 建议 · 等待红笔成绩" else "导入名单后可用"
        }
        binding.suggestionLabel.text = label
        val readyOrMulti = state.gradeSuggestionMode == GradeSuggestionMode.READY || state.gradeSuggestionMode == GradeSuggestionMode.MULTIPLE
        binding.suggestionLabel.setTextColor(
            when (state.gradeSuggestionMode) {
                GradeSuggestionMode.READY -> getColor(R.color.m3_on_primary_container)
                GradeSuggestionMode.MULTIPLE, GradeSuggestionMode.READING -> getColor(R.color.m3_on_surface)
                GradeSuggestionMode.BLOCKED -> getColor(R.color.m3_on_warning_container)
                else -> getColor(R.color.m3_on_surface_variant)
            }
        )
        val barTint = when (state.gradeSuggestionMode) {
            GradeSuggestionMode.READY -> getColor(R.color.m3_primary_container)
            GradeSuggestionMode.MULTIPLE -> getColor(R.color.m3_surface_container_high)
            GradeSuggestionMode.READING -> getColor(R.color.m3_tertiary_container)
            GradeSuggestionMode.UNCERTAIN, GradeSuggestionMode.MUTED, GradeSuggestionMode.PAUSED,
            GradeSuggestionMode.EXPIRED, GradeSuggestionMode.OFF -> getColor(R.color.m3_surface_container)
            GradeSuggestionMode.BLOCKED -> getColor(R.color.m3_warning_container)
            else -> getColor(R.color.m3_surface_container_low)
        }
        binding.suggestionScroll.backgroundTintList = ColorStateList.valueOf(barTint)
        binding.suggestionScroll.contentDescription = state.gradeSuggestionMessage
        if (!readyOrMulti || state.gradeSuggestionMode != GradeSuggestionMode.MULTIPLE) return
        for (s in state.gradeSuggestions) {
            val chip = TextView(this)
            val levelWord = confidenceWord(s.level)
            val text = SpannableString("${s.value} · $levelWord")
            text.setSpan(RelativeSizeSpan(1.22f), 0, s.value.toString().length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            chip.text = text
            chip.textSize = 14f
            chip.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            chip.includeFontPadding = false
            chip.gravity = Gravity.CENTER
            chip.setPadding(dp(10), dp(6), dp(10), dp(6))
            chip.minHeight = dp(36)
            chip.isClickable = true
            chip.isFocusable = true
            val bgRes = when (s.level) {
                GradeConfidenceLevel.HIGH -> R.drawable.bg_suggestion_chip_high
                GradeConfidenceLevel.MEDIUM -> R.drawable.bg_suggestion_chip_medium
                GradeConfidenceLevel.LOW -> R.drawable.bg_suggestion_chip_low
            }
            val textRes = when (s.level) {
                GradeConfidenceLevel.HIGH -> R.color.suggestion_text_high
                GradeConfidenceLevel.MEDIUM -> R.color.suggestion_text_medium
                GradeConfidenceLevel.LOW -> R.color.suggestion_text_low
            }
            chip.setBackgroundResource(bgRes)
            chip.setTextColor(ContextCompat.getColorStateList(this, textRes))
            chip.contentDescription = "红笔候选 ${s.value}，相对置信$levelWord，点按填入输入框，不改其他学生"
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.marginStart = dp(6)
            chip.layoutParams = lp
            chip.setOnClickListener { viewModel.acceptGradeSuggestion(s.candidateId) }
            installPressFeedback(chip)
            binding.suggestionRow.addView(chip)
        }
    }

    private fun maybeRunDebugExport(state: ScanUiState) {
        if (!debugExportNow || debugExportStarted || !state.hasRoster || state.loading) return
        debugExportStarted = true
        lifecycleScope.launch {
            val result = runCatching { viewModel.buildExportPackage() }
            result.onSuccess { pkg ->
                if (pkg.zipBytes != null && pkg.status != "BLOCKED") {
                    val dir = withContext(Dispatchers.IO) {
                        File(getExternalFilesDir(null), "exports").also { it.mkdirs() }
                    }
                    withContext(Dispatchers.IO) { File(dir, pkg.fileName).writeBytes(pkg.zipBytes) }
                    android.util.Log.i(
                        "GradeScanDebugExport",
                        "status=${pkg.status} bytes=${pkg.zipBytes.size} recorded=${pkg.recordedCount} warnings=${pkg.openWarnings} blockers=${pkg.openBlockers} file=${pkg.fileName}"
                    )
                } else {
                    android.util.Log.i("GradeScanDebugExport", "status=${pkg.status} blockers=${pkg.openBlockers} no zip")
                }
            }.onFailure { android.util.Log.e("GradeScanDebugExport", "failed ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    private fun renderHistory(items: List<HistoryItem>) {
        val historyContent = findViewById<LinearLayout>(R.id.drawerHistoryContent)
        historyContent.removeAllViews()
        if (items.isEmpty()) {
            val tv = TextView(this).apply {
                text = "尚无已离开的学生"
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(dp(16), dp(6), dp(16), dp(6))
            }
            historyContent.addView(tv)
            return
        }
        for ((idx, item) in items.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(5), dp(2), dp(5), dp(2))
                setBackgroundResource(R.drawable.bg_history_row)
                isClickable = true
                isFocusable = true
            }
            val name = TextView(this).apply {
                text = item.name
                textSize = 14f
                setTextColor(getColor(R.color.ink))
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val hasGrade = item.gradeValue != null
            val badge = TextView(this).apply {
                text = item.gradeValue?.toString() ?: "—"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minWidth = dp(38)
                setPadding(dp(9), dp(2), dp(9), dp(2))
                includeFontPadding = false
                setBackgroundResource(R.drawable.bg_status_pill)
                backgroundTintList = ColorStateList.valueOf(getColor(if (hasGrade) R.color.saved_green_bg else R.color.surface_bg))
                setTextColor(getColor(if (hasGrade) R.color.saved_green else R.color.muted))
            }
            row.addView(badge)
            row.contentDescription =
                "${item.name}，${item.className}，成绩 ${item.gradeValue ?: "未录入"}，点按查看成绩历史并修改"
            row.setOnClickListener { openStudentHistory(item) }
            historyContent.addView(row)
            if (idx != items.lastIndex) {
                val divider = View(this)
                divider.setBackgroundColor(getColor(R.color.divider))
                historyContent.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(8); marginEnd = dp(8)
                })
            }
        }
    }

    private fun openStudentHistory(item: HistoryItem) {
        closeSideDrawer()
        lifecycleScope.launch {
            val detail = runCatching { viewModel.studentHistory(item.studentId) }.getOrNull()
            if (isFinishing || isDestroyed) return@launch
            if (detail == null) {
                Toast.makeText(this@MainActivity, "无法读取该学生的成绩记录", Toast.LENGTH_LONG).show()
                return@launch
            }
            StudentHistoryDialog(
                host = this@MainActivity,
                initialDetail = detail,
                loadDetail = { viewModel.studentHistory(item.studentId) },
                saveGrade = { value, relatedAuditId ->
                    viewModel.applyHistoricalGrade(item.studentId, value, relatedAuditId)
                },
                onEnterIdentity = { studentId ->
                    viewModel.manualAssign(studentId)
                    Toast.makeText(
                        this@MainActivity, "已进入 ${detail.name} 的身份空间", Toast.LENGTH_SHORT
                    ).show()
                },
            ).show()
        }
    }

    private fun openSideDrawer() {
        updateDrawerTorchStatus()
        binding.drawerLayout.openDrawer(GravityCompat.START, true)
    }

    private fun closeSideDrawer() {
        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START, true)
        }
        clearDrawerSearch()
    }

    private fun openRightDrawer() {
        updateDrawerTorchStatus()
        renderRedRecommendSetting(viewModel.ui.value)
        binding.drawerLayout.openDrawer(GravityCompat.END, true)
    }

    private fun closeRightDrawer() {
        if (binding.drawerLayout.isDrawerOpen(GravityCompat.END)) {
            binding.drawerLayout.closeDrawer(GravityCompat.END, true)
        }
    }

    // ---------- left drawer: identity search + history (query empty shows history) ----------

    private fun initDrawerSearch() {
        val search = findViewById<EditText>(R.id.drawerSearch)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { refreshDrawerSearch() }
        })
        search.setOnEditorActionListener { _, _, _ ->
            hideDrawerKeyboard()
            true
        }
    }

    /** Query non-empty: roster matches for manual assignment; empty: history list. */
    private fun refreshDrawerSearch() {
        val query = findViewById<EditText>(R.id.drawerSearch).text.toString().trim()
        val results = findViewById<View>(R.id.drawerSearchResults)
        val historySection = findViewById<View>(R.id.drawerHistorySection)
        if (query.isEmpty()) {
            results.visibility = View.GONE
            historySection.visibility = View.VISIBLE
            renderHistory(viewModel.ui.value.history)
        } else {
            historySection.visibility = View.GONE
            results.visibility = View.VISIBLE
            renderSearchResults(query)
        }
    }

    private fun renderSearchResults(query: String) {
        val caption = findViewById<TextView>(R.id.drawerSearchCaption)
        val rows = findViewById<LinearLayout>(R.id.drawerSearchRows)
        val search = findViewById<EditText>(R.id.drawerSearch)
        val candidates = viewModel.candidatesForManual(query)
        rows.removeAllViews()
        caption.text = when {
            candidates.isEmpty() -> "没有匹配的学生"
            candidates.size >= 50 -> "匹配结果较多 · 仅显示前 50 人 · 可继续输入缩小范围"
            else -> "匹配 ${candidates.size} 人 · 点按指定当前学生"
        }
        if (candidates.isEmpty()) return
        for (c in candidates) {
            val numberText = c.studentNumber?.let { "学号 $it" } ?: "学号 名单未提供"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setBackgroundResource(R.drawable.bg_history_row)
                isClickable = true
                isFocusable = true
                contentDescription = "${c.name}，${c.className}，$numberText，点按指定为当前学生"
            }
            row.addView(TextView(this).apply {
                text = c.name
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.ink))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
            })
            row.addView(TextView(this).apply {
                text = "${c.className} · $numberText"
                textSize = 12f
                setTextColor(getColor(R.color.m3_on_surface_variant))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            })
            row.setOnClickListener {
                // Same audited MANUAL path as before (original OCR evidence + source are recorded).
                viewModel.manualAssign(c.studentId)
                hideDrawerKeyboard()
                search.setText("")
                closeSideDrawer()
                Toast.makeText(this, "已人工指定：${c.name}", Toast.LENGTH_SHORT).show()
            }
            rows.addView(row)
        }
    }

    private fun clearDrawerSearch() {
        val search = findViewById<EditText?>(R.id.drawerSearch) ?: return
        if (search.text.isNotEmpty()) search.setText("")
        search.clearFocus()
        hideDrawerKeyboard()
    }

    private fun hideDrawerKeyboard() {
        val search = findViewById<EditText?>(R.id.drawerSearch) ?: return
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
    }

    private fun updateDrawerTorchStatus() {
        val on = scanner.isTorchRequested
        drawerTorchStatus?.text = if (on) "开" else "关"
        drawerTorchStatus?.setTextColor(getColor(if (on) R.color.m3_primary else R.color.m3_on_surface_variant))
    }

    /** MD3 modal end settings drawer: camera helpers, task info, verification/import actions. */
    private fun buildRightDrawer() {
        val items = findViewById<LinearLayout>(R.id.rightDrawerItems)
        items.removeAllViews()
        findViewById<TextView>(R.id.rightDrawerClose).setOnClickListener { closeRightDrawer() }
        val openRosterAction = {
            openRoster.launch(arrayOf("application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream"))
        }
        addDrawerSection(items, "相机辅助")
        val redRow = addDrawerSwitchRow(
            items, "红笔推荐", "开启后自动推荐并填入成绩；手动输入后本轮不再自动填", R.drawable.ic_edit,
        ) {
            if (!viewModel.ui.value.trainingModeEnabled) {
                viewModel.setGradeRecommendationEnabled(!viewModel.ui.value.redRecommendEnabled)
            }
        }
        redRecommendRow = redRow.first
        redRecommendSwitch = redRow.second
        drawerTorchStatus = addDrawerItem(items, "闪光灯常亮", R.drawable.ic_flashlight, "关", closeBefore = false) {
            toggleTorch()
        }
        addDrawerItem(items, "重启相机预览", R.drawable.ic_refresh) { scanner.stop(); startCamera() }
        addDrawerSection(items, "学习模式")
        val trainingPair = addDrawerSwitchRow(
            items, "训练模式",
            "开启后左下变为“拍照”键；拍下识别区后输入真实成绩保存为本地训练样本，仅本机保存",
            R.drawable.ic_photo_camera,
        ) {
            viewModel.setTrainingModeEnabled(!viewModel.ui.value.trainingModeEnabled)
        }
        trainingRow = trainingPair.first
        trainingSwitch = trainingPair.second
        addDrawerSection(items, "当前任务")
        addDrawerItem(items, "批次信息与进度", R.drawable.ic_info) { showBatchInfo(viewModel.ui.value) }
        addDrawerItem(items, "名单与班级", R.drawable.ic_classes) { showClasses(viewModel.ui.value) }
        addDrawerSection(items, "核对与名单")
        addDrawerItem(items, "异常、结算与导出", R.drawable.ic_warning) { runSettlementAndShow() }
        addDrawerItem(items, "导入或切换 Excel 名单", R.drawable.ic_upload) { openRosterAction() }
        addDrawerSection(items, "数据管理")
        addDrawerItem(items, "清除已录入数据", R.drawable.ic_delete, danger = true) {
            confirmClearEnteredData()
        }
        addDrawerItem(items, "清除已加载的表格", R.drawable.ic_delete_sweep, danger = true) {
            confirmClearLoadedRoster()
        }
        addDrawerNote(items, "清除操作不可恢复；已导出或分享到其他 App 的 ZIP 不受影响。")
        addDrawerSection(items, "关于与支持")
        addDrawerItem(
            items, "检查更新", R.drawable.ic_refresh, trailing = "v${ScanViewModel.APP_VERSION}"
        ) { checkForUpdates() }
        addDrawerItem(items, "GitHub 主页", R.drawable.ic_github) { openGitHubHome() }
        addDrawerItem(items, "捐赠与致谢", R.drawable.ic_favorite) {
            startActivity(Intent(this@MainActivity, ThanksActivity::class.java))
        }
        addDrawerNote(items, "仅在点击“检查更新”或打开 GitHub 链接时联网；成绩与名单不会上传。")
    }

    private fun addDrawerSwitchRow(
        parent: LinearLayout, title: String, subtitle: String, iconRes: Int, onClick: () -> Unit,
    ): Pair<View, SwitchCompat> {
        val row = layoutInflater.inflate(R.layout.view_drawer_switch_row, parent, false)
        row.findViewById<ImageView>(R.id.drawerSwitchIcon).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(getColor(R.color.m3_on_surface_variant))
        }
        row.findViewById<TextView>(R.id.drawerSwitchTitle).text = title
        row.findViewById<TextView>(R.id.drawerSwitchSubtitle).text = subtitle
        val sw = row.findViewById<SwitchCompat>(R.id.drawerSwitch)
        row.setOnClickListener { onClick() }
        parent.addView(row)
        renderRedRecommendSetting(viewModel.ui.value)
        renderTrainingSetting(viewModel.ui.value)
        return row to sw
    }

    private fun addDrawerSection(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.TextAppearance_GradeScan_LabelMedium)
            setTextColor(getColor(R.color.m3_primary))
            setPadding(dp(16), dp(16), dp(16), dp(6))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun addDrawerNote(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            setTextAppearance(R.style.TextAppearance_GradeScan_LabelSmall)
            setTextColor(getColor(R.color.m3_on_surface_variant))
            setLineSpacing(0f, 1.15f)
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun addDrawerItem(
        parent: LinearLayout, title: String, iconRes: Int, trailing: String? = null,
        closeBefore: Boolean = true, danger: Boolean = false, onClick: () -> Unit,
    ): TextView? {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            minimumHeight = dp(56)
            setBackgroundResource(R.drawable.bg_drawer_item)
            isClickable = true
            isFocusable = true
        }
        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(
                getColor(if (danger) R.color.m3_error else R.color.m3_on_surface_variant)
            )
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        row.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.TextAppearance_GradeScan_LabelLarge)
            setTextColor(getColor(if (danger) R.color.m3_error else R.color.m3_on_surface))
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        var statusView: TextView? = null
        if (trailing != null) {
            statusView = TextView(this).apply {
                text = trailing
                setTextAppearance(R.style.TextAppearance_GradeScan_LabelMedium)
                setTextColor(getColor(R.color.m3_on_surface_variant))
                includeFontPadding = false
                setPadding(dp(8), 0, dp(4), 0)
            }
            row.addView(statusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        row.setOnClickListener {
            if (closeBefore) closeRightDrawer()
            onClick()
        }
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return statusView
    }

    private fun confirmClearEnteredData() {
        val state = viewModel.ui.value
        if (!state.hasRoster) {
            Toast.makeText(this, "尚未加载表格", Toast.LENGTH_SHORT).show()
            return
        }
        if (state.gradedCount == 0 && state.scannedCount == 0) {
            Toast.makeText(this, "当前没有已录入数据", Toast.LENGTH_SHORT).show()
            return
        }
        val message = buildString {
            append("将清除当前表格“${state.taskTitle ?: "未命名"}”的全部已录入数据：\n")
            append("• ${state.gradedCount} 个有效成绩、所有草稿、成绩修订与审计记录\n")
            append("• ${state.scannedCount} 名学生的扫描激活记录、OCR 观察与异常清单\n")
            append("• 该任务的扫描会话、OCR 候选与结算记录\n\n")
            append("名单、班级、学生工作区与原始 Excel 副本会保留，可以重新扫描录入。\n")
            append("已保存或分享到其他 App 的文件不受影响。此操作不可恢复。")
        }
        M3AlertDialog(
            host = this,
            title = "清除已录入数据？",
            message = message,
            actions = listOf(
                M3DialogAction("取消"),
                M3DialogAction("清除数据", role = M3DialogActionRole.DANGER) {
                    performClearEnteredData()
                },
            ),
        ).show()
    }

    private fun confirmClearLoadedRoster() {
        val state = viewModel.ui.value
        if (!state.hasRoster) {
            Toast.makeText(this, "尚未加载表格", Toast.LENGTH_SHORT).show()
            return
        }
        val message = buildString {
            append("将从 App 中移除当前加载的表格“${state.taskTitle ?: "未命名"}”：\n")
            append("• 当前任务、${state.studentCount} 名学生的名单关联和 ${state.classCount} 个班级批次\n")
            append("• 所有学生工作区、${state.gradedCount} 个有效成绩、草稿、审计、扫描记录与异常清单\n")
            append("• 如果原始 Excel 没有其他任务使用，也会删除 App 私有副本\n\n")
            append("其他已导入任务不受影响；已保存或分享到其他 App 的 ZIP/Excel 不受影响。")
            append("重新导入同一份 Excel 可以恢复名单（成绩不会恢复）。\n")
            append("此操作不可恢复。")
        }
        M3AlertDialog(
            host = this,
            title = "清除已加载的表格？",
            message = message,
            actions = listOf(
                M3DialogAction("取消"),
                M3DialogAction("清除表格", role = M3DialogActionRole.DANGER) {
                    performClearLoadedRoster()
                },
            ),
        ).show()
    }

    private fun performClearEnteredData() {
        if (dataMutationInProgress) {
            Toast.makeText(this, "正在执行清除操作，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        dataMutationInProgress = true
        lifecycleScope.launch {
            val result = viewModel.clearEnteredData()
            dataMutationInProgress = false
            result.onSuccess {
                pendingExport = null
                Toast.makeText(this@MainActivity, "已清除当前表格的已录入数据", Toast.LENGTH_LONG).show()
            }.onFailure { e ->
                Toast.makeText(
                    this@MainActivity,
                    "清除失败：${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun performClearLoadedRoster() {
        if (dataMutationInProgress) {
            Toast.makeText(this, "正在执行清除操作，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        dataMutationInProgress = true
        lifecycleScope.launch {
            val result = viewModel.clearLoadedRoster()
            dataMutationInProgress = false
            result.onSuccess {
                pendingExport = null
                Toast.makeText(this@MainActivity, "已清除已加载的表格", Toast.LENGTH_LONG).show()
            }.onFailure { e ->
                Toast.makeText(
                    this@MainActivity,
                    "清除失败：${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun shareExportToWeChat(pkg: ExportPackage) {
        val bytes = pkg.zipBytes
        if (bytes == null) {
            Toast.makeText(this, "导出包为空，无法分享", Toast.LENGTH_LONG).show()
            return
        }
        pendingExport = null
        lifecycleScope.launch {
            val prepared = runCatching {
                withContext(Dispatchers.IO) {
                    ExportShareStore.prepare(cacheDir, pkg.fileName, bytes)
                }
            }
            prepared.onFailure { e ->
                Toast.makeText(
                    this@MainActivity,
                    "准备微信分享失败：${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            val file = prepared.getOrNull() ?: return@launch
            val uri = runCatching {
                FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
            }.getOrElse { e ->
                Toast.makeText(
                    this@MainActivity,
                    "无法准备分享链接：${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            val base = Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, pkg.fileName)
                clipData = ClipData.newRawUri("gradescan-export", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setPackage("com.tencent.mm")
            }
            for (mime in listOf("application/zip", "*/*")) {
                val intent = Intent(base).setType(mime)
                try {
                    runCatching {
                        grantUriPermission(
                            "com.tencent.mm", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    startActivity(intent)
                    Toast.makeText(
                        this@MainActivity, "已打开微信，请选择朋友发送", Toast.LENGTH_LONG
                    ).show()
                    return@launch
                } catch (_: Exception) {
                    // WeChat may be absent or may not accept the first MIME type; try the next.
                }
            }
            Toast.makeText(
                this@MainActivity,
                "无法拉起微信。请确认已安装微信后重试。",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun checkForUpdates() {
        if (updateCheckInProgress) {
            Toast.makeText(this, "正在检查更新，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        updateCheckInProgress = true
        Toast.makeText(this, "正在检查 GitHub Release…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val update = try {
                GitHubReleaseChecker.checkForUpdate(ScanViewModel.APP_VERSION)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateCheckResult.Failure("检查更新失败：${e.message ?: e.javaClass.simpleName}")
            }
            updateCheckInProgress = false
            if (isFinishing || isDestroyed) return@launch
            when (update) {
                is UpdateCheckResult.UpdateAvailable -> showUpdateAvailable(update)
                is UpdateCheckResult.UpToDate -> M3AlertDialog(
                    host = this@MainActivity,
                    title = "已是最新版本",
                    message = "当前版本：v${update.currentVersion}\n" +
                        (update.latestTag?.let { "GitHub 最新 Release：$it\n" } ?: "") +
                        "\n未发现比当前版本更新的 Release（包含预发布版）。",
                    actions = listOf(M3DialogAction("好的")),
                ).show()
                is UpdateCheckResult.Failure -> M3AlertDialog(
                    host = this@MainActivity,
                    title = "检查更新失败",
                    message = update.message + "\n\n当前版本：v${ScanViewModel.APP_VERSION}\n" +
                        "你仍可以打开发布页面手动查看更新。",
                    actions = listOf(
                        M3DialogAction("关闭"),
                        M3DialogAction("打开 Releases", role = M3DialogActionRole.PRIMARY) {
                            openUrl(GitHubReleaseChecker.RELEASES_PAGE_URL)
                        },
                    ),
                ).show()
            }
        }
    }

    private fun showUpdateAvailable(update: UpdateCheckResult.UpdateAvailable) {
        val latest = update.latest
        val notes = latest.body.trim().take(3000).ifEmpty { "（该 Release 没有附带更新说明）" }
        val message = buildString {
            append("当前版本：v${update.currentVersion}\n")
            append("最新版本：${latest.tag}")
            if (latest.name.isNotBlank() && latest.name != latest.tag) append(" · ${latest.name}")
            append("\n类型：${if (latest.prerelease) "预发布版（Pre-release）" else "正式版"}\n")
            latest.publishedAt?.let { append("发布时间：${formatPublishedAt(it)}\n") }
            append("\n更新说明：\n")
            append(notes)
            append(if (latest.body.length > 3000) "\n…（内容已截断，完整说明见发布页）" else "")
            append("\n\n可在发布页下载 APK，再按系统提示安装。")
        }
        M3AlertDialog(
            host = this,
            title = "发现新版本 ${latest.tag}",
            message = message,
            actions = listOf(
                M3DialogAction("稍后"),
                M3DialogAction("打开发布页", role = M3DialogActionRole.PRIMARY) {
                    openUrl(latest.htmlUrl)
                },
            ),
        ).show()
    }

    private fun openGitHubHome() {
        openUrl(GitHubReleaseChecker.REPO_URL)
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "未找到可打开链接的浏览器", Toast.LENGTH_LONG).show()
        }
    }

    private fun formatPublishedAt(raw: String): String = runCatching {
        java.time.Instant.parse(raw)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }.getOrDefault(raw)

    private fun toggleTorch() {
        if (!scanner.isActive) {
            Toast.makeText(this, "相机尚未就绪，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        val target = !scanner.isTorchRequested
        scanner.setTorchEnabled(target) { ok, error ->
            updateDrawerTorchStatus()
            val msg = com.gradescan.local.ui.TorchFeedback.resultMessage(target, ok, error)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showBatchInfo(state: ScanUiState) {
        val msg = if (!state.hasRoster) "尚未导入名单" else buildString {
            append("${state.taskTitle}\n")
            append("工作表：${state.sheetName} · 格式：${state.format}\n")
            append("成绩列：${state.gradeColumnHeader}\n")
            append("学生 ${state.studentCount} 人 · 班级 ${state.classCount} 个\n")
            append("已扫描激活：${state.scannedCount} 人 · 已有有效成绩：${state.gradedCount} 人\n")
            if (state.actualFrame.isNotBlank()) append("相机分析帧：${state.actualFrame}\n")
            append("当前任务仅保存在本机 Room；除主动检查更新或打开 GitHub 链接外不联网，成绩不会上传。")
        }
        M3AlertDialog(
            host = this,
            title = "批次信息 / 进度",
            message = msg,
            actions = listOf(M3DialogAction("好的")),
        ).show()
    }

    private fun showClasses(state: ScanUiState) {
        if (!state.hasRoster) {
            Toast.makeText(this, "尚未导入名单", Toast.LENGTH_SHORT).show()
            return
        }
        val msg = state.classes.joinToString("\n") { "${it.name} · ${it.studentCount} 人" }
        M3AlertDialog(
            host = this,
            title = "名单与班级（${state.classCount} 个班）",
            message = msg,
            actions = listOf(M3DialogAction("关闭")),
        ).show()
    }

    private fun runSettlementAndShow() {
        if (!viewModel.ui.value.hasRoster) {
            Toast.makeText(this, "尚未导入名单", Toast.LENGTH_SHORT).show()
            return
        }
        binding.scanStatus.text = "正在核验名单/成绩/审计并构建结算包…"
        lifecycleScope.launch {
            val result = runCatching { viewModel.buildExportPackage() }
            result.onFailure {
                M3AlertDialog(
                    host = this@MainActivity,
                    title = "结算失败",
                    message = it.message ?: it.javaClass.simpleName,
                    actions = listOf(M3DialogAction("关闭")),
                ).show()
            }.onSuccess { pkg ->
                if (pkg.status == "BLOCKED" || pkg.zipBytes == null) {
                    M3AlertDialog(
                        host = this@MainActivity,
                        title = "禁止结算：存在阻断异常",
                        message = pkg.summary + "\n\n阻断项：\n" +
                            pkg.blockerMessages.joinToString("\n").take(2500),
                        actions = listOf(M3DialogAction("关闭")),
                    ).show()
                } else {
                    pendingExport = pkg
                    val hash = com.gradescan.local.domain.settlement.ExportBuilder.sha256(pkg.zipBytes).take(16)
                    val message = buildString {
                        append(pkg.summary)
                        append("\n\n文件：${pkg.fileName}\n大小：${pkg.zipBytes.size} 字节\nZIP SHA-256：$hash…\n\n")
                        append("包内含 manifest.json、HARNESS_README.md、students.json、grades.csv、exceptions.json、audit_log.json，")
                        append("以及可用的 source_workbook.xls/xlsx 原始工作簿副本；不含训练样本或裁剪图。\n\n")
                        append("“保存 ZIP…”使用系统文件选择器；“分享到微信”会把该 ZIP 交给微信分享给朋友。")
                    }
                    M3AlertDialog(
                        host = this@MainActivity,
                        title = "导出包已就绪",
                        message = message,
                        actions = listOf(
                            M3DialogAction("分享到微信", role = M3DialogActionRole.PRIMARY) {
                                shareExportToWeChat(pkg)
                            },
                            M3DialogAction("保存 ZIP…") { createExportDocument.launch(pkg.fileName) },
                            M3DialogAction("取消") { pendingExport = null },
                        ),
                        onCancel = { pendingExport = null },
                    ).show()
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun displayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    companion object {
        fun InputStream.readLimited(max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = read(buf)
                if (n < 0) break
                total += n
                if (total > max) error("文件超过 ${max / 1024 / 1024}MB 限制")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
