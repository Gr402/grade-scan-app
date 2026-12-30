# 成绩扫码枪 · GradeScan Local

**Android 本地离线学生名单/成绩采集测试版**（`0.3.0-beta.1`，versionCode 4）

> ⚠️ **早期测试版**：项目仍在验证中，不能替代学校官方阅卷/成绩系统。自动识别和红笔成绩建议可能出错，任何写入正式成绩表的结果都必须由人工复核。请先备份原始文件。

GradeScan Local 是一个 Android 本地应用：导入 Excel 名单，用摄像头识别学生题头（姓名/班级/学号），在手机上录入或接受红笔成绩建议，并把结果导出为 ZIP。导出包带有面向通用 AI Harness 的自描述说明和原始工作簿副本，可按包内说明交给通用 AI 编码代理处理。

**English summary:** GradeScan Local is an experimental, offline-first Android app for scanning student identities from a class roster and collecting/exporting grades. Scanning, recognition, grades and exports stay on-device. The app declares INTERNET only for a user-initiated GitHub Release update check and for opening GitHub links in the browser; it never uploads rosters, grades or source workbooks. Red-pen score recognition is experimental; this is not an official grading system. See the Chinese sections below for details.

## 功能概览

- **本地 Excel 名单**：用系统文件选择器导入 `.xls`（Excel 97-2003）或 `.xlsx`；本地识别工作表、表头、姓名/班级/学号列和成绩列，不修改源文件。
- **本地 OCR 身份识别**：使用打包在 App 内的 ML Kit 中文文字识别（离线、不联网），按本地名单做保守的身份匹配；模糊/冲突时要求人工确认。
- **数字键盘录入**：本地保存、草稿恢复、历史记录、学生搜索、有效成绩与审计事件。
- **红笔成绩建议（实验性）**：本地红墨检测 + 小型数字模型给出候选分数；单值稳定时可选自动填入，多候选不自动选择。**真实红笔场景未完成准确率验证**。
- **学习/训练模式**：把当前共用 ROI 的裁剪图保存在 App 私有目录，用人工输入的真实分数打标签；样本不上传、不进入成绩库或导出 ZIP。手机端只做采集，训练在电脑上离线进行。
- **任务级 ZIP 导出（protocol v2）**：包含 `manifest.json`、`HARNESS_README.md`、可选原始工作簿副本 `source_workbook.xls|xlsx`、学生索引、成绩 CSV、异常清单和审计日志。
- **通用 AI Harness 友好**：ZIP 自带回填说明；支持把多份 ZIP 交给具备合并/冲突处理能力的通用 AI 编码代理。本仓库不包含 Harness 消费端，也不保证任意 Harness 会自动执行。
- **微信/文件管理器打开方式**：支持从微信“用其他应用打开 / 更多打开方式”等入口接收 xls/xlsx 名单（需系统解析到本 App）。
- **Material Design 3 界面**：自定义数字键盘、左右抽屉、首次启动相机授权说明页；左下搜索/历史键为 24dp 放大镜图标按钮。
- **学生历史窗口（MD3）**：点按左侧历史记录中的学生姓名/行打开小窗口；上半部分是姓名、班级、学号，点按身份卡可进入该学生身份空间（等效人工指定）；下半部分显示当前主工作区有效成绩与历史修订，点按成绩可直接修改（0–100，留空清除），保存会追加修订而不覆盖历史。
- **数据管理**：右侧设置新增“清除已录入数据”（清空当前任务的有效成绩、草稿、审计、扫描与结算记录，保留名单、工作区和原始 Excel 副本）和“清除已加载的表格”（移除当前任务及其名单/工作区/工作簿副本，其他任务不受影响）。两者都有不可恢复确认。
- **关于与支持**：提供 GitHub 主页入口、捐赠与致谢页（感谢名单：`@落日啵啵`、`@Best-Lin`）以及手动“检查更新”。更新检查对比 GitHub Release（含预发布版本），不会在后台自动联网，也不会发送名单或成绩。
- **分享到微信**：ZIP 导出结果窗口新增“分享到微信”，通过 App 私有缓存与 FileProvider 临时只读授权把 ZIP 交给微信发送给朋友；未安装微信时会给出提示。

## 界面预览

![空名单状态（无数据）](docs/screenshots/empty-state.png)

*空名单状态：Android 模拟器上的 debug 测试构建，画面不含任何学生数据；截图时未启用相机帧。*

## 重要限制与免责声明

