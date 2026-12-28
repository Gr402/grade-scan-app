package com.gradescan.local.data

import androidx.room.withTransaction
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.data.db.AuditEventEntity
import com.gradescan.local.data.db.GradeCurrentEntity
import com.gradescan.local.data.db.GradeEditDraftEntity
import com.gradescan.local.data.db.StudentWorkspaceEntity
import com.gradescan.local.data.db.WorkItemEntity
import com.gradescan.local.domain.identity.Normalizer
import com.gradescan.local.domain.model.GradeInputSources
import com.gradescan.local.domain.model.GradeRules
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

class StaleDraftException(message: String) : IllegalStateException(message)

data class GradeView(
    val workspaceId: String,
    val value: Int?,
    val revision: Long,
    val draftText: String?,
    val updatedAt: Long,
    val lastAuditId: String?,
)

/**
 * Single writer for grade state. Every change is serialized by a Mutex and committed in one
 * Room transaction with its audit event. This is the only path that may change grade_current.
 */
class GradeRepository(private val db: AppDatabase) {
    private val dao = db.gradeDao()
    private val mutex = Mutex()

    private fun snapshotJson(value: Int?, revision: Long): String =
        "{\"value\":${value ?: "null"},\"revision\":$revision}"

    /** Idempotently ensures a student's PRIMARY work item/workspace/empty grade exists. */
    suspend fun ensurePrimaryWorkspace(batchId: String, studentId: String, now: Long): StudentWorkspaceEntity =
        mutex.withLock {
            dao.getWorkspaceByWorkItem(primaryWorkItemId(batchId, studentId))?.let { return@withLock it }
            db.withTransaction {
                val workId = primaryWorkItemId(batchId, studentId)
                val wsId = Normalizer.stableId("workspace", workId)
                dao.insertWorkItem(
                    WorkItemEntity(
                        workItemId = workId, batchId = batchId, studentId = studentId,
                        ordinal = 1, kind = "PRIMARY", createdAt = now,
                    )
                )
                val ws = StudentWorkspaceEntity(
                    workspaceId = wsId, workItemId = workId, batchId = batchId,
                    studentId = studentId, createdAt = now,
                )
                dao.insertWorkspace(ws)
                dao.insertGrade(GradeCurrentEntity(workspaceId = wsId, value = null, revision = 0, updatedAt = now))
                ws
            }
        }

    /** Reads the durable effective value; never derives it from a draft. */
    suspend fun getGrade(workspaceId: String): GradeCurrentEntity? = dao.getGrade(workspaceId)

    suspend fun getDraft(workspaceId: String): GradeEditDraftEntity? = dao.getDraft(workspaceId)

    suspend fun getView(workspaceId: String): GradeView? {
        val g = dao.getGrade(workspaceId) ?: return null
        val d = dao.getDraft(workspaceId)
        return GradeView(workspaceId, g.value, g.revision, d?.text, g.updatedAt, g.lastAuditId)
    }

    /**
     * Records a validated input draft durably. Commit to effective happens later in [commitDraft].
     * Invalid input is rejected before it ever reaches the draft table.
     */
    suspend fun putDraft(
        workspaceId: String,
        text: String,
        now: Long,
        sessionId: String? = null,
        source: String = "MANUAL_KEYPAD",
        candidateId: String? = null,
    ): GradeEditDraftEntity = mutex.withLock {
        val parsed = GradeRules.parseDraft(text).getOrElse { throw IllegalArgumentException(it.message) }
        db.withTransaction {
            val grade = dao.getGrade(workspaceId) ?: error("workspace has no grade row: $workspaceId")
            val old = dao.getDraft(workspaceId)
            val seq = (old?.editSeq ?: 0L) + 1L
            val draft = GradeEditDraftEntity(
                workspaceId = workspaceId,
                text = text,
                editSeq = seq,
                baseRevision = grade.revision,
                opId = UUID.randomUUID().toString(),
                updatedAt = now,
                updatedSessionId = sessionId,
                source = source,
                sourceCandidateId = candidateId,
            )
            dao.upsertDraft(draft)
            draft
        }
    }

