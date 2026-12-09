# Changelog

## 8.8-B — 2026-12-09

### 稳定性

- `BookLease` 关闭失败增加一次有界重试；清理调度器不可用时改用守护线程兜底关闭，
  仍保留幂等 `release()` 和可等待的关闭 Job。
- HTTP 请求解析改为严格 origin-form：拒绝绝对 URI、非 HTTP/1.x、重复的
  `Content-Length`/`Host`/`Transfer-Encoding`、同时出现 `Content-Length` 与
  `Transfer-Encoding`、带符号长度、非法头字段和控制字符。
- 上传体读取拆到 `TransferUploadBody`：拒绝负 chunk、坏分块分隔符、空文件、超限 chunk；
  服务停止后不再发布最后一段上传；临时文件在所有失败路径删除。
- 恢复失败结果新增 `rollbackFailed`，恢复页不再把“回滚未确认”误报成“数据保持原样”；
  备份事务失败和回滚失败补充 WARN 日志。
- 页面收集协程增加统一异常日志；搜索对话框创建失败时关闭窗口；Wi-Fi 锁异常路径释放。

### 可维护性

- `TransferServer` 渐进拆出 `TransferUploadBody`。
- `EpubBook` 渐进拆出 `EpubNavigation`。
- `LibraryView` 渐进拆出 `LibraryLayout`（标签条与书卡操作区几何）。
- `SettingsView` 渐进拆出 `SettingsCardLayout`（步进器/模式分段/窄屏开关几何）。
- 源码内 UI 不再调用 `Prefs`：时长改用 `ReadingDuration`、字体名改用
  `readingFontName`、DPI 基准改用 `SettingsDataStore`；`Prefs` 保留并标记为兼容门面。

### 测试与文档

- 单元测试从 111 项增加到 145 项，全部通过。
- 新增 `TransferHttpCodecTest`、`TransferUploadBodyTest`、`EpubNavigationTest`、
  `LibraryLayoutTest`、`SettingsCardLayoutTest`、`PreferenceKeysCompatibilityTest`。
- 新增无外部测试依赖的 Android 仪器冒烟 `DeviceSmokeRunner`，仪器 APK 可构建；
  当前无连接设备，**未执行**。
- 新增 `docs/8.8-B-stability.md`、`docs/8.8-B-architecture.md`、
  `docs/8.8-B-compatibility.md`、`docs/8.8-B-test-report.md`。

### 构建

- versionCode 75，versionName 8.8-B。
- Standard APK：`summerread-8.8-B.apk`
- Hua APK：`summerread-8.8-B-hua.apk`

## 8.8-A — 2026-12-09

- 书籍资源所有权、传书并发限制、页面生命周期、EPUB 关闭与异常日志治理。
- 111 项单元测试通过；Standard/Hua 正式包构建。

## 8.7 — 2026-12-09

- 导航、导入、阅读会话、Preference Store 分层；备份格式 v2 与回滚策略。
- 80 项单元测试通过。
