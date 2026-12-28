package com.gradescan.local.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// Time columns are UTC epoch milliseconds. All tables are app-private local Room tables.

@Entity(tableName = "workbook", indices = [Index("original_sha256")])
data class WorkbookEntity(
    @ColumnInfo(name = "workbook_id")
    @PrimaryKey val workbookId: String,
    @ColumnInfo(name = "original_filename")
    val originalFilename: String?,
    @ColumnInfo(name = "original_sha256")
    val originalSha256: String,
    val format: String,
    @ColumnInfo(name = "metadata_json")
    val metadataJson: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)

@Entity(tableName = "roster_import", indices = [Index("workbook_id")])
data class RosterImportEntity(
    @ColumnInfo(name = "roster_import_id")
    @PrimaryKey val rosterImportId: String,
    @ColumnInfo(name = "workbook_id")
    val workbookId: String,
    @ColumnInfo(name = "protocol_version")
    val protocolVersion: Int = 1,
    @ColumnInfo(name = "source_sha256")
    val sourceSha256: String,
    @ColumnInfo(name = "imported_at")
    val importedAt: Long,
    @ColumnInfo(name = "stats_json")
    val statsJson: String? = null,
    val status: String = "IMPORTED",
)

@Entity(
    tableName = "school_class",
    indices = [Index(value = ["roster_import_id", "name_norm"], unique = true)]
)
data class SchoolClassEntity(
    @ColumnInfo(name = "class_id")
    @PrimaryKey val classId: String,
    @ColumnInfo(name = "roster_import_id")
    val rosterImportId: String,
    @ColumnInfo(name = "name_raw")
    val nameRaw: String,
    @ColumnInfo(name = "name_norm")
    val nameNorm: String,
    @ColumnInfo(name = "display_order")
    val displayOrder: Int = 0,
)

@Entity(
    tableName = "student",
    indices = [Index("normalized_name"), Index("student_number_norm")]
)
data class StudentEntity(
    @ColumnInfo(name = "student_id")
    @PrimaryKey val studentId: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "normalized_name")
    val normalizedName: String,
    @ColumnInfo(name = "student_number_raw")
    val studentNumberRaw: String? = null,
    @ColumnInfo(name = "student_number_norm")
    val studentNumberNorm: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)

@Entity(
    tableName = "roster_entry",
    indices = [
        Index(value = ["roster_import_id", "student_id"], unique = true),
        Index(value = ["roster_import_id", "source_row"], unique = true),
        Index("class_id"),
    ]
)
data class RosterEntryEntity(
    @ColumnInfo(name = "roster_entry_id")
    @PrimaryKey val rosterEntryId: String,
    @ColumnInfo(name = "roster_import_id")
    val rosterImportId: String,
    @ColumnInfo(name = "student_id")
    val studentId: String,
    @ColumnInfo(name = "class_id")
    val classId: String,
    @ColumnInfo(name = "source_row")
    val sourceRow: Int,
    @ColumnInfo(name = "source_cells_json")
    val sourceCellsJson: String? = null,
    @ColumnInfo(name = "name_at_import_raw")
    val nameAtImportRaw: String,
    @ColumnInfo(name = "student_number_at_import_raw")
    val studentNumberAtImportRaw: String? = null,
)

@Entity(tableName = "collection_task", indices = [Index("roster_import_id"), Index("workbook_id")])
data class CollectionTaskEntity(
    @ColumnInfo(name = "task_id")
    @PrimaryKey val taskId: String,
    @ColumnInfo(name = "workbook_id")
    val workbookId: String,
    @ColumnInfo(name = "roster_import_id")
    val rosterImportId: String,
    val title: String,
    @ColumnInfo(name = "sheet_name")
    val sheetName: String,
    @ColumnInfo(name = "header_row")
    val headerRow: Int,
    @ColumnInfo(name = "column_mapping_json")
    val columnMappingJson: String,
    @ColumnInfo(name = "grade_min")
    val gradeMin: Int = 0,
    @ColumnInfo(name = "grade_max")
    val gradeMax: Int = 100,
    @ColumnInfo(name = "grade_type")
    val gradeType: String = "INTEGER",
    @ColumnInfo(name = "protocol_version")
    val protocolVersion: Int = 1,
    val status: String = "ACTIVE",
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "closed_at")
    val closedAt: Long? = null,
)

