package com.gradescan.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.DataMaintenanceRepository
import com.gradescan.local.data.SourceWorkbookStore
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.data.db.AuditEventEntity
import com.gradescan.local.data.db.BatchEntity
import com.gradescan.local.data.db.CollectionTaskEntity
import com.gradescan.local.data.db.ExceptionCaseEntity
import com.gradescan.local.data.db.GradeCurrentEntity
import com.gradescan.local.data.db.GradeEditDraftEntity
import com.gradescan.local.data.db.IdentityEpisodeEntity
import com.gradescan.local.data.db.OcrCandidateEntity
import com.gradescan.local.data.db.OcrObservationEntity
import com.gradescan.local.data.db.RosterEntryEntity
import com.gradescan.local.data.db.RosterImportEntity
import com.gradescan.local.data.db.ScanEventEntity
import com.gradescan.local.data.db.ScanSessionEntity
import com.gradescan.local.data.db.SchoolClassEntity
import com.gradescan.local.data.db.SettlementReportEntity
import com.gradescan.local.data.db.StudentEntity
import com.gradescan.local.data.db.StudentWorkspaceEntity
import com.gradescan.local.data.db.WorkItemEntity
import com.gradescan.local.data.db.WorkbookEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DataMaintenanceRepositoryInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var filesDir: File
    private lateinit var repo: DataMaintenanceRepository

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        filesDir = File(context.cacheDir, "maintenance-test-${UUID.randomUUID()}").apply { mkdirs() }
        repo = DataMaintenanceRepository(db, filesDir)
    }

    @After fun tearDown() {
        db.close()
        filesDir.deleteRecursively()
    }

    @Test fun clearEnteredDataResetsGradesAndActivityButKeepsRosterAndSourceCopy() {
        runBlocking {
            seedRoster("wb-a", "ri-a", "class-a", "student-a", "entry-a")
            seedTask("task-a", "wb-a", "ri-a", "class-a", "batch-a", "student-a", "ws-a", "wi-a", 88, 1)
            val sourceFile = SourceWorkbookStore.fileFor(filesDir, "wb-a", "XLSX")
            assertTrue(sourceFile.isFile)

            repo.clearEnteredData("task-a", 20_000)

            val grade = db.gradeDao().getGrade("ws-a")!!
            assertNull(grade.value)
            assertEquals(0L, grade.revision)
            assertNull(grade.lastAuditId)
            val ws = db.gradeDao().getWorkspace("ws-a")!!
            assertEquals(0, ws.activationCount)
            assertNull(ws.firstActivatedAt)
            assertNull(ws.lastActivatedAt)
            assertNull(ws.lastSessionId)
            assertNull(ws.lastEpisodeId)

            // Roster, task, batches, workspaces and the original workbook copy are preserved.
            assertEquals(1, count("collection_task"))
            assertEquals(1, count("batch"))
            assertEquals(1, count("work_item"))
            assertEquals(1, count("student_workspace"))
            assertEquals(1, count("grade_current"))
            assertEquals(1, count("roster_import"))
            assertEquals(1, count("school_class"))
            assertEquals(1, count("roster_entry"))
            assertEquals(1, count("student"))
            assertEquals(1, count("workbook"))
            assertTrue(sourceFile.isFile)

            // All entered/derived activity is gone.
            for (table in listOf(
                "grade_edit_draft", "audit_event", "scan_session", "identity_episode", "ocr_observation",
                "scan_event", "ocr_candidate", "exception_case", "settlement_report",
            )) {
                assertEquals("expected $table to be cleared", 0, count(table))
            }
        }
    }

    @Test fun clearLoadedRosterRemovesTaskRosterStudentAndOrphanedSourceCopy() {
        runBlocking {
            seedRoster("wb-b", "ri-b", "class-b", "student-b", "entry-b")
            seedTask("task-b", "wb-b", "ri-b", "class-b", "batch-b", "student-b", "ws-b", "wi-b", 73, 1)
            val sourceFile = SourceWorkbookStore.fileFor(filesDir, "wb-b", "XLSX")
            assertTrue(sourceFile.isFile)

            repo.clearLoadedRoster("task-b")

            for (table in listOf(
                "collection_task", "batch", "work_item", "student_workspace", "grade_current",
                "grade_edit_draft", "audit_event", "scan_session", "identity_episode", "ocr_observation",
                "scan_event", "ocr_candidate", "exception_case", "settlement_report",
                "roster_import", "school_class", "roster_entry", "student", "workbook",
            )) {
                assertEquals("expected $table to be cleared", 0, count(table))
            }
            assertFalse(sourceFile.exists())
        }
    }

    @Test fun clearLoadedRosterKeepsRowsStillUsedByAnotherTask() {
        runBlocking {
            seedRoster("wb-shared", "ri-shared", "class-shared", "student-shared", "entry-shared")
            seedTask(
                "task-a", "wb-shared", "ri-shared", "class-shared", "batch-a", "student-shared",
                "ws-a", "wi-a", 61, 1,
            )
            seedTask(
                "task-b", "wb-shared", "ri-shared", "class-shared", "batch-b", "student-shared",
                "ws-b", "wi-b", 77, 1,
            )
            val sourceFile = SourceWorkbookStore.fileFor(filesDir, "wb-shared", "XLSX")
            assertTrue(sourceFile.isFile)

            repo.clearLoadedRoster("task-a")

            // Task A is gone.
            assertNull(db.rosterDao().getTask("task-a"))
            assertNull(db.gradeDao().getWorkspace("ws-a"))
            assertNull(db.gradeDao().getGrade("ws-a"))
            // Task B and the shared roster/workbook rows remain fully usable.
            assertNotNull(db.rosterDao().getTask("task-b"))
            assertEquals(1, count("collection_task"))
            assertEquals(1, count("batch"))
            assertEquals(1, count("work_item"))
            assertEquals(1, count("student_workspace"))
            assertEquals(1, count("grade_current"))
            assertEquals(77, db.gradeDao().getGrade("ws-b")!!.value)
            assertEquals(1, count("audit_event"))
            assertEquals(1, count("scan_session"))
            assertEquals(1, count("exception_case"))
            assertEquals(1, count("settlement_report"))
            assertEquals(1, count("roster_import"))
            assertEquals(1, count("school_class"))
            assertEquals(1, count("roster_entry"))
            assertEquals(1, count("student"))
            assertEquals(1, count("workbook"))
            assertTrue(sourceFile.isFile)
        }
    }

    private fun count(table: String): Int =
        db.query("SELECT COUNT(*) FROM $table", emptyArray()).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private suspend fun seedRoster(
        workbookId: String, importId: String, classId: String, studentId: String, entryId: String,
    ) {
        assertTrue(
            SourceWorkbookStore.save(
                filesDir, workbookId, "XLSX", "synthetic-workbook-$workbookId".toByteArray()
            )
        )
        db.rosterDao().insertWorkbook(
            WorkbookEntity(
                workbookId = workbookId, originalFilename = "synthetic-$workbookId.xlsx",
                originalSha256 = "sha-$workbookId", format = "XLSX", createdAt = 1,
            )
        )
        db.rosterDao().insertRosterImport(
            RosterImportEntity(
                rosterImportId = importId, workbookId = workbookId, protocolVersion = 1,
                sourceSha256 = "sha-$workbookId", importedAt = 1, status = "IMPORTED",
            )
        )
        db.rosterDao().insertClasses(
            listOf(SchoolClassEntity(classId = classId, rosterImportId = importId, nameRaw = "合成班", nameNorm = "合成班"))
        )
        db.rosterDao().insertStudents(
            listOf(
                StudentEntity(
                    studentId = studentId, displayName = "合成学生", normalizedName = "合成学生",
                    studentNumberRaw = "S-$studentId", studentNumberNorm = "S-$studentId", createdAt = 1,
                )
            )
        )
        db.rosterDao().insertRosterEntries(
            listOf(
                RosterEntryEntity(
                    rosterEntryId = entryId, rosterImportId = importId, studentId = studentId,
                    classId = classId, sourceRow = 2, nameAtImportRaw = "合成学生",
                    studentNumberAtImportRaw = "S-$studentId",
                )
            )
        )
    }

    private suspend fun seedTask(
        taskId: String, workbookId: String, importId: String, classId: String, batchId: String,
        studentId: String, workspaceId: String, workItemId: String, gradeValue: Int, activationCount: Int,
    ) {
        val sessionId = "sess-$taskId"
        val episodeId = "ep-$taskId"
        val auditId = "audit-$taskId"
        db.rosterDao().insertTask(
            CollectionTaskEntity(
                taskId = taskId, workbookId = workbookId, rosterImportId = importId,
                title = "合成任务 $taskId", sheetName = "名单", headerRow = 0,
                columnMappingJson = "{}", createdAt = 1,
            )
        )
        db.rosterDao().insertBatches(
            listOf(BatchEntity(batchId = batchId, taskId = taskId, classId = classId, createdAt = 1))
        )
        db.gradeDao().insertWorkItem(
            WorkItemEntity(
                workItemId = workItemId, batchId = batchId, studentId = studentId,
                ordinal = 1, kind = "PRIMARY", createdAt = 1,
            )
        )
        db.gradeDao().insertWorkspace(
            StudentWorkspaceEntity(
                workspaceId = workspaceId, workItemId = workItemId, batchId = batchId,
                studentId = studentId, activationCount = activationCount,
                firstActivatedAt = 1, lastActivatedAt = 2, lastSessionId = sessionId,
                lastEpisodeId = episodeId, createdAt = 1,
            )
        )
        db.gradeDao().insertGrade(
            GradeCurrentEntity(
                workspaceId = workspaceId, value = gradeValue, revision = 1, updatedAt = 10,
                lastAuditId = auditId,
            )
        )
        db.gradeDao().upsertDraft(
            GradeEditDraftEntity(
                workspaceId = workspaceId, text = "99", editSeq = 1, baseRevision = 0,
                opId = "draft-$taskId", updatedAt = 11, updatedSessionId = sessionId,
            )
        )
        db.gradeDao().insertAudit(
            AuditEventEntity(
                auditId = auditId, batchId = batchId, batchSeq = 1, workspaceId = workspaceId,
                studentId = studentId, eventType = "GRADE_CREATED", actor = "USER",
                source = "MANUAL_KEYPAD", beforeJson = "{\"value\":null}",
                afterJson = "{\"value\":$gradeValue}", revision = 1, opId = "op-$taskId",
                sessionId = sessionId, episodeId = episodeId, occurredAt = 10, recordedAt = 10,
            )
        )
        db.scanDao().upsertSession(
            ScanSessionEntity(
                sessionId = sessionId, taskId = taskId, startedAt = 1, appVersion = "test",
                deviceModel = "test", activeWorkspaceId = workspaceId, activeEpisodeId = episodeId,
                generation = 1,
            )
        )
        db.scanDao().upsertEpisode(
            IdentityEpisodeEntity(
                episodeId = episodeId, sessionId = sessionId, startedAt = 1, lastObservedAt = 2,
                state = "READY", decisionSource = "MANUAL", resolvedStudentId = studentId,
                resolvedWorkspaceId = workspaceId, activatedAt = 2,
            )
        )
        db.scanDao().insertObservation(
            OcrObservationEntity(
                observationId = "obs-$taskId", sessionId = sessionId, episodeId = episodeId,
                capturedAtMono = 1, capturedAtUtc = 2, frameSeq = 1, rawText = "合成学生",
                parsedFieldsJson = "{}", engineName = "test", engineVersion = "1",
            )
        )
        db.scanDao().insertScanEvent(
            ScanEventEntity(
                scanEventId = "evt-$taskId", sessionId = sessionId, episodeId = episodeId,
                batchId = batchId, workspaceId = workspaceId, studentId = studentId,
                kind = "WORKSPACE_ACTIVATED", occurredAt = 10,
            )
        )
        db.scanDao().upsertCandidate(
            OcrCandidateEntity(
                candidateId = "cand-$taskId", sessionId = sessionId, episodeId = episodeId,
                workspaceId = workspaceId, capturedAt = 1, createdAt = 1, value = gradeValue,
                rank = 1, status = "SUGGESTED",
            )
        )
        db.scanDao().upsertException(
            ExceptionCaseEntity(
                exceptionId = "ex-$taskId", taskId = taskId, batchId = batchId,
                workspaceId = workspaceId, studentId = studentId, type = "GRADE_EMPTY",
                severity = "WARN", status = "OPEN", dedupeKey = "dedupe-$taskId", createdAt = 1,
            )
        )
        db.scanDao().insertSettlement(
            SettlementReportEntity(
                exportId = "settle-$taskId", batchId = batchId, createdAt = 1,
                status = "CLEAN_EXPORT", rulesVersion = "1", dataVersion = 1, appVersion = "test",
            )
        )
    }
}
