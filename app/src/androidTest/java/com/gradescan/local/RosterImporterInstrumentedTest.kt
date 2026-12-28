package com.gradescan.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.GradeRepository
import com.gradescan.local.data.RosterImporter
import com.gradescan.local.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class RosterImporterInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var importer: RosterImporter
    private lateinit var grades: GradeRepository

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        importer = RosterImporter(db)
        grades = GradeRepository(db)
    }

    @After fun tearDown() { db.close() }

    @Test fun directXlsxImportCreatesRosterBatchesWorkspacesAndGrades() {
        runBlocking {
        val bytes = syntheticRosterXlsx()
        val r = importer.importWorkbook("synthetic-roster.xlsx", bytes, 10_000)
        assertFalse(r.alreadyImported)
        assertEquals("XLSX", r.format)
        assertEquals("名单", r.sheetName)
        assertEquals("期末(必填)", r.gradeColumnHeader)
        assertEquals(5, r.studentCount)
        assertEquals(2, r.classCount)
        assertEquals(5, r.classes.sumOf { it.studentCount })
        assertTrue(r.warnings.any { it.contains("同名") })
        assertTrue(r.warnings.any { it.contains("学号") })

        val dao = db.rosterDao()
        val task = dao.getTask(r.taskId)!!
        assertEquals("期末(必填)", org.json.JSONObject(task.columnMappingJson).getJSONObject("grade").getString("header"))
        assertEquals(5, dao.entryCount(r.rosterImportId))
        val batches = dao.batchesForTask(r.taskId)
        assertEquals(2, batches.size)
        var workCount = 0
        for (batch in batches) {
            val items = db.gradeDao().workItemsForBatch(batch.batchId)
            workCount += items.size
            for (item in items) {
                assertEquals("PRIMARY", item.kind)
                val ws = db.gradeDao().getWorkspaceByWorkItem(item.workItemId)!!
                val grade = db.gradeDao().getGrade(ws.workspaceId)!!
                assertEquals(null, grade.value)
                assertEquals(0L, grade.revision)
            }
        }
        assertEquals(5, workCount)

        // A legitimate existing grade must not be reset by re-importing the same workbook.
        val anyItem = db.gradeDao().workItemsForBatch(batches.first().batchId).first()
        val ws = db.gradeDao().getWorkspaceByWorkItem(anyItem.workItemId)!!
        grades.putDraft(ws.workspaceId, "88", 10_001)
        grades.commitDraft(ws.workspaceId, 10_002)
        val again = importer.importWorkbook("synthetic-roster.xlsx", bytes, 20_000)
        assertTrue(again.alreadyImported)
        assertEquals(r.taskId, again.taskId)
        assertEquals(88, grades.getGrade(ws.workspaceId)!!.value)
        assertEquals(1L, grades.getGrade(ws.workspaceId)!!.revision)
        assertEquals(1, db.gradeDao().auditCountForWorkspace(ws.workspaceId))
        assertEquals(5, db.rosterDao().entryCount(r.rosterImportId))
        }
    }

    @Test fun badWorkbookIsRejectedWithoutPartialWrites() {
        runBlocking {
        val r = runCatching { importer.importWorkbook("bad.xlsx", "nope".toByteArray(), 1) }
        assertTrue(r.isFailure)
        assertTrue(db.rosterDao().allTasks().isEmpty())
        assertTrue(db.rosterDao().allStudents().isEmpty())
        }
    }

    private fun syntheticRosterXlsx(): ByteArray {
        val shared = listOf(
            "序号", "班级", "学号", "姓名", "平时(必填)", "期末(必填)", "备注",
            "测试一班", "张三", "00012345", "李四", "20260102",
            "测试二班", "张三", "20260103", "王五",
        )
        val sst = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            for (s in shared) append("<si><t>").append(s).append("</t></si>")
            append("</sst>")
        }
        fun s(row: Int, col: String, idx: Int) = """<c r="$col$row" t="s"><v>$idx</v></c>"""
        val rows = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
            append("""<row r="1">${s(1, "A", 0)}${s(1, "B", 1)}${s(1, "C", 2)}${s(1, "D", 3)}${s(1, "E", 4)}${s(1, "F", 5)}${s(1, "G", 6)}</row>""")
            append("""<row r="2">${s(2, "B", 7)}${s(2, "C", 9)}${s(2, "D", 8)}</row>""")
            append("""<row r="3">${s(3, "B", 7)}<c r="C3"><v>20260102</v></c>${s(3, "D", 10)}</row>""")
            append("""<row r="4">${s(4, "B", 12)}${s(4, "C", 14)}${s(4, "D", 13)}</row>""")
            append("""<row r="5">${s(5, "B", 7)}<c r="D5" t="inlineStr"><is><t>王五</t></is></c></row>""")
            append("""<row r="6">${s(6, "B", 7)}<c r="C6" t="inlineStr"><is><t>00099999</t></is></c>${s(6, "D", 10)}</row>""")
            append("</sheetData></worksheet>")
        }
        val files = linkedMapOf(
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="名单" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to sst,
            "xl/worksheets/sheet1.xml" to rows,
        )
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            for ((name, text) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
