package com.gradescan.local.domain.grade

import com.gradescan.local.domain.model.DecisionSource

data class GradeSuggestionConfig(
    val minStableFrames: Int = 2,
    val trackTtlMs: Long = 2400L,
    val maxMissedFrames: Int = 3,
    val maxExposed: Int = 3,
    val highConfidence: Float = 0.84f,
    val mediumConfidence: Float = 0.62f,
    val maxStableFrames: Int = 9,
    val redInkMinPixels: Int = 5,
    val minConsistency: Float = 0.66f,
    /**
     * After a supporting identity frame, the teacher may move the SAME shared ROI from the printed
     * header onto the red score. Grade frames inside this bounded capture window are accepted as
     * belonging to that just-confirmed student (still never auto-filled). Refreshed by every
     * supporting identity observation; closed early by a new/unsupported header or camera stop.
     */
    val captureWindowMs: Long = 8000L,
)

/**
 * Pure, serialized gate + cross-frame stabiliser for grade-OCR suggestions.
 *
 * Ownership rules enforced here (the ViewModel also checks frame seq/session before calling):
 * - identity OCR and grade OCR share one user-positioned ROI. A recognition frame is ingested only
 *   while bound to the just-confirmed workspace, inside the capture window refreshed by supporting
 *   identity frames, and not muted by an earlier manual edit/acceptance in this episode;
 * - moving the ROI away from the header (identity absent) does NOT immediately close grade capture:
 *   that is the normal action needed to aim at the red score. The window expires after a bounded
 *   time; already-stable suggestions then stay latched, while later/out-of-window frames are dropped;
 * - a new tentative/unmatched/conflicting header, workspace switch or camera stop retracts them;
 * - multiple distinct stable values are all exposed; a single value is never chosen when another
 *   localised digit region is unresolved.
 * - the "红笔推荐" switch ([setRecommendationEnabled]) is independent of manual-input mute: when
 *   OFF nothing is proposed; when ON again, a manual-edit mute for the current episode survives.
 */
class GradeSuggestionController(private val config: GradeSuggestionConfig = GradeSuggestionConfig()) {
    private data class Binding(
        val workspaceId: String,
        val generation: Long,
        val source: DecisionSource,
        val activatedAtMono: Long,
    )

    private data class Vote(
        var count: Int = 0,
        var scoreSum: Float = 0f,
        var confidenceSum: Float = 0f,
        var lastConfidence: Float = 0f,
    )

    private data class Track(
        val id: Long,
        var box: NormBox,
        var hits: Int = 0,
        var missed: Int = 0,
        var lastSeenMono: Long,
        val votes: LinkedHashMap<Int, Vote> = LinkedHashMap(),
    ) {
        val totalVotes: Int get() = votes.values.sumOf { it.count }
    }

    private var binding: Binding? = null
    private var gateOpen = false
    private var muted = false
    private var awaitingFreshEpisode = true
    private var nextTrackId = 1L
    private val tracks = LinkedHashMap<Long, Track>()
    private var framesSeen = 0
    private var redObservations = 0
    private var lastRedSeenMono = Long.MIN_VALUE
    private var lastFrameHadUnresolved = false
    private var snapshot: GradeSuggestionSnapshot = GradeSuggestionSnapshot()
    private var leaseUntilMono: Long = Long.MIN_VALUE
    private var recommendEnabled = true

    val currentBindingWorkspaceId: String? get() = binding?.workspaceId
    val boundGeneration: Long? get() = binding?.generation
    val isGateOpen: Boolean get() = gateOpen
    val isMuted: Boolean get() = muted
    val isRecommendationEnabled: Boolean get() = recommendEnabled
    fun snapshot(): GradeSuggestionSnapshot = snapshot

    private fun offSnapshot(): GradeSuggestionSnapshot =
        GradeSuggestionSnapshot(mode = GradeSuggestionMode.OFF, message = "红笔推荐已关闭 · 可在右侧设置中开启")