@Entity(tableName = "batch", indices = [Index(value = ["task_id", "class_id"], unique = true)])
data class BatchEntity(
    @ColumnInfo(name = "batch_id")
    @PrimaryKey val batchId: String,
    @ColumnInfo(name = "task_id")
    val taskId: String,
    @ColumnInfo(name = "class_id")
    val classId: String,
    val status: String = "OPEN",
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "closed_at")
    val closedAt: Long? = null,
)

@Entity(
    tableName = "work_item",
    indices = [
        Index(value = ["batch_id", "student_id", "ordinal"], unique = true),
        Index("batch_id"), Index("student_id"),
    ]
)
data class WorkItemEntity(
    @ColumnInfo(name = "work_item_id")
    @PrimaryKey val workItemId: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "student_id")
    val studentId: String,
    val ordinal: Int = 1,
    val kind: String = "PRIMARY",
    @ColumnInfo(name = "roster_entry_id")
    val rosterEntryId: String? = null,
    @ColumnInfo(name = "created_reason")
    val createdReason: String = "ROSTER_DEFAULT",
    @ColumnInfo(name = "created_audit_id")
    val createdAuditId: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)

@Entity(tableName = "student_workspace", indices = [Index(value = ["work_item_id"], unique = true), Index("batch_id")])
data class StudentWorkspaceEntity(
    @ColumnInfo(name = "workspace_id")
    @PrimaryKey val workspaceId: String,
    @ColumnInfo(name = "work_item_id")
    val workItemId: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "student_id")
    val studentId: String,
    @ColumnInfo(name = "activation_count")
    val activationCount: Int = 0,
    @ColumnInfo(name = "first_activated_at")
    val firstActivatedAt: Long? = null,
    @ColumnInfo(name = "last_activated_at")
    val lastActivatedAt: Long? = null,
    @ColumnInfo(name = "last_session_id")
    val lastSessionId: String? = null,
    @ColumnInfo(name = "last_episode_id")
    val lastEpisodeId: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)

@Entity(tableName = "grade_current")
data class GradeCurrentEntity(
    @ColumnInfo(name = "workspace_id")
    @PrimaryKey val workspaceId: String,
    val value: Int? = null,
    val revision: Long = 0,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "last_audit_id")
    val lastAuditId: String? = null,
)

@Entity(tableName = "grade_edit_draft")
data class GradeEditDraftEntity(
    @ColumnInfo(name = "workspace_id")
    @PrimaryKey val workspaceId: String,
    val text: String,
    @ColumnInfo(name = "edit_seq")
    val editSeq: Long,
    @ColumnInfo(name = "base_revision")
    val baseRevision: Long,
    @ColumnInfo(name = "op_id")
    val opId: String? = null,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "updated_session_id")
    val updatedSessionId: String? = null,
    /** Input origin persisted with the draft so debounce/crash cannot silently re-label OCR_ACCEPT. */
    @ColumnInfo(name = "source", defaultValue = "'MANUAL_KEYPAD'")
    val source: String = "MANUAL_KEYPAD",
    @ColumnInfo(name = "source_candidate_id")
    val sourceCandidateId: String? = null,
)

@Entity(
    tableName = "audit_event",
    indices = [
        Index(value = ["batch_id", "batch_seq"], unique = true),
        Index("workspace_id", "revision"),
        Index(value = ["op_id"], unique = true),
    ]
)
data class AuditEventEntity(
    @ColumnInfo(name = "audit_id")
    @PrimaryKey val auditId: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "batch_seq")
    val batchSeq: Long,
    @ColumnInfo(name = "workspace_id")
    val workspaceId: String? = null,
    @ColumnInfo(name = "student_id")
    val studentId: String? = null,
    @ColumnInfo(name = "event_type")
    val eventType: String,
    val actor: String,
    val source: String,
    @ColumnInfo(name = "before_json")
    val beforeJson: String? = null,
    @ColumnInfo(name = "after_json")
    val afterJson: String? = null,
    val revision: Long? = null,
    @ColumnInfo(name = "related_audit_id")
    val relatedAuditId: String? = null,
    @ColumnInfo(name = "op_id")
    val opId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String? = null,
    @ColumnInfo(name = "episode_id")
    val episodeId: String? = null,
    @ColumnInfo(name = "occurred_at")
    val occurredAt: Long,
    @ColumnInfo(name = "recorded_at")
    val recordedAt: Long,
    @ColumnInfo(name = "prev_hash")
    val prevHash: String? = null,
    @ColumnInfo(name = "event_hash")
    val eventHash: String? = null,
)

