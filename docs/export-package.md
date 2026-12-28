# 任务级导出包（protocol v2，供任意通用 AI Harness 消费）

一次导出为该采集任务（一个工作簿 × 一个成绩项，如“期末”）的全部班级批次生成**一个 ZIP**。
它不修改原始 Excel；ZIP 内置面向通用 AI 编码代理的说明 `HARNESS_README.md`，并附带 App 建立索引时
读取到的原始工作簿字节副本 `source_workbook.xls|xlsx`（可用时）。DeepSeek Harness、Codex、Claude Code、
WorkBuddy 等**任意通用 AI Harness 不需要安装“成绩扫码枪”专用插件**：读取说明后用其已有的文件/Python/Office
工具即可完成单包回填，或多包合并后回填，并二次读取校验。

> 说明文件是自然语言协议，不是可执行插件/API。本仓库不包含任何特定 Harness 的实现，也未对第三方
> Harness 做端到端实测；不同 Harness 是否具备写 `.xls`、运行 Python、自动合并多包的能力取决于它自身。
> 包内说明已写明规则与无法完成时应报告什么，不保证不遵守说明的调用方也会得到正确结果。

## 文件（ZIP 白名单）

1. `manifest.json`
2. `HARNESS_README.md`（protocol v2 新增：自描述回填/合并说明，随包生成、含本次任务事实）
3. `source_workbook.xls` 或 `source_workbook.xlsx`（可选；App 保存了原始工作簿副本且 SHA-256 校验通过时才有）
4. `students.json`
5. `grades.csv`（UTF-8 无 BOM，CRLF，RFC4180 引号转义）
6. `exceptions.json`
7. `audit_log.json`

不包含：OCR 原始裁剪图像、`ocr_sample` 训练池、`ocr_candidate` 建议、数据库、`.tmp` 文件。
**注意**：`source_workbook.*` 是用户导入的完整原始工作簿字节（可能含成绩列之外的其他工作表/数据），
分享 ZIP 等于分享该工作簿；只交给有权限处理这份名单的人。

## 原始工作簿副本（source_workbook）

- 导入名单解析成功后，App 把**实际读到的字节**存入私有目录
  `files/source_workbooks/<workbook_id>.<xls|xlsx>`（新导入与“重新导入旧任务”都会补存）；不写回源文件。
- 导出时用 `workbook.workbook_id` + `format` 读取，并核对 SHA-256 等于 `workbook.original_sha256`；
  不一致或缺失时不放入副本，并在 `manifest.workbook.source_copy_included=false` 与 `HARNESS_README.md`
  中明确说明“本包未包含”，要求 Harness 向用户索取原始 Excel 并核对 SHA-256，不能盲写。
- 在 protocol v2 之前导入、且之后未重新导入过的任务，设备上没有原始字节副本；把原来的 Excel 重新导入一次即可补存
  （同一字节会得到相同 task/workbook ID，不会另建任务）。
- 副本是“建立索引时的源工作簿”。若用户之后在 Excel 里改过目标表（行列变化、另存），目标文件的 SHA-256
  会与 `original_sha256` 不同；`HARNESS_README.md` 要求 Harness 先逐行核对身份并提示风险，不直接盲写。

## manifest.json

| 字段 | 说明 |
|---|---|
| `package_format` | `gradescan-task-package` |
| `schema_version` / `protocol_version` | 当前 2 |
| `export_id` | 每次导出新 UUID；与 `settlement_report.export_id` 对应 |
| `exported_at` | ISO-8601 UTC |
| `app_version` | 实际构建的 versionName，例如 `0.2.0-beta.1` |
| `settlement_status` | `CLEAN_EXPORT` / `EXPORT_WITH_EXCEPTIONS` / `BLOCKED`；BLOCKED 不生成 ZIP |
| `rules_version` | 结算规则版本 `settlement-v1` |
| `guide_file` | 恒为 `HARNESS_README.md` |
| `task` | `task_id`、标题、sheet、header_row、grade_min/max/type、`column_mapping`（name/class/studentNumber/grade 各含 `col`（0 基）、`letter`、`header`；gradeCandidates） |
| `workbook` | `workbook_id`、原始文件名、`original_sha256`、format、`read_only_source:true`、`source_copy_included:true/false`、`source_copy_filename`（`source_workbook.xls|xlsx` 或 `null`） |
| `batches` | 每个班批次 `batch_id,class_id,class_name,status,student_count` |
| `data_version` | 当前含 `audit_event_count` 与该包生成前的 settlement record id |
| `counts` | `totalStudents`, `recordedGrades`, `unscannedStudents`, `scannedWithoutGrade`, `openWarnings`, `openBlockers`, `classes`, `batches`, `auditEvents` |
| `files` | 除 manifest 自身外所有 ZIP 条目的 `path,bytes,sha256`；包含 `HARNESS_README.md` 与存在时的 `source_workbook.*`（共 5 或 6 项；manifest 自身由外层 settlement_report 哈希记录） |
| `privacy` | `local_only:true`, `contains_training_samples:false`, `contains_cropped_images:false`, `contains_source_workbook:true/false` |