    private fun publish(candidate: GradeSuggestionSnapshot): GradeSuggestionSnapshot {
        snapshot = if (recommendEnabled) candidate else offSnapshot()
        return snapshot
    }

    fun unbind() {
        binding = null
        gateOpen = false
        leaseUntilMono = Long.MIN_VALUE
        muted = false
        awaitingFreshEpisode = true
        resetRecognition()
        snapshot = if (recommendEnabled) GradeSuggestionSnapshot() else offSnapshot()
    }

    /**
     * The camera-helper switch takes effect immediately. OFF suppresses all recognition and
     * clears any visible suggestions; the binding/gate are kept, and a manual-input mute for the
     * current episode is preserved so turning ON never overrides a human-entered grade.
     */
    fun setRecommendationEnabled(enabled: Boolean): GradeSuggestionSnapshot {
        if (recommendEnabled == enabled) return snapshot
        recommendEnabled = enabled
        resetRecognition()
        if (binding == null) {
            snapshot = if (enabled) GradeSuggestionSnapshot() else offSnapshot()
            return snapshot
        }
        snapshot = when {
            !enabled -> offSnapshot()
            muted -> GradeSuggestionSnapshot(mode = GradeSuggestionMode.MUTED, message = "已改用键盘 · 本轮不再推荐 OCR 成绩")
            gateOpen -> GradeSuggestionSnapshot(mode = GradeSuggestionMode.IDLE, message = "红笔推荐已开启 · 等待红笔成绩")
            else -> GradeSuggestionSnapshot(mode = GradeSuggestionMode.IDLE, message = "红笔推荐已开启 · 等待确认当前题头")
        }
        return snapshot
    }

    /** A newly activated or manually assigned workspace: new binding generation, fresh gate. */
    fun onActivated(workspaceId: String, generation: Long, source: DecisionSource, atMono: Long) {
        binding = Binding(workspaceId, generation, source, atMono)
        gateOpen = true
        muted = false
        awaitingFreshEpisode = false
        leaseUntilMono = atMono + config.captureWindowMs
        resetRecognition()
        publish(
            GradeSuggestionSnapshot(
                mode = GradeSuggestionMode.IDLE, message = "等待红笔成绩 · 开启红笔推荐时自动填入，手动输入后本轮不再推荐",
            )
        )
    }

    /** Restores binding after process/activity recreation: no suggestion until identity is fresh. */
    fun onRestored(workspaceId: String, generation: Long, source: DecisionSource, atMono: Long) {
        binding = Binding(workspaceId, generation, source, atMono)
        gateOpen = false
        muted = false
        awaitingFreshEpisode = true
        leaseUntilMono = Long.MIN_VALUE
        resetRecognition()
        publish(
            GradeSuggestionSnapshot(
                mode = GradeSuggestionMode.IDLE, message = "等待确认当前题头后再显示 OCR 建议",
            )
        )
    }

    /**
     * Called after the ViewModel processed an identity frame that supports the active student.
     * Every supporting frame refreshes the bounded grade-capture window. Reopening after expiry/
     * unsupported/stop starts a clean episode and clears mute for the same workspace. A stable
     * previous value is never quoted across a new binding generation.
     */
    fun onIdentitySupports(activeWorkspaceId: String?, atMono: Long): GradeSuggestionSnapshot {
        val b = binding ?: return snapshot
        if (activeWorkspaceId != b.workspaceId) return snapshot
        leaseUntilMono = atMono + config.captureWindowMs
        if (!gateOpen) {
            awaitingFreshEpisode = false
            gateOpen = true
            muted = false
            resetRecognition()
            publish(
                GradeSuggestionSnapshot(
                    mode = GradeSuggestionMode.IDLE, message = "已确认当前学生 · 正在等待红笔成绩",
                )
            )
        }
        return snapshot
    }