@Entity(tableName = "scan_session", indices = [Index("task_id"), Index("started_at")])
data class ScanSessionEntity(
    @ColumnInfo(name = "session_id")
    @PrimaryKey val sessionId: String,
    @ColumnInfo(name = "task_id")
    val taskId: String,
    @ColumnInfo(name = "started_at")
    val startedAt: Long,
    @ColumnInfo(name = "ended_at")
    val endedAt: Long? = null,
    @ColumnInfo(name = "stop_reason")
    val stopReason: String? = null,
    @ColumnInfo(name = "app_version")
    val appVersion: String,
    @ColumnInfo(name = "device_model")
    val deviceModel: String? = null,
    @ColumnInfo(name = "active_workspace_id")
    val activeWorkspaceId: String? = null,
    @ColumnInfo(name = "active_episode_id")
    val activeEpisodeId: String? = null,
    val generation: Long = 0,
    @ColumnInfo(name = "resumed_from_session_id")
    val resumedFromSessionId: String? = null,
)

@Entity(tableName = "identity_episode", indices = [Index("session_id", "started_at")])
data class IdentityEpisodeEntity(
    @ColumnInfo(name = "episode_id")
    @PrimaryKey val episodeId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "started_at")
    val startedAt: Long,
    @ColumnInfo(name = "last_observed_at")
    val lastObservedAt: Long,
    @ColumnInfo(name = "ended_at")
    val endedAt: Long? = null,
    @ColumnInfo(name = "end_reason")
    val endReason: String? = null,
    val state: String,
    @ColumnInfo(name = "decision_source")
    val decisionSource: String? = null,
    @ColumnInfo(name = "resolved_student_id")
    val resolvedStudentId: String? = null,
    @ColumnInfo(name = "resolved_workspace_id")
    val resolvedWorkspaceId: String? = null,
    @ColumnInfo(name = "evidence_summary_json")
    val evidenceSummaryJson: String? = null,
    @ColumnInfo(name = "representative_observation_id")
    val representativeObservationId: String? = null,
    @ColumnInfo(name = "activated_at")
    val activatedAt: Long? = null,
    @ColumnInfo(name = "manual_audit_id")
    val manualAuditId: String? = null,
)

@Entity(tableName = "ocr_observation", indices = [Index("episode_id", "captured_at_utc"), Index("session_id")])
data class OcrObservationEntity(
    @ColumnInfo(name = "observation_id")
    @PrimaryKey val observationId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "episode_id")
    val episodeId: String? = null,
    @ColumnInfo(name = "captured_at_mono")
    val capturedAtMono: Long,
    @ColumnInfo(name = "captured_at_utc")
    val capturedAtUtc: Long,
    @ColumnInfo(name = "frame_seq")
    val frameSeq: Long,
    @ColumnInfo(name = "roi_norm_json")
    val roiNormJson: String? = null,
    @ColumnInfo(name = "raw_text")
    val rawText: String,
    @ColumnInfo(name = "parsed_fields_json")
    val parsedFieldsJson: String,
    @ColumnInfo(name = "engine_name")
    val engineName: String,
    @ColumnInfo(name = "engine_version")
    val engineVersion: String,
    @ColumnInfo(name = "latency_ms")
    val latencyMs: Long? = null,
    @ColumnInfo(name = "image_ref")
    val imageRef: String? = null,
)

@Entity(tableName = "scan_event", indices = [Index("session_id", "occurred_at"), Index("workspace_id")])
data class ScanEventEntity(
    @ColumnInfo(name = "scan_event_id")
    @PrimaryKey val scanEventId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "episode_id")
    val episodeId: String? = null,
    @ColumnInfo(name = "batch_id")
    val batchId: String? = null,
    @ColumnInfo(name = "workspace_id")
    val workspaceId: String? = null,
    @ColumnInfo(name = "student_id")
    val studentId: String? = null,
    val kind: String,
    @ColumnInfo(name = "occurred_at")
    val occurredAt: Long,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String? = null,
    @ColumnInfo(name = "correlation_id")
    val correlationId: String? = null,
)

