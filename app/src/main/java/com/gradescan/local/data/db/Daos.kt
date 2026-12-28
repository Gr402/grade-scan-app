package com.gradescan.local.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

data class HistoryProjection(
    val workspaceId: String,
    val studentId: String,
    val studentName: String,
    val className: String,
    val studentNumber: String?,
    val gradeValue: Int?,
    val updatedAt: Long?,
    val activationCount: Int,
    val lastActivatedAt: Long?,
)

@Dao
interface RosterDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkbook(row: WorkbookEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRosterImport(row: RosterImportEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClasses(rows: List<SchoolClassEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStudents(rows: List<StudentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRosterEntries(rows: List<RosterEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(row: CollectionTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatches(rows: List<BatchEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkItems(rows: List<WorkItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkspaces(rows: List<StudentWorkspaceEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGrades(rows: List<GradeCurrentEntity>)

    @Query("SELECT * FROM workbook WHERE original_sha256 = :sha LIMIT 1")
    suspend fun findWorkbookBySha(sha: String): WorkbookEntity?

    @Query("SELECT * FROM workbook WHERE workbook_id = :id")
    suspend fun getWorkbook(id: String): WorkbookEntity?

    @Query("SELECT * FROM roster_import WHERE roster_import_id = :id")
    suspend fun getRosterImport(id: String): RosterImportEntity?

    @Query("SELECT * FROM roster_import WHERE workbook_id = :workbookId ORDER BY imported_at DESC")
    suspend fun importsForWorkbook(workbookId: String): List<RosterImportEntity>

    @Query("SELECT * FROM student WHERE student_id = :id")
    suspend fun getStudent(id: String): StudentEntity?

    @Query("SELECT * FROM student")
    suspend fun allStudents(): List<StudentEntity>

    @Query("SELECT * FROM school_class WHERE roster_import_id = :importId ORDER BY display_order")
    suspend fun classesForImport(importId: String): List<SchoolClassEntity>

    @Query("SELECT * FROM school_class")
    suspend fun allClasses(): List<SchoolClassEntity>

    @Query("SELECT * FROM roster_entry WHERE roster_import_id = :importId ORDER BY source_row")
    suspend fun entriesForImport(importId: String): List<RosterEntryEntity>

    @Query("SELECT * FROM roster_entry")
    suspend fun allEntries(): List<RosterEntryEntity>

    @Query("SELECT COUNT(*) FROM roster_entry WHERE roster_import_id = :importId")
    suspend fun entryCount(importId: String): Int

    @Query("SELECT * FROM collection_task WHERE task_id = :id")
    suspend fun getTask(id: String): CollectionTaskEntity?

    @Query("SELECT * FROM collection_task ORDER BY created_at DESC")
    suspend fun allTasks(): List<CollectionTaskEntity>

    @Query("SELECT * FROM batch WHERE task_id = :taskId ORDER BY created_at")
    suspend fun batchesForTask(taskId: String): List<BatchEntity>

    @Query("SELECT * FROM batch WHERE task_id = :taskId AND class_id = :classId LIMIT 1")
    suspend fun findBatch(taskId: String, classId: String): BatchEntity?

    @Query("SELECT * FROM batch WHERE batch_id = :id")
    suspend fun getBatch(id: String): BatchEntity?
}

@Dao
interface GradeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkItem(row: WorkItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkspace(row: StudentWorkspaceEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGrade(row: GradeCurrentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGrade(row: GradeCurrentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDraft(row: GradeEditDraftEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAudit(row: AuditEventEntity)

    @Update
    suspend fun updateWorkspace(row: StudentWorkspaceEntity)

    @Delete
    suspend fun deleteDraft(row: GradeEditDraftEntity)

    @Query("DELETE FROM grade_edit_draft WHERE workspace_id = :workspaceId")
    suspend fun deleteDraftByWorkspace(workspaceId: String)

    @Query("SELECT * FROM grade_current WHERE workspace_id = :workspaceId")
    suspend fun getGrade(workspaceId: String): GradeCurrentEntity?

    @Query("SELECT * FROM grade_edit_draft WHERE workspace_id = :workspaceId")
    suspend fun getDraft(workspaceId: String): GradeEditDraftEntity?

    @Query("SELECT * FROM grade_edit_draft ORDER BY updated_at")
    suspend fun allDrafts(): List<GradeEditDraftEntity>

    @Query("SELECT * FROM student_workspace WHERE workspace_id = :workspaceId")
    suspend fun getWorkspace(workspaceId: String): StudentWorkspaceEntity?

    @Query("SELECT * FROM student_workspace WHERE work_item_id = :workItemId")
    suspend fun getWorkspaceByWorkItem(workItemId: String): StudentWorkspaceEntity?

    @Query("SELECT * FROM work_item WHERE batch_id = :batchId AND student_id = :studentId ORDER BY ordinal")
    suspend fun workItemsForStudent(batchId: String, studentId: String): List<WorkItemEntity>

    @Query("SELECT * FROM work_item WHERE batch_id = :batchId ORDER BY student_id, ordinal")
    suspend fun workItemsForBatch(batchId: String): List<WorkItemEntity>

    @Query("SELECT * FROM work_item WHERE work_item_id = :id")
    suspend fun getWorkItem(id: String): WorkItemEntity?

    @Query("SELECT COALESCE(MAX(batch_seq), 0) FROM audit_event WHERE batch_id = :batchId")
    suspend fun maxBatchSeq(batchId: String): Long

    @Query("SELECT * FROM audit_event WHERE workspace_id = :workspaceId ORDER BY revision DESC, recorded_at DESC, batch_seq DESC LIMIT 1")
    suspend fun latestAuditForWorkspace(workspaceId: String): AuditEventEntity?

    @Query("SELECT * FROM audit_event WHERE workspace_id = :workspaceId ORDER BY revision DESC, batch_seq DESC")
    suspend fun auditsForWorkspace(workspaceId: String): List<AuditEventEntity>

    @Query("SELECT * FROM audit_event WHERE batch_id = :batchId ORDER BY batch_seq")
    suspend fun auditsForBatch(batchId: String): List<AuditEventEntity>

    @Query("SELECT * FROM audit_event WHERE workspace_id = :workspaceId ORDER BY batch_seq DESC LIMIT 1")
    suspend fun lastAuditBySeq(workspaceId: String): AuditEventEntity?

    @Query("SELECT * FROM audit_event WHERE op_id = :opId LIMIT 1")
    suspend fun auditByOpId(opId: String): AuditEventEntity?

    @Query("SELECT COUNT(*) FROM audit_event WHERE workspace_id = :workspaceId")
    suspend fun auditCountForWorkspace(workspaceId: String): Int
}

@Dao
interface ScanDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(row: ScanSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisode(row: IdentityEpisodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertObservation(row: OcrObservationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCandidate(row: OcrCandidateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModelVersion(row: ModelVersionEntity)

    @Query("SELECT * FROM model_version WHERE model_version_id = :id")
    suspend fun getModelVersion(id: String): ModelVersionEntity?

    @Query("SELECT * FROM ocr_candidate WHERE candidate_id = :id")
    suspend fun getCandidate(id: String): OcrCandidateEntity?

    @Query("UPDATE ocr_candidate SET status = :status WHERE workspace_id = :workspaceId AND status = 'SUGGESTED'")
    suspend fun markSuggestedCandidates(workspaceId: String, status: String)

    @Query("UPDATE ocr_candidate SET status = 'SUPERSEDED' WHERE status = 'SUGGESTED'")
    suspend fun supersedeAllSuggestedCandidates()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScanEvent(row: ScanEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertException(row: ExceptionCaseEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSettlement(row: SettlementReportEntity)

    @Query("SELECT * FROM scan_session WHERE session_id = :id")
    suspend fun getSession(id: String): ScanSessionEntity?

    @Query("SELECT * FROM scan_session WHERE task_id = :taskId ORDER BY started_at DESC LIMIT 1")
    suspend fun latestSession(taskId: String): ScanSessionEntity?

    @Query("SELECT * FROM scan_session WHERE started_at >= :since ORDER BY started_at")
    suspend fun sessionsSince(since: Long): List<ScanSessionEntity>

    @Query("SELECT * FROM identity_episode WHERE episode_id = :id")
    suspend fun getEpisode(id: String): IdentityEpisodeEntity?

    @Query("SELECT * FROM identity_episode WHERE session_id = :sessionId ORDER BY started_at")
    suspend fun episodesForSession(sessionId: String): List<IdentityEpisodeEntity>

    @Query("SELECT * FROM ocr_observation WHERE episode_id = :episodeId ORDER BY captured_at_utc")
    suspend fun observationsForEpisode(episodeId: String): List<OcrObservationEntity>

    @Query("SELECT * FROM ocr_observation WHERE session_id = :sessionId ORDER BY captured_at_utc DESC LIMIT :limit")
    suspend fun recentObservations(sessionId: String, limit: Int): List<OcrObservationEntity>

    @Query("SELECT * FROM scan_event WHERE session_id = :sessionId ORDER BY occurred_at")
    suspend fun eventsForSession(sessionId: String): List<ScanEventEntity>

    @Query("SELECT * FROM scan_event WHERE workspace_id = :workspaceId ORDER BY occurred_at")
    suspend fun eventsForWorkspace(workspaceId: String): List<ScanEventEntity>

    @Query("SELECT * FROM scan_event WHERE batch_id = :batchId ORDER BY occurred_at")
    suspend fun eventsForBatch(batchId: String): List<ScanEventEntity>

    @Query("SELECT * FROM exception_case WHERE task_id = :taskId ORDER BY created_at")
    suspend fun exceptionsForTask(taskId: String): List<ExceptionCaseEntity>

    @Query("SELECT * FROM exception_case WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId) ORDER BY created_at")
    suspend fun exceptionsForTaskBatches(taskId: String): List<ExceptionCaseEntity>

    @Query("SELECT * FROM exception_case WHERE dedupe_key = :key LIMIT 1")
    suspend fun exceptionByKey(key: String): ExceptionCaseEntity?

    @Query("SELECT * FROM ocr_candidate WHERE workspace_id = :workspaceId AND status = 'SUGGESTED' ORDER BY created_at DESC LIMIT :limit")
    suspend fun activeCandidates(workspaceId: String, limit: Int = 10): List<OcrCandidateEntity>

    @Query("UPDATE ocr_candidate SET status = :status, accepted_audit_id = :auditId WHERE candidate_id = :candidateId")
    suspend fun updateCandidateStatus(candidateId: String, status: String, auditId: String?)

    @Query("SELECT * FROM audit_event WHERE workspace_id = :workspaceId ORDER BY revision DESC, batch_seq DESC LIMIT :limit")
    suspend fun recentGradeAudits(workspaceId: String, limit: Int = 50): List<AuditEventEntity>

    @Query(
        """SELECT sw.workspace_id AS workspaceId, sw.student_id AS studentId, s.display_name AS studentName,
                  sc.name_raw AS className, s.student_number_raw AS studentNumber,
                  gc.value AS gradeValue, gc.updated_at AS updatedAt,
                  sw.activation_count AS activationCount, sw.last_activated_at AS lastActivatedAt
           FROM student_workspace sw
           JOIN work_item wi ON wi.work_item_id = sw.work_item_id
           JOIN student s ON s.student_id = sw.student_id
           JOIN batch b ON b.batch_id = sw.batch_id
           JOIN school_class sc ON sc.class_id = b.class_id
           LEFT JOIN grade_current gc ON gc.workspace_id = sw.workspace_id
           WHERE b.task_id = :taskId AND sw.workspace_id != :excludeWorkspaceId
             AND (sw.activation_count > 0 OR gc.value IS NOT NULL)
           ORDER BY COALESCE(sw.last_activated_at, 0) DESC, gc.updated_at DESC
           LIMIT :limit"""
    )
    suspend fun historyForTask(taskId: String, excludeWorkspaceId: String = "", limit: Int = 30): List<HistoryProjection>

    @Query(
        """SELECT COUNT(*) FROM grade_current gc
           JOIN student_workspace sw ON sw.workspace_id = gc.workspace_id
           JOIN batch b ON b.batch_id = sw.batch_id
           WHERE b.task_id = :taskId AND gc.value IS NOT NULL"""
    )
    suspend fun gradedCountForTask(taskId: String): Int

    @Query(
        """SELECT COUNT(*) FROM student_workspace sw
           JOIN batch b ON b.batch_id = sw.batch_id
           WHERE b.task_id = :taskId AND sw.activation_count > 0"""
    )
    suspend fun scannedCountForTask(taskId: String): Int

    @Query("SELECT sw.* FROM student_workspace sw JOIN batch b ON b.batch_id = sw.batch_id WHERE b.task_id = :taskId ORDER BY sw.batch_id, sw.student_id")
    suspend fun workspacesForTask(taskId: String): List<StudentWorkspaceEntity>

    @Query("SELECT gc.* FROM grade_current gc JOIN student_workspace sw ON sw.workspace_id = gc.workspace_id JOIN batch b ON b.batch_id = sw.batch_id WHERE b.task_id = :taskId")
    suspend fun gradesForTask(taskId: String): List<GradeCurrentEntity>

    @Query("SELECT wi.* FROM work_item wi JOIN batch b ON b.batch_id = wi.batch_id WHERE b.task_id = :taskId ORDER BY wi.batch_id, wi.ordinal, wi.student_id")
    suspend fun workItemsForTask(taskId: String): List<WorkItemEntity>

    @Query("SELECT ae.* FROM audit_event ae JOIN batch b ON b.batch_id = ae.batch_id WHERE b.task_id = :taskId ORDER BY b.created_at, ae.batch_seq")
    suspend fun auditsForTask(taskId: String): List<AuditEventEntity>

    @Query("SELECT * FROM settlement_report ORDER BY created_at DESC LIMIT :limit")
    suspend fun recentSettlements(limit: Int = 20): List<SettlementReportEntity>

    @Query("SELECT * FROM settlement_report WHERE export_id = :id")
    suspend fun getSettlement(id: String): SettlementReportEntity?
}