    /**
     * A new header is present but does not support the active student (TENTATIVE/UNMATCHED/CONFLICT
     * or a pending different READY identity). Retract latched suggestions; manual keypad is separate.
     */
    fun onIdentityUnsupportedHeader(): GradeSuggestionSnapshot {
        binding ?: return snapshot
        gateOpen = false
        awaitingFreshEpisode = true
        leaseUntilMono = Long.MIN_VALUE
        resetRecognition()
        publish(
            GradeSuggestionSnapshot(
                mode = GradeSuggestionMode.BLOCKED, message = "新题头身份未确认 · 暂不绑定 OCR 建议，仍可手动输入",
            )
        )
        return snapshot
    }

    /**
     * Identity header absent > grace. This only prepares switching; it no longer stops grade OCR:
     * the shared ROI is intentionally moved from the header to the red score at this point.
     */
    fun onHeaderDeparted(): GradeSuggestionSnapshot {
        binding ?: return snapshot
        awaitingFreshEpisode = true
        if (recommendEnabled) {
            snapshot = snapshot.copy(message = "题头已离开 · 可把红笔成绩移入同一识别区继续核对")
        }
        return snapshot
    }

    /**
     * Advances the capture-window clock even when no red grade frame arrives (identity frames tick
     * every ~200ms). On expiry, stable suggestions stay actionable/latched for the active student;
     * partial tracks are discarded and later recognition frames are ignored until fresh identity
     * support or a new activation reopens the gate.
     */
    fun onTime(nowMono: Long): GradeSuggestionSnapshot {
        binding ?: return snapshot
        if (!recommendEnabled) return snapshot
        if (gateOpen && nowMono > leaseUntilMono) {
            gateOpen = false
            awaitingFreshEpisode = true
            resetRecognition()
            if (!muted) {
                snapshot = if (snapshot.suggestions.isNotEmpty()) {
                    publish(snapshot.copy(message = "建议已锁定给当前学生 · 可点按或继续用键盘"))
                } else {
                    publish(
                        GradeSuggestionSnapshot(
                            mode = GradeSuggestionMode.EXPIRED,
                            message = "红笔识别窗口已结束 · 重新对准题头确认，或直接用键盘输入",
                        )
                    )
                }
            }
        }
        return snapshot
    }

    /** Camera stopped / backgrounded / scan task reloaded: volatile suggestions must not survive. */
    fun onCameraStopped(): GradeSuggestionSnapshot {
        binding ?: return snapshot
        gateOpen = false
        leaseUntilMono = Long.MIN_VALUE
        awaitingFreshEpisode = true
        resetRecognition()
        publish(
            GradeSuggestionSnapshot(
                mode = GradeSuggestionMode.PAUSED, message = "扫描已暂停 · 恢复并重新确认身份后再显示 OCR 建议",
            )
        )
        return snapshot
    }

    /** Human deliberately chose the keypad while suggestions were visible. Reject all this episode. */
    fun onManualInput(): GradeSuggestionSnapshot {
        if (binding == null) return snapshot
        muted = true
        resetRecognition()
        publish(GradeSuggestionSnapshot(mode = GradeSuggestionMode.MUTED, message = "已改用键盘 · 本轮不再推荐 OCR 成绩"))
        return snapshot
    }

    /** Human tapped an OCR suggestion. It is now an input value; stop proposing for this episode. */
    fun onAccepted(): GradeSuggestionSnapshot {
        if (binding == null) return snapshot
        muted = true
        resetRecognition()
        publish(GradeSuggestionSnapshot(mode = GradeSuggestionMode.MUTED, message = "已采纳 OCR 建议 · 自动保存 / 仍可继续编辑"))
        return snapshot
    }

    /** The switch auto-filled a single stable suggestion; still mute further proposals this episode. */
    fun onAutoAccepted(): GradeSuggestionSnapshot {
        if (binding == null) return snapshot
        muted = true
        resetRecognition()
        publish(GradeSuggestionSnapshot(mode = GradeSuggestionMode.MUTED, message = "已自动填入红笔推荐 · 自动保存 / 仍可继续编辑"))
        return snapshot
    }

