package com.gradescan.local.domain.settlement

/**
 * Generates the self-describing HARNESS_README.md embedded in every exported ZIP.
 *
 * The guide is written for ANY general-purpose coding agent (DeepSeek Harness, Codex, Claude
 * Code, WorkBuddy, ...): no 成绩扫码枪 plugin is required — the agent only needs to read this file
 * and the other ZIP entries, then use standard file/Python/office tools to write grades back to
 * the target workbook (which is normally the same workbook as the included source copy).
 */
object HarnessGuide {
    const val FILE_NAME = "HARNESS_README.md"

    data class Info(
        val taskTitle: String,
        val taskId: String,
        val workbookOriginalFilename: String?,
        val workbookFormat: String,
        val workbookOriginalSha256: String,
        val sheetName: String,
        val gradeHeader: String,
        val gradeColumnLetter: String,
        val studentCount: Int,
        val recordedCount: Int,
        /** e.g. "source_workbook.xls" when the original workbook copy is inside the ZIP, else null. */
        val sourceCopyEntryName: String?,
    )

    fun build(info: Info): String {
        val copyLine = if (info.sourceCopyEntryName != null) {
            "已包含：`${info.sourceCopyEntryName}`（App 建立索引时读取到的原始工作簿字节副本；SHA-256 应与 " +
                "`manifest.workbook.original_sha256` 完全一致）。通常它就是要回填的目标 Excel（或目标表的同源基准），" +
                "可直接打开对照表头、行号与单元格。"
        } else {
            "未包含：本包生成时设备上没有该工作簿的原始副本（常见于较早导入的任务）。请向用户索取原始 Excel，" +
                "并核对它的 SHA-256 等于 `manifest.workbook.original_sha256` 后再回填；不要用姓名/行号盲写。"
        }
        val template = """
# 成绩扫码枪导出包 · 通用 AI Harness 回填说明（protocol v2）

你是通用 AI 编码代理（DeepSeek Harness / Codex / Claude Code / WorkBuddy 等任意主流 Harness）。
本 ZIP 自带说明、索引、成绩数据和原始 Excel 副本，**不需要安装“成绩扫码枪”App 的任何插件**；
请阅读本文件后，使用你当前环境已有的文件/Python/Office 工具完成成绩写回，或在多份 ZIP 时先合并再写回。

## 1. 本次任务摘要

- 任务标题: {{TASK_TITLE}}
- task_id: `{{TASK_ID}}`
- 原始工作簿文件名: {{WORKBOOK_FILENAME}}
- 工作簿格式: {{WORKBOOK_FORMAT}}
- 原始工作簿 SHA-256: `{{WORKBOOK_SHA}}`
- 使用的工作表: `{{SHEET}}`
- 成绩列: `{{GRADE_HEADER}}`（列字母 `{{GRADE_LETTER}}`）
- 名单学生数: {{STUDENT_COUNT}}；本包有效成绩（RECORDED）人数: {{RECORDED_COUNT}}
- ZIP 内原始工作簿副本: {{SOURCE_COPY_STATUS}}

## 2. ZIP 文件清单与用途

| 文件 | 用途 |
|---|---|
| `HARNESS_README.md` | 本说明（请完整阅读） |
| `manifest.json` | 包标识、任务/工作簿元数据、工作表与列映射、`files` 中每个文件的 bytes + SHA-256 |
| `students.json` | 每个学生：`student_id`、姓名、班级、学号、`batch_id`、`workspace_id`、`source_row`、`source_cells`（含成绩单元格地址） |
| `grades.csv` | 每名学生一行：`student_id,student_name,grade,status,revision,updated_at,workspace_id,...`；**只有 `status=RECORDED` 才是有效成绩** |
| `exceptions.json` | 扫描/结算异常清单（WARN/BLOCKER；出现大量 `NOT_SCANNED` WARN 属正常，见下） |
| `audit_log.json` | 追加式审计事件，仅用于核对；不是写回目标表的必需输入 |
| `{{SOURCE_COPY_NAME}}` | 仅当上面显示“已包含”时存在：原始 Excel 工作簿副本（字节级备份） |

## 3. 单份 ZIP：写回目标 Excel 的步骤（必读规则）

1. **先备份目标文件，永不原地覆盖原始文件。** 写入用户的工作副本（例如 `目标表_已回填.xlsx`），保留原文件。
2. **校验包完整性**：确认 `manifest.package_format == "gradescan-task-package"`；解压并读取 `manifest.files` 列出的每个
   文件，核对其 `bytes` 与 `sha256`。若包含原始工作簿副本，核对它的 SHA-256 等于 `manifest.workbook.original_sha256`。
   任何校验不通过：停止并向用户报告，不要写入。
3. **确认目标工作簿身份**：目标文件应就是 `manifest.workbook.original_sha256` 对应的原工作簿（同一份名单）。
   若目标文件的 SHA-256 不同（例如用户另存、改过格式/行列），不要直接盲写：先用 `students.json` 的 `source_cells`、
   `source_row`、姓名/班级/学号与目标表逐行人工核对并明确提示风险；无法确认时把情况报告给用户。
4. **定位工作表与列**：打开 `manifest.task.sheet_name` 指定的工作表；用 `manifest.task.column_mapping.grade`
   （`letter`/`col`/`header`）确认成绩列；每个学生的目标单元格优先使用 `students.json` 中的
   `source_cells.grade`（例如 `"F17"`），并用 `source_row` 对照。写入前核对该行的姓名/学号/班级与
   `students.json` 一致；不一致则跳过并记入报告。
5. **只回填有效成绩**：只处理 `grades.csv` 中 `status == "RECORDED"` 且 `grade` 非空（0–100 整数）的行，把该整数写入
   对应学生成绩单元格。`NOT_SCANNED` / `SCANNED_NO_GRADE` 的行**保持目标表原值不变**，不得写空覆盖，
   不得为了“补齐”而自动写 0 分。不要修改其它列、其它学生或其它工作表；不要删除原表格式/公式/批注。
   - `.xlsx` 推荐用 Python `openpyxl`（`load_workbook` 后只改目标单元格再 `save` 为副本，随后重新打开校验）；
     若表含宏/复杂公式可用 `keep_vba=True` 或由用户的 Office/LibreOffice 处理，但必须重新读取校验。
   - `.xls`（Excel 97-2003）可用 `xlrd` 读取、`xlwt` 或 LibreOffice 写入；注意保留原格式/表结构并重新读取校验。
     若当前环境缺少库，可按现有环境安装/使用可用工具，或让用户在 Excel 中操作；不要安装“成绩扫码枪”专用插件。
6. **写回后二次校验并生成报告**：重新读取目标文件，确认每个被写入单元格的值等于 `grades.csv` 中的值；报告至少包含：
   包 export_id/task_id、工作簿 SHA、计划写入人数、实际写入人数、跳过人数及原因、冲突、目标文件路径。
7. **隐私**：所有文件只在本机/用户指定目录处理，不上传、不提交到 Git、不发送网络请求。

> 关于异常：单设备的 `NOT_SCANNED` / `GRADE_EMPTY` 等是它“自己没扫到/自己没录”的派生提示；
> `EXPORT_WITH_EXCEPTIONS` 不代表包损坏。把 `exceptions.json` 作为回填报告参考即可，不要据此清空目标表已有成绩。

## 4. 多份 ZIP（同一名单分给多个人扫描）如何合并与写回

先按 `manifest.task.task_id` 和 `manifest.workbook.original_sha256` 对 ZIP 分组：**只有 task_id 与原始工作簿 SHA-256
完全相同的包才属于同一任务，才能合并**；不同组请分开处理或询问用户。

合并规则（以防某人的空行/未扫描覆盖别人的成绩）：

1. 以 `students.json` 的 `student_id`（或 `workspace_id`）为主键做并集；每名学生**只采纳 `status == "RECORDED"`
   的成绩**。某包的 `NOT_SCANNED` / `SCANNED_NO_GRADE` 绝不能覆盖另一个包的 `RECORDED`，绝不能清空目标表已有值。
2. 同一学生若被多个包 `RECORDED`：
   - 成绩相同 → 去重即可；
   - 成绩不同 → **判定为冲突**，不要自动挑选、不要自动覆盖；把所有候选（值 + 来源文件名）列给用户，
     由用户决定或人工核对后再写；无法解决时该学生不写并记录 REPORT。
   - 不要用各包的 `revision`、`batch_seq`、`updated_at` 判断谁更新：它们是各设备本机局部值，跨设备不可比。
3. 各包的 `exceptions.json` 中 `NOT_SCANNED` / `GRADE_EMPTY` 等派生警告只反映该设备自己的扫描范围；合并后不要
   直接汇总成最终结论，应按合并后的成绩重新判断；扫描期异常（如识别冲突/未匹配）可按学生/类型合并去重。
   `audit_log.json` 是各设备独立日志（batch_seq 各从本地开始），不要拼成一条审计链，也不要据它判断冲突胜负。
4. 最稳妥的作业方式是让不同操作员负责**互不重叠**的学生/班级，这样并集无冲突，直接按上面规则写回。
5. 若发现同一学生跨包 RECORDED 不同值、工作簿 SHA 不一致、映射行对不上：把问题写给用户，不要静默猜测。

参考实现思路（不需要特定插件）：

```python
# 1) 读入多个 zip 的 manifest/students/grades（标准库 zipfile/json/csv 即可）
# 2) 校验 task_id 与 workbook.original_sha256 分组；校验 manifest.files 的 sha256
# 3) recorded[student_id] = {value: int, sources: [zipname]}：只收 status == "RECORDED"
#    值不同 -> conflicts.append(...)；不要用 revision/updated_at 决胜负
# 4) 打开源/目标工作簿副本，按 students.json 的 source_cells["grade"] 写 recorded 学生的目标单元格
#    写前核对 source_cells/姓名学号；写后重新打开逐格校验；输出写入/跳过/冲突报告
```

## 5. 给写回者的输出建议

- 写入结果：目标文件副本路径、成功写入人数、按学生列出的写入值、跳过与冲突清单。
- 若无法完成（缺原始工作簿、SHA 不一致、多人冲突、缺 Office/Python 库写 `.xls`）：明确说明阻塞点和已完成校验，
  不要产生半写回的“成功”假象。保留原文件与中间报告，方便重试。
"""
        return template.trimIndent()
            .replace("{{TASK_TITLE}}", info.taskTitle)
            .replace("{{TASK_ID}}", info.taskId)
            .replace("{{WORKBOOK_FILENAME}}", info.workbookOriginalFilename ?: "（未记录文件名）")
            .replace("{{WORKBOOK_FORMAT}}", info.workbookFormat)
            .replace("{{WORKBOOK_SHA}}", info.workbookOriginalSha256)
            .replace("{{SHEET}}", info.sheetName)
            .replace("{{GRADE_HEADER}}", info.gradeHeader)
            .replace("{{GRADE_LETTER}}", info.gradeColumnLetter)
            .replace("{{STUDENT_COUNT}}", info.studentCount.toString())
            .replace("{{RECORDED_COUNT}}", info.recordedCount.toString())
            .replace("{{SOURCE_COPY_STATUS}}", copyLine)
            .replace(
                "{{SOURCE_COPY_NAME}}",
                info.sourceCopyEntryName ?: "source_workbook.<xls|xlsx>（本包未包含）",
            )
    }
}
