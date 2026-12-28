package com.gradescan.local

import com.gradescan.local.domain.settlement.HarnessGuide
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** protocol v2: the self-contained guide for any generic AI Harness (no app plugin required). */
class HarnessGuideTest {
    private fun info(sourceCopy: String? = "source_workbook.xlsx") = HarnessGuide.Info(
        taskTitle = "期末名单 · 期末成绩",
        taskId = "11111111-2222-3333-4444-555555555555",
        workbookOriginalFilename = "期末名单.xlsx",
        workbookFormat = "XLSX",
        workbookOriginalSha256 = "a".repeat(64),
        sheetName = "名单",
        gradeHeader = "期末成绩",
        gradeColumnLetter = "F",
        studentCount = 40,
        recordedCount = 17,
        sourceCopyEntryName = sourceCopy,
    )

    @Test fun guideWithSourceCopyIsSelfDescribingAndCarriesTaskFacts() {
        val g = HarnessGuide.build(info())
        assertTrue(g.contains("protocol v2"))
        assertTrue(g.contains("HARNESS_README.md"))
        assertTrue(g.contains("11111111-2222-3333-4444-555555555555"))
        assertTrue(g.contains("期末名单.xlsx"))
        assertTrue(g.contains("名单"))
        assertTrue(g.contains("期末成绩"))
        assertTrue(g.contains("`F`"))
        assertTrue(g.contains("40"))
        assertTrue(g.contains("17"))
        assertTrue(g.contains("a".repeat(64)))
        assertTrue(g.contains("已包含：`source_workbook.xlsx`"))
        assertTrue(g.contains("source_workbook.xlsx"))
        assertFalse(g.contains("{{"))
    }

    @Test fun guideWorksForEveryMainstreamHarnessWithoutAppPlugin() {
        val g = HarnessGuide.build(info())
        assertTrue(g.contains("不需要安装成绩扫码枪") || g.contains("不需要安装“成绩扫码枪”App 的任何插件"))
        listOf("DeepSeek Harness", "Codex", "Claude Code", "WorkBuddy").forEach {
            assertTrue("guide should name $it", g.contains(it))
        }
        // Standard tools only: no proprietary consumer required.
        assertTrue(g.contains("openpyxl"))
        assertTrue(g.contains("xlrd"))
        assertTrue(g.contains("manifest.json"))
    }

    @Test fun guideSpecifiesBackfillSafetyRules() {
        val g = HarnessGuide.build(info())
        // Only RECORDED values may be written; empty statuses must not overwrite existing cells.
        assertTrue(g.contains("status == \"RECORDED\""))
        assertTrue(g.contains("NOT_SCANNED"))
        assertTrue(g.contains("SCANNED_NO_GRADE"))
        assertTrue(g.contains("保持目标表原值不变"))
        // Locate target cells by stable ids + source_cells, not name/row alone.
        assertTrue(g.contains("student_id"))
        assertTrue(g.contains("source_cells.grade"))
        assertTrue(g.contains("source_row"))
        // Verify manifest hashes and a backup copy before writing.
        assertTrue(g.contains("sha256"))
        assertTrue(g.contains("先备份目标文件"))
        assertTrue(g.contains("二次校验") || g.contains("重新读取目标文件"))
    }

    @Test fun guideExplainsMultiZipMergeAndConflictRules() {
        val g = HarnessGuide.build(info())
        assertTrue(g.contains("多份 ZIP"))
        assertTrue(g.contains("同一名单分给多个人扫描"))
        assertTrue(g.contains("original_sha256"))
        assertTrue(g.contains("只采纳 `status == \"RECORDED\"`"))
        assertTrue(g.contains("NOT_SCANNED"))
        assertTrue(g.contains("判定为冲突"))
        assertTrue(g.contains("不要自动挑选"))
        assertTrue(g.contains("revision"))
        assertTrue(g.contains("更新") || g.contains("谁更新") || g.contains("各设备本机局部值"))
        assertTrue(g.contains("不要拼成一条审计链"))
        assertTrue(g.contains("互不重叠"))
    }

    @Test fun guideWithoutStoredSourceCopyTellsHarnessWhatIsMissing() {
        val g = HarnessGuide.build(info(sourceCopy = null))
        assertTrue(g.contains("未包含"))
        assertTrue(g.contains("本包未包含"))
        assertTrue(g.contains("请向用户索取原始 Excel"))
        assertTrue(g.contains("a".repeat(64)))
        assertFalse(g.contains("已包含：`source_workbook"))
        assertFalse(g.contains("{{"))
    }
}