    /**
     * Ingests a per-frame result only when the gate is open. Returns the latest UI snapshot.
     * Callers must check that the observation came from the current binding generation / support.
     */
    fun onRecognitionFrame(obs: GradeFrameObservation, nowMonoOverride: Long? = null): GradeSuggestionSnapshot {
        val b = binding ?: return snapshot
        if (!recommendEnabled) return snapshot
        if (!gateOpen || muted) return snapshot
        if (obs.atMonoMs < b.activatedAtMono) return snapshot
        val now = nowMonoOverride ?: obs.atMonoMs
        if (now > leaseUntilMono) return onTime(now)
        framesSeen++
        val red = obs.redInkPixels >= config.redInkMinPixels
        if (red) {
            redObservations++
            lastRedSeenMono = now
        } else if (lastRedSeenMono != Long.MIN_VALUE && now - lastRedSeenMono > config.trackTtlMs) {
            redObservations = 0
        }
        lastFrameHadUnresolved = obs.unresolvedRegions.isNotEmpty()

        val stillAvailable = tracks.values.filterTo(ArrayList()) { now - it.lastSeenMono <= config.trackTtlMs }
        val expired = tracks.values.filter { t -> stillAvailable.none { it.id == t.id } }
        for (t in expired) tracks.remove(t.id)
        val usedThisFrame = HashSet<Long>()
        for (raw in obs.candidates.sortedByDescending { it.rankScore }) {
            val value = raw.value ?: continue
            val chosen = stillAvailable
                .filter { it.id !in usedThisFrame && matches(it.box, raw.box) }
                .maxByOrNull { it.box.iou(raw.box) }
            if (chosen != null) {
                usedThisFrame.add(chosen.id)
                chosen.missed = 0
                chosen.hits++
                chosen.lastSeenMono = now
                chosen.box = blend(chosen.box, raw.box)
                chosen.votes.getOrPut(value) { Vote() }.let {
                    it.count++
                    it.scoreSum += raw.rankScore
                    it.confidenceSum += raw.confidence ?: 0f
                    it.lastConfidence = raw.confidence ?: 0f
                }
                stillAvailable.remove(chosen)
            } else {
                val t = Track(
                    id = nextTrackId++, box = raw.box, hits = 1, lastSeenMono = now,
                )
                t.votes[value] = Vote(
                    count = 1, scoreSum = raw.rankScore,
                    confidenceSum = raw.confidence ?: 0f, lastConfidence = raw.confidence ?: 0f,
                )
                tracks[t.id] = t
            }
        }
        for (t in stillAvailable) {
            if (t.id in usedThisFrame) continue
            t.missed++
            if (t.missed >= config.maxMissedFrames || now - t.lastSeenMono > config.trackTtlMs) tracks.remove(t.id)
        }
        refreshSnapshot(now)
        return snapshot
    }

