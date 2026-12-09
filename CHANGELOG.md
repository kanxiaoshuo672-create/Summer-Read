# Changelog

## 8.9.3 — 2026-12-10

### 性能

- TXT 打开去掉了一次性整流 UTF-8 校验：改为只校验开头 64 KiB 样本并截到
  字符边界，32 MiB 的 TXT 不再把全文解码两遍。
- TXT 读取改用 `File.readBytes()` 一次分配，不再经 `ByteArrayOutputStream`
  扩容复制。
- TXT 章节索引由「全书多行正则 `findAll`」改为按行线性扫描，只用首字白名单
  把正则限制在极少数候选行；大纲与原实现一致。
- TXT 章节切块直接在全书字符串上按行扫描，不再先复制整章子串。
- EPUB 章节增加 3 条 LRU 缓存（超长章节不缓存），翻回上一章、改字号重排、
  退出菜单再进入不再重新解压解析 XHTML。
- EPUB 段落 flush 用字符扫描判断空块，去掉每个段落一次整块 `toString()`。
- 书架刷新（列目录、读每本书的字数缓存）移到 IO 线程，书多时首屏不再卡主线程。

### 构建

- versionCode 79，versionName 8.9.3。

## 8.9.2 — 2026-12-10

### 界面

- 设置页开关按 M3E 加状态指示图标：选中显示勾、未选中显示叉，图标取轨道色
  形成镂空效果，随开关动画同步换色。

### 构建

- versionCode 78，versionName 8.9.2。
- 正式包开启 R8 代码与资源裁剪、只保留中英语言资源、dex 压缩存储：standard 包从
  12.6 MiB 降到 1.6 MiB。裁剪后 dex 由 7988 类 / 75489 方法降到 1385 类 / 10513 方法
  （自有代码 632 类）。未上机做冒烟验证。
- 签名只输出 v2/v3（minSdk 30），不再生成 v1 的 JAR 签名清单。

### 许可

- 项目协议由 MIT 改为 GNU General Public License v3.0（GPL-3.0）。


## 8.9.1 — 2026-12-10

### 修复

- 设置页子控件改为“布局完成后再创建、交互时原地更新”：修复圆屏设置页里卡片
  和文字还在、按钮/开关却消失，点一次才恢复的问题。
- 开关、步进器、亮度分段不再在每次点按时整页重建 Material 控件，点开关不再卡顿。

### 构建

- versionCode 77，versionName 8.9.1。

## 8.9 — 2026-12-10

### 架构

- `TransferServer` 1006 → 222 行：拆出 `TransferSessionManager`、`TransferSession`、
  `TransferAccessToken`、`TransferConnectionHandler`、`TransferRouter`、
  `TransferFileHandler`、`TransferUploadHandler`、`TransferStatsHandler`、
  `TransferEvents`、`TransferNames`；保留 `TransferHttpCodec`/`TransferUploadBody`。
- `ReaderView` 765 → 646 行：拆出 `ReaderGeometry`、`ReaderViewState`、
  `ReaderChromeRenderer`、`ReaderGestureHandler`；保留 `ReaderCanvasRenderer`/
  `ReaderInputController`/`ReaderAutoScroll`。
- `EpubBook` 669 → 220 行：拆出 `EpubPackageParser`、`EpubDom`、`EpubHtmlNode`、
  `EpubStyleResolver`、`EpubContentParser`、`EpubImageLoader`、`EpubTextCounter`；
  `EpubArchive` 退回只管理 ZIP entry/stream/close。
- `LibraryView` 625 → 327 行、`SettingsView` 570 → 295 行：拆出 Renderer/
  TouchController/Geometry/CardBuilder。
- `MainActivity` 428 → 359 行：传书服务生命周期移到 `TransferServerController`；
  WifiLock 在服务重启和启动失败时也释放。
- `ReadingBackupManager` 422 → 277 行：文件 I/O 与指纹移到
  `ReadingBackupFileStore`/`BookFingerprint`。

### 数据

- 移除未被生产调用的 `ReadingStateStore.startReading/stopReading/recordReading`，
  阅读时长只能经 `ReaderSessionCoordinator` 幂等结算。
- `Bookmarks` 标记 `@Deprecated`；新增旧门面 CI 检查。`Prefs`/`Bookmarks` 历史方法保留。
- 未改变 SharedPreferences 键名、备份 v1/v2、书签 JSON、CSV 列、上传限制。

### 测试与文档

- 单元测试 145 → **221 项**，44 个套件，全部通过；原有断言未弱化。
- 新增 Reader/Library/Settings 纯逻辑、Transfer 路由/令牌/Session、EPUB 包/DOM/CSS/
  字数、指纹、旧门面/数据入口、性能基线测试。
- 扩展 `DeviceSmokeRunner`（TXT/EPUB/图片/偏好/资源），修复 `check(false)` 未计入失败；
  仪器 APK 已构建，**当前无设备，未执行**。
- 新增 `docs/8.9-*.md`、`tools/check-legacy-facades.sh`、`tools/ci.sh`。
- Host 基线：12MB TXT open 163ms / chapter 9ms / count 36ms；200 章 EPUB open 5ms
  （host JVM，不是手表性能结论）。

### 构建

- versionCode 76，versionName 8.9。
- Standard APK：`summerread-8.9.apk`（13,207,076 字节，SHA-256 `7b4d4c24…de4f1b2`）
- `apksigner verify` 通过，v3=true，versionCode 76 / versionName 8.9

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

## 8.8-A — 2026-12-09

- 书籍资源所有权、传书并发限制、页面生命周期、EPUB 关闭与异常日志治理。
- 111 项单元测试通过；Standard 正式包构建。

## 8.7 — 2026-12-09

- 导航、导入、阅读会话、Preference Store 分层；备份格式 v2 与回滚策略。
- 80 项单元测试通过。