    /**
     * Commits the current draft to grade_current + append-only audit, atomically.
     * If the draft already equals the effective value, it is cleared without a value event.
     * Returns null when there is no pending draft.
     */
    suspend fun commitDraft(
        workspaceId: String,
        now: Long,
        source: String? = null,
        sessionId: String? = null,
        episodeId: String? = null,
    ): GradeCurrentEntity? = mutex.withLock {
        db.withTransaction {
            val draft = dao.getDraft(workspaceId) ?: return@withTransaction null
            val grade = dao.getGrade(workspaceId) ?: error("workspace has no grade row: $workspaceId")
            val newValue = GradeRules.parseDraft(draft.text).getOrElse {
                throw StaleDraftException("草稿格式无效，未提交为有效成绩")
            }
            if (draft.baseRevision != grade.revision) {
                throw StaleDraftException("草稿基于旧版本 revision=${draft.baseRevision}，当前=${grade.revision}")
            }
            if (newValue == grade.value) {
                if (GradeInputSources.isOcr(draft.source) && draft.sourceCandidateId != null) {
                    // A suggestion (human tap or switch-enabled auto-fill) equals the effective
                    // grade: no value event is fabricated, but the candidate is still ACCEPTED.
                    db.scanDao().updateCandidateStatus(draft.sourceCandidateId, "ACCEPTED", null)
                }
                dao.deleteDraftByWorkspace(workspaceId)
                return@withTransaction grade
            }
            val ws = dao.getWorkspace(workspaceId) ?: error("workspace missing: $workspaceId")
            val newRevision = grade.revision + 1
            val auditId = UUID.randomUUID().toString()
            val seq = dao.maxBatchSeq(ws.batchId) + 1
            val prev = dao.auditsForBatch(ws.batchId).lastOrNull()
            val audit = AuditEventEntity(
                auditId = auditId,
                batchId = ws.batchId,
                batchSeq = seq,
                workspaceId = workspaceId,
                studentId = ws.studentId,
                eventType = when {
                    grade.value == null -> "GRADE_CREATED"
                    newValue == null -> "GRADE_CLEARED"
                    else -> "GRADE_UPDATED"
                },
                actor = "USER",
                source = source ?: draft.source,
                beforeJson = snapshotJson(grade.value, grade.revision),
                afterJson = if (draft.source == "MANUAL_KEYPAD" && source == null) {
                    snapshotJson(newValue, newRevision)
                } else {
                    JSONObject().put("value", newValue).put("revision", newRevision).apply {
                        put("inputSource", draft.source)
                        draft.sourceCandidateId?.let { put("candidateId", it) }
                    }.toString()
                },
                revision = newRevision,
                opId = draft.opId ?: UUID.randomUUID().toString(),
                sessionId = sessionId ?: draft.updatedSessionId,
                episodeId = episodeId,
                occurredAt = draft.updatedAt,
                recordedAt = now,
                prevHash = prev?.eventHash,
                eventHash = null,
            )
            val updated = grade.copy(
                value = newValue, revision = newRevision, updatedAt = now, lastAuditId = auditId,
            )
            dao.upsertGrade(updated)
            dao.deleteDraftByWorkspace(workspaceId)
            dao.insertAudit(audit)
            if (GradeInputSources.isOcr(draft.source) && draft.sourceCandidateId != null) {
                db.scanDao().updateCandidateStatus(draft.sourceCandidateId, "ACCEPTED", auditId)
            }
            updated
        }
    } ?: null

    /**
     * Applies a historical correction to a workspace that is not necessarily active.
     * It is a new revision + new audit, never an overwrite/deletion of old events.
     */
    suspend fun applyHistoricalEdit(
        workspaceId: String,
        newValue: Int?,
        now: Long,
        source: String = "HISTORY_EDIT",
        sessionId: String? = null,
        eventType: String = if (newValue == null) "GRADE_CLEARED" else "GRADE_RESTORED",
        relatedAuditId: String? = null,
    ): GradeCurrentEntity? = mutex.withLock {
        db.withTransaction {
            val grade = dao.getGrade(workspaceId) ?: return@withTransaction null
            if (newValue == grade.value) return@withTransaction grade
            val ws = dao.getWorkspace(workspaceId) ?: error("workspace missing")
            val newRevision = grade.revision + 1
            val auditId = UUID.randomUUID().toString()
            val prev = dao.auditsForBatch(ws.batchId).lastOrNull()
            val audit = AuditEventEntity(
                auditId = auditId, batchId = ws.batchId, batchSeq = dao.maxBatchSeq(ws.batchId) + 1,
                workspaceId = workspaceId, studentId = ws.studentId, eventType = eventType,
                actor = "USER", source = source,
                beforeJson = snapshotJson(grade.value, grade.revision),
                afterJson = snapshotJson(newValue, newRevision), revision = newRevision,
                relatedAuditId = relatedAuditId, opId = UUID.randomUUID().toString(),
                sessionId = sessionId, occurredAt = now, recordedAt = now,
                prevHash = prev?.eventHash,
            )
            val updated = grade.copy(value = newValue, revision = newRevision, updatedAt = now, lastAuditId = auditId)
            dao.upsertGrade(updated)
            // A pending local input based on the old effective value must not later overwrite this edit.
            dao.deleteDraftByWorkspace(workspaceId)
            dao.insertAudit(audit)
            updated
        }
    }

    /**
     * Recovery: any draft surviving a process death is idempotently promoted using a single
     * transaction. The caller should decide how to surface failures (invalid/stale drafts remain).
     */
    suspend fun recoverPendingDrafts(now: Long): List<GradeCurrentEntity> {
        val results = ArrayList<GradeCurrentEntity>()
        for (d in dao.allDrafts()) {
            val r = runCatching { commitDraft(d.workspaceId, now, source = "RECOVERY") }.getOrNull()
            if (r != null) results.add(r)
        }
        return results
    }

    /** Rebuilds the effective value from the append-only audit chain for integrity checks. */
    suspend fun rebuildFromAudit(workspaceId: String): Pair<Int?, Long>? {
        val audits = dao.auditsForWorkspace(workspaceId).sortedBy { it.batchSeq }
        val gradeEvents = audits.filter { it.revision != null }
        if (gradeEvents.isEmpty()) return null
        val latest = gradeEvents.maxByOrNull { it.revision!! }!!
        val value = Regex("\"value\":(null|-?\\d+)").find(latest.afterJson.orEmpty())?.groupValues?.get(1)
        return (value?.takeIf { it != "null" }?.toIntOrNull()) to latest.revision!!
    }

    /** Consistency invariant: current revision/value must equal the latest grade audit. */
    suspend fun checkConsistency(workspaceId: String): Boolean {
        val g = dao.getGrade(workspaceId) ?: return false
        val rebuilt = rebuildFromAudit(workspaceId) ?: return g.revision == 0L && g.value == null
        return rebuilt.first == g.value && rebuilt.second == g.revision && g.lastAuditId != null
    }

    companion object {
        fun primaryWorkItemId(batchId: String, studentId: String): String =
            Normalizer.stableId("workitem", "$batchId|$studentId|1")
    }
}
