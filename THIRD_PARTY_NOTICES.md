# Third-party notices

GradeScan Local 的源码按 Apache License 2.0 发布，但依赖和打包资源保留各自许可。以下列表基于项目的 Gradle 依赖声明；具体版本以 `app/build.gradle.kts` 和 Gradle 锁定的依赖为准。

## Runtime dependencies

| Component | License | Notes / links |
|---|---|---|
| AndroidX AppCompat / Core / Activity / Lifecycle / RecyclerView / DrawerLayout | Apache License 2.0 | https://developer.android.com/jetpack/androidx |
| AndroidX Room | Apache License 2.0 | https://developer.android.com/jetpack/androidx/releases/room |
| AndroidX CameraX | Apache License 2.0 | https://developer.android.com/media/camera/camerax |
| Kotlin / kotlinx.coroutines | Apache License 2.0 | https://kotlinlang.org/ · https://github.com/Kotlin/kotlinx.coroutines |
| Google ML Kit Text Recognition Chinese (bundled, `16.0.1`) | Google ML Kit terms / applicable Google terms | https://developers.google.com/ml-kit/terms · https://developers.google.com/ml-kit |
| JExcelAPI (JXL) `2.6.12` | GNU Lesser General Public License (LGPL) | Used unmodified to read legacy `.xls` workbooks. Project: http://www.jexcelapi.org · Maven: https://mvnrepository.com/artifact/net.sourceforge.jexcelapi/jxl/2.6.12 · License text: [licenses/LGPL-2.1.txt](licenses/LGPL-2.1.txt) |

## Build/test dependencies

| Component | License | Notes |
|---|---|---|
| Android Gradle Plugin / KSP | Apache License 2.0 | Build-time only |
| JUnit 4.13.2 | Eclipse Public License 1.0 | JVM tests |
| AndroidX Test (ext-junit, runner, core) | Apache License 2.0 | Instrumented tests |
| kotlinx-coroutines-test | Apache License 2.0 | Tests |
| Gradle Wrapper | Apache License 2.0 | Included `gradle-wrapper.jar` |

## ML Kit and Android packaging

ML Kit 的中文文字识别以 bundling 方式打包在 App 中，可实现离线识别。使用、分发或商用前请阅读并遵守 Google 的 ML Kit Terms 及适用的 Google APIs Terms；ML Kit 可能随其 AAR 分发额外的第三方声明，请以依赖包内声明和 Google 官方页面为准。

本项目在 Android 打包配置中排除了部分 `META-INF/LICENSE*` / `META-INF/NOTICE*` 文件以减小 APK 体积；**如果分发 APK，请另行随包附带本文件、`LICENSE`、`licenses/LGPL-2.1.txt` 及相关第三方声明**。

## JXL / LGPL information

JXL 是独立的 Java 库，本项目未修改它，只通过 Gradle 依赖读取 `.xls` 文件。JXL 的源码/二进制可从 Maven Central 或 JExcelAPI 项目获取。相关源码仓库和许可文本请以 JExcelAPI 官方发布为准；若分发包含 JXL 的 APK，请遵守 LGPL 关于许可证副本、版权声明和可替换/重链接的相应要求。

## Synthetic assets

- 红笔数字模型权重（`app/src/main/assets/grade_digits_v1.bin`）与测试夹具由本项目的 `tools/` 脚本从本地安装字体渲染的合成数据生成；仓库不分发字体文件，也不包含真实教师笔迹或学生数据。
- App 图标、UI 装饰与文档文字为本项目自有或已确认授权的资产，随项目按 Apache License 2.0 发布（另有说明的除外）。

## Contact

项目公开仓库建立后，第三方许可/署名遗漏请通过仓库 Issue 联系维护者；请勿在公开渠道提交真实学生数据。