- 真实教师红笔笔迹的准确率/误建议率尚未经过受控验证；当前数字模型主要由合成字体渲染数据训练，**不能把红笔建议当作正式成绩**。
- CNN / 手写连笔 / 涂改识别未实现；遇到不确定输入时，应用可能不给出建议或需要人工录入。
- 仅支持 Android 8.0+（minSdk 26），以竖屏为主；没有 iOS/桌面客户端、没有云同步、没有多设备自动合并。
- 多份 ZIP 的合并规则写在每个导出包的 `HARNESS_README.md` 中，但 App 本身不执行多包合并；合并与回填由外部 Harness/脚本完成并需人工复核。
- 导出 ZIP 中的 `source_workbook.*` 是完整原始工作簿字节，可能包含成绩列以外的其他工作表和数据。分享 ZIP 等于分享该工作簿。
- “检查更新”只对比 GitHub 上的 Release 版本并打开发布页，不提供 App 内自动下载/安装；实际安装仍需用户下载 APK 并按系统提示确认。该功能依赖 GitHub API 与网络可用性。
- 微信分享需要设备已安装微信，最终能否发送/接收由微信版本与系统分享机制决定。
- 本项目是测试版，API、数据结构和交互仍可能变化。

## 隐私与权限

- App 正常使用只需要相机权限；另声明 **INTERNET**，仅用于用户主动点击“检查更新”或在 App 内打开 GitHub 链接。没有 ACCESS_NETWORK_STATE、存储或文件管理权限。Android/AndroidX 可能自动附带系统内部权限，详见 [PRIVACY.md](PRIVACY.md)。
- Excel 导入使用系统 SAF 选择器（`OpenDocument`），ZIP 导出使用 SAF 保存器（`CreateDocument`），不需要全盘存储权限。
- 学生名单、成绩、审计记录和原始工作簿副本保存在 App 私有存储中；安卓系统云备份已关闭。
- App 不会在后台自动联网，也不会把名单、成绩、原始工作簿或训练样本上传到任何服务器；只有用户主动检查更新时才会匿名访问 GitHub API 获取公开 Release 信息。未集成广告或分析 SDK。请自行按当地法律与学校政策处理学生个人信息。
- 详细数据流与导出包隐私说明见 [PRIVACY.md](PRIVACY.md)。

## 环境要求与构建

- **JDK 17**
- **Android SDK**：`compileSdk 37`、`targetSdk 36`、`minSdk 26`（需安装对应 Android SDK Platform / Build-Tools；Android Studio 可直接打开项目同步）
- 首次构建需要联网下载 Gradle 依赖；仓库不包含 `.toolchain`、SDK 或本机 `local.properties`。
- 项目使用 Gradle Wrapper，无需预装 Gradle。

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

Debug APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

> 仪器测试需要 Android 设备/模拟器，并且 Gradle 的 `connectedDebugAndroidTest` 会卸载并清空目标 App 的数据。不要在存有真实名单的手机上直接运行；请用专用测试设备/模拟器，或先完整备份数据。

## 快速使用

1. 安装 debug APK 并授予相机权限（首次启动会先显示授权说明页）。
2. 打开右侧“设置”抽屉 →“导入或切换 Excel 名单”，选择 `.xlsx`/`.xls` 名单。
3. 把题头（姓名/班级/学号行）放进相机识别区；识别出学生后，用数字键盘录入成绩或查看红笔成绩建议。
4. 打开左侧抽屉：搜索学生可直接人工指定；点按历史记录中的学生行会打开学生成绩窗口。点窗口上方的身份卡可进入对应身份空间；点当前成绩或历史成绩可直接修改。
5. 需要清空数据时，打开右侧“数据管理”，按提示确认“清除已录入数据”或“清除已加载的表格”。前者保留名单，后者移除当前表格。
6. 打开“异常、结算与导出”生成 ZIP；结果窗口可“保存 ZIP…”或“分享到微信”。保存后也可以把 ZIP 交给你信任的通用 AI Harness，按包内 `HARNESS_README.md` 处理。
7. 右侧“关于与支持”中可检查更新、打开 GitHub 主页、查看捐赠与致谢名单。
8. 微信里收到 xlsx 时，可通过“用其他应用打开 / 更多打开方式”选择本 App（需要系统显示该入口）。

### Excel 名单格式

支持 `.xls` / `.xlsx`，单文件 ≤ 30 MB；在前 24 行内识别表头，姓名列表头必需，班级/学号/成绩列为可选但成绩列需有识别类表头（如“期末”“成绩”）。推荐从第一行开始使用简单表头：

