# 微信/文件管理器“用其他应用打开 / 更多打开方式”支持（xls / xlsx）

从本版本起，成绩扫码枪会出现在 Android 系统的“打开方式”列表中，用于 `.xls` / `.xlsx` 名单：

- 微信聊天窗口里打开 Excel 文件 → 右上角“…”→ **用其他应用打开 / 更多打开方式** → **成绩扫码枪**；
- 文件管理器、邮件、网盘等通过 `ACTION_VIEW` 打开 xls/xlsx 时同样可选；
- 其他 App 的“分享到”列表（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）也支持这两个 MIME 类型。

**不需要存储/文件管理权限**：微信通过 content URI + 临时 URI 授权把文件交给 App，App 复制到自己的私有缓存后解析。

## 1. 关键实现：FileOpenActivity + intent-filter

清单中新增 `com.gradescan.local.FileOpenActivity`（`exported=true`，无界面 trampoline，透明主题）：

```xml
<activity android:name=".FileOpenActivity" android:exported="true" ...>
  <intent-filter>
    <action android:name="android.intent.action.VIEW" />
    <category android:name="android.intent.category.DEFAULT" />
    <data android:mimeType="application/vnd.ms-excel" />
    <data android:mimeType="application/msexcel" />
    <data android:mimeType="application/ms-excel" />
    <data android:mimeType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" />
  </intent-filter>
  <!-- 同样的 MIME 还注册了 SEND 与 SEND_MULTIPLE（均带 DEFAULT） -->
</activity>
```

要点：

- **`ACTION_VIEW` + `CATEGORY_DEFAULT` + MIME 类型**，三者缺一不可。Android 的隐式 Intent 按 MIME 匹配，
  不以文件扩展名匹配；只写 `.xlsx` 或只写 `file` scheme 都不会让微信列表出现本 App。
- xls 的标准 MIME 是 `application/vnd.ms-excel`，xlsx 是
  `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`；另加了 xls 的常见别名
  `application/msexcel`、`application/ms-excel`。
- **没有**注册 `*/*`、`application/octet-stream` 或通用 `application/*`，因此不会出现在图片、APK、ZIP 等无关文件的
  打开方式列表中；也不会因为 `<queries>`（那是调用方查询其他 App 用的）而受影响。
- 微信 8.0.80 的 dex 中能看到上述两个标准 MIME 的映射；在真机 `cmd package query-activities` 中，安装本版本后
  xls/xlsx 两个 MIME 的 VIEW 候选里均出现 `com.gradescan.local/.FileOpenActivity`。
- `MainActivity` 设 `launchMode="singleTop"`，收到新文件时走 `onNewIntent`，不再叠多个 Activity 实例。

## 2. 文件接收与导入流程

1. 微信/其他 App 启动 `FileOpenActivity`，在 `Intent.data`、`ClipData`、或 `EXTRA_STREAM`
   （`SEND` / `SEND_MULTIPLE`）中给出 content URI。
2. `FileOpenActivity` 在 URI 授权仍有效时，把文件流复制到应用私有
   `cache/incoming_roster/incoming_<uuid>.<xls|xlsx>`（上限 30 MB，与原导入限制一致），并读取显示名。
   复制完成后才跳转；即使原 App 收回 URI 授权也不影响后续处理。
3. 若相机权限尚未授予 → 先进入现有 `PermissionActivity`（说明为什么需要相机），待用户授权后自动进入主界面；
   若已授权 → 直接进入 `MainActivity`。待导入信息通过 Intent extras 传递，不会因经过授权页丢失。
4. `MainActivity` 弹出确认对话框：

   > 导入 Excel 名单
   > 是否将「文件名」导入为名单任务？
   > 导入后会切换到该名单任务；现有任务和成绩仍保留在本机。仅本机解析，不上传。

   点“导入名单”才调用原有 `ScanViewModel.importRoster`（同一解析/去重/原始工作簿留档逻辑）；点“取消”或返回键删除缓存文件。
   因此不会因为误点“打开方式”而静默切换当前名单。