## students.json

`{schema_version, task_id, export_id, students:[...]}`。每个学生（名册条目）：

| 字段 | 说明 |
|---|---|
| `student_id` | **内部稳定 UUID**，不是真实学号；跨导出/回填的首选关联键 |
| `name` | 原名单姓名 |
| `class_id`, `class_name` | 班 ID 与原班名（保留全角/`+` 等） |
| `student_number` | 真实学号字符串或 `null`；保留前导零；缺失不伪造 |
| `batch_id`, `workspace_id`, `primary_work_item_id` | 当前班批次/工作区/主工作项 |
| `source_row` | 工作簿 1-based 行号（仅供回填定位，不作身份键） |
| `source_cells` | name/class/studentNumber/grade 等列行引用，如 `{"name":"D17","grade":"F17"}` |

## grades.csv

表头：
`batch_id,class_name,student_id,student_name,student_number,work_ordinal,grade,status,revision,updated_at,workspace_id`

- 每个工作项（当前每学生一个 PRIMARY，`work_ordinal=1`）一行；当前只有主成绩。
- `grade`：0–100 整数；`status=RECORDED` 时非空。空成绩为空字符串。
- `status`：`RECORDED` / `SCANNED_NO_GRADE`（已激活过但当前为空）/ `NOT_SCANNED`。
- `revision`：`grade_current.revision`（每次有效变更 +1）；`updated_at` UTC epoch ms。
- 导出以**当前有效值**为准，不导出草稿。清空是有效值 NULL + 审计，不是删除历史。

## exceptions.json

`{schema_version, task_id, export_id, status, counts, exceptions:[...]}`

每条异常：`exception_id, type, severity(WARN|BLOCKER), status(OPEN|RESOLVED), batch_id, workspace_id, student_id, student_name, dedupe_key, detail, created_at, updated_at, resolved_at, resolution_note`。

主要类型：

- 扫描期产生（WARN，不自动消除）：`UNMATCHED_SCAN`、`IDENTITY_CONFLICT`、`GRADE_NOT_ENTERED_ON_SWITCH`。
- 结算派生（可随修正自动 RESOLVED/重开）：`NOT_SCANNED`(WARN)、`GRADE_EMPTY`(WARN)、
  `DUPLICATE_WORK_SUSPECTED`(WARN)、`GRADE_OUT_OF_RANGE`(BLOCKER)、`AUDIT_MISMATCH`(BLOCKER)。
- 三态：无 OPEN 异常→`CLEAN_EXPORT`；仅 WARN→`EXPORT_WITH_EXCEPTIONS`（仍输出 ZIP，包含异常清单）；
  任一 OPEN BLOCKER→`BLOCKED`（不输出成绩 ZIP）。
- 默认不“忽略”异常；当前 MVP 未实现人工豁免，派生 WARN 可通过修正数据或后续人工解决后自动/显式消失。

## audit_log.json

`{schema_version, task_id, export_id, events:[...]}`，事件按 batch 建立顺序、batch_seq 排序。
字段：`audit_id,batch_id,batch_seq,workspace_id,student_id,event_type,actor,source,before,after,revision,related_audit_id,op_id,session_id,episode_id,occurred_at,recorded_at`。

- 成绩：`GRADE_CREATED/GRADE_UPDATED/GRADE_CLEARED`（revision 非空，before/after 有 `value,revision`）；
  未来有 `GRADE_RESTORED/GRADE_UNDONE`。
- 工作区激活审计：`WORKSPACE_ACTIVATED`（revision 空，after 有 workspace/student/reason/decisionSource）；
  `source=MANUAL_IDENTITY/AUTO_IDENTITY`，人工指定与自动分开。
- `op_id` 幂等；`revision` 单调；当前 `event_hash/prev_hash` 列存在但尚未启用哈希链。

## Harness 建议消费顺序

0. **先完整阅读 `HARNESS_README.md`**：它是本包自描述说明（任务摘要、文件用途、单包回填步骤、多 ZIP 合并规则）。
   不需要任何成绩扫码枪专用插件。
