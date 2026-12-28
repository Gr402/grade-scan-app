package com.gradescan.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.GradeRepository
import com.gradescan.local.data.RosterImporter
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.domain.settlement.ExportBuilder
import com.gradescan.local.domain.settlement.ExportBuilder.Companion.sha256
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ExportBuilderInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var importer: RosterImporter
    private lateinit var grades: GradeRepository
    private lateinit var exporter: ExportBuilder
    private lateinit var filesDir: File

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        filesDir = File(context.cacheDir, "test_export_${UUID.randomUUID()}").apply { mkdirs() }
        importer = RosterImporter(db, filesDir)
        grades = GradeRepository(db)
        exporter = ExportBuilder(db, filesDir)
    }

    @After fun tearDown() { db.close(); filesDir.deleteRecursively() }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) out[e.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        return out
    }

    @Test fun cleanPackageHasWhitelistFilesAndValidHashes() {
        runBlocking {
            val sourceBytes = tinyWorkbook()
            val r = importer.importWorkbook("tiny.xlsx", sourceBytes, 1000)
            val batch = db.rosterDao().batchesForTask(r.taskId).single()
            val items = db.gradeDao().workItemsForBatch(batch.batchId)
            assertEquals(2, items.size)
            val ws1 = db.gradeDao().getWorkspaceByWorkItem(items[0].workItemId)!!
            val ws2 = db.gradeDao().getWorkspaceByWorkItem(items[1].workItemId)!!
            grades.putDraft(ws1.workspaceId, "85", 1001); grades.commitDraft(ws1.workspaceId, 1002)
            grades.putDraft(ws2.workspaceId, "90", 1003); grades.commitDraft(ws2.workspaceId, 1004)

            // Before export the two roster students have no derived settlement exceptions.
            val pkg = exporter.build(r.taskId, 2000, "test")
            assertEquals("CLEAN_EXPORT", pkg.status)
            assertNotNull(pkg.zipBytes)
            assertEquals(2, pkg.recordedCount)
            assertEquals(0, pkg.openWarnings)
            assertEquals(0, pkg.openBlockers)
            val bytes = pkg.zipBytes!!
            val files = unzip(bytes)
            assertEquals(
                setOf(
                    "manifest.json", "HARNESS_README.md", "source_workbook.xlsx",
                    "students.json", "grades.csv", "exceptions.json", "audit_log.json",
                ),
                files.keys,
            )
            val manifest = JSONObject(String(files["manifest.json"]!!, Charsets.UTF_8))
            assertEquals("CLEAN_EXPORT", manifest.getString("settlement_status"))
            assertFalse(manifest.getJSONObject("privacy").getBoolean("contains_training_samples"))
            assertFalse(manifest.getJSONObject("privacy").getBoolean("contains_cropped_images"))
            val manifestFiles = manifest.getJSONArray("files")
            assertEquals(6, manifestFiles.length())
            for (i in 0 until manifestFiles.length()) {
                val f = manifestFiles.getJSONObject(i)
                val data = files.getValue(f.getString("path"))
                assertEquals(f.getInt("bytes"), data.size)
                assertEquals(f.getString("sha256"), sha256(data))
            }
            val students = JSONObject(String(files["students.json"]!!, Charsets.UTF_8)).getJSONArray("students")
            assertEquals(2, students.length())
            // Internal stable UUID is distinct from the real student number field.
            val first = students.getJSONObject(0)
            assertTrue(first.getString("student_id").contains('-'))
            assertEquals("00012345", first.getString("student_number"))
            val csv = String(files["grades.csv"]!!, Charsets.UTF_8)
            assertTrue(csv.contains("RECORDED"))
            assertEquals(2, csv.trim().lines().size - 1)
            assertTrue(csv.contains(",85,") || csv.contains(",90,"))
            val exceptions = JSONObject(String(files["exceptions.json"]!!, Charsets.UTF_8))
            assertEquals(0, exceptions.getJSONArray("exceptions").length())
            val audit = JSONObject(String(files["audit_log.json"]!!, Charsets.UTF_8))
            assertEquals(2, audit.getJSONArray("events").length())

            // protocol v2: self-describing guide + exact source workbook backup + cell refs.
            assertEquals(2, manifest.getInt("schema_version"))
            assertEquals(2, manifest.getInt("protocol_version"))
            assertEquals("HARNESS_README.md", manifest.getString("guide_file"))
            assertEquals("D", manifest.getJSONObject("task").getJSONObject("column_mapping")
                .getJSONObject("grade").getString("letter"))
            val wb = manifest.getJSONObject("workbook")
            assertTrue(wb.getBoolean("source_copy_included"))
            assertEquals("source_workbook.xlsx", wb.getString("source_copy_filename"))
            assertEquals(r.fileSha256, wb.getString("original_sha256"))
            assertTrue(manifest.getJSONObject("privacy").getBoolean("contains_source_workbook"))
            assertTrue(files.getValue("source_workbook.xlsx").contentEquals(sourceBytes))
            assertEquals(6, manifestFiles.length())
            assertEquals("D2", first.getJSONObject("source_cells").getString("grade"))

            val readme = String(files["HARNESS_README.md"]!!, Charsets.UTF_8)
            assertTrue(readme.contains("protocol v2"))
            assertTrue(readme.contains(r.taskId))
            assertTrue(readme.contains(r.fileSha256))
            assertTrue(readme.contains("source_workbook.xlsx"))
            assertTrue(readme.contains("status == \"RECORDED\""))
            assertTrue(readme.contains("判定为冲突"))
            assertTrue(readme.contains("DeepSeek Harness"))
            assertTrue(readme.contains("openpyxl"))
            assertTrue(String(files["source_workbook.xlsx"]!!, Charsets.ISO_8859_1).startsWith("PK"))
            // ZIP bytes themselves are deterministic for the report hash check.
            assertEquals(64, sha256(bytes).length)
        }
    }

    @Test fun packageWithoutStoredSourceCopySaysSoAndStaysValid() {
        runBlocking {
            val r = importer.importWorkbook("tiny.xlsx", tinyWorkbook(), 1000)
            val batch = db.rosterDao().batchesForTask(r.taskId).single()
            val item = db.gradeDao().workItemsForBatch(batch.batchId).first()
            val ws = db.gradeDao().getWorkspaceByWorkItem(item.workItemId)!!
            grades.putDraft(ws.workspaceId, "85", 1001); grades.commitDraft(ws.workspaceId, 1002)
            // Simulates an older task whose workbook bytes were never persisted.
            val pkg = ExportBuilder(db).build(r.taskId, 2000, "test")
            assertNotNull(pkg.zipBytes)
            val files = unzip(pkg.zipBytes!!)
            assertFalse(files.containsKey("source_workbook.xlsx"))
            assertTrue(files.containsKey("HARNESS_README.md"))
            val manifest = JSONObject(String(files["manifest.json"]!!, Charsets.UTF_8))
            assertFalse(manifest.getJSONObject("workbook").getBoolean("source_copy_included"))
            assertTrue(manifest.getJSONObject("workbook").isNull("source_copy_filename"))
            assertFalse(manifest.getJSONObject("privacy").getBoolean("contains_source_workbook"))
            assertEquals(5, manifest.getJSONArray("files").length())
            val readme = String(files["HARNESS_README.md"]!!, Charsets.UTF_8)
            assertTrue(readme.contains("未包含"))
            assertTrue(readme.contains(r.fileSha256))
        }
    }

    @Test fun missingGradeProducesWarningAndWithExceptionsExport() {
        runBlocking {
            val r = importer.importWorkbook("tiny.xlsx", tinyWorkbook(), 1000)
            val batch = db.rosterDao().batchesForTask(r.taskId).single()
            val item = db.gradeDao().workItemsForBatch(batch.batchId).first()
            val ws = db.gradeDao().getWorkspaceByWorkItem(item.workItemId)!!
            val missingItem = db.gradeDao().workItemsForBatch(batch.batchId).first { it.workItemId != item.workItemId }
            val missingWs = db.gradeDao().getWorkspaceByWorkItem(missingItem.workItemId)!!
            grades.putDraft(ws.workspaceId, "85", 1001); grades.commitDraft(ws.workspaceId, 1002)
            val pkg = exporter.build(r.taskId, 2000, "test")
            assertEquals("EXPORT_WITH_EXCEPTIONS", pkg.status)
            assertNotNull(pkg.zipBytes)
            assertEquals(1, pkg.openWarnings)
            val ex = db.scanDao().exceptionByKey("NOT_SCANNED:${missingWs.workspaceId}")!!
            assertEquals("OPEN", ex.status)
            assertEquals("WARN", ex.severity)

            // Once the student gets a valid grade, the derived warning is auto-resolved on re-check.
            grades.putDraft(missingWs.workspaceId, "86", 3001); grades.commitDraft(missingWs.workspaceId, 3002)
            val clean = exporter.build(r.taskId, 4000, "test")
            assertEquals("CLEAN_EXPORT", clean.status)
            assertEquals("RESOLVED", db.scanDao().exceptionByKey("NOT_SCANNED:${missingWs.workspaceId}")!!.status)
        }
    }

    @Test fun corruptOrOutOfRangeGradeBlocksExportAndProducesNoZip() {
        runBlocking {
            val r = importer.importWorkbook("tiny.xlsx", tinyWorkbook(), 1000)
            val batch = db.rosterDao().batchesForTask(r.taskId).single()
            val item = db.gradeDao().workItemsForBatch(batch.batchId).first()
            val ws = db.gradeDao().getWorkspaceByWorkItem(item.workItemId)!!
            grades.putDraft(ws.workspaceId, "85", 1001); grades.commitDraft(ws.workspaceId, 1002)
            val g = db.gradeDao().getGrade(ws.workspaceId)!!
            // Simulate corrupted effective value/inconsistent audit state.
            db.gradeDao().upsertGrade(g.copy(value = 150))
            val pkg = exporter.build(r.taskId, 2000, "test")
            assertEquals("BLOCKED", pkg.status)
            assertNull(pkg.zipBytes)
            assertTrue(pkg.openBlockers > 0)
            assertTrue(db.scanDao().exceptionsForTask(r.taskId).any { it.type == "GRADE_OUT_OF_RANGE" && it.severity == "BLOCKER" })
        }
    }

    private fun tinyWorkbook(): ByteArray {
        val shared = listOf("姓名", "学号", "班级", "期末(必填)", "张三", "00012345", "测试班", "李四", "20260102")
        val sst = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            for (s in shared) append("<si><t>").append(s).append("</t></si>")
            append("</sst>")
        }
        fun s(row: Int, col: String, idx: Int) = """<c r="$col$row" t="s"><v>$idx</v></c>"""
        val rows = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
            append("""<row r="1">${s(1, "A", 0)}${s(1, "B", 1)}${s(1, "C", 2)}${s(1, "D", 3)}</row>""")
            append("""<row r="2">${s(2, "A", 4)}${s(2, "B", 5)}${s(2, "C", 6)}</row>""")
            append("""<row r="3">${s(3, "A", 7)}<c r="B3"><v>20260102</v></c>${s(3, "C", 6)}</row>""")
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
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
