package com.gradescan.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.GradeRepository
import com.gradescan.local.data.StaleDraftException
import com.gradescan.local.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GradeRepositoryInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: GradeRepository
    private val batch = "batch-test"
    private val student = "student-test"

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = GradeRepository(db)
    }

    @After fun tearDown() { db.close() }

    @Test fun draftToEffectiveToAuditIsAtomicAndAppendOnly() {
        runBlocking {
        val ws = repo.ensurePrimaryWorkspace(batch, student, 1000)
        val g0 = repo.getGrade(ws.workspaceId)!!
        assertEquals(null, g0.value)
        assertEquals(0L, g0.revision)

        repo.putDraft(ws.workspaceId, "84", 1001)
        // Draft is durable but not yet an effective grade.
        assertEquals(null, repo.getGrade(ws.workspaceId)!!.value)
        assertEquals("84", repo.getDraft(ws.workspaceId)!!.text)
        val g1 = repo.commitDraft(ws.workspaceId, 1002)!!
        assertEquals(84, g1.value)
        assertEquals(1L, g1.revision)
        assertNull(repo.getDraft(ws.workspaceId))
        var audits = db.gradeDao().auditsForWorkspace(ws.workspaceId)
        assertEquals(1, audits.size)
        assertEquals("GRADE_CREATED", audits[0].eventType)
        assertTrue(audits[0].beforeJson!!.contains("\"value\":null"))
        assertTrue(audits[0].afterJson!!.contains("\"value\":84"))
        assertEquals(1L, audits[0].batchSeq)
        assertTrue(repo.checkConsistency(ws.workspaceId))

        repo.putDraft(ws.workspaceId, "88", 1003)
        val g2 = repo.commitDraft(ws.workspaceId, 1004, sessionId = "s1")!!
        assertEquals(88, g2.value)
        assertEquals(2L, g2.revision)
        audits = db.gradeDao().auditsForWorkspace(ws.workspaceId)
        assertEquals(2, audits.size)
        val latest = audits.maxByOrNull { it.batchSeq }!!
        assertEquals("GRADE_UPDATED", latest.eventType)
        assertTrue(latest.beforeJson!!.contains("\"value\":84"))
        assertTrue(latest.afterJson!!.contains("\"value\":88"))
        assertEquals(2L, latest.revision)
        assertEquals(latest.auditId, repo.getGrade(ws.workspaceId)!!.lastAuditId)
        val rebuilt = repo.rebuildFromAudit(ws.workspaceId)!!
        assertEquals(88, rebuilt.first)
        assertEquals(2L, rebuilt.second)

        // Clearing is a real audited edit to NULL, not physical deletion of history.
        repo.putDraft(ws.workspaceId, "", 1005)
        val g3 = repo.commitDraft(ws.workspaceId, 1006)!!
        assertNull(g3.value)
        assertEquals(3L, g3.revision)
        audits = db.gradeDao().auditsForWorkspace(ws.workspaceId)
        assertEquals(3, audits.size)
        assertEquals("GRADE_CLEARED", audits.maxByOrNull { it.batchSeq }!!.eventType)
        assertTrue(repo.checkConsistency(ws.workspaceId))
        assertFalse(repo.checkConsistency("missing-workspace"))
        }
    }

    @Test fun committingSameValueClearsDraftWithoutPollutingAudit() {
        runBlocking {
        val ws = repo.ensurePrimaryWorkspace(batch, student, 2000)
        repo.putDraft(ws.workspaceId, "90", 2001)
        repo.commitDraft(ws.workspaceId, 2002)
        repo.putDraft(ws.workspaceId, "90", 2003)
        val g = repo.commitDraft(ws.workspaceId, 2004)!!
        assertEquals(90, g.value)
        assertEquals(1L, g.revision)
        assertNull(repo.getDraft(ws.workspaceId))
        assertEquals(1, db.gradeDao().auditCountForWorkspace(ws.workspaceId))
        }
    }

    @Test fun staleDraftCannotOverwriteNewerRevisionAndRemainsVisible() {
        runBlocking {
        val ws = repo.ensurePrimaryWorkspace(batch, student, 3000)
        repo.putDraft(ws.workspaceId, "84", 3001)
        repo.commitDraft(ws.workspaceId, 3002)
        repo.putDraft(ws.workspaceId, "85", 3003)
        val current = repo.getGrade(ws.workspaceId)!!
        db.gradeDao().upsertGrade(current.copy(value = 90, revision = current.revision + 1, updatedAt = 3004))
        try {
            repo.commitDraft(ws.workspaceId, 3005)
            fail("expected StaleDraftException")
        } catch (e: StaleDraftException) {
            assertTrue(e.message!!.contains("旧版本"))
        }
        assertEquals(90, repo.getGrade(ws.workspaceId)!!.value)
        assertEquals(2L, repo.getGrade(ws.workspaceId)!!.revision)
        assertEquals("85", repo.getDraft(ws.workspaceId)!!.text)
        }
    }

    @Test fun historicalEditIsNewRevisionAndDoesNotTouchOtherWorkspace() {
        runBlocking {
        val a = repo.ensurePrimaryWorkspace(batch, "student-A", 4000)
        val b = repo.ensurePrimaryWorkspace(batch, "student-B", 4000)
        repo.putDraft(a.workspaceId, "84", 4001); repo.commitDraft(a.workspaceId, 4002)
        repo.putDraft(b.workspaceId, "70", 4003); repo.commitDraft(b.workspaceId, 4004)
        val beforeB = repo.getGrade(b.workspaceId)!!
        val changedA = repo.applyHistoricalEdit(a.workspaceId, 88, 4005)!!
        assertEquals(88, changedA.value)
        assertEquals(2L, changedA.revision)
        assertEquals("HISTORY_EDIT", db.gradeDao().auditsForWorkspace(a.workspaceId).maxByOrNull { it.batchSeq }!!.source)
        assertEquals(beforeB, repo.getGrade(b.workspaceId))
        assertTrue(repo.checkConsistency(a.workspaceId))
        }
    }

    @Test fun recoveryOfKilledProcessCommitsPendingDraftIdempotentlyAfterReopen() {
        runBlocking {
        val name = "recovery-test-${UUID.randomUUID()}.db"
        val fileCtx = ApplicationProvider.getApplicationContext<Context>()
        fileCtx.deleteDatabase(name)
        val db1 = Room.databaseBuilder(fileCtx, AppDatabase::class.java, name).build()
        val repo1 = GradeRepository(db1)
        val ws = repo1.ensurePrimaryWorkspace(batch, student, 5000)
        repo1.putDraft(ws.workspaceId, "88", 5001)
        // Simulate process death: no commitDraft, close the database immediately.
        db1.close()

        val db2 = Room.databaseBuilder(fileCtx, AppDatabase::class.java, name).build()
        val repo2 = GradeRepository(db2)
        assertEquals("88", repo2.getDraft(ws.workspaceId)!!.text)
        val recovered = repo2.recoverPendingDrafts(5100)
        assertEquals(1, recovered.size)
        assertEquals(88, repo2.getGrade(ws.workspaceId)!!.value)
        assertEquals(1L, repo2.getGrade(ws.workspaceId)!!.revision)
        assertNull(repo2.getDraft(ws.workspaceId))
        assertEquals(1, db2.gradeDao().auditCountForWorkspace(ws.workspaceId))
        assertTrue(repo2.recoverPendingDrafts(5200).isEmpty())
        assertEquals(1, db2.gradeDao().auditCountForWorkspace(ws.workspaceId))
        assertTrue(repo2.checkConsistency(ws.workspaceId))
        db2.close()
        fileCtx.deleteDatabase(name)
        }
    }

    @Test fun invalidDraftIsRejectedBeforePersisting() {
        runBlocking {
        val ws = repo.ensurePrimaryWorkspace(batch, student, 6000)
        for (bad in listOf("101", "abc", "8.5", "-1", "0001")) {
            try {
                repo.putDraft(ws.workspaceId, bad, 6001)
                fail("expected rejection for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertNull(repo.getDraft(ws.workspaceId))
        assertEquals(0, db.gradeDao().auditCountForWorkspace(ws.workspaceId))
        assertNotNull(repo.getGrade(ws.workspaceId))
        }
    }
}