1. 校验 ZIP 可解压、只含白名单条目、`manifest.files` 每个路径大小/SHA-256 一致；若包内含 `source_workbook.*`，
   核对它的 SHA-256 等于 `workbook.original_sha256`；目标工作簿应与 `workbook.original_sha256` 一致。
2. 读 `manifest.task.column_mapping` 与 `students.json`，以 `student_id` 关联原始工作簿行/单元格（不要用姓名/行号单独匹配）。
   每个学生的成绩目标单元格优先用 `source_cells.grade`（如 `F17`），写前核对行身份。
3. `grades.csv` 仅回填 `status=RECORDED` 且 `grade` 非空的值；`NOT_SCANNED/SCANNED_NO_GRADE` 保留原表并报告，不得写空覆盖或自动写 0。
4. 读 `exceptions.json` 附回填报告；`BLOCKED` 包不会存在 ZIP；`EXPORT_WITH_EXCEPTIONS` 是正常包。
5. 审计可用于核对每次创建/修改；回填永远在**副本**上进行并重新读取校验；保留原文件。
6. 多份 ZIP：先按 `HARNESS_README.md` §4 的规则合并（见下节），再回填。

注意：名单尚未完全扫描时，导出结果可能包含大量 `NOT_SCANNED` 等 WARN，此时状态为
`EXPORT_WITH_EXCEPTIONS`；这是有意保留的异常清单，不是导出失败。

## 多操作员 / 多 ZIP 合并约定（已写入每个 ZIP 的 HARNESS_README.md §4）

App 每次导出都是一个**完整任务快照**（包含全名单每名学生一行，不管本机是否扫过）。同一份名单分发给多个
操作员各自扫描、各自导出多个 ZIP 时，**每个 ZIP 自带 `HARNESS_README.md` 说明合并规则**；但本仓库不包含
Harness 消费端实现，能否自动完成仍取决于接收方是否按说明操作。`HARNESS_README.md` 与本文要求 Harness 显式遵守：

1. **必须使用完全相同的原始工作簿字节**（改名不影响；但另存/重存/改动会让 `workbook.original_sha256` 不同）。
   `task_id / workbook_id / roster_import_id / student_id / class_id / batch_id / workspace_id` 都由工作簿
   SHA-256、sheet 名、行与规范化字段确定性派生；字节一致才能跨设备用 `student_id`/`workspace_id` 对齐。
   哈希不一致的包不能靠姓名/行号硬合并，必须停止并人工处理。
2. **按 `student_id`（或 `workspace_id`）取并集，只采纳 `grades.csv` 中 `status=RECORDED` 的成绩**。
   某包的 `NOT_SCANNED` / `SCANNED_NO_GRADE` 绝不能覆盖另一个包的 `RECORDED`；不要把各包整表顺序覆盖。
3. **同一学生被多个包 RECORDED 必须检查冲突**：值相同→去重；值不同→标记冲突交人工，不能自动选一个。
   各设备的 `revision`/`batch_seq`/`updated_at` 都是**本机局部值**（两台设备对同一学生可能都是 revision=1；
   设备时钟未必同步），不能拿它们判断“哪份更新”；audit_id/op_id 也是各设备随机生成，不能跨包当同一 id。
4. **异常清单不能直接照搬**：`NOT_SCANNED`/`GRADE_EMPTY`/`DUPLICATE_WORK_SUSPECTED`/`GRADE_OUT_OF_RANGE`/
   `AUDIT_MISMATCH` 等是各设备基于自己本地扫描范围的派生结论；合并后必须按合并结果重新计算派生异常/最终状态，
   否则会把其他操作员处理过的学生误报为 NOT_SCANNED。扫描期异常（UNMATCHED_SCAN/IDENTITY_CONFLICT/
   GRADE_NOT_ENTERED_ON_SWITCH）可按学生/类型合并并去重。每个包自身可能是 `EXPORT_WITH_EXCEPTIONS`，这是正常的。
5. **audit_log 是多台设备各自独立的日志**：batch_seq 从各自本地开始、会重叠，不能直接串联成一条审计链或按
   batch_seq 去重；Harness 合并报告应保留每份来源包标识（或附原始包），不能把多包 audit 当成单一有序流。
6. **最稳妥的作业方式**：把同一任务按学生/班级**互不重叠**地分给各操作员（每人只录自己负责的学生），并给 Harness
   准备一个明确的“多包合并”步骤（或先合并为单个规范化包再回填）；若 Harness 目前只会处理单包，请勿直接投喂多份
   ZIP 到同一目标表，否则可能出现重复/覆盖/异常报告失真。需要时可在 App/PC 侧先实现并校验合并器。
