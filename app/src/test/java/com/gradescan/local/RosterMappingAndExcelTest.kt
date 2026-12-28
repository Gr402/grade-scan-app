package com.gradescan.local

import com.gradescan.local.domain.identity.RosterMapping
import com.gradescan.local.domain.model.ParsedWorkbook
import com.gradescan.local.domain.model.SheetData
import com.gradescan.local.excel.WorkbookReader
import com.gradescan.local.excel.XlsxWorkbookReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RosterMappingAndExcelTest {
    private fun headerSheet(): SheetData = SheetData(
        "Sheet1", listOf(
            listOf("序号", "班级", "学号", "姓名", "平时(必填)", "期末(必填)", "备注"),
            listOf("1", "测试班", "00012345", "张三", "", "", ""),
            listOf("2", "测试班", "20260102", "李四", "", "", ""),
            listOf("", "", "", "", "", "", ""),
            listOf("3", "其他班", "", "王五", "", "", ""),
        )
    )

    @Test fun headerMappingFindsNameClassNumberAndGradeColumns() {
        val m = RosterMapping.detectMapping(headerSheet())
        assertNotNull(m)
        m!!
        assertEquals(0, m.headerRowIndex)
        assertEquals(3, m.nameCol)
        assertEquals(1, m.classCol)
        assertEquals(2, m.studentNumberCol)
        assertEquals(listOf("平时(必填)", "期末(必填)"), m.gradeCandidates.map { it.header })
        assertEquals(5, m.defaultGradeCol)
    }

    @Test fun headerRowMayBeBelowTitleRows() {
        val sheet = SheetData("名单", listOf(
            listOf("2026 年期末成绩采集名单"),
            emptyList(),
            listOf("序号", "班级", "学号", "姓名", "总评成绩", "备注"),
            listOf("1", "测试班", "0001", "张三", "", ""),
        ))
        val m = RosterMapping.detectMapping(sheet)
        assertNotNull(m)
        assertEquals(2, m!!.headerRowIndex)
        assertEquals(4, m.defaultGradeCol)
        assertEquals(3, m.nameCol)
    }

    @Test fun extractionSkipsBlankNamesAndDoesNotInventMissingValues() {
        val sheet = headerSheet()
        val m = RosterMapping.detectMapping(sheet)!!
        val rows = RosterMapping.extractRows(sheet, m)
        assertEquals(3, rows.size)
        assertEquals(2, rows[0].sourceRow)
        assertEquals("00012345", rows[0].studentNumber)
        assertEquals("测试班", rows[0].className)
        assertEquals(5, rows[2].sourceRow)
        assertNull(rows[2].studentNumber)
        assertEquals("其他班", rows[2].className)
    }

    @Test fun choosesFirstNonEmptySheetWithDetectableRoster() {
        val wb = ParsedWorkbook("XLS", listOf(
            SheetData("说明", listOf(listOf("这是封面"))),
            headerSheet(),
            SheetData("空", emptyList()),
        ))
        assertEquals("Sheet1", RosterMapping.chooseSheet(wb)!!.name)
        val plan = RosterMapping.plan(wb)!!
        assertEquals(3, plan.usableRows.size)
    }

    @Test fun xlsxReaderReadsSharedStringsInlineStringsAndNumericCells() {
        val bytes = makeMinimalXlsx()
        val wb = WorkbookReader.read(bytes, "roster.xlsx")
        assertEquals("XLSX", wb.format)
        val s = wb.sheets.single()
        assertEquals("名单", s.name)
        assertEquals(listOf("姓名", "学号", "班级", "期末(必填)"), s.rows[0])
        assertEquals(listOf("张三", "00012345", "测试班", "88"), s.rows[1])
        assertEquals(listOf("李四", "20260102", "测试班"), s.rows[2])
        assertEquals(listOf("王五", "20260103", "测试班"), s.rows[3])
        val plan = RosterMapping.plan(wb)!!
        assertEquals("期末(必填)", plan.mapping.gradeCandidates.single().header)
        assertEquals(3, plan.usableRows.size)
    }

    @Test fun workbookMagicDetectionRejectsUnknownData() {
        val r = runCatching { WorkbookReader.read("not an excel".toByteArray(), "fake.xls") }
        assertTrue(r.isFailure)
    }

    private fun makeMinimalXlsx(): ByteArray {
        val files = linkedMapOf(
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="名单" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="10" uniqueCount="10">
<si><t>姓名</t></si><si><t>学号</t></si><si><t>班级</t></si><si><t>期末(必填)</t></si>
<si><t>张三</t></si><si><t>00012345</t></si><si><t>测试班</t></si><si><t>李四</t></si><si><t>王五</t></si><si><t>20260103</t></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row>
<row r="2"><c r="A2" t="s"><v>4</v></c><c r="B2" t="s"><v>5</v></c><c r="C2" t="s"><v>6</v></c><c r="D2"><v>88</v></c></row>
<row r="3"><c r="A3" t="inlineStr"><is><t>李四</t></is></c><c r="B3"><v>20260102</v></c><c r="C3" t="s"><v>6</v></c><c r="D3"/></row>
<row r="4"><c r="A4" t="s"><v>8</v></c><c r="B4" t="s"><v>9</v></c><c r="C4" t="s"><v>6</v></c></row>
</sheetData></worksheet>""",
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