    private fun refreshSnapshot(now: Long) {
        val recentRed = lastRedSeenMono != Long.MIN_VALUE && now - lastRedSeenMono <= config.trackTtlMs
        val stable = tracks.values.mapNotNull { stableOf(it) }
        if (stable.isNotEmpty()) {
            val distinct = stable.groupBy { it.value }
                .map { (_, list) -> list.maxByOrNull { it.rankScore }!! }
                .sortedWith(compareByDescending<StableCandidate> { it.rankScore }.thenBy { it.value })
            if (lastFrameHadUnresolved) {
                publish(
                    GradeSuggestionSnapshot(
                        mode = GradeSuggestionMode.UNCERTAIN, working = false, redSeen = true,
                        message = "另有红迹无法可靠识别 · 请核对后点选或改用键盘",
                    )
                )
                return
            }
            if (distinct.size > config.maxExposed) {
                publish(
                    GradeSuggestionSnapshot(
                        mode = GradeSuggestionMode.UNCERTAIN, working = false, redSeen = true,
                        message = "红色候选过多，无法可靠区分 · 请用键盘输入",
                    )
                )
                return
            }
            val suggestions = distinct.mapIndexed { idx, sc ->
                StableGradeSuggestion(
                    trackId = sc.trackId, value = sc.value, confidence = sc.confidence,
                    level = levelOf(sc.confidence, sc.stableFrames), stableFrames = sc.stableFrames,
                    rank = idx + 1, box = sc.box, modelVersionId = GRADE_MODEL_VERSION_ID,
                )
            }
            publish(
                GradeSuggestionSnapshot(
                    mode = if (suggestions.size == 1) GradeSuggestionMode.READY else GradeSuggestionMode.MULTIPLE,
                    suggestions = suggestions, working = false, redSeen = true,
                    message = if (suggestions.size == 1) "OCR 建议 ${suggestions[0].value} · 自动填入输入框"
                    else "多个红色候选，未强行选取 · 请核对后点选，或用键盘输入",
                )
            )
            return
        }
        publish(
            when {
                tracks.isNotEmpty() || (recentRed && redObservations < config.minStableFrames) ->
                    GradeSuggestionSnapshot(
                        mode = GradeSuggestionMode.READING, working = true, redSeen = recentRed,
                        message = "正在跨帧核对红笔成绩…",
                    )
                recentRed -> GradeSuggestionSnapshot(
                    mode = GradeSuggestionMode.UNCERTAIN, working = false, redSeen = true,
                    message = "红迹不足以确定成绩 · 请用键盘输入或调整纸张后重试",
                )
                else -> GradeSuggestionSnapshot(
                    mode = GradeSuggestionMode.IDLE, working = false, redSeen = false,
                    message = "未看到可靠红笔成绩 · 可随时用键盘输入",
                )
            }
        )
    }

    private data class StableCandidate(
        val trackId: Long, val value: Int, val confidence: Float, val stableFrames: Int,
        val rankScore: Float, val box: NormBox,
    )

    private fun stableOf(t: Track): StableCandidate? {
        val total = t.totalVotes
        if (total < config.minStableFrames || t.votes.isEmpty()) return null
        val lead = t.votes.entries.maxWithOrNull(compareBy<Map.Entry<Int, Vote>> { it.value.count }.thenBy { it.value.scoreSum }) ?: return null
        if (lead.value.count < config.minStableFrames) return null
        if (lead.value.count.toFloat() / total < config.minConsistency) return null
        val avgConf = lead.value.confidenceSum / lead.value.count
        val avgScore = lead.value.scoreSum / lead.value.count
        // A slightly stronger position prior only orders candidates; it never hides a second one.
        val stabilityBonus = 1f + minOf(lead.value.count, 6) * 0.015f
        return StableCandidate(
            trackId = t.id, value = lead.key, confidence = avgConf,
            stableFrames = minOf(lead.value.count, config.maxStableFrames),
            rankScore = avgScore * stabilityBonus, box = t.box,
        )
    }

    private fun levelOf(confidence: Float, stableFrames: Int): GradeConfidenceLevel = when {
        confidence >= config.highConfidence && stableFrames >= 3 -> GradeConfidenceLevel.HIGH
        confidence >= config.mediumConfidence && stableFrames >= config.minStableFrames -> GradeConfidenceLevel.MEDIUM
        else -> GradeConfidenceLevel.LOW
    }

    private fun matches(previous: NormBox, current: NormBox): Boolean {
        if (previous.iou(current) >= 0.15f) return true
        val scale = maxOf(
            minOf(previous.width, previous.height),
            minOf(current.width, current.height),
            0.025f,
        )
        return previous.distanceTo(current) <= 0.65f * scale
    }

    private fun blend(old: NormBox, new: NormBox): NormBox {
        val a = 0.55f
        val b = 1f - a
        return NormBox(
            left = old.left * a + new.left * b, top = old.top * a + new.top * b,
            right = old.right * a + new.right * b, bottom = old.bottom * a + new.bottom * b,
        )
    }

    private fun resetRecognition() {
        tracks.clear()
        framesSeen = 0
        redObservations = 0
        lastRedSeenMono = Long.MIN_VALUE
        lastFrameHadUnresolved = false
    }
}