@Entity(tableName = "ocr_candidate", indices = [Index("workspace_id", "status", "created_at"), Index("session_id")])
data class OcrCandidateEntity(
    @ColumnInfo(name = "candidate_id")
    @PrimaryKey val candidateId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "episode_id")
    val episodeId: String? = null,
    @ColumnInfo(name = "workspace_id")
    val workspaceId: String? = null,
    @ColumnInfo(name = "captured_at")
    val capturedAt: Long,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    val value: Int,
    val confidence: Float? = null,
    val rank: Int = 0,
    @ColumnInfo(name = "stable_frames")
    val stableFrames: Int? = null,
    @ColumnInfo(name = "bbox_json")
    val bboxJson: String? = null,
    @ColumnInfo(name = "model_version_id")
    val modelVersionId: String? = null,
    val status: String = "SUGGESTED",
    @ColumnInfo(name = "accepted_audit_id")
    val acceptedAuditId: String? = null,
)

@Entity(tableName = "ocr_sample", indices = [Index("batch_id"), Index("confirmed_for_training")])
data class OcrSampleEntity(
    @ColumnInfo(name = "sample_id")
    @PrimaryKey val sampleId: String,
    @ColumnInfo(name = "crop_ref")
    val cropRef: String,
    @ColumnInfo(name = "crop_sha256")
    val cropSha256: String,
    @ColumnInfo(name = "prediction_json")
    val predictionJson: String,
    @ColumnInfo(name = "final_human_value")
    val finalHumanValue: Int? = null,
    @ColumnInfo(name = "is_corrected")
    val isCorrected: Boolean? = null,
    @ColumnInfo(name = "suspect_alteration")
    val suspectAlteration: Boolean? = null,
    @ColumnInfo(name = "model_version_id")
    val modelVersionId: String? = null,
    @ColumnInfo(name = "confirmed_for_training")
    val confirmedForTraining: Boolean = false,
    @ColumnInfo(name = "source_candidate_id")
    val sourceCandidateId: String? = null,
    @ColumnInfo(name = "batch_id")
    val batchId: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "confirmed_at")
    val confirmedAt: Long? = null,
)

@Entity(tableName = "model_version", indices = [Index("kind", "status")])
data class ModelVersionEntity(
    @ColumnInfo(name = "model_version_id")
    @PrimaryKey val modelVersionId: String,
    val kind: String,
    val name: String,
    val version: String,
    val scope: String,
    @ColumnInfo(name = "artifact_ref")
    val artifactRef: String? = null,
    @ColumnInfo(name = "artifact_sha256")
    val artifactSha256: String? = null,
    @ColumnInfo(name = "parent_model_id")
    val parentModelId: String? = null,
    val status: String = "INSTALLED",
    @ColumnInfo(name = "metrics_json")
    val metricsJson: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "activated_at")
    val activatedAt: Long? = null,
    @ColumnInfo(name = "retired_at")
    val retiredAt: Long? = null,
)

@Entity(tableName = "exception_case", indices = [Index("batch_id", "status", "type"), Index("task_id")])
data class ExceptionCaseEntity(
    @ColumnInfo(name = "exception_id")
    @PrimaryKey val exceptionId: String,
    @ColumnInfo(name = "task_id")
    val taskId: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String? = null,
    @ColumnInfo(name = "workspace_id")
    val workspaceId: String? = null,
    @ColumnInfo(name = "student_id")
    val studentId: String? = null,
    val type: String,
    val severity: String = "WARN",
    val status: String = "OPEN",
    @ColumnInfo(name = "dedupe_key")
    val dedupeKey: String,
    @ColumnInfo(name = "detail_json")
    val detailJson: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long? = null,
    @ColumnInfo(name = "resolved_at")
    val resolvedAt: Long? = null,
    @ColumnInfo(name = "resolved_by_audit_id")
    val resolvedByAuditId: String? = null,
    @ColumnInfo(name = "resolution_note")
    val resolutionNote: String? = null,
)

@Entity(tableName = "settlement_report", indices = [Index("batch_id", "created_at")])
data class SettlementReportEntity(
    @ColumnInfo(name = "export_id")
    @PrimaryKey val exportId: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    val status: String,
    @ColumnInfo(name = "rules_version")
    val rulesVersion: String,
    @ColumnInfo(name = "data_version")
    val dataVersion: Long,
    @ColumnInfo(name = "counts_json")
    val countsJson: String? = null,
    @ColumnInfo(name = "files_manifest_json")
    val filesManifestJson: String? = null,
    @ColumnInfo(name = "zip_sha256")
    val zipSha256: String? = null,
    @ColumnInfo(name = "local_zip_ref")
    val localZipRef: String? = null,
    @ColumnInfo(name = "app_version")
    val appVersion: String,
)