5. 导入成功/失败继续用原有 Toast 提示；`source_workbooks/` 会同时保存原始工作簿副本（见 protocol v2 文档）。
6. 缓存目录中最近的文件会保留（避免后一个 Intent 让前一个确认框的文件失效），只清理 7 天前的遗留副本。

## 3. 安全边界

- `FileOpenActivity` 只读微信/调用方授予的 URI，不请求存储权限。
- `MainActivity` 即使被其他 App 显式启动，也只接受位于本 App 私有
  `cacheDir/incoming_roster/` 下、文件名以 `incoming_` 开头的普通文件；其他路径不会读取（也不会删除）。
- 文件大小上限 30 MB；空文件/无法打开的 URI 会提示“无法读取该 Excel”并回到 App 用户可用界面。
- 所有解析仍在本机，不上传；导出 ZIP 行为不变。
- `src/debug` 里的 FileProvider（authority `com.gradescan.local.debugfiles`）只用于 debug 构建的自动化测试/adb 模拟，
  release 不包含。

## 4. 验证状态与已知边界

已覆盖：

- 系统 xls/xlsx `VIEW` 查询中可解析到 `FileOpenActivity`；
- 仪器测试覆盖 xls/xlsx 的 VIEW/SEND 解析、content URI 复制/显示名/大小边界/清理，以及
  VIEW/SEND/SEND_MULTIPLE/ClipData 的 URI 提取；
- 开发环境用 debug FileProvider 模拟 content URI 启动 `FileOpenActivity`，验证会生成私有缓存副本并拉起
  `MainActivity` 的导入确认对话框。

未覆盖/注意：

- 尚未在所有微信/企业微信版本上逐一确认聊天窗口内的“更多打开方式”入口；最终列表由系统与客户端版本决定。

- 只注册了 `.xls` / `.xlsx` 对应的标准 MIME。若某个版本的微信或企业微信发出的是
  `*/*`、无 MIME、或 `application/octet-stream`，它不会命中本 App（微信 8.0.80 使用标准 MIME；
  企业微信不同版本可能走 SEND 或 `*/*`）。如需覆盖这类 App，应在保持只读 content URI 的前提下
  针对其 provider authority 增加受限过滤器，并实际验证不会把 App 暴露到无关文件类型。
- 打开的文件会被当作**名单**导入；不是名单的 xlsx（如财务表）会在确认后提示“未找到可用的名单表头”，不会修改原文件。
- 仅支持 `.xls`（Excel 97-2003）/`.xlsx`；`.xlsm`、`.xlsb`、`.csv` 等不在此入口范围内（详见
  [excel-import-format.md](excel-import-format.md)）。
- 若系统/微信缓存了旧的“打开方式”列表，升级安装后重启微信或重新打开文件；首次可能需要在系统列表里选择一次。

## 5. 使用步骤

1. 安装包含本特性的测试构建。
2. 微信里接收 `.xlsx` / `.xls`；打开文件 → 右上角“…”→ **用其他应用打开 / 更多打开方式** → **成绩扫码枪**。
3. 首次使用如相机权限未授予，先在授权说明页授权；返回/自动进入后出现“导入 Excel 名单”确认框。
4. 点“导入名单”→ 自动切换到该名单任务；打开右侧设置可核对任务；原任务与成绩仍保留。
5. 如需确认系统解析结果，可执行：

   ```powershell
   adb shell cmd package query-activities --brief -a android.intent.action.VIEW -t application/vnd.openxmlformats-officedocument.spreadsheetml.sheet
   adb shell cmd package query-activities --brief -a android.intent.action.VIEW -t application/vnd.ms-excel
   ```

   输出中应包含 `com.gradescan.local/.FileOpenActivity`。