| 姓名 | 班级 | 学号 | 期末成绩 |
|---|---|---|---|
| 张三 | 一班 | 20260101 | |
| 李四 | 一班 | 20260102 | |

完整规则、表头关键词、合并单元格/公式限制、多设备需使用字节一致工作簿的要求见 [docs/excel-import-format.md](docs/excel-import-format.md)。

### ZIP 导出包

导出协议当前为 **protocol v2**（manifest schema/protocol 2）：

- `manifest.json`、`HARNESS_README.md`、可选 `source_workbook.xls|xlsx`、`students.json`、`grades.csv`、`exceptions.json`、`audit_log.json`
- 只写入 `status=RECORDED` 的成绩；`NOT_SCANNED` / `SCANNED_NO_GRADE` 不覆盖目标表
- 多操作员多 ZIP 的合并与冲突规则写在包内 README
- 不导出 OCR 裁剪图、训练样本或候选建议

字段说明和 Harness 消费顺序见 [docs/export-package.md](docs/export-package.md)。

导出完成后点“分享到微信”，App 会把 ZIP 临时复制到私有缓存 `cache/share/` 并拉起微信的发送界面；该缓存只通过非导出的 FileProvider 对微信临时授予只读权限。清除已录入数据或清除表格时会同时清理分享缓存。分享到微信的 ZIP 副本以及已保存到系统文件的 ZIP 不在 App 管理范围内。

### 从微信/文件管理器打开

支持 xls/xlsx 标准 MIME 的 `ACTION_VIEW` 与 `ACTION_SEND`。接收到的文件会先复制到 App 私有缓存，再在 `MainActivity` 中让用户确认导入，不会静默切换名单。实现、边界和手动验证步骤见 [docs/wechat-open-with.md](docs/wechat-open-with.md)。

## 测试与验证

- **JVM 单元测试**：120 passed（Gradle `testDebugUnitTest`；新增版本比较、分享缓存与源工作簿删除测试）。
- **Android 仪器测试**：28 passed（在 Android 17 / API 37 模拟器上执行 `connectedDebugAndroidTest`；含数据库迁移、导入、导出包、协议 v2、数据清除、Release 解析、FileProvider 分享读取、微信打开方式接收存储等）。
- **合成评估**：140 张匿名、字体渲染的红笔数字合成帧用于回归；它们**不是**真实教师笔迹，相关指标只用于开发回归。
- 仓库内只包含合成测试夹具；真实学生名单、导出包、数据库和设备备份不在仓库中。
- 版本号改为 `0.3.0-beta.1` 后执行了 JVM 测试、debug 构建与仪器测试；另外在模拟器上用合成名单手工验证了学生历史窗口（含历史成绩修改和进入身份空间）、清除已录入数据/清除表格、更新检查、GitHub 链接、感谢页，以及未安装微信时的分享提示。
- 真实微信客户端上的 ZIP 发送仍需在装有微信的设备上验证；本次自动化只验证了 ZIP 准备、FileProvider 读取与拉起微信的 Intent。

## 仓库结构

```text
app/                     Android 应用（Kotlin、Views、Room、CameraX、ML Kit）
  src/main/java/         业务与界面代码
  src/main/res/          布局、图标、颜色/样式 token
  src/main/assets/       本地红笔数字模型权重（由项目脚本生成）
  src/test/              JVM 单元测试
  src/test/resources/    合成测试夹具（无真实数据）
  src/androidTest/       仪器测试
  schemas/               Room 数据库 schema
docs/                    公开使用/协议文档与界面截图（内部开发日志不在本仓库）
gradle/                  Gradle Wrapper
tools/                   离线合成数据/模型训练脚本
```

## 第三方组件与许可

本项目源码采用 [Apache License 2.0](LICENSE)。第三方依赖保留其各自许可，包括 Apache-2.0 的 AndroidX/CameraX/Room 等组件、**LGPL 的 JExcelAPI（JXL）**，以及 Google ML Kit 的条款。完整列表、链接与 JXL 源获取信息见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

ML Kit 的中文文字识别模型随 App 打包以便离线工作；使用或再分发时请遵守 Google ML Kit 相关条款。

## 安全与贡献

- 发现安全问题请按 [SECURITY.md](SECURITY.md) 私下报告；不要在 Issue 中附真实学生名单、成绩、数据库、导出 ZIP 或任何可识别个人身份的信息。
- 贡献代码/测试前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。
- 本项目与任何学校、考试机构或 Google 无关联。

## 许可

Copyright 2026 GradeScan Local contributors.

除另有说明外，本项目按 Apache License 2.0 授权；详见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。第三方组件与合成资产见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
