# Contributing

欢迎提交 Issue 和 Pull Request。项目处于测试版阶段，请优先修复可复现的正确性、隐私和可用性问题。

## 最重要的规则：不要提交真实学生数据

本仓库只允许合成/匿名测试数据。**不要**提交：

- 真实学生名单 `.xls` / `.xlsx` / `.csv`
- 成绩、数据库、导出 ZIP
- 包含真实姓名/学号/班级的截图、日志或测试夹具
- 原始工作簿副本、APK 签名 keystore 或本机路径

`.gitignore` 已加入常见数据文件模式，但这只是防误提交的第一道保险；提交前请自行检查 diff。

## 开发环境

- JDK 17
- Android SDK：`compileSdk 37`、`targetSdk 36`、`minSdk 26`
- Gradle Wrapper（仓库自带）

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

Windows 使用 `gradlew.bat`。首次构建需要联网下载依赖。Android Studio 可直接打开项目，使用对应的 Gradle JDK 和 Android SDK。

## 变更要求

- 修复 Bug 时尽量补一个可复现的单元/仪器测试；测试数据必须匿名或合成。
- 修改导出包/导入格式时同步更新 `docs/export-package.md`、`docs/excel-import-format.md`，并保持向后兼容说明。
- 不要悄悄改变隐私范围：核心扫描/识别/成绩/导出保持离线；当前 INTERNET 只用于用户主动发起的 GitHub Release 更新检查和打开 GitHub 链接。不要加入后台自动联网、云同步、遥测或上传学生数据；涉及网络行为变化时必须单独讨论并更新 `PRIVACY.md`。
- 不要删除或绕过现有的安全边界（如 `IncomingRosterStore` 的私有缓存路径校验、导出只写 `RECORDED` 的规则）。
- 国际化/文案改动请保持中文原意，避免只有内部含义的术语直接暴露给用户。

## 测试设备

仪器测试会安装/卸载测试包并可能清空目标 App 数据。不要直接对存有真实名单的手机运行 `connectedDebugAndroidTest`；请使用专用测试设备或模拟器，或先做好完整备份。

## 提交信息与 PR

- 说明动机、修改范围、测试方式和已知限制。
- 附真实设备/Android 版本时请只写型号/系统版本，不要附设备序列号。
- 如果变更涉及模型/合成夹具生成，请记录种子与脚本版本，避免结果不可复现。

## 许可

提交贡献即表示你同意按本项目的 Apache License 2.0 授权你的贡献；第三方依赖仍遵循各自许可。
