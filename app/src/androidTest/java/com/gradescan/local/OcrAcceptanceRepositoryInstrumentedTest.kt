package com.gradescan.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.GradeRepository
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.data.db.OcrCandidateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OcrAcceptanceRepositoryInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: GradeRepository
    private val batch = "batch-ocr-test"
    private val student = "student-ocr-test"

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = GradeRepository(db)
    }

    @After fun tearDown() { db.close() }

    private suspend fun candidate(id: String, ws: String, value: Int = 88) {
        db.scanDao().upsertCandidate(
            OcrCandidateEntity(
                candidateId = id, sessionId = "s1", episodeId = "ep1", workspaceId = ws,
                capturedAt = 1000, createdAt = 1001, value = value, confidence = .93f, rank = 1,
                stableFrames = 3, bboxJson = "{}", modelVersionId = "grade-digits-mlp-v1", status = "SUGGESTED",
            )
        )
    }

    @Test fun ocrAcceptedDraftIsDurableFirstThenCommitsWithOcrSourceAndLinkedAudit() {
        runBlocking {
            val ws = repo.ensurePrimaryWorkspace(batch, student, 1000)
            candidate("cand-1", ws.workspaceId)
            // The tap only persists a draft; effective grade is still empty until debounce/commit.
            val d = repo.putDraft(ws.workspaceId, "88", 1100, "s1", source = "OCR_ACCEPT", candidateId = "cand-1")
            assertEquals("OCR_ACCEPT", d.source)
            assertEquals("cand-1", d.sourceCandidateId)
            assertNull(repo.getGrade(ws.workspaceId)!!.value)
            assertEquals("SUGGESTED", db.scanDao().getCandidate("cand-1")!!.status)
            val updated = repo.commitDraft(ws.workspaceId, 1400)!!
            assertEquals(88, updated.value)
            assertEquals(1L, updated.revision)
            val audit = db.gradeDao().auditsForWorkspace(ws.workspaceId).single()
            assertEquals("OCR_ACCEPT", audit.source)
            assertTrue(audit.afterJson!!.contains("\"inputSource\":\"OCR_ACCEPT\""))
            assertTrue(audit.afterJson!!.contains("\"candidateId\":\"cand-1\""))
            val c = db.scanDao().getCandidate("cand-1")!!
            assertEquals("ACCEPTED", c.status)
            assertEquals(audit.auditId, c.acceptedAuditId)
            assertNull(repo.getDraft(ws.workspaceId))
            assertTrue(repo.checkConsistency(ws.workspaceId))
        }
    }

    @Test fun manualKeypadAuditStaysManualAndSameValueOcrAcceptAddsNoPhantomAudit() {
        runBlocking {
            val ws = repo.ensurePrimaryWorkspace(batch, student, 2000)
            repo.putDraft(ws.workspaceId, "84", 2001)
            repo.commitDraft(ws.workspaceId, 2002)
            var audits = db.gradeDao().auditsForWorkspace(ws.workspaceId)
            assertEquals(1, audits.size)
            assertEquals("MANUAL_KEYPAD", audits[0].source)
            // Candidate says the same 84 the student already has. Human taps it: accepted state is
            // recorded, draft clears, no duplicate effective revision or fake value audit is made.
            candidate("cand-same", ws.workspaceId, 84)
            repo.putDraft(ws.workspaceId, "84", 2003, "s1", source = "OCR_ACCEPT", candidateId = "cand-same")
            val after = repo.commitDraft(ws.workspaceId, 2004)!!
            assertEquals(84, after.value)
            assertEquals(1L, after.revision)
            audits = db.gradeDao().auditsForWorkspace(ws.workspaceId)
            assertEquals(1, audits.size)
            assertNull(repo.getDraft(ws.workspaceId))
            val c = db.scanDao().getCandidate("cand-same")!!
            assertEquals("ACCEPTED", c.status)
            assertNull(c.acceptedAuditId)
            assertTrue(repo.checkConsistency(ws.workspaceId))
        }
    }

    @Test fun candidateLifecycleRowsPersistSuggestedAcceptedRejectedAndSupersededSeparately() {
        runBlocking {
            val ws = repo.ensurePrimaryWorkspace(batch, student, 3000)
            candidate("suggested", ws.workspaceId, 80)
            candidate("accepted", ws.workspaceId, 81)
            candidate("rejected", ws.workspaceId, 82)
            candidate("superseded", ws.workspaceId, 83)
            db.scanDao().updateCandidateStatus("accepted", "ACCEPTED", null)
            db.scanDao().updateCandidateStatus("rejected", "REJECTED", null)
            db.scanDao().updateCandidateStatus("superseded", "SUPERSEDED", null)
            assertEquals("SUGGESTED", db.scanDao().getCandidate("suggested")!!.status)
            assertEquals("ACCEPTED", db.scanDao().getCandidate("accepted")!!.status)
            assertEquals("REJECTED", db.scanDao().getCandidate("rejected")!!.status)
            assertEquals("SUPERSEDED", db.scanDao().getCandidate("superseded")!!.status)
            // None of these OCR-only rows is a grade or value audit.
            assertNull(repo.getGrade(ws.workspaceId)!!.value)
            assertEquals(0, db.gradeDao().auditCountForWorkspace(ws.workspaceId))
        }
    }

    @Test fun crashRecoveryCommitsOcrDraftWithFrozenRecoverySourceButPreservesOriginAndCandidateLink() {
        runBlocking {
            val name = "ocr-recovery-${UUID.randomUUID()}.db"
            val fileCtx = ApplicationProvider.getApplicationContext<Context>()
            fileCtx.deleteDatabase(name)
            val db1 = Room.databaseBuilder(fileCtx, AppDatabase::class.java, name).build()
            val repo1 = GradeRepository(db1)
            try {
                val ws = repo1.ensurePrimaryWorkspace(batch, student, 5000)
                db1.scanDao().upsertCandidate(
                    OcrCandidateEntity(
                        candidateId = "cand-recovery", sessionId = "s1", workspaceId = ws.workspaceId,
                        capturedAt = 5001, createdAt = 5001, value = 88, confidence = .9f, rank = 1,
                        stableFrames = 3, modelVersionId = "grade-digits-mlp-v1", status = "SUGGESTED",
                    )
                )
                repo1.putDraft(ws.workspaceId, "88", 5002, "s1", source = "OCR_ACCEPT", candidateId = "cand-recovery")
                // Simulate process death before the debounce commit. Effective value is still empty.
                assertNull(repo1.getGrade(ws.workspaceId)!!.value)
            } finally {
                db1.close()
            }
            val db2 = Room.databaseBuilder(fileCtx, AppDatabase::class.java, name).build()
            try {
                val repo2 = GradeRepository(db2)
                val wsId = repo2.ensurePrimaryWorkspace(batch, student, 5000).workspaceId
                val recovered = repo2.recoverPendingDrafts(5100)
                assertEquals(1, recovered.size)
                assertEquals(88, repo2.getGrade(wsId)!!.value)
                val audit = db2.gradeDao().auditsForWorkspace(wsId).single()
                // Frozen phase-1 recovery rule: crash-recovered draft uses source=RECOVERY.
                assertEquals("RECOVERY", audit.source)
                // Phase-2 provenance is still traceable inside the immutable snapshot and candidate.
                assertTrue(audit.afterJson!!.contains("\"inputSource\":\"OCR_ACCEPT\""))
                assertTrue(audit.afterJson!!.contains("\"candidateId\":\"cand-recovery\""))
                val c = db2.scanDao().getCandidate("cand-recovery")!!
                assertEquals("ACCEPTED", c.status)
                assertEquals(audit.auditId, c.acceptedAuditId)
                assertTrue(repo2.recoverPendingDrafts(5200).isEmpty())
                assertEquals(1, db2.gradeDao().auditCountForWorkspace(wsId))
                assertTrue(repo2.checkConsistency(wsId))
            } finally {
                db2.close()
                fileCtx.deleteDatabase(name)
            }
        }
    }
}
