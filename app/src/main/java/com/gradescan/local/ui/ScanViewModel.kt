package com.gradescan.local.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gradescan.local.GradeScanApp
import com.gradescan.local.data.ClassSummary
import com.gradescan.local.data.ExportShareStore
import com.gradescan.local.data.GradeRepository
import com.gradescan.local.data.RosterImportResult
import com.gradescan.local.data.db.AuditEventEntity
import com.gradescan.local.data.db.ExceptionCaseEntity
import com.gradescan.local.data.db.IdentityEpisodeEntity
import com.gradescan.local.data.db.ModelVersionEntity
import com.gradescan.local.data.db.OcrCandidateEntity
import com.gradescan.local.data.db.OcrObservationEntity
import com.gradescan.local.data.db.ScanEventEntity
import com.gradescan.local.data.db.ScanSessionEntity
import com.gradescan.local.data.db.StudentWorkspaceEntity
import com.gradescan.local.data.training.TrainingSampleStore
import com.gradescan.local.domain.identity.CandidateAssessment
import com.gradescan.local.domain.identity.IdentityAssessment
import com.gradescan.local.domain.identity.IdentityEngine
import com.gradescan.local.domain.identity.IdentitySearch
import com.gradescan.local.domain.identity.Normalizer
import com.gradescan.local.domain.identity.RosterIndex
import com.gradescan.local.domain.ocr.RosterAwareEvidenceExtractor
import com.gradescan.local.domain.grade.GradeConfidenceLevel
import com.gradescan.local.domain.grade.GradeAutoFillPolicy
import com.gradescan.local.domain.grade.GradeFrameObservation
import com.gradescan.local.domain.grade.GradeModelMetadata
import com.gradescan.local.domain.grade.GradeSuggestionController
import com.gradescan.local.domain.grade.GradeSuggestionConfig
import com.gradescan.local.domain.grade.GradeSuggestionMode
import com.gradescan.local.domain.grade.GradeSuggestionSnapshot
import com.gradescan.local.domain.model.DecisionSource
import com.gradescan.local.domain.model.GradeInputSources
import com.gradescan.local.domain.model.GradeRules
import com.gradescan.local.domain.model.IdentityState
import com.gradescan.local.domain.model.ParsedFields
import com.gradescan.local.domain.model.RosterStudent
import com.gradescan.local.domain.model.ScanFrameResult
import com.gradescan.local.domain.settlement.ExportBuilder
import com.gradescan.local.domain.settlement.ExportPackage
import com.gradescan.local.domain.training.TrainingCapture
import com.gradescan.local.domain.training.TrainingSampleNaming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.TreeMap
import java.util.UUID

data class StudentCard(
    val studentId: String,
    val name: String,
    val className: String,
    val studentNumber: String?,
    val classId: String,
    val batchId: String,
    val workspaceId: String,
)

data class ManualCandidate(
    val studentId: String,
    val name: String,
    val className: String,
    val studentNumber: String?,
)

data class HistoryItem(
    val workspaceId: String,
    val studentId: String,
    val name: String,
    val className: String,
    val studentNumber: String?,
    val gradeValue: Int?,
    val updatedAt: Long?,
    val activationCount: Int,
)

/** A stable, persisted OCR candidate offered as a tap-only suggestion (never an effective grade). */
data class GradeSuggestionUi(
    val candidateId: String,
    val value: Int,
    val level: GradeConfidenceLevel,
    val stableFrames: Int,
    val rank: Int,
)

data class ScanUiState(
    val loading: Boolean = true,
    val hasRoster: Boolean = false,
    val taskTitle: String? = null,
    val sheetName: String = "",
    val format: String = "",
    val gradeColumnHeader: String = "",
    val studentCount: Int = 0,
    val classCount: Int = 0,
    val gradedCount: Int = 0,
    val scannedCount: Int = 0,
    val classes: List<ClassSummary> = emptyList(),
    val importBusy: Boolean = false,
    val importError: String? = null,
    val importMessage: String? = null,
    val identityState: IdentityState = IdentityState.IDLE,
    val identityLabel: String = "等待扫描题头",
    val identityReason: String = "",
    val evidenceText: String = "",
    val candidates: List<ManualCandidate> = emptyList(),
    val displayed: StudentCard? = null,
    val activeWorkspaceId: String? = null,
    val inputEnabled: Boolean = false,
    val manualAssigned: Boolean = false,
    val restored: Boolean = false,
    val gradeValue: Int? = null,
    val revision: Long = 0,
    val draftText: String = "",
    val saved: Boolean = true,
    val saveError: String? = null,
    val statusMessage: String = "请把题头姓名放入识别框",
    val history: List<HistoryItem> = emptyList(),
    val cameraError: String? = null,
    val lastOcrLatencyMs: Long? = null,
    val actualFrame: String = "",
    val roi: FloatArray = floatArrayOf(0.07f, 0.10f, 0.93f, 0.42f),
    val gradeSuggestions: List<GradeSuggestionUi> = emptyList(),
    val gradeSuggestionMode: GradeSuggestionMode = GradeSuggestionMode.IDLE,
    val gradeSuggestionMessage: String = "等待红笔成绩",
    val gradeRedSeen: Boolean = false,
    val lastGradeLatencyMs: Long? = null,
    /** Camera-helper switch "红笔推荐": ON auto-fills a single stable suggestion unless muted. */
    val redRecommendEnabled: Boolean = true,
    /** Learning mode: exclusive "拍照" key, no auto OCR fill, manual scores label local samples. */
    val trainingModeEnabled: Boolean = false,
    val trainingPendingCount: Int = 0,
    val trainingLabel: Int? = null,
)

/**
 * Application-facing scan session state machine.
 * All frame results / keypad intents / switch decisions are serialized by [actionMutex] so a
 * grade write or identity switch cannot interleave with another.
 */
class ScanViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as GradeScanApp).container
    private val db = container.db
    private val rosterDao = db.rosterDao()
    private val gradeDao = db.gradeDao()
    private val scanDao = db.scanDao()
    private val grades = container.gradeRepository
    private val exportBuilder = ExportBuilder(db, getApplication<Application>().filesDir)

    private val _ui = MutableStateFlow(ScanUiState())
    val ui: StateFlow<ScanUiState> = _ui.asStateFlow()

    private val actionMutex = Mutex()
    private var rosterIndex: RosterIndex? = null
    private var rosterById: Map<String, RosterStudent> = emptyMap()
    private var taskId: String? = null
    private var sessionId: String? = null
    private var engine: IdentityEngine? = null
    private var activeStudent: RosterStudent? = null
    private var activeWorkspaceId: String? = null
    private var activeDecisionSource: DecisionSource = DecisionSource.AUTO
    private var lastSupportMono = 0L
    private var pendingReplacementId: String? = null
    private var pendingReplacementSince = 0L
    /** True once the current active student's header has been absent long enough to allow a next READY identity. */
    private var headerLeftSinceActivation = false
    private var editSessionOpen = false
    private var debounceJob: Job? = null
    private var episodeId: String? = null
    private var episodeStartedUtc = 0L
    private var episodeStartMono = 0L
    private var episodeState: IdentityState? = null
    private var episodeRawSummary: String = ""
    private val gradeSuggestions = GradeSuggestionController(
        GradeSuggestionConfig(captureWindowMs = GRADE_CAPTURE_WINDOW_MS)
    )
    private var redRecommendEnabled: Boolean = container.prefs.redRecommendEnabled
    private var trainingModeEnabled: Boolean = container.prefs.trainingModeEnabled
    private val effectiveRecommendEnabled: Boolean get() = redRecommendEnabled && !trainingModeEnabled
    private data class PendingTrainingCapture(
        val id: String, val imageFile: File, val metaFile: File, val groupKey: String,
        var label: Int? = null,
    )
    private var activeTrainingCapture: PendingTrainingCapture? = null
    /** Controller track id -> persisted ocr_candidate row id. Only currently SUGGESTED rows are mapped. */
    private val mappedSuggestionIds = LinkedHashMap<Long, String>()
    private var bindingGeneration: Long = 0L
    private var activeActivatedMono: Long = 0L
    /**
     * Newest identity frame whose OCR result has been processed. Red-pixel results use the same
     * CameraScanner frameSeq as identity; a grade result that races ahead waits here until its
     * frame's identity disposition is known, so a new student's header can never leak red pixels
     * into the previous workspace.
     */
    private var lastProcessedIdentityFrameSeq: Long = Long.MIN_VALUE
    private val pendingGradeFrames = TreeMap<Long, GradeFrameObservation>()

    init {
        val initialSuggestion = gradeSuggestions.setRecommendationEnabled(effectiveRecommendEnabled)
        _ui.update {
            it.copy(
                redRecommendEnabled = redRecommendEnabled,
                trainingModeEnabled = trainingModeEnabled,
                gradeSuggestionMode = initialSuggestion.mode,
                gradeSuggestionMessage = initialSuggestion.message,
            )
        }
        viewModelScope.launch { actionMutex.withLock { loadActiveTaskLocked() } }
    }

    // ---------- roster/task loading ----------

    private suspend fun loadActiveTaskLocked() {
        val id = container.prefs.activeTaskId
        if (id == null) {
            _ui.update { it.copy(loading = false, hasRoster = false, importMessage = "尚未导入名单") }
            return
        }
        val task = runCatching { rosterDao.getTask(id) }.getOrNull()
        if (task == null) {
            _ui.update { it.copy(loading = false, hasRoster = false) }
            return
        }
        runCatching { grades.recoverPendingDrafts(System.currentTimeMillis()) }
        // Any SUGGESTED row surviving a process kill/activity loss is stale: it can never pop back
        // into a new binding. ACCEPTED/REJECTED rows remain as append-only OCR audit.
        runCatching { scanDao.supersedeAllSuggestedCandidates() }
        ensureGradeModelRegisteredLocked(System.currentTimeMillis())
        val classes = rosterDao.classesForImport(task.rosterImportId)
        val entries = rosterDao.entriesForImport(task.rosterImportId)
        val students = rosterDao.allStudents().associateBy { it.studentId }
        val classById = classes.associateBy { it.classId }
        val indexStudents = entries.mapNotNull { e ->
            val s = students[e.studentId] ?: return@mapNotNull null
            val c = classById[e.classId] ?: return@mapNotNull null
            RosterStudent(
                studentId = s.studentId, classId = c.classId, className = c.nameRaw,
                name = s.displayName, normalizedName = s.normalizedName,
                studentNumber = s.studentNumberRaw, normalizedStudentNumber = s.studentNumberNorm,
                sourceRow = e.sourceRow,
            )
        }
        rosterIndex = RosterIndex(indexStudents)
        rosterById = indexStudents.associateBy { it.studentId }
        engine = IdentityEngine(rosterIndex!!)
        taskId = task.taskId
        val mapping = runCatching { JSONObject(task.columnMappingJson) }.getOrNull()
        val header = mapping?.optJSONObject("grade")?.optString("header").orEmpty()
        val counts = entries.groupingBy { it.classId }.eachCount()
        val classSummaries = classes.map { ClassSummary(it.classId, it.nameRaw, counts[it.classId] ?: 0) }
        val existingSession = scanDao.latestSession(task.taskId)
        val session = if (existingSession != null && existingSession.endedAt == null) existingSession else {
            val newId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            ScanSessionEntity(
                sessionId = newId, taskId = task.taskId, startedAt = now,
                appVersion = APP_VERSION, deviceModel = Build.MODEL,
            ).also { scanDao.upsertSession(it) }
        }
        sessionId = session.sessionId
        container.prefs.lastSessionId = session.sessionId

        resetVolatileState()
        _ui.update {
            it.copy(
                loading = false, hasRoster = true, taskTitle = task.title, sheetName = task.sheetName,
                format = runCatching { rosterDao.getWorkbook(task.workbookId)?.format }.getOrNull().orEmpty(),
                gradeColumnHeader = header, studentCount = entries.size, classCount = classes.size,
                classes = classSummaries, importBusy = false, importError = null,
                statusMessage = "名单已在本机就绪 · 请把题头姓名放入识别框",
                actualFrame = "", lastOcrLatencyMs = null,
            )
        }

        // Restore the last confirmed active workspace (never resurrect volatile OCR evidence).
        val restoredWsId = session.activeWorkspaceId
        if (restoredWsId != null) {
            val ws = gradeDao.getWorkspace(restoredWsId)
            val item = ws?.let { gradeDao.getWorkItem(it.workItemId) }
            val student = ws?.let { rosterById[it.studentId] }
            val restoredEpisode = session.activeEpisodeId?.let { scanDao.getEpisode(it) }
            if (ws != null && item != null && student != null) {
                activeStudent = student
                activeWorkspaceId = ws.workspaceId
                activeDecisionSource = if (restoredEpisode?.decisionSource == "MANUAL") DecisionSource.MANUAL else DecisionSource.AUTO
                lastSupportMono = SystemClock.elapsedRealtime()
                headerLeftSinceActivation = false
                val restoreMono = SystemClock.elapsedRealtime()
                bindingGeneration = session.generation
                activeActivatedMono = restoreMono
                gradeSuggestions.onRestored(ws.workspaceId, session.generation, activeDecisionSource, restoreMono)
                val restoredSuggestionSnap = gradeSuggestions.snapshot()
                val view = grades.getView(ws.workspaceId)
                _ui.update {
                    it.copy(
                        displayed = toCard(student, ws), activeWorkspaceId = ws.workspaceId,
                        inputEnabled = true, restored = true, manualAssigned = activeDecisionSource == DecisionSource.MANUAL,
                        gradeValue = view?.value, draftText = view?.draftText ?: view?.value?.toString().orEmpty(),
                        saved = view?.draftText == null, identityState = IdentityState.READY,
                        identityLabel = "已恢复上次确认的工作区 · 可继续录入", identityReason = "已提交的有效成绩与草稿来自本地数据库",
                        statusMessage = "已恢复上一位确认学生；继续扫描新题头仍按离开/切换规则处理",
                        gradeSuggestions = emptyList(), gradeSuggestionMode = restoredSuggestionSnap.mode,
                        gradeSuggestionMessage = restoredSuggestionSnap.message, gradeRedSeen = false,
                        trainingPendingCount = 0, trainingLabel = null,
                    )
                }
            }
        }
        refreshHistoryAndProgressLocked()
    }

    private fun resetVolatileState() {
        debounceJob?.cancel(); debounceJob = null
        engine?.reset()
        gradeSuggestions.unbind()
        mappedSuggestionIds.clear()
        bindingGeneration = 0L; activeActivatedMono = 0L
        lastProcessedIdentityFrameSeq = Long.MIN_VALUE
        pendingGradeFrames.clear()
        activeStudent = null; activeWorkspaceId = null
        lastSupportMono = 0L; pendingReplacementId = null; pendingReplacementSince = 0L
        headerLeftSinceActivation = false
        editSessionOpen = false
        episodeId = null; episodeStartedUtc = 0L; episodeStartMono = 0L; episodeState = null; episodeRawSummary = ""
        activeTrainingCapture = null
        _ui.update { it.copy(trainingPendingCount = 0, trainingLabel = null) }
    }

    private fun idleSuggestionMessage(): String = when {
        trainingModeEnabled -> "学习模式 · 手动输入真实成绩"
        effectiveRecommendEnabled -> "等待红笔成绩"
        else -> "红笔推荐已关闭 · 可在右侧设置中开启"
    }

    /** Clears every per-student UI field without touching task/roster metadata or camera error. */
    private fun resetActiveStudentUi() {
        _ui.update {
            it.copy(
                identityState = IdentityState.IDLE,
                identityLabel = "等待扫描题头",
                identityReason = "",
                evidenceText = "",
                candidates = emptyList(),
                displayed = null,
                activeWorkspaceId = null,
                inputEnabled = false,
                manualAssigned = false,
                restored = false,
                gradeValue = null,
                revision = 0,
                draftText = "",
                saved = true,
                saveError = null,
                history = emptyList(),
                gradedCount = 0,
                scannedCount = 0,
                statusMessage = "请把题头姓名放入识别框",
                gradeSuggestions = emptyList(),
                gradeSuggestionMode = if (effectiveRecommendEnabled) GradeSuggestionMode.IDLE else GradeSuggestionMode.OFF,
                gradeSuggestionMessage = idleSuggestionMessage(),
                gradeRedSeen = false,
                lastGradeLatencyMs = null,
                trainingPendingCount = 0,
                trainingLabel = null,
            )
        }
    }

    fun importRoster(fileName: String, bytes: ByteArray) {
        viewModelScope.launch {
            actionMutex.withLock {
                _ui.update { it.copy(importBusy = true, importError = null, importMessage = null) }
                val result = runCatching {
                    // Persist any pending input of the old task before replacing it.
                    if (activeWorkspaceId != null) flushActiveDraftLocked(System.currentTimeMillis())
                    withContext(Dispatchers.IO) {
                        container.rosterImporter.importWorkbook(fileName, bytes, System.currentTimeMillis())
                    }
                }
                result.onSuccess { r ->
                    retireAllSuggestionsLocked("SUPERSEDED")
                    gradeSuggestions.unbind()
                    activeTrainingCapture = null
                    container.prefs.activeTaskId = r.taskId
                    _ui.update {
                        it.copy(
                            importBusy = false, importMessage = importResultMessage(r),
                            taskTitle = r.title, displayed = null, activeWorkspaceId = null,
                            inputEnabled = false, gradeValue = null, draftText = "", saved = true,
                            history = emptyList(), identityState = IdentityState.IDLE,
                            identityLabel = "等待扫描题头", candidates = emptyList(),
                            evidenceText = "", restored = false, manualAssigned = false,
                            gradeSuggestions = emptyList(),
                            gradeSuggestionMode = if (effectiveRecommendEnabled) GradeSuggestionMode.IDLE else GradeSuggestionMode.OFF,
                            gradeSuggestionMessage = when {
                                trainingModeEnabled -> "学习模式 · 手动输入真实成绩"
                                effectiveRecommendEnabled -> "等待红笔成绩"
                                else -> "红笔推荐已关闭 · 可在右侧设置中开启"
                            },
                            gradeRedSeen = false, lastGradeLatencyMs = null,
                            trainingPendingCount = 0, trainingLabel = null,
                        )
                    }
                    loadActiveTaskLocked()
                }.onFailure { e ->
                    _ui.update { it.copy(importBusy = false, importError = "导入失败：${e.message ?: e.javaClass.simpleName}") }
                }
            }
        }
    }

    private fun importResultMessage(r: RosterImportResult): String {
        val sb = StringBuilder()
        sb.append(if (r.alreadyImported) "任务已存在，直接打开" else "导入成功（仅本机解析）")
        sb.append(" · ${r.format} · ${r.sheetName} · ${r.studentCount} 人 / ${r.classCount} 班")
        if (r.warnings.isNotEmpty()) sb.append(" · 提示：").append(r.warnings.joinToString("；"))
        return sb.toString()
    }

    // ---------- destructive maintenance (user-confirmed in the UI) ----------

    /**
     * Clears all grades/drafts/audits/scan activity of the loaded task while keeping the roster,
     * workspaces, task and app-private source workbook. A fresh scan session is opened afterwards.
     */
    suspend fun clearEnteredData(): Result<Unit> = actionMutex.withLock {
        runCatching {
            val tid = taskId ?: error("当前没有已加载的表格")
            _ui.update { it.copy(statusMessage = "正在清除已录入数据…") }
            debounceJob?.cancel(); debounceJob = null
            withContext(Dispatchers.IO) {
                container.dataMaintenance.clearEnteredData(tid, System.currentTimeMillis())
                ExportShareStore.clear(getApplication<Application>().cacheDir)
            }
            resetVolatileState()
            resetActiveStudentUi()
            loadActiveTaskLocked()
            _ui.update { it.copy(statusMessage = "已清除已录入数据 · 名单仍然保留，可重新扫描") }
        }.onFailure { e ->
            _ui.update { it.copy(statusMessage = "清除失败：${e.message ?: e.javaClass.simpleName}") }
        }
    }

    /**
     * Removes the loaded task and its roster/workspace rows. Other tasks are preserved; roster and
     * workbook rows (plus the app-private source workbook file) are removed only when orphaned.
     */
    suspend fun clearLoadedRoster(): Result<Unit> = actionMutex.withLock {
        runCatching {
            val tid = taskId ?: error("当前没有已加载的表格")
            _ui.update { it.copy(statusMessage = "正在清除已加载的表格…") }
            debounceJob?.cancel(); debounceJob = null
            withContext(Dispatchers.IO) {
                container.dataMaintenance.clearLoadedRoster(tid)
                ExportShareStore.clear(getApplication<Application>().cacheDir)
            }
            resetVolatileState()
            rosterIndex = null
            rosterById = emptyMap()
            taskId = null
            sessionId = null
            engine = null
            container.prefs.activeTaskId = null
            container.prefs.lastSessionId = null
            resetActiveStudentUi()
            _ui.update {
                it.copy(
                    loading = false, hasRoster = false, taskTitle = null, sheetName = "", format = "",
                    gradeColumnHeader = "", studentCount = 0, classCount = 0,
                    classes = emptyList(), importBusy = false, importError = null, importMessage = null,
                    actualFrame = "", lastOcrLatencyMs = null,
                    statusMessage = "尚未导入名单 · 已清除已加载的表格",
                )
            }
        }.onFailure { e ->
            _ui.update { it.copy(statusMessage = "清除失败：${e.message ?: e.javaClass.simpleName}") }
        }
    }

    // ---------- camera frames ----------

    fun onScanFrame(frame: ScanFrameResult) {
        viewModelScope.launch { actionMutex.withLock { processFrameLocked(frame) } }
    }

    fun onCameraError(message: String) {
        _ui.update { it.copy(cameraError = message) }
    }

    fun onCameraFrameSize(width: Int, height: Int) {
        _ui.update { it.copy(actualFrame = "${width}×${height}") }
    }

    fun onCameraStarted() {
        _ui.update { it.copy(cameraError = null) }
    }

    private suspend fun processFrameLocked(frame: ScanFrameResult) {
        processIdentityFrameLocked(frame)
        if (frame.frameSeq > lastProcessedIdentityFrameSeq) lastProcessedIdentityFrameSeq = frame.frameSeq
        if (activeWorkspaceId != null) {
            val before = gradeSuggestions.snapshot()
            val after = gradeSuggestions.onTime(frame.atMonoMs)
            if (after !== before) applySuggestionSnapshotLocked(after, null)
        }
        // Red pixels for this frame can now be judged with the identity disposition of this frame.
        drainPendingGradeFramesLocked()
    }

    private suspend fun processIdentityFrameLocked(frame: ScanFrameResult) {
        val index = rosterIndex ?: return
        val eng = engine ?: return
        val nowUtc = frame.atUtcMs
        val mono = frame.atMonoMs
        // Label parser output stays primary; roster-aware fallback recovers unlabelled real headers
        // (e.g. 「学校 新汽5班 姓名」 without 姓名：/班级： labels) by exact roster-name token match.
        val fields = RosterAwareEvidenceExtractor.enrich(frame.fields, frame.rawText, index)
        val usableIdentity = fields.name != null || fields.className != null || fields.studentNumber != null

        // Persist raw observation as evidence/diagnostic only; it is never a grade record.
        val obsId = UUID.randomUUID().toString()
        if (frame.rawText.isNotBlank() || usableIdentity) {
            runCatching {
                scanDao.insertObservation(
                    OcrObservationEntity(
                        observationId = obsId, sessionId = sessionId ?: return,
                        episodeId = episodeId, capturedAtMono = mono, capturedAtUtc = nowUtc,
                        frameSeq = frame.frameSeq, rawText = frame.rawText,
                        parsedFieldsJson = JSONObject().apply {
                            put("name", fields.name ?: JSONObject.NULL)
                            put("className", fields.className ?: JSONObject.NULL)
                            put("studentNumber", fields.studentNumber ?: JSONObject.NULL)
                        }.toString(),
                        engineName = frame.engineName, engineVersion = frame.engineVersion,
                        latencyMs = frame.latencyMs,
                    )
                )
            }
        }
        _ui.update { it.copy(lastOcrLatencyMs = frame.latencyMs) }

        // Header absence only PREPARES for the next identity. It never closes the active workspace
        // or locks the keyboard: after raising a paper to scan, the teacher commonly lowers it and
        // types with both hands while the ROI is empty. Manual input stays bound to the currently
        // active student until a new READY identity is actually accepted and switched to.
        if (activeStudent != null && !headerLeftSinceActivation && mono - lastSupportMono > ABSENCE_MS) {
            markHeaderLeftLocked(nowUtc)
        }

        if (!usableIdentity) {
            if (activeStudent == null) {
                _ui.update {
                    it.copy(identityState = IdentityState.IDLE, identityLabel = "等待扫描题头",
                        evidenceText = "", candidates = emptyList(), inputEnabled = false)
                }
            }
            // With an active workspace, ROI absence is just a miss: keep editing enabled.
            return
        }

        val assessment = eng.observe(fields, mono)
        ensureEpisodeLocked(assessment, frame, obsId)
        val a = activeStudent
        val wasHeaderLeft = headerLeftSinceActivation

        if (a != null) {
            val supports = frameSupports(a, fields)
            if (supports) {
                lastSupportMono = mono
                pendingReplacementId = null
                pendingReplacementSince = 0L
                headerLeftSinceActivation = false
                if (wasHeaderLeft) {
                    // Same student re-enters while still the active workspace: reuse it, no new grade row.
                    logScanEventLocked(
                        "REENTRY", activeWorkspaceId, a.studentId, nowUtc,
                        JSONObject().put("mode", "SAME_ACTIVE_WORKSPACE_REUSED").toString(),
                    )
                }
                // Every supporting identity frame refreshes the bounded grade-capture window. The
                // shared ROI may then be moved onto the red score even though identity OCR stops
                // seeing the header. Reopening after expiry/unsupported starts a clean episode.
                val beforeSupport = gradeSuggestions.snapshot()
                val afterSupport = gradeSuggestions.onIdentitySupports(activeWorkspaceId, mono)
                if (afterSupport !== beforeSupport) applySuggestionSnapshotLocked(afterSupport, null)
            }

            if (!supports) {
                // New/unconfirmed header: retract any grade suggestions for the old active student.
                // Manual keypad remains untouched; only OCR recommendation binding has a gate.
                applySuggestionSnapshotLocked(gradeSuggestions.onIdentityUnsupportedHeader(), null)
                val readyId = assessment.resolvedStudentId
                if (readyId != null && readyId != a.studentId) {
                    val departed = headerLeftSinceActivation || mono - lastSupportMono >= ABSENCE_MS
                    if (departed) {
                        // Previous header already left (or has been silent long enough): a fresh READY
                        // next identity can activate immediately after flushing the old draft.
                        val next = rosterById[readyId]
                        if (next != null) {
                            val switchedNow = activateStudentLocked(
                                next, DecisionSource.AUTO, assessment, nowUtc, mono, "题头离开后新身份 READY"
                            )
                            if (switchedNow) return@processIdentityFrameLocked
                        }
                    } else if (pendingReplacementId == readyId) {
                        if (mono - pendingReplacementSince >= REPLACEMENT_STABLE_MS) {
                            val next = rosterById[readyId]
                            if (next != null) {
                                val switchedNow = activateStudentLocked(
                                    next, DecisionSource.AUTO, assessment, nowUtc, mono, "持续新身份置换"
                                )
                                if (switchedNow) return@processIdentityFrameLocked
                            }
                        }
                    } else {
                        pendingReplacementId = readyId
                        pendingReplacementSince = mono
                    }
                } else if (readyId == null) {
                    pendingReplacementId = null
                    pendingReplacementSince = 0L
                }
            } else {
                pendingReplacementId = null
                pendingReplacementSince = 0L
            }

            // The active workspace stays editable regardless of ROI state or tentative/conflicting
            // readings of a new header. Those only produce weak visual feedback; manual input is a
            // deliberate action for the active student. Automatic grade-OCR suggestions are a
            // separate future feature and must still never bind across an unconfirmed identity.
            val cand = assessment.candidates.firstOrNull { it.student.studentId == a.studentId }
            val replacementPending = pendingReplacementId != null && pendingReplacementId != a.studentId
            val state = when {
                supports -> IdentityState.READY
                replacementPending -> IdentityState.TENTATIVE
                else -> assessment.state
            }
            val label = when {
                replacementPending -> "识别到新身份，确认切换中…（当前学生仍可编辑）"
                !supports && assessment.state == IdentityState.CONFLICT -> "新题头核验冲突 · 当前学生仍可编辑"
                !supports && assessment.state == IdentityState.UNMATCHED -> "新题头未匹配 · 当前学生仍可编辑"
                !supports && assessment.state == IdentityState.TENTATIVE -> "新题头初步匹配 · 当前学生仍可编辑"
                activeDecisionSource == DecisionSource.MANUAL -> "人工指定 · 可录入"
                else -> "可录入 · 持续扫描升级交叉证据"
            }
            val reason = if (supports && activeDecisionSource == DecisionSource.MANUAL) "人工指定确认" else assessment.reason
            _ui.update {
                it.copy(
                    identityState = state, identityLabel = label, identityReason = reason,
                    evidenceText = evidenceText(cand, assessment), candidates = assessment.candidates.map(::toManual),
                    inputEnabled = true, saveError = it.saveError,
                    statusMessage = "输入自动保存 · 移开题头不锁键盘；共用识别框可继续扫红笔成绩",
                )
            }
            logStateTransitionLocked(assessment, frame, nowUtc)
            refreshHistoryAndProgressLocked()
            return
        }

        // No active workspace yet: only READY (or manual assignment) can enable input.
        val readyId = assessment.resolvedStudentId
        if (assessment.state == IdentityState.READY && readyId != null) {
            val next = rosterById[readyId] ?: return
            activateStudentLocked(next, DecisionSource.AUTO, assessment, nowUtc, mono, "READY 自动")
            return
        }
        _ui.update {
            it.copy(
                identityState = assessment.state,
                identityLabel = when (assessment.state) {
                    IdentityState.TENTATIVE -> "初步匹配 · 继续扫描或人工选择"
                    IdentityState.CONFLICT -> "身份冲突 · 不绑定任何学生"
                    IdentityState.UNMATCHED -> "未匹配 · 可手动指定学生"
                    else -> "等待扫描题头"
                },
                identityReason = assessment.reason,
                evidenceText = evidenceText(null, assessment),
                candidates = assessment.candidates.map(::toManual),
                inputEnabled = false,
                statusMessage = "请把题头姓名放入识别框；也可打开左侧栏搜索指定学生",
            )
        }
        logStateTransitionLocked(assessment, frame, nowUtc)
    }

    private fun frameSupports(student: RosterStudent, fields: ParsedFields): Boolean {
        val index = rosterIndex ?: return false
        val n = fields.name?.let(Normalizer::normalizeName)?.takeIf { it.isNotEmpty() }
        if (n != null) {
            val exact = index.byName[n].orEmpty()
            val nameMatches = if (exact.isNotEmpty()) exact.any { it.studentId == student.studentId }
            else index.nearName(n).any { it.studentId == student.studentId }
            if (!nameMatches) return false
        } else {
            // No name in this frame: any exact ID/class corroboration retains the active latched workspace.
            val num = fields.studentNumber?.let(Normalizer::normalizeStudentNumber)
            val cls = fields.className?.let(Normalizer::normalizeClassName)?.takeIf { it.isNotEmpty() }
            val idMatch = num != null && student.normalizedStudentNumber != null && num == student.normalizedStudentNumber
            val classMatch = cls != null && index.classMembers[cls]?.any { it.studentId == student.studentId } == true
            if (!idMatch && !classMatch) return false
        }
        return !frameConflicts(student, fields)
    }

    private fun frameConflicts(student: RosterStudent, fields: ParsedFields): Boolean {
        val index = rosterIndex ?: return false
        val n = fields.name?.let(Normalizer::normalizeName)?.takeIf { it.isNotEmpty() }
        if (n != null) {
            val exact = index.byName[n].orEmpty()
            if (exact.isNotEmpty()) {
                if (exact.none { it.studentId == student.studentId }) return true
            } else if (index.nearName(n).none { it.studentId == student.studentId }) {
                return true
            }
        }
        val num = fields.studentNumber?.let(Normalizer::normalizeStudentNumber)
        if (num != null && student.normalizedStudentNumber != null && num != student.normalizedStudentNumber) return true
        val cls = fields.className?.let(Normalizer::normalizeClassName)?.takeIf { it.isNotEmpty() }
        if (cls != null) {
            val members = index.classMembers[cls]
            if (!members.isNullOrEmpty() && members.none { it.studentId == student.studentId }) return true
        }
        return false
    }

    // ---------- episodes / events / exceptions ----------

    private suspend fun ensureEpisodeLocked(assessment: IdentityAssessment, frame: ScanFrameResult, obsId: String) {
        val nowUtc = frame.atUtcMs
        if (episodeId == null) {
            episodeId = UUID.randomUUID().toString()
            episodeStartedUtc = nowUtc
            episodeStartMono = frame.atMonoMs
            episodeState = null
            episodeRawSummary = frame.rawText.take(500)
        }
        if (episodeState != assessment.state || scanDao.getEpisode(episodeId ?: "") == null) {
            val epId = episodeId ?: return
            val existing = scanDao.getEpisode(epId)
            val row = IdentityEpisodeEntity(
                episodeId = epId, sessionId = sessionId ?: "", startedAt = existing?.startedAt ?: episodeStartedUtc,
                lastObservedAt = nowUtc,
                endedAt = existing?.endedAt,
                endReason = existing?.endReason,
                state = assessment.state.name,
                decisionSource = existing?.decisionSource,
                resolvedStudentId = existing?.resolvedStudentId,
                resolvedWorkspaceId = existing?.resolvedWorkspaceId,
                evidenceSummaryJson = JSONObject().apply {
                    put("reason", assessment.reason)
                    put("candidates", assessment.candidates.size)
                    put("topExactNameFrames", assessment.candidates.firstOrNull()?.exactNameFrames ?: 0)
                    put("topIdFrames", assessment.candidates.firstOrNull()?.idExactFrames ?: 0)
                    put("topClassFrames", assessment.candidates.firstOrNull()?.classExactFrames ?: 0)
                    put("topConflictFrames", assessment.candidates.firstOrNull()?.conflictFrames ?: 0)
                }.toString(),
                representativeObservationId = existing?.representativeObservationId ?: obsId,
                activatedAt = existing?.activatedAt, manualAuditId = existing?.manualAuditId,
            )
            scanDao.upsertEpisode(row)
            episodeState = assessment.state
        }
    }

    private suspend fun logStateTransitionLocked(assessment: IdentityAssessment, frame: ScanFrameResult, nowUtc: Long) {
        val prev = lastLoggedIdentityState
        if (prev == assessment.state) return
        lastLoggedIdentityState = assessment.state
        when (assessment.state) {
            IdentityState.CONFLICT -> {
                logScanEventLocked("IDENTITY_CONFLICT", null, null, nowUtc,
                    JSONObject().put("reason", assessment.reason).put("candidates", assessment.candidates.size).toString())
                raiseExceptionLocked("IDENTITY_CONFLICT", null, null, null, "CONFLICT:${episodeId ?: "none"}",
                    "身份字段冲突，系统未绑定", nowUtc)
            }
            IdentityState.UNMATCHED -> {
                logScanEventLocked("UNMATCHED", null, null, nowUtc,
                    JSONObject().put("rawLength", frame.rawText.length).toString())
                raiseExceptionLocked("UNMATCHED_SCAN", null, null, null, "UNMATCHED:${episodeId ?: "none"}",
                    "扫描到题头但未匹配到学生；原始 OCR 已保留", nowUtc)
            }
            IdentityState.READY -> logScanEventLocked("IDENTITY_READY", activeWorkspaceId, activeStudent?.studentId, nowUtc,
                JSONObject().put("reason", assessment.reason).toString())
            else -> {}
        }
    }
    private var lastLoggedIdentityState: IdentityState? = null

    private suspend fun logScanEventLocked(
        kind: String, workspaceId: String?, studentId: String?, atUtc: Long, payload: String?,
    ) {
        val sid = sessionId ?: return
        val batchId = workspaceId?.let { gradeDao.getWorkspace(it)?.batchId }
        scanDao.insertScanEvent(
            ScanEventEntity(
                scanEventId = UUID.randomUUID().toString(), sessionId = sid, episodeId = episodeId,
                batchId = batchId, workspaceId = workspaceId, studentId = studentId,
                kind = kind, occurredAt = atUtc, payloadJson = payload,
            )
        )
    }

    private suspend fun raiseExceptionLocked(
        type: String, batchId: String?, workspaceId: String?, studentId: String?,
        dedupeKey: String, detail: String, nowUtc: Long,
    ) {
        val tid = taskId ?: return
        if (scanDao.exceptionByKey(dedupeKey) != null) return
        scanDao.upsertException(
            ExceptionCaseEntity(
                exceptionId = UUID.randomUUID().toString(), taskId = tid, batchId = batchId,
                workspaceId = workspaceId, studentId = studentId, type = type, dedupeKey = dedupeKey,
                detailJson = JSONObject().put("detail", detail).put("episodeId", episodeId ?: JSONObject.NULL).toString(),
                createdAt = nowUtc,
            )
        )
    }

    // ---------- workspace activation / switching ----------

    private suspend fun activateStudentLocked(
        student: RosterStudent, source: DecisionSource, assessment: IdentityAssessment?,
        nowUtc: Long, mono: Long, reason: String,
    ): Boolean {
        val tid = taskId ?: return false
        val batch = rosterDao.findBatch(tid, student.classId) ?: run {
            _ui.update { it.copy(statusMessage = "未找到该学生所属班级批次") }; return false
        }
        val workItemId = com.gradescan.local.data.GradeRepository.primaryWorkItemId(batch.batchId, student.studentId)
        val ws = gradeDao.getWorkspaceByWorkItem(workItemId)
            ?: grades.ensurePrimaryWorkspace(batch.batchId, student.studentId, nowUtc)

        // Commit any pending old-workspace input BEFORE activating the new student.
        if (activeWorkspaceId != null) {
            if (!flushActiveDraftLocked(nowUtc)) return false
        }
        // Any still-SUGGESTED OCR candidates belonged to the old binding generation.
        retireAllSuggestionsLocked("SUPERSEDED")
        val previousWs = activeWorkspaceId
        val previousStudent = activeStudent
        if (previousWs != null && previousWs != ws.workspaceId) {
            val previousGrade = grades.getGrade(previousWs)
            if (previousGrade != null && previousGrade.value == null) {
                val pws = gradeDao.getWorkspace(previousWs)
                raiseExceptionLocked(
                    "GRADE_NOT_ENTERED_ON_SWITCH", pws?.batchId, previousWs, previousStudent?.studentId,
                    "NO_GRADE_ON_SWITCH:$previousWs", "上一位学生本轮结束时没有有效成绩", nowUtc,
                )
            }
        }

        val nowCurrent = gradeDao.getWorkspace(ws.workspaceId) ?: ws
        val updatedWs = nowCurrent.copy(
            activationCount = nowCurrent.activationCount + 1,
            firstActivatedAt = nowCurrent.firstActivatedAt ?: nowUtc,
            lastActivatedAt = nowUtc, lastSessionId = sessionId, lastEpisodeId = episodeId,
        )
        gradeDao.updateWorkspace(updatedWs)

        activeStudent = student
        activeWorkspaceId = ws.workspaceId
        activeDecisionSource = source
        pendingReplacementId = null; pendingReplacementSince = 0L
        lastSupportMono = mono
        headerLeftSinceActivation = false
        editSessionOpen = false
        engine?.reset()

        val view = grades.getView(ws.workspaceId)
        val card = toCard(student, updatedWs)
        val session = sessionId?.let { scanDao.getSession(it) }
        val newGeneration = (session?.generation ?: bindingGeneration) + 1L
        if (session != null) {
            scanDao.upsertSession(
                session.copy(
                    activeWorkspaceId = ws.workspaceId, activeEpisodeId = episodeId,
                    generation = newGeneration,
                )
            )
        }
        bindingGeneration = newGeneration
        activeActivatedMono = mono
        gradeSuggestions.onActivated(ws.workspaceId, newGeneration, source, mono)
        val ep = episodeId
        if (ep != null) {
            val old = scanDao.getEpisode(ep)
            val actor = if (source == DecisionSource.MANUAL) "USER" else "SYSTEM"
            val auditId = UUID.randomUUID().toString()
            val seq = gradeDao.maxBatchSeq(updatedWs.batchId) + 1
            val audit = AuditEventEntity(
                auditId = auditId, batchId = updatedWs.batchId, batchSeq = seq,
                workspaceId = updatedWs.workspaceId, studentId = student.studentId,
                eventType = "WORKSPACE_ACTIVATED", actor = actor,
                source = if (source == DecisionSource.MANUAL) "MANUAL_IDENTITY" else "AUTO_IDENTITY",
                afterJson = JSONObject().put("workspaceId", updatedWs.workspaceId)
                    .put("studentId", student.studentId).put("reason", reason)
                    .put("decisionSource", source.name).toString(),
                revision = null, opId = auditId, sessionId = sessionId, episodeId = ep,
                occurredAt = nowUtc, recordedAt = nowUtc,
            )
            gradeDao.insertAudit(audit)
            scanDao.upsertEpisode(
                IdentityEpisodeEntity(
                    episodeId = ep, sessionId = sessionId ?: "", startedAt = old?.startedAt ?: episodeStartedUtc,
                    lastObservedAt = nowUtc, endedAt = null, endReason = null,
                    state = IdentityState.READY.name, decisionSource = source.name,
                    resolvedStudentId = student.studentId, resolvedWorkspaceId = updatedWs.workspaceId,
                    evidenceSummaryJson = old?.evidenceSummaryJson, representativeObservationId = old?.representativeObservationId,
                    activatedAt = nowUtc, manualAuditId = if (source == DecisionSource.MANUAL) auditId else null,
                )
            )
        }
        logScanEventLocked(
            if (updatedWs.activationCount > 1) "REENTRY" else "WORKSPACE_ACTIVATED",
            updatedWs.workspaceId, student.studentId, nowUtc,
            JSONObject().put("reason", reason).put("source", source.name)
                .put("activationCount", updatedWs.activationCount).toString(),
        )
        if (updatedWs.activationCount > 1) {
            logScanEventLocked("WORKSPACE_ACTIVATED", updatedWs.workspaceId, student.studentId, nowUtc,
                JSONObject().put("reason", reason).put("source", source.name).toString())
        }
        lastLoggedIdentityState = null

        _ui.update {
            it.copy(
                displayed = card, activeWorkspaceId = updatedWs.workspaceId, inputEnabled = true,
                restored = false, manualAssigned = source == DecisionSource.MANUAL,
                gradeValue = view?.value, draftText = view?.draftText ?: view?.value?.toString().orEmpty(),
                saved = view?.draftText == null, saveError = null,
                identityState = IdentityState.READY,
                identityLabel = if (source == DecisionSource.MANUAL) "人工指定 · 可录入" else "可录入 · 持续扫描升级交叉证据",
                identityReason = reason, evidenceText = evidenceText(assessment?.candidates?.firstOrNull { c -> c.student.studentId == student.studentId }, assessment),
                candidates = assessment?.candidates?.map(::toManual).orEmpty(),
                statusMessage = if (view?.value != null) "已恢复该学生当前有效成绩 ${view?.value}，可直接修改" else "首次进入该学生工作区 · 输入成绩自动保存",
                trainingPendingCount = 0, trainingLabel = null,
            )
        }
        activeTrainingCapture = null
        applySuggestionSnapshotLocked(gradeSuggestions.snapshot(), null)
        refreshHistoryAndProgressLocked()
        return true
    }

    /**
     * The header left the ROI (or stayed silent long enough). This ONLY records departure evidence
     * and closes the identity-observation episode so a following READY identity may activate.
     * The active workspace, its grade draft/input focus, and the numeric keypad stay untouched.
     */
    private suspend fun markHeaderLeftLocked(nowUtc: Long) {
        val leaving = activeStudent ?: return
        if (headerLeftSinceActivation) return
        headerLeftSinceActivation = true
        pendingReplacementId = null; pendingReplacementSince = 0L
        engine?.reset()
        val leavingWs = activeWorkspaceId
        if (leavingWs != null) logScanEventLocked("HEADER_DEPARTED", leavingWs, leaving.studentId, nowUtc, null)
        episodeId?.let { ep ->
            scanDao.getEpisode(ep)?.let { old ->
                scanDao.upsertEpisode(old.copy(endedAt = nowUtc, endReason = "ABSENT", lastObservedAt = old.lastObservedAt))
            }
        }
        episodeId = null; episodeStartedUtc = 0L; episodeStartMono = 0L; episodeState = null
        lastLoggedIdentityState = null
        _ui.update {
            it.copy(
                inputEnabled = activeWorkspaceId != null, identityState = IdentityState.IDLE,
                identityLabel = "题头已离开 · 可把红笔成绩放入同一识别区",
                identityReason = "移开题头只用于准备切换，不锁键盘；识别区仍可继续扫红笔成绩",
                evidenceText = "", candidates = emptyList(),
                statusMessage = "当前学生仍可录入；可把红笔成绩放入同一识别区，或继续用键盘。识别到新学生才会切换",
            )
        }
        // Already-stable suggestions stay latched for this active workspace; only new results are blocked.
        applySuggestionSnapshotLocked(gradeSuggestions.onHeaderDeparted(), null)
    }

    private fun toCard(student: RosterStudent, ws: StudentWorkspaceEntity): StudentCard =
        StudentCard(student.studentId, student.name, student.className, student.studentNumber, student.classId, ws.batchId, ws.workspaceId)

    private fun toManual(c: CandidateAssessment): ManualCandidate =
        ManualCandidate(c.student.studentId, c.student.name, c.student.className, c.student.studentNumber)

    private fun evidenceText(cand: CandidateAssessment?, assessment: IdentityAssessment?): String {
        val c = cand ?: assessment?.candidates?.firstOrNull() ?: return ""
        return "姓名 ${c.exactNameFrames} 帧${if (c.nearNameFrames > 0) " + 近似 ${c.nearNameFrames}" else ""} · 学号 ${c.idExactFrames} · 班级 ${c.classExactFrames} · 冲突 ${c.conflictFrames}"
    }

    // ---------- manual identity ----------

    fun candidatesForManual(query: String): List<ManualCandidate> {
        return (rosterById.values).map { ManualCandidate(it.studentId, it.name, it.className, it.studentNumber) }
            .filter { m -> IdentitySearch.matches(query, m.name, m.className, m.studentNumber) }
            .sortedWith(compareBy({ it.className }, { it.name }, { it.sourceRowSafe() }))
            .take(50)
    }
    private fun ManualCandidate.sourceRowSafe(): Int = rosterById[studentId]?.sourceRow ?: 0

    fun manualAssign(studentId: String) {
        viewModelScope.launch {
            actionMutex.withLock {
                val student = rosterById[studentId] ?: return@withLock
                val mono = SystemClock.elapsedRealtime()
                val nowUtc = System.currentTimeMillis()
                val fakeAssessment = IdentityAssessment(
                    IdentityState.READY,
                    listOf(CandidateAssessment(student, 0, 0, 0, 0, 0, 0, false)),
                    studentId, mono, "人工指定",
                )
                if (episodeId == null) {
                    episodeId = UUID.randomUUID().toString()
                    episodeStartedUtc = nowUtc; episodeStartMono = mono
                }
                if (activateStudentLocked(student, DecisionSource.MANUAL, fakeAssessment, nowUtc, mono, "人工指定身份")) {
                    _ui.update { it.copy(manualAssigned = true, identityLabel = "人工指定 · 可录入", identityReason = "人工从名单指定，原始 OCR 与操作已记录") }
                }
            }
        }
    }

    // ---------- grade editing / auto-save ----------

    fun onDigit(digit: Char) {
        viewModelScope.launch {
            actionMutex.withLock {
                if (activeWorkspaceId == null || _ui.value.inputEnabled.not()) return@withLock
                if (digit !in '0'..'9') return@withLock
                val current = if (editSessionOpen) _ui.value.draftText else (_ui.value.gradeValue?.toString() ?: "")
                val next = if (!editSessionOpen) digit.toString() else (GradeRules.appendDigit(current, digit) ?: return@withLock)
                muteGradeSuggestionsForManualInputLocked()
                putDraftLocked(next)
            }
        }
    }

    fun onBackspace() {
        viewModelScope.launch {
            actionMutex.withLock {
                if (activeWorkspaceId == null || _ui.value.inputEnabled.not()) return@withLock
                val current = if (editSessionOpen) _ui.value.draftText else (_ui.value.gradeValue?.toString() ?: "")
                val next = GradeRules.backspace(current)
                if (next == current && !editSessionOpen) return@withLock
                muteGradeSuggestionsForManualInputLocked()
                putDraftLocked(next)
            }
        }
    }

    fun onClear() {
        viewModelScope.launch {
            actionMutex.withLock {
                if (activeWorkspaceId == null || _ui.value.inputEnabled.not()) return@withLock
                if (!editSessionOpen && _ui.value.gradeValue == null && _ui.value.draftText.isEmpty()) return@withLock
                muteGradeSuggestionsForManualInputLocked()
                putDraftLocked("")
            }
        }
    }

    private suspend fun putDraftLocked(text: String) {
        val ws = activeWorkspaceId ?: return
        try {
            editSessionOpen = true
            grades.putDraft(ws, text, System.currentTimeMillis(), sessionId, source = "MANUAL_KEYPAD")
            _ui.update {
                it.copy(draftText = text, saved = false, saveError = null, statusMessage = "正在自动保存…")
            }
            scheduleDebounceLocked(ws)
        } catch (e: Exception) {
            _ui.update { it.copy(saveError = "输入未保存：${e.message ?: e.javaClass.simpleName}", statusMessage = "保存失败，请重试") }
        }
    }

    private fun scheduleDebounceLocked(ws: String) {
        debounceJob?.cancel()
        debounceJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            actionMutex.withLock {
                commitDraftLocked(ws, System.currentTimeMillis())
            }
        }
    }

    private suspend fun commitDraftLocked(ws: String, nowUtc: Long): Boolean {
        return try {
            val draft = grades.getDraft(ws)
            if (draft == null) {
                if (ws == activeWorkspaceId) {
                    val g = grades.getGrade(ws)
                    _ui.update { it.copy(saved = true, gradeValue = g?.value, draftText = g?.value?.toString().orEmpty(), saveError = null) }
                }
                return true
            }
            // No explicit override: the persisted draft source decides MANUAL_KEYPAD / OCR_ACCEPT / OCR_AUTO.
            val updated = grades.commitDraft(ws, nowUtc, sessionId = sessionId, episodeId = episodeId) ?: return true
            if (ws == activeWorkspaceId) {
                // Keep the editing session open across debounce commits: a human may type the
                // second digit of a two-digit grade more than one debounce interval after the
                // first. Leaving this true lets the next digit append to the saved value; it is
                // reset when activating another workspace or after a deliberate departure.
                _ui.update {
                    it.copy(
                        gradeValue = updated.value, revision = updated.revision,
                        draftText = updated.value?.toString().orEmpty(), saved = true, saveError = null,
                        statusMessage = when {
                            updated.value == null -> "已保存：当前成绩为空"
                            trainingModeEnabled -> "已自动保存 · 有效成绩 ${updated.value}（学习模式标签）"
                            draft.source == GradeInputSources.OCR_ACCEPT -> "已自动保存 · 有效成绩 ${updated.value}（OCR 建议经人工点选）"
                            draft.source == GradeInputSources.OCR_AUTO -> "已自动保存 · 有效成绩 ${updated.value}（红笔推荐自动填入）"
                            else -> "已自动保存 · 有效成绩 ${updated.value}"
                        },
                    )
                }
                if (trainingModeEnabled) updateActiveTrainingLabelLocked(updated.value, draft.source)
                refreshHistoryAndProgressLocked()
            }
            true
        } catch (e: Exception) {
            if (ws == activeWorkspaceId) {
                _ui.update { it.copy(saved = false, saveError = "保存失败：${e.message ?: e.javaClass.simpleName}", statusMessage = "保存失败，旧有效值未被覆盖") }
            }
            false
        }
    }

    /** Commit any pending draft before switching/leaving/background. Returns false if not durable. */
    private suspend fun flushActiveDraftLocked(nowUtc: Long): Boolean {
        debounceJob?.cancel(); debounceJob = null
        val ws = activeWorkspaceId ?: return true
        return commitDraftLocked(ws, nowUtc)
    }

    fun flushNow() {
        viewModelScope.launch { actionMutex.withLock { if (activeWorkspaceId != null) flushActiveDraftLocked(System.currentTimeMillis()) } }
    }

    // ---------- red-ink grade OCR suggestions (tap-only, independent of identity confidence) ----------

    fun onGradeFrame(observation: GradeFrameObservation) {
        viewModelScope.launch { actionMutex.withLock { processGradeFrameLocked(observation) } }
    }

    private suspend fun processGradeFrameLocked(obs: GradeFrameObservation) {
        _ui.update { it.copy(lastGradeLatencyMs = obs.latencyMs) }
        if (obs.frameSeq > lastProcessedIdentityFrameSeq) {
            // Both lanes use CameraScanner's shared frameSeq. Identity OCR for this frame has not
            // finished yet: never let its red score race ahead onto the previous student.
            pendingGradeFrames[obs.frameSeq] = obs
            while (pendingGradeFrames.size > 16) pendingGradeFrames.remove(pendingGradeFrames.firstKey())
            Log.i(
                TAG_GRADE,
                "grade-frame seq=${obs.frameSeq} latencyMs=${obs.latencyMs} accepted=false drop=AWAITING_IDENTITY_FRAME " +
                    "mode=${gradeSuggestions.snapshot().mode.name} ${gradeDiagnosticDetail(obs)}"
            )
            return
        }
        ingestGradeObservationLocked(obs)
    }

    /** Releases red observations whose frame's identity disposition is now known (including neutral
     * "no identity text in ROI" frames while the shared ROI is being aimed at the red score). */
    private suspend fun drainPendingGradeFramesLocked() {
        while (true) {
            val first = pendingGradeFrames.firstEntry() ?: break
            if (first.key > lastProcessedIdentityFrameSeq) break
            pendingGradeFrames.remove(first.key)
            ingestGradeObservationLocked(first.value)
        }
    }

    private suspend fun ingestGradeObservationLocked(obs: GradeFrameObservation) {
        val ws = activeWorkspaceId
        var drop: String? = null
        when {
            ws == null -> drop = "NO_ACTIVE_WORKSPACE"
            gradeSuggestions.currentBindingWorkspaceId != ws -> drop = "BINDING_MISMATCH"
            gradeSuggestions.boundGeneration != bindingGeneration -> drop = "GENERATION_MISMATCH"
            !effectiveRecommendEnabled -> drop = if (trainingModeEnabled) "TRAINING_MODE" else "RECOMMEND_DISABLED"
            obs.atMonoMs < activeActivatedMono -> drop = "CAPTURED_BEFORE_ACTIVATION"
            gradeSuggestions.isMuted -> drop = "MUTED_THIS_EPISODE"
            !gradeSuggestions.isGateOpen -> drop = "CAPTURE_WINDOW_CLOSED"
            else -> {
                // Shared ROI workflow: after READY the ROI is deliberately moved from the header
                // to the red score. Neutral/empty identity frames do not block that; only a new
                // unsupported identity header retracts the gate, and the bounded lease expires.
                val next = gradeSuggestions.onRecognitionFrame(obs)
                applySuggestionSnapshotLocked(next, obs)
                maybeAutoFillGradeSuggestionLocked(next)
            }
        }
        Log.i(
            TAG_GRADE,
            "grade-frame seq=${obs.frameSeq} latencyMs=${obs.latencyMs} accepted=${drop == null} drop=${drop ?: "NONE"} " +
                "mode=${gradeSuggestions.snapshot().mode.name} ${gradeDiagnosticDetail(obs)}"
        )
    }

    /**
     * Local-only red-pen stage diagnostics (logcat tag GradeScanGradeVision; never uploaded or
     * written to the database/export). Tells apart red-mask misses, glyph localization/filtering
     * failures, chain/format rejection and classifier confidence below threshold:
     * crop dims -> working mask dims -> red pixels -> glyph count -> per-region reason/digits/
     * probabilities/box. Real-pen accuracy is still unmeasured; these numbers are for diagnosis.
     */
    private fun gradeDiagnosticDetail(obs: GradeFrameObservation): String {
        val detail = obs.regions.joinToString(" ; ") { r ->
            val confs = r.digitConfidences.joinToString(",") { String.format(Locale.US, "%.3f", it) }
            val box = String.format(
                Locale.US, "%.3f,%.3f,%.3f,%.3f",
                r.box.left, r.box.top, r.box.right, r.box.bottom,
            )
            "[reason=${r.reason} glyphs=${r.glyphCount} value=${r.value ?: "-"} digits=${r.digits} conf=$confs box=$box]"
        }
        return "crop=${obs.frameWidth}x${obs.frameHeight} work=${obs.workingWidth}x${obs.workingHeight} " +
            "red=${obs.redInkPixels} glyphs=${obs.glyphCount} regions=${obs.regions.size} detail=$detail"
    }

    /**
     * Persists only the currently visible stabilized suggestions as SUGGESTED candidates and
     * mirrors them into UI. Old mappings become SUPERSEDED; final status transitions are owned by
     * accept/manual-input/retire helpers below.
     */
    private suspend fun applySuggestionSnapshotLocked(snapshot: GradeSuggestionSnapshot, obs: GradeFrameObservation?) {
        val ws = activeWorkspaceId ?: return
        val sid = sessionId ?: return
        val now = System.currentTimeMillis()
        val desired = LinkedHashSet<Long>()
        val nextMap = LinkedHashMap<Long, String>()
        for (st in snapshot.suggestions) {
            desired.add(st.trackId)
            val existing = mappedSuggestionIds[st.trackId]
            if (existing != null) {
                val old = scanDao.getCandidate(existing)
                if (old != null && old.status == "SUGGESTED") {
                    val needsUpdate = old.value != st.value || old.rank != st.rank || old.stableFrames != st.stableFrames ||
                        old.modelVersionId != st.modelVersionId
                    if (needsUpdate) {
                        scanDao.upsertCandidate(
                            old.copy(
                                value = st.value, confidence = st.confidence, rank = st.rank,
                                stableFrames = st.stableFrames, modelVersionId = st.modelVersionId,
                            )
                        )
                    }
                    nextMap[st.trackId] = existing
                    continue
                }
            }
            val id = UUID.randomUUID().toString()
            val boxJson = JSONObject().apply {
                put("left", st.box.left.toDouble()).put("top", st.box.top.toDouble())
                put("right", st.box.right.toDouble()).put("bottom", st.box.bottom.toDouble())
                put("normalized", true).put("coordinateSpace", "shared_roi_crop").put("trackId", st.trackId)
                put("workspaceGeneration", bindingGeneration)
                put("frameSeq", obs?.frameSeq ?: JSONObject.NULL)
            }.toString()
            scanDao.upsertCandidate(
                OcrCandidateEntity(
                    candidateId = id, sessionId = sid, episodeId = episodeId, workspaceId = ws,
                    capturedAt = obs?.atUtcMs ?: now, createdAt = now,
                    value = st.value, confidence = st.confidence, rank = st.rank,
                    stableFrames = st.stableFrames, bboxJson = boxJson,
                    modelVersionId = st.modelVersionId, status = "SUGGESTED", acceptedAuditId = null,
                )
            )
            nextMap[st.trackId] = id
        }
        val oldMap = mappedSuggestionIds.toMap()
        mappedSuggestionIds.clear()
        mappedSuggestionIds.putAll(nextMap)
        for ((trackId, candidateId) in oldMap) {
            if (trackId !in desired) markSuggestionIfStillSuggestedLocked(candidateId, "SUPERSEDED", null)
        }
        val uiList = snapshot.suggestions.mapNotNull { st ->
            nextMap[st.trackId]?.let { id ->
                GradeSuggestionUi(
                    candidateId = id, value = st.value, level = st.level,
                    stableFrames = st.stableFrames, rank = st.rank,
                )
            }
        }
        _ui.update {
            it.copy(
                gradeSuggestions = uiList, gradeSuggestionMode = snapshot.mode,
                gradeSuggestionMessage = snapshot.message, gradeRedSeen = snapshot.redSeen,
            )
        }
    }

    private suspend fun markSuggestionIfStillSuggestedLocked(candidateId: String, status: String, auditId: String?) {
        val row = scanDao.getCandidate(candidateId)
        if (row != null && row.status == "SUGGESTED") scanDao.updateCandidateStatus(candidateId, status, auditId)
    }

    private suspend fun retireAllSuggestionsLocked(status: String) {
        val old = mappedSuggestionIds.toMap()
        mappedSuggestionIds.clear()
        for ((_, candidateId) in old) markSuggestionIfStillSuggestedLocked(candidateId, status, null)
    }

    /** A human keypad key wins over OCR: reject visible suggestions and stop recommending this episode. */
    private suspend fun muteGradeSuggestionsForManualInputLocked() {
        if (gradeSuggestions.currentBindingWorkspaceId == null) return
        retireAllSuggestionsLocked("REJECTED")
        applySuggestionSnapshotLocked(gradeSuggestions.onManualInput(), null)
    }

    /**
     * Camera-helper switch "红笔推荐". Persisted immediately. OFF suppresses all recommendations
     * and withdraws currently visible candidates; ON resumes for the active workspace unless a
     * manual edit already muted this episode. A single stable suggestion is then auto-filled.
     */
    fun setGradeRecommendationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            actionMutex.withLock {
                if (redRecommendEnabled == enabled) return@withLock
                redRecommendEnabled = enabled
                container.prefs.redRecommendEnabled = enabled
                val next = gradeSuggestions.setRecommendationEnabled(effectiveRecommendEnabled)
                if (activeWorkspaceId != null && sessionId != null) {
                    applySuggestionSnapshotLocked(next, null)
                } else {
                    _ui.update {
                        it.copy(
                            gradeSuggestions = emptyList(), gradeSuggestionMode = next.mode,
                            gradeSuggestionMessage = next.message, gradeRedSeen = false,
                        )
                    }
                }
                _ui.update { it.copy(redRecommendEnabled = enabled) }
            }
        }
    }

    /**
     * Independent learning mode. Enabling shows the exclusive "拍照" key and suppresses all red
     * recommendation/auto-fill (controller OFF) so sample labels come only from the teacher's
     * manual score entry. Disabling restores the red-recommend switch's persisted behaviour.
     */
    fun setTrainingModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            actionMutex.withLock {
                if (trainingModeEnabled == enabled) return@withLock
                trainingModeEnabled = enabled
                container.prefs.trainingModeEnabled = enabled
                if (!enabled) activeTrainingCapture = null
                val next = gradeSuggestions.setRecommendationEnabled(effectiveRecommendEnabled)
                if (activeWorkspaceId != null && sessionId != null) {
                    applySuggestionSnapshotLocked(next, null)
                } else {
                    _ui.update {
                        it.copy(
                            gradeSuggestions = emptyList(), gradeSuggestionMode = next.mode,
                            gradeSuggestionMessage = next.message, gradeRedSeen = false,
                        )
                    }
                }
                _ui.update {
                    it.copy(
                        trainingModeEnabled = enabled,
                        trainingPendingCount = if (enabled && activeTrainingCapture != null) 1 else 0,
                        trainingLabel = if (enabled) activeTrainingCapture?.label else null,
                    )
                }
            }
        }
    }

    /**
     * Called after CameraScanner saved the ROI PNG for a learning-mode capture. Metadata is
     * written to the app-private sidecar; the label starts null and is filled only by a later
     * human keypad commit for this active workspace.
     */
    fun onTrainingCapture(capture: TrainingCapture) {
        viewModelScope.launch {
            actionMutex.withLock {
                val ws = activeWorkspaceId
                if (!trainingModeEnabled || ws == null) {
                    runCatching { capture.file.delete() }
                    return@withLock
                }
                val metaFile = runCatching {
                    withContext(Dispatchers.IO) {
                        TrainingSampleStore.writeNewMetadata(
                            imageFile = capture.file, id = capture.id, width = capture.width,
                            height = capture.height, roiNorm = capture.roiNorm,
                            capturedAtUtc = capture.capturedAtUtc,
                            groupKey = TrainingSampleNaming.groupKey(ws),
                        )
                    }
                }.getOrNull() ?: return@withLock
                activeTrainingCapture = PendingTrainingCapture(
                    id = capture.id, imageFile = capture.file, metaFile = metaFile,
                    groupKey = TrainingSampleNaming.groupKey(ws),
                )
                _ui.update {
                    it.copy(
                        trainingPendingCount = 1, trainingLabel = null,
                        gradeSuggestionMode = GradeSuggestionMode.OFF,
                        gradeSuggestionMessage = "学习模式 · 已拍下识别区，请输入真实成绩",
                    )
                }
            }
        }
    }

    /** Human keypad recovery/flush commits after a capture update the sidecar label (never OCR). */
    private suspend fun updateActiveTrainingLabelLocked(value: Int?, source: String) {
        val pending = activeTrainingCapture ?: return
        if (GradeInputSources.isOcr(source)) return
        pending.label = value
        val now = System.currentTimeMillis()
        runCatching {
            withContext(Dispatchers.IO) {
                TrainingSampleStore.updateLabel(pending.metaFile, value, source, now)
            }
        }
        _ui.update { it.copy(trainingPendingCount = 1, trainingLabel = value) }
    }

    /**
     * Auto-fill only a single stable READY suggestion while the switch is ON and the teacher has
     * not manually edited this episode. Multiple candidates are never auto-picked.
     */
    private suspend fun maybeAutoFillGradeSuggestionLocked(snapshot: GradeSuggestionSnapshot) {
        val auto = GradeAutoFillPolicy.singleAutoFillCandidate(
            recommendationEnabled = effectiveRecommendEnabled,
            mutedForEpisode = gradeSuggestions.isMuted,
            snapshot = snapshot,
        ) ?: return
        val candidateId = mappedSuggestionIds[auto.trackId] ?: return
        acceptGradeSuggestionLocked(candidateId, source = GradeInputSources.OCR_AUTO)
    }

    /** Must be called only from a click on a currently displayed/persisted SUGGESTED candidate. */
    fun acceptGradeSuggestion(candidateId: String) {
        viewModelScope.launch {
            actionMutex.withLock {
                acceptGradeSuggestionLocked(candidateId)
            }
        }
    }

    /** Caller holds actionMutex; validates against the currently displayed + persisted candidate. */
    private suspend fun acceptGradeSuggestionLocked(
        candidateId: String,
        source: String = GradeInputSources.OCR_ACCEPT,
    ) {
        val ws = activeWorkspaceId ?: return
        if (!_ui.value.inputEnabled) return
        val offered = _ui.value.gradeSuggestions.firstOrNull { it.candidateId == candidateId } ?: return
        val row = scanDao.getCandidate(candidateId) ?: return
        if (row.workspaceId != ws || row.sessionId != sessionId || row.status != "SUGGESTED" || row.value != offered.value) return
        if (gradeSuggestions.currentBindingWorkspaceId != ws || gradeSuggestions.boundGeneration != bindingGeneration) return
        try {
            editSessionOpen = true
            // Same durable draft path as keypad, only provenance differs. No effective grade is
            // written here: debounce/switch/flush still commits it through GradeRepository.
            grades.putDraft(
                ws, offered.value.toString(), System.currentTimeMillis(), sessionId,
                source = source, candidateId = candidateId,
            )
            val before = mappedSuggestionIds.toMap()
            mappedSuggestionIds.clear()
            for ((_, other) in before) if (other != candidateId) {
                markSuggestionIfStillSuggestedLocked(other, "REJECTED", null)
            }
            // ACCEPTED now (human tap or switch-enabled auto-fill); accepted_audit_id is linked
            // by the GradeRepository transaction once/if a new effective revision is committed.
            scanDao.updateCandidateStatus(candidateId, "ACCEPTED", null)
            val muted = if (source == GradeInputSources.OCR_AUTO) {
                gradeSuggestions.onAutoAccepted()
            } else {
                gradeSuggestions.onAccepted()
            }
            applySuggestionSnapshotLocked(muted, null)
            _ui.update {
                it.copy(
                    draftText = offered.value.toString(), saved = false, saveError = null,
                    statusMessage = if (source == GradeInputSources.OCR_AUTO) {
                        "已自动填入红笔推荐 ${offered.value} · 自动保存中，可继续修改"
                    } else {
                        "已填入 OCR 建议 ${offered.value} · 自动保存中，可继续编辑"
                    },
                )
            }
            scheduleDebounceLocked(ws)
        } catch (e: Exception) {
            _ui.update {
                it.copy(saveError = "OCR 建议未填入：${e.message ?: e.javaClass.simpleName}", statusMessage = "填入失败，旧有效值未被覆盖")
            }
        }
    }

    /** Foreground loss: in-flight red results must be stale; pending SUGGESTED rows cannot resurrect. */
    fun onScanningStopped() {
        viewModelScope.launch {
            actionMutex.withLock {
                pendingGradeFrames.clear()
                retireAllSuggestionsLocked("SUPERSEDED")
                applySuggestionSnapshotLocked(gradeSuggestions.onCameraStopped(), null)
            }
        }
    }

    private suspend fun ensureGradeModelRegisteredLocked(now: Long) {
        runCatching {
            val metrics = JSONObject()
                .put("syntheticOnly", true)
                .put("heldoutStyleSamples", 2400)
                .put("heldoutStyleDigitAccuracy", 0.9054166666666666)
                .put(
                    "note",
                    "0.905 is a provisional same-architecture model trained without 6 font families; " +
                        "final exported weights include all fonts. Synthetic only, NOT real teacher red-pen accuracy"
                )
            val existing = scanDao.getModelVersion(GradeModelMetadata.VERSION_ID)
            val row = existing?.copy(
                artifactSha256 = GradeModelMetadata.ARTIFACT_SHA256,
                status = if (existing.status == "RETIRED") existing.status else "INSTALLED",
                metricsJson = metrics.toString(),
            ) ?: ModelVersionEntity(
                    modelVersionId = GradeModelMetadata.VERSION_ID, kind = GradeModelMetadata.KIND,
                    name = GradeModelMetadata.NAME, version = GradeModelMetadata.VERSION,
                    scope = GradeModelMetadata.SCOPE, artifactRef = GradeModelMetadata.ARTIFACT_REF,
                    artifactSha256 = GradeModelMetadata.ARTIFACT_SHA256, status = "INSTALLED",
                    metricsJson = metrics.toString(), createdAt = now, activatedAt = now,
                )
            if (row != existing) scanDao.insertModelVersion(row)
        }
    }

    /**
     * Builds a task-level settlement package after flushing the current pending draft.
     * Read-only for grades; may persist derived exception reconciliation + settlement report.
     */
    suspend fun buildExportPackage(): ExportPackage {
        return actionMutex.withLock {
            val now = System.currentTimeMillis()
            if (activeWorkspaceId != null) flushActiveDraftLocked(now)
            val tid = taskId ?: error("尚未导入名单，无法导出")
            val pkg = exportBuilder.build(tid, now, APP_VERSION)
            _ui.update {
                it.copy(statusMessage = when (pkg.status) {
                    "BLOCKED" -> "禁止结算：存在 ${pkg.openBlockers} 项阻断异常，未生成成绩 ZIP"
                    "EXPORT_WITH_EXCEPTIONS" -> "已带异常清单导出 · ${pkg.recordedCount}/${pkg.totalStudents} 人已有有效成绩"
                    else -> "正常导出 · ${pkg.recordedCount}/${pkg.totalStudents} 人已有有效成绩"
                })
            }
            refreshHistoryAndProgressLocked()
            pkg
        }
    }

    // ---------- student history window ----------

    /**
     * Reads the PRIMARY workspace of one roster student: identity, current effective grade and
     * append-only grade revisions. The latest revision that already equals the current grade is
     * represented by the current card, so it is not repeated in the "earlier history" list.
     */
    suspend fun studentHistory(studentId: String): StudentHistoryDetail? = actionMutex.withLock {
        val tid = taskId ?: return@withLock null
        val student = rosterById[studentId] ?: return@withLock null
        val batch = rosterDao.findBatch(tid, student.classId) ?: return@withLock null
        val workItemId = GradeRepository.primaryWorkItemId(batch.batchId, studentId)
        val workspace = gradeDao.getWorkspaceByWorkItem(workItemId)
        val grade = workspace?.let { grades.getGrade(it.workspaceId) }
        val audits = workspace?.let { scanDao.recentGradeAudits(it.workspaceId, 100) } ?: emptyList()
        val gradeEvents = audits
            .filter { it.revision != null }
            .sortedWith(
                compareByDescending<AuditEventEntity> { it.revision ?: -1L }
                    .thenByDescending { it.recordedAt }
            )
        val latest = gradeEvents.firstOrNull()
        val latestMatchesCurrent = grade != null && latest != null &&
            latest.revision == grade.revision && auditGradeValue(latest.afterJson) == grade.value
        val historyEvents = if (latestMatchesCurrent) gradeEvents.drop(1) else gradeEvents
        StudentHistoryDetail(
            studentId = studentId,
            name = student.name,
            className = student.className,
            studentNumber = student.studentNumber,
            workspaceId = workspace?.workspaceId,
            currentValue = grade?.value,
            currentUpdatedAt = grade?.updatedAt,
            currentRevision = grade?.revision ?: 0L,
            currentAuditId = grade?.lastAuditId ?: latest?.auditId,
            currentSourceLabel = (if (latestMatchesCurrent) latest else gradeEvents.firstOrNull())?.source?.let(::gradeSourceLabel),
            history = historyEvents.map { event ->
                GradeHistoryEntry(
                    auditId = event.auditId,
                    value = auditGradeValue(event.afterJson),
                    timestamp = event.recordedAt,
                    sourceLabel = gradeSourceLabel(event.source),
                    eventLabel = gradeEventLabel(event.eventType),
                    revision = event.revision,
                )
            },
        )
    }

    /**
     * Applies a history-window edit to the student's PRIMARY workspace. It always appends a new
     * revision/audit (never rewrites or deletes old events) and only affects the addressed student.
     * Returns [HistoricalGradeEditResult.changed] = false when the value is already current.
     */
    suspend fun applyHistoricalGrade(
        studentId: String,
        newValue: Int?,
        relatedAuditId: String?,
    ): Result<HistoricalGradeEditResult> = actionMutex.withLock {
        runCatching {
            if (newValue != null && newValue !in GradeRules.MIN..GradeRules.MAX) {
                error("成绩必须在 ${GradeRules.MIN}–${GradeRules.MAX} 之间")
            }
            val tid = taskId ?: error("当前没有已加载的表格")
            val student = rosterById[studentId] ?: error("该学生不在当前名单中")
            val batch = rosterDao.findBatch(tid, student.classId) ?: error("未找到该学生所属班级批次")
            val now = System.currentTimeMillis()
            val workspace = gradeDao.getWorkspaceByWorkItem(
                GradeRepository.primaryWorkItemId(batch.batchId, studentId)
            ) ?: grades.ensurePrimaryWorkspace(batch.batchId, studentId, now)
            val current = grades.getGrade(workspace.workspaceId) ?: error("成绩记录不存在")
            if (current.value == newValue) {
                return@runCatching HistoricalGradeEditResult(workspace.workspaceId, newValue, false)
            }
            val eventType = when {
                newValue == null -> "GRADE_CLEARED"
                current.value == null -> "GRADE_CREATED"
                else -> "GRADE_RESTORED"
            }
            val updated = grades.applyHistoricalEdit(
                workspaceId = workspace.workspaceId,
                newValue = newValue,
                now = now,
                source = "HISTORY_EDIT",
                sessionId = sessionId,
                eventType = eventType,
                relatedAuditId = relatedAuditId,
            ) ?: error("无法更新该学生的成绩")
            if (workspace.workspaceId == activeWorkspaceId) {
                debounceJob?.cancel(); debounceJob = null
                editSessionOpen = false
                muteGradeSuggestionsForManualInputLocked()
                _ui.update {
                    it.copy(
                        gradeValue = updated.value,
                        revision = updated.revision,
                        draftText = updated.value?.toString().orEmpty(),
                        saved = true,
                        saveError = null,
                        statusMessage = if (updated.value == null) {
                            "历史修改已保存 · 当前成绩已清除"
                        } else {
                            "历史修改已保存 · 当前有效成绩 ${updated.value}"
                        },
                    )
                }
            }
            refreshHistoryAndProgressLocked()
            HistoricalGradeEditResult(workspace.workspaceId, updated.value, true)
        }.onFailure { e ->
            _ui.update { it.copy(statusMessage = "历史修改失败：${e.message ?: e.javaClass.simpleName}") }
        }
    }

    // ---------- history / progress ----------

    private suspend fun refreshHistoryAndProgressLocked() {
        val tid = taskId ?: return
        runCatching {
            val active = activeWorkspaceId.orEmpty()
            val rows = scanDao.historyForTask(tid, active, 30).map {
                HistoryItem(it.workspaceId, it.studentId, it.studentName, it.className, it.studentNumber, it.gradeValue, it.updatedAt, it.activationCount)
            }
            val graded = scanDao.gradedCountForTask(tid)
            val scanned = scanDao.scannedCountForTask(tid)
            _ui.update { it.copy(history = rows, gradedCount = graded, scannedCount = scanned) }
        }
    }

    companion object {
        const val APP_VERSION = "0.3.0-beta.1"
        private const val TAG_GRADE = "GradeScanGradeVision"
        const val DEBOUNCE_MS = 300L
        const val ABSENCE_MS = 1200L
        const val REPLACEMENT_STABLE_MS = 650L
        /** Shared ROI: time after last identity support to aim at the red score and stabilize it. */
        const val GRADE_CAPTURE_WINDOW_MS = 8000L
    }
}
