# Summer Read Fork 开发与设备适配指南

本文面向准备 Fork Summer Read、修改并适配其他 Android 手表的开发者。文档以当前仓库源码为依据，源码版本为 9.6.7。以 `src/`、`btcore/`、`phone/`、`docs/` 开头的路径相对于仓库根目录；后文为便于阅读，部分位置会使用类名或包内相对名指代，完整仓库路径见 2.1 的模块表。

本指南说明原项目的设备和实现边界，不构成对其他设备、系统版本或硬件组合的兼容性承诺。设备是否可用，必须由 Fork 开发者在自己的目标和测试设备上验证。

## 第一章 项目定位与开发基准

### 1.1 项目定位

Summer Read 是一个个人需求驱动的 Android 手表离线阅读器，主要支持 TXT 和 EPUB。项目目标是解决个人在手表上的阅读需求，不是覆盖所有 Android 智能手表、所有屏幕规格和所有厂商系统。

因此，原项目可以在 Fork 后继续开发和适配，但原项目的维护优先级仍是维护者自己的目标设备。其他开发者可以在遵守 [GNU GPL v3.0](../LICENSE) 的前提下 Fork、修改、测试和发布自己的版本。

### 1.2 开发与测试基准

| 项目 | 当前基准 |
| --- | --- |
| 主要开发与真机测试设备 | OPPO Watch X2 |
| 已记录的系统与屏幕 | ColorOS 17 / Android 11，466×466 圆屏 |
| 手表端最低版本 | `minSdk 30`（Android 11） |
| 手表端目标版本 | `targetSdk 34` |
| 手表端构建 SDK | `compileSdk 37`，`compileSdkMinor 2` |
| 手表端包名 | `github.summer_moon.dsh` |
| 阅读格式 | TXT、EPUB |
| 手机辅助端 | Summer Link，包名 `github.summer_moon.link`，`minSdk 29` |
| 项目许可证 | GNU GPL v3.0，见 `LICENSE` |

真机测试结论来自 `README.md` 的“设备验证记录”：维护者已在 OPPO Watch X2 上完成真机测试，但没有保存逐项设备日志。本指南不把这一结论扩展到其他机型。

以 OPPO Watch X2 作为开发基准，不代表应用只能在 OPPO Watch X2 上运行；也不代表任意 Android/AOSP 手表只要安装成功，就能使用全部功能。屏幕形状、DPI、文件选择器、蓝牙协议栈、后台策略和厂商系统设置都可能造成差异。

### 1.3 不要混淆验证状态

Fork 开发过程中应分别记录以下状态，不能用前一种状态替代后一种状态：

| 状态 | 含义 | 能证明什么 |
| --- | --- | --- |
| 理论兼容 | 设备运行 Android，具备应用声明的基础能力 | 只能说明“原理上可能运行” |
| 代码层面具备兼容条件 | 源码没有硬性排斥该设备，且没有依赖不存在的 API | 只能说明代码条件和入口存在 |
| 已完成构建验证 | 在目标 Android SDK/NDK 环境下成功构建对应产物 | 只能证明编译、打包和裁剪流程通过 |
| 已完成模拟器测试 | 在某个模拟器镜像、分辨率和 API 上执行过指定场景 | 只能证明该模拟器场景的结果 |
| 已完成真机测试 | 在目标型号、目标系统版本和真实硬件上执行过指定场景 | 才能作为该设备组合的设备结论 |

当前仓库的真机结论只覆盖 OPPO Watch X2；其他设备属于“未验证”。仓库中的 Host JVM 测试、构建脚本和 AndroidTest 产物不能替代目标手表上的真机测试。现有测试边界见[测试指南](development/testing-guide.md)。

### 1.4 维护责任边界

- 原项目主要维护 OPPO Watch X2 环境下的 Summer Read。
- Fork 可以按 GPL-3.0 允许的方式修改；Fork 版本的测试、发布、缺陷修复和用户支持由 Fork 开发者负责。
- 原项目不保证第三方设备的兼容性，也不承担第三方修改造成的问题。
- 第三方版本应明确标注其修改内容、目标设备和已发现的限制。
- 本指南不是对其他设备兼容性的承诺，也不代表原项目今后必须接受所有设备适配需求。

## 第二章 源码结构与修改入口

### 2.1 模块与关键文件

下表列出 Fork 开发者最需要先看的入口。未列出的文件并不表示不重要；修改具体功能前，应继续阅读对应的调用方、测试和文档。

| 模块 | 关键文件与主要类 | 主要职责 | Fork 时的关注点 |
| --- | --- | --- | --- |
| 应用入口与生命周期 | `AndroidManifest.xml`；`src/com/dsh/watchreader/app/SummerReadApp.kt`；`src/com/dsh/watchreader/app/AppCompositionRoot.kt`；`src/com/dsh/watchreader/MainActivity.kt`；`src/com/dsh/watchreader/navigation/AppNavigator.kt`；`src/com/dsh/watchreader/ScreenHost.kt` | 应用进程启动、依赖装配、Activity 生命周期、页面导航和页面状态恢复 | 只改必要的启动、系统能力判断和权限入口；不要在组合根里加入机型分支 |
| UI 层 | `src/com/dsh/watchreader/Ui.kt`；`src/com/dsh/watchreader/ui/LibraryView.kt`；`src/com/dsh/watchreader/ui/LibraryRenderer.kt`；`src/com/dsh/watchreader/ui/SettingsView.kt`；`src/com/dsh/watchreader/ui/BackupView.kt`；`src/com/dsh/watchreader/ui/reader/ReaderView.kt`；`src/com/dsh/watchreader/ui/reader/ReaderGeometry.java`；`src/com/dsh/watchreader/ui/reader/ReaderMenuLayout.kt`；`src/com/dsh/watchreader/ui/library/LibraryGeometry.kt`；`src/com/dsh/watchreader/ui/UiCard.kt` | 自绘页面、页面布局、绘制、手势容器和通用尺寸令牌 | 优先检查尺寸单位、圆屏安全区、页面边距、弹窗和触控区域 |
| TXT 引擎 | `src/com/dsh/watchreader/engine/ReadingEngine.kt`；`src/com/dsh/watchreader/reading/TxtBook.kt`；`src/com/dsh/watchreader/reading/txt/StreamingTxtBook.kt`；`src/com/dsh/watchreader/reading/txt/TxtNormalizer.kt`；`src/com/dsh/watchreader/reading/txt/TxtChapterReader.kt`；`src/com/dsh/watchreader/reading/txt/TxtChapterCache.kt`；`src/com/dsh/watchreader/reading/txt/TxtChapterSections.kt`；`src/com/dsh/watchreader/reading/txt/TxtArtifactStore.kt`；`src/com/dsh/watchreader/reading/TxtEncoding.kt` | 编码探测、规范化缓存、章节索引、按需读取和长章展示分段 | 通常不因屏幕或设备型号修改；低内存设备应先用诊断确认瓶颈 |
| EPUB 引擎 | `src/com/dsh/watchreader/epub/EpubBook.kt`；`src/com/dsh/watchreader/epub/EpubArchive.kt`；`src/com/dsh/watchreader/epub/EpubPackageParser.kt`；`src/com/dsh/watchreader/epub/EpubContentParser.kt`；`src/com/dsh/watchreader/epub/EpubCssParser.kt`；`src/com/dsh/watchreader/epub/EpubStyleResolver.kt`；`src/com/dsh/watchreader/epub/EpubImageLoader.kt`；`src/com/dsh/watchreader/epub/EpubFontLoader.kt`；`src/com/dsh/watchreader/epub/EpubSvgRenderer.kt` | EPUB 容器解析、spine 章节、CSS、图片、字体、SVG 和导航 | 通常不因设备型号修改；若字体或图片显示异常，先区分 EPUB 内容问题、系统字体缺失和内存/硬件限制 |
| 书架与书籍管理 | `src/com/dsh/watchreader/repository/CatalogRepository.kt`；`src/com/dsh/watchreader/repository/BookImportRepository.kt`；`src/com/dsh/watchreader/repository/BookDeletionService.kt`；`src/com/dsh/watchreader/viewmodel/LibraryViewModel.kt`；`src/com/dsh/watchreader/viewmodel/ShelfCatalogLoader.kt`；`src/com/dsh/watchreader/data/BookImport.kt`；`src/com/dsh/watchreader/data/BookFiles.kt` | 书籍发现、导入、排序、合集、删除和书架展示 | 重点关注目标设备的 SAF、文件权限和外部存储目录行为 |
| 数据与偏好 | `src/com/dsh/watchreader/data/preferences/ReaderStores.kt`；`src/com/dsh/watchreader/data/preferences/ReadingPreferenceKeys.kt`；`src/com/dsh/watchreader/data/preferences/ReadingProgressStore.kt`；`src/com/dsh/watchreader/data/preferences/BookmarkDataStore.kt`；`src/com/dsh/watchreader/data/preferences/ReadingStatisticsStore.kt`；`src/com/dsh/watchreader/data/preferences/BookIdentityStore.kt`；`src/com/dsh/watchreader/repository/ReaderRepository.kt` | 阅读进度、书签、统计、书架、合集、设置和书籍身份 | 不要把设备适配变成数据格式改造；保留既有键名和迁移路径 |
| 蓝牙与传输 | `src/com/dsh/watchreader/bt/BtService.kt`；`src/com/dsh/watchreader/bt/BtActivityCoordinator.kt`；`src/com/dsh/watchreader/bt/BtTransferView.kt`；`src/com/dsh/watchreader/bt/WatchPublish.kt`；`btcore/src/main/java/com/dsh/srbt/BtEngine.kt`；`btcore/src/main/java/com/dsh/srbt/link/LinkManager.kt`；`btcore/src/main/java/com/dsh/srbt/link/LinkTransport.kt`；`btcore/src/main/java/com/dsh/srbt/transfer/FileTransferManager.kt`；`phone/` | 设备发现、通道选择、连接、握手、分包、ACK、校验和断点续传 | 重点检查通道能力广播、L2CAP/GATT/RFCOMM 回退、MTU、后台连接和权限 |
| 备份与恢复 | `src/com/dsh/watchreader/backup/ReadingBackupManager.kt`；`src/com/dsh/watchreader/backup/FullBackupExporter.kt`；`src/com/dsh/watchreader/backup/FullBackupImporter.kt`；`src/com/dsh/watchreader/backup/FullBackupFileStore.kt`；`src/com/dsh/watchreader/backup/FullBackupTransaction.kt`；`src/com/dsh/watchreader/backup/ReadingBackupFileStore.kt`；`src/com/dsh/watchreader/ui/BackupDocumentPicker.kt` | 五类数据的快照、ZIP 导出、恢复预检、事务写入和回滚 | 重点检查 SAF、下载目录回退、低存储和恢复中断后的行为 |
| 文件访问与导入 | `src/com/dsh/watchreader/contracts/BookFileAccess.kt`；`src/com/dsh/watchreader/files/BookFileCoordinator.kt`；`src/com/dsh/watchreader/data/BookImport.kt`；`src/com/dsh/watchreader/import/ImportIntentHandler.kt`；`src/com/dsh/watchreader/import/ImportView.kt`；`src/com/dsh/watchreader/import/UploadView.kt` | 系统选择器、树形文件夹导入、文件中转、同名冲突和原子发布 | 重点关注 DocumentsUI/SAF 是否存在、`file://` Intent 和 MIME 标记差异 |
| 设备诊断 | `src-fsc/com/dsh/watchreader/developer/DeveloperDeviceInfo.kt`；`src-fsc/com/dsh/watchreader/developer/compatibility/DeveloperCompatibilityChecker.kt`；`src-fsc/com/dsh/watchreader/developer/ble/DeveloperBleTestSession.kt`；`src-fsc/com/dsh/watchreader/developer/DeveloperBleTestView.kt` | 仅 FSC 构建提供的设备信息、兼容性检查、蓝牙测试和诊断报告 | 可作为 Fork 的自测入口，但它本身不能替代真机验收 |

根项目当前有 `standard` 和 `fsc` 两个产品 flavor。`standard` 是普通阅读构建；`fsc` 将 `src-fsc` 加入源码集，提供开发者诊断界面，`versionNameSuffix` 为 `-FSC`。普通发布不应把 FSC 构建当作 standard 构建。`src-standard` 是 standard 的 flavor 源码，当前主要包含 `DeveloperBuild.kt` 的空实现。

> 说明：FSC 版是开发者测试版本，仅用于本地排查和验证，不进入正式发布，也不应作为普通用户版本分发。本指南提及 FSC 只是为了说明开发和诊断入口，不改变这一边界。

### 2.2 应用入口

- 进程入口是 `SummerReadApp`，它懒加载唯一的 `AppCompositionRoot`。
- `AppCompositionRoot` 创建 `BookFiles`、`ReaderStores`、`AuxiliaryStores`、`ReaderRepository` 和 `ReadingBackupManager`，并在首屏前处理未完成的恢复事务和阅读会话恢复。
- `MainActivity` 实现 `ScreenHost`；页面通过 `ScreenHost` 访问导航和系统动作，不直接持有 Activity 的全部能力。
- `AppNavigator` 负责页面创建、销毁、返回和读取器的页面状态。

**需要修改的情况：** 目标系统的启动方式或权限流程确有必要变化，或新增 Fork 自己的诊断入口时。

**不建议修改的情况：** 仅仅为了“屏蔽设备不支持”而在组合根里加入机型判断，或为了适配屏幕修改依赖装配。屏幕问题应优先进入几何和布局文件。

### 2.3 UI 与屏幕入口

- 尺寸令牌在 `Ui.kt`：`Ui.unit(context)`、`Ui.dp()`、`Ui.sp()`，以及圆屏半径/弦长计算。
- 阅读页安全区在 `ui/reader/ReaderGeometry.java`；阅读菜单布局在 `ui/reader/ReaderMenuLayout.kt`。
- 书架和书签的圆屏内缩在 `ui/library/LibraryGeometry.kt`。
- 卡片规格在 `ui/UiCard.kt`；典型的固定视觉高度有 `REGULAR` 的 48、`CHILD` 的 36、`HERO` 的 124、`COMPACT_HERO` 的 96（这些数值在运行时都要乘以尺寸单位 `d`）。
- 文件选择器、导入、备份、蓝牙页面也使用同一套自绘页面和 `Ui.unit`，不能只检查 `ReaderView`。

**需要修改的情况：** 非 466×466 设备、方屏/长方形屏、不同像素密度、系统字体缩放，或页面边缘被裁切时。应优先修改尺寸计算和安全区计算，避免逐页写死新的像素值。

**不建议修改的情况：** TXT/EPUB 解析、备份事务或 Repository 仅因 UI 尺寸问题被顺手改动；这类改动会扩大数据兼容风险。

### 2.4 TXT 引擎

主要入口为 `engine/ReadingEngine.kt` 和 `reading/txt/StreamingTxtBook.kt`。流式路径通过 `TxtStreamEncoding` 做编码探测，`TxtNormalizer` 生成规范化缓存，`TxtChapterReader` 按索引读取章节，`TxtChapterCache` 提供有界缓存和相邻章节预加载。`TxtChapterSections` 负责把长章节拆成连续的展示分段，`TxtArtifactStore` 管理缓存代际。

**需要修改的情况：** 目标设备的存储吞吐、内存或文件访问能力确实影响打开/阅读，应先定位到具体瓶颈。若需要改变章节或展示分段规则，必须同时评估已有进度、书签、搜索和缓存的原因。

**不建议修改的情况：** 仅仅因为设备型号不同就改编码探测、章节识别或章节缓存。设备适配默认不应改变 TXT 的解析语义。

### 2.5 EPUB 引擎

主要入口为 `epub/EpubBook.kt`。它组合 `EpubArchive`、`EpubPackageParser`、`EpubNavigation`、`EpubContentParser`、`EpubCssParser`、`EpubStyleResolver`、`EpubImageLoader`、`EpubFontLoader` 和 `EpubSvgRenderer`。一个 spine 项对应一章，CSS 只支持仓库实现的子集，图片、字体和 SVG 都有大小与资源限制。

**需要修改的情况：** 目标系统的字体、WebView（如相关诊断项）、GPU/Canvas 或内存限制造成实际故障，且已通过日志或复现确认。字体缺失与 EPUB 解析失败是两种不同问题，不能通过改解析器掩盖。

**不建议修改的情况：** 仅仅为了让某本书“看起来更像其他阅读器”而改 CSS 支持、章节映射或资源上限。这些改动会影响搜索、进度、书签和备份兼容性，应作为独立功能变更处理。

### 2.6 书架、导入与文件访问

`data/BookFiles.kt` 把书籍放在应用专属外部目录下的 `books/`；优先 `getExternalFilesDir(null)`，不可用时回退到内部 `filesDir`。`BookFileCoordinator` 统一处理同名冲突、临时文件和原子发布。`BookImport` 通过 `contentResolver` 读取 SAF URI，文件夹导入使用 `ACTION_OPEN_DOCUMENT_TREE`，普通导入使用 `ACTION_OPEN_DOCUMENT`，另有一个基于 `ACTION_GET_CONTENT` 的“其他文件管理器”路径。

**需要修改的情况：** 目标设备没有系统文件选择器、文件选择器不返回可读 URI、MIME 类型异常、外部应用目录不可用，或需要 Fork 自己定义导入入口。

**不建议修改的情况：** 在只有目标设备差异时，不要把 `BookFiles` 改成全局外部存储路径，也不要新增宽泛的存储权限来绕过 SAF。这会影响多用户、分区存储、卸载数据清理和备份完整性。

### 2.7 数据存储

`ReaderStores` 把设置、进度、统计、书签、合集、书籍身份和阅读会话放在同一个 `reader` SharedPreferences 文件，并通过 `PreferenceAccess` 串行化读写。`AuxiliaryStores` 另管理字数统计和书架视图偏好。键名集中在 `ReadingPreferenceKeys.kt`；这些字符串和书籍身份规则是升级/备份兼容的一部分。

**需要修改的情况：** 只有明确的数据迁移需求，并且已经设计旧版本读取、旧数据迁移、备份兼容和回滚。设备适配本身通常只需要保证存储能读、能写、空间足够。

**不建议修改的情况：** 为了“在新设备上清空数据重来”而删除、重命名或改写既有键；为了兼容新屏幕而改变 `bookId`、章节偏移或书签存储格式。更安全的做法是保留数据，隔离 UI 适配代码。

### 2.8 蓝牙与传输

手表端由 `bt/BtService.kt` 承载前台传输服务，`bt/BtActivityCoordinator.kt` 处理权限、监听器和接收后刷新，`bt/WatchPublish.kt` 把接收结果发布到书架。核心在 `btcore/`：`BtEngine` 聚合扫描/连接/任务，`LinkManager` 管理通道与监听，`LinkTransport` 提供 L2CAP、GATT 和 RFCOMM，`FileTransferManager` 管理文件传输。Summer Link 在 `phone/` 中复用同一个 `btcore`。

**需要修改的情况：** 目标设备的蓝牙能力广播、通道支持、MTU、配对前置条件、后台限制或权限行为不同，导致实际传输失败。修改必须同时检查手表端和手机端。

**不建议修改的情况：** 不要先改服务 UUID、协议版本、帧格式、分块语义或安全握手，只为“绕过”某个设备的连接失败。先确认失败究竟发生在扫描、广播、通道建立、握手、权限还是后台策略。协议和安全的详细边界见[Summer Link 与蓝牙](user-guide/summer-link.md)与[安全模型](security/security-model.md)。

### 2.9 备份与恢复

`backup/ReadingBackupManager.kt` 是统一门面；`FullBackupExporter`、`FullBackupImporter`、`FullBackupValidator`、`FullBackupTransaction`、`FullBackupRestoreVerifier` 和 `RestoreJournal` 处理全量备份事务；`ReadingBackupFileStore`、`FullBackupFileStore` 处理 SAF 和下载目录回退。当前格式为 `summer-read-full`、`formatVersion: 1`，五类数据为 `BOOKS`、`READING_STATS`、`BOOKMARKS`、`READING_PROGRESS`、`SETTINGS`。

**需要修改的情况：** 目标设备没有 DocumentsUI、下载目录不可见、文件选择器行为异常，或系统在恢复过程中杀进程。应区分“文件存取失败”和“备份格式/事务失败”，前者优先改底层文件存取边界。

**不建议修改的情况：** 不要改写 manifest 字段、类别路径、书籍身份或恢复事务来适配单台设备。完整备份当前不加密；SHA-256 用于完整性校验，不是来源认证。格式和恢复事务见[备份与恢复指南](user-guide/backup-guide.md)。

### 2.10 诊断工具

`src-fsc` 中的 `DeveloperCompatibilityChecker` 会采集 API、屏幕尺寸、densityDpi、是否圆屏、SAF 可用性、ZIP 读取、缓存可写性、蓝牙适配器/BLE/权限、MTU 未检测状态等；`DeveloperDeviceInfo` 显示设备型号、屏幕、内存和运行时信息。`DeveloperBleTestSession` 是手动蓝牙测试会话，未连接时不会把测试标记为通过。

这些工具属于 FSC flavor，不是 standard 发布包的运行时依赖。Fork 可以把它们作为排查入口，但诊断页显示的“平台支持”不等于目标应用已通过设备验收；例如 GATT 能力检查在不连接对端时只代表平台支持。

## 第三章 屏幕与 UI 适配

### 3.1 屏幕参数在源码中的实际使用

| 参数 | 当前使用方式 | Fork 时的检查点 |
| --- | --- | --- |
| 屏幕分辨率 | `Ui.unit()` 读取 `resources.displayMetrics.widthPixels/heightPixels`，取较小边作为基准；`ReaderGeometry`、弹窗和列表还直接使用 View 宽高 | 非 466×466 时确认页面宽度、正文区和弹窗是否仍可读 |
| 屏幕物理尺寸 | 未在应用逻辑中读取或参与计算 | 需要按物理尺寸判断时自行采集和验证，不能假定像素数相同就物理大小相同 |
| `density` / `densityDpi` | 主应用尺寸计算不读取 `density` 或 `densityDpi`；FSC 诊断页会展示 `densityDpi` | 不同像素密度设备上，应用内尺寸不会自动按系统 density 换算 |
| 应用内 DPI | `SettingsDataStore` 默认 320，可调范围 240–440；`Ui.unit()` 使用 `dpi / 320` 缩放 | 先区分系统 density 与应用内 DPI；不要把两者混为一个设置 |
| dp 与 px | `Ui.dp()` 使用 `Ui.unit()`，`Ui.sp()` 同样使用该自定义单位；不是 Android 原生 `density` 换算 | 新增布局不要直接写像素值；如果必须使用像素，明确原因 |
| `smallestScreenWidthDp` | `btcore/src/main/java/com/dsh/srbt/model/Models.kt` 的 `BtIdentity.isProbablyWatch()` 会用 `smallestScreenWidthDp <= 240` 作为手表判断辅助；主应用的 UI 没有使用该字段做布局分支 | 该辅助值不能作为某台设备一定适配的依据 |
| 屏幕宽高比 | 主应用没有按宽高比分支；圆屏计算始终以 `min(width, height) / 2` 为半径 | 非 1:1 屏幕要重新检查所有圆形安全区假设 |
| 系统字体缩放 | 主应用自绘文字主要使用 `Ui.sp()`；`configuration.fontScale` 仅在 FSC 兼容性检查中出现 | 如果用户开启系统字体缩放，自绘界面不会自动跟随；需要决定是否适配 |

当前 `Ui.unit()` 的核心是：

- 以较小边宽度计算基准，`DESIGN_WIDTH = 233f`；
- 默认把 466px 圆屏视作 233dp 的设计宽度；
- 乘以应用内 DPI 相对 320 的比例；
- 结果限制在 `1.2f..4.5f`。

因此，像素宽度相同但物理尺寸、density 或字体缩放不同的设备，不能被认为已经通过屏幕适配。应用内 DPI 只改变自定义尺寸单位，不会改变系统字体、系统文件选择器或系统弹窗。

### 3.2 圆屏适配

仓库采用“按圆计算安全区”的自绘方案，而不是依赖固定布局约束：

- `Ui.roundScreenRadius(width, height)` 取短边的一半作为半径。
- `Ui.roundScreenInset(width, height, y, padding)` 根据当前 Y 位置计算水平弦宽，再给内容加左右内缩；弹窗、搜索框、备份页、部分菜单会使用它。
- `ui/reader/ReaderGeometry.metrics(width, height, unit)` 根据半径和内容矩形四角，迭代计算阅读页 `padX`、`padTop`、`padBottom`；基础值为 30/44/48 unit 左右，最终值会随窗口和圆屏安全半径变化。它还把安全半径缩小 `2 * unit`，为抗锯齿和表冠预留余量。
- `ui/library/LibraryGeometry.contentInset()` 使用至少 `24 * unit` 和圆屏弦宽内缩；`bandInset()` 会分别检查行的上/下边界，避免只看一行文字导致整张卡片被错误压缩。
- `ReaderMenuLayout` 有意不把整个视口的 `bandInset` 套到所有卡片上；它使用固定的 13 unit 左右边距和固定行高。这是针对圆屏的视觉设计选择，不代表方屏也一定合适。
- `M3eDialog` 根据标题栏和按钮栏的实际 Y 区间，用圆屏弦宽调整内边距；它还会在 `onShow` 后再次设置全屏布局，以应对部分手表 ROM 忽略 show 前布局设置的情况。

**检查清单：**

1. 圆屏最左/最右边缘的文字、图标、按钮和进度条是否被裁切；
2. 顶部标题、章节名、底部页码/按钮是否在圆弧内；
3. 列表滚动时，上下边缘的卡片是否随弦宽变化而保持可点击；
4. 弹窗标题、说明、操作按钮是否同时落在安全区；
5. 长标题、长书名、大字号、低 DPI 和高 DPI 下的省略与换行；
6. 阅读页的首页、末页、脚注、搜索高亮和全屏滚动是否仍避开弧边；
7. 用户调整应用内 DPI 后，是否与固定视觉高度发生冲突。

### 3.3 方屏适配

当前主应用没有运行时 `isScreenRound` 分支。除 FSC 兼容性检查会报告 `configuration.isScreenRound` 外，UI 默认按圆屏安全区计算。方屏设备因此可能出现以下问题：

- 圆屏弦宽内缩会在方屏四角以外额外收窄内容，页面宽度利用率下降；
- 为了圆弧而设置的上/下安全区可能造成不必要的顶部或底部空白；
- 弹窗、目录、搜索、备份页仍按圆形边界收窄，按钮可能离边缘过远；
- `ReaderMenuLayout` 的固定边距在更宽或更矮的方屏上需要重新检查；
- 现有测试主要覆盖几何函数和 466×466 圆屏基准，不代表方屏已完成真机验证。

**适配建议：**

1. 先为尺寸/安全区计算增加明确的屏幕形状输入，而不是删除所有圆屏内缩。
2. 区分“圆形裁切内缩”和“通用页面边距”：方屏应保留后者，减少前者。
3. 重建阅读页、书架、设置、弹窗和备份页的截图/触控测试；不要只改阅读页。
4. 检查横竖比例和内容高度分配，尤其是空状态、长列表和长文本。
5. 不要直接将 466 像素替换成目标像素值；应使用 `unit` 和实际 View 宽高计算。

### 3.4 交互适配

| 交互项 | 当前实现 | 适配关注点 |
| --- | --- | --- |
| 触摸区域 | 卡片和按钮多以 `UiCard.Style` 的最小高度和 `unit` 计算；部分弹窗按钮使用固定 36 unit 高度并乘 `unit` | 目标屏幕的触摸目标是否足够大；不要只按视觉字体大小判断 |
| 触摸滑动 | 使用 `ViewConfiguration.scaledTouchSlop`（列表/页面）和阅读页自定义 `dragSlopDp()`（8 或 18 dp，乘 `unit`） | 不同系统触摸阈值和手表手势冲突；滑动与点击切换是否误触 |
| 长按 | `Ui.LIBRARY_LONG_PRESS_MS = 600L`、`BOOKMARK_LONG_PRESS_MS = 520L`、`READER_LONG_PRESS_MS = 550L` | 这些是交互时间阈值，不是屏幕尺寸；只在实际误触/迟滞时按设备验证调整 |
| 越界切章 | `ReaderView.inputChapterSlop()` 为 36 unit | 边缘手势是否触发翻章；与表冠、返回键是否冲突 |
| 返回操作 | `MainActivity` 通过 `OnBackPressedCallback` 调用 `AppNavigator.handleBack()`；阅读页 `onBack()` 保存并退出 | 目标系统的返回手势/实体键是否触发同一路径 |
| 表冠/旋转输入 | `MainActivity.dispatchGenericMotionEvent()` 调用 `Screen.handleRotary()`；阅读页读取 `AXIS_SCROLL` / `AXIS_VSCROLL`；部分页面还支持 `KEYCODE_NAVIGATE_NEXT/PREVIOUS` 等键 | 旋转速度、方向和事件轴可能因设备而异；验收必须使用真实表冠，不应只依赖模拟按键 |
| 实体按键 | 阅读页识别 `KEYCODE_NAVIGATE_NEXT/PREVIOUS`、`PAGE_DOWN/UP`、`DPAD_*`、`VOLUME_*`、`MEDIA_NEXT/PREVIOUS` | 不同厂商的按键映射、长按行为和系统保留按键可能不同 |
| 操作可达性 | 依赖 View 宽高、`Ui.unit` 和圆屏安全区计算 | 小屏、厚边框、方屏和手大用户都要实机检查 |

### 3.5 固定尺寸、动态尺寸和硬编码的分界

当前 UI 中同时存在三类数值，不能把所有固定尺寸都判定为错误：

1. **合理的视觉设计尺寸**：例如 48/52/54 unit 的卡片/触控行高、30 unit 的步进按钮、字号和圆角令牌。这些数值定义的是设计比例，仍会乘 `unit`。
2. **需要适配的设备尺寸假设**：例如 `Ui.unit` 以 466px 对应 233dp 为基准；`ReaderGeometry` 使用圆屏安全区迭代；`ReaderMenuLayout` 用固定左右边距并主动避免整屏 `bandInset`。这些是当前 OPPO Watch X2 基准下的布局策略，换屏幕形状或宽度后必须检查。
3. **可能造成其他设备显示异常的硬编码**：例如把某一屏宽、某个系统 density 或某一设备的安全区直接写死，或直接用固定的像素值替代 View 尺寸。当前源码中更常见的是按 `unit` 缩放的设计尺寸；如果 Fork 新增代码直接把 466、320 或某一按钮的像素值写死，应优先改为计算值。

判断标准不是“源码里有没有数字”，而是“这个数字是否定义视觉比例、是否经过 `unit` 缩放、是否依赖特定屏幕形状、是否在目标设备上实测”。

## 第四章 Android 系统与权限适配

### 4.1 Android 与构建版本

| 项目 | 当前配置 | 来源 |
| --- | --- | --- |
| 手表端包名 / namespace | `github.summer_moon.dsh` | `build.gradle.kts`、`AndroidManifest.xml` |
| 手表端 `minSdk` | 30 | `build.gradle.kts` |
| 手表端 `targetSdk` | 34 | `build.gradle.kts` |
| 手表端 `compileSdk` | 37 / minor 2 | `build.gradle.kts` |
| Java 源码/目标字节码 | Java 17 | `build.gradle.kts` |
| Android Gradle Plugin | 9.5.3 | `build.gradle.kts` |
| Kotlin | 2.5.0（显式声明 Compose 插件） | `build.gradle.kts` |
| Gradle Wrapper | 9.9.4 | `gradle/wrapper/gradle-wrapper.properties` |
| Summer Link `minSdk` / `targetSdk` | 29 / 34 | `phone/build.gradle.kts` |
| `btcore` `minSdk` | 29 | `btcore/build.gradle.kts` |

手表端主要依赖包括 Material Components 1.14.0、AndroidX Activity 1.8.0、Lifecycle ViewModel KTX 2.6.2、Kotlin Coroutines Android 1.6.4 和仓库内的 ZXing Core JAR。它们不是设备适配层；修改这些依赖可能改变最低系统要求、界面控件和打包结果，应作为独立的升级任务处理。

Android API 代码分支主要是：

- API 31+：蓝牙扫描/连接/广播的运行时权限；
- API 33+：通知权限、Parcelable 读取重载和动态广播接收器导出标记；
- API 34：前台服务使用 `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` 的 `startForeground()` 重载；
- API 31+：震动使用 `VibratorManager`。

### 4.2 权限的实际声明与请求

根 `AndroidManifest.xml` 直接声明：

- `VIBRATE`
- `INTERNET`
- `ACCESS_NETWORK_STATE`
- `ACCESS_WIFI_STATE`
- `WAKE_LOCK`

`:btcore` 的 Manifest 通过库合并带入：

- 经典蓝牙：`BLUETOOTH`、`BLUETOOTH_ADMIN`（`maxSdkVersion=30`）、`ACCESS_FINE_LOCATION`（`maxSdkVersion=30`）；
- Android 12+：`BLUETOOTH_SCAN`（`usesPermissionFlags="neverForLocation"`）、`BLUETOOTH_CONNECT`、`BLUETOOTH_ADVERTISE`；
- `POST_NOTIFICATIONS`；
- `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`；
- `WAKE_LOCK`。

应用没有声明 `READ_EXTERNAL_STORAGE`、`WRITE_EXTERNAL_STORAGE` 或 `MANAGE_EXTERNAL_STORAGE`。书籍放在应用专属目录，导入和备份通过 SAF/MediaStore 完成。不要把“没有存储权限”误读为“应用不能导入书籍”；真正的限制来自目标系统是否有文件选择器、URI 是否可读和下载目录是否可写。

运行时请求由 `BtActivityCoordinator.requestPermissions()` 和 Summer Link 的 `MainActivity.requestBtPermissions()` 发起，权限集合来自 `BtPermissions.requiredForScan()` 与 `requiredForNotifications()`：

- Android 12+：扫描、连接、广播权限一起请求；
- Android 13+：同一组请求再加入通知权限；
- Android 11 及以下（Summer Link 可到 API 29）：扫描前请求位置权限，不请求 Android 12+ 的附近设备权限。

如果目标设备没有完整的手势/系统权限对话框，或厂商把权限拆到其他设置页，应用不能自动保证权限一定授予。应在目标设备上走完整路径，并以实际权限状态和蓝牙状态为准。

`android.hardware.type.watch` 在根 Manifest 中声明为 `required="false"`；这使应用不会因为设备不声明手表 feature 而必然无法安装，但不代表非手表设备适合使用。Summer Link 的 Manifest 把 `android.hardware.bluetooth` 声明为 `required="true"`。

### 4.3 厂商系统差异

以下差异需要在目标设备上实机确认，不能把某一厂商的行为说成 Android 的统一行为：

| 差异类别 | 可能出现的问题 | 当前源码中的处理/建议 |
| --- | --- | --- |
| 后台进程管理 | 切后台后进程被清理，传输服务或阅读会话中断 | `BtService` 使用前台服务；仍需在目标 ROM 检查省电/后台策略 |
| 电池优化 | 后台计时、服务和蓝牙连接被限制 | 代码不控制厂商白名单；用户需在系统设置中确认 |
| 后台服务限制 | `startForegroundService()` 被拒绝或服务很快被停止 | `BtService.startForegroundSafely()` 捕获失败并停止服务；失败原因应记录到日志 |
| 文件访问限制 | 没有 DocumentsUI、SAF 返回不可读 URI、下载目录不可见 | 使用 SAF，部分路径回退到 MediaStore/下载目录；没有选择器时应明确提示 |
| 蓝牙连接限制 | 后台扫描/连接被系统限制、配对后仍无法建立通道 | 检查蓝牙/附近设备权限、系统配对状态、扫描/广播和前台服务；不要只看扫描结果 |
| 应用自启动限制 | 重启后服务不自动开始 | 当前没有 `BOOT_COMPLETED` 接收器；重启后需由用户重新打开应用或传输入口 |
| 触感/弹窗行为 | 部分系统忽略震动属性、弹窗布局或系统触感开关不同 | `Haptics` 会尝试带属性震动和不带属性回退；`M3eDialog` 会在显示后重设全屏布局 |

代码中可确认的厂商适配痕迹包括：

- `ui/Haptics.kt` 的注释说明不再读取已废弃的 `Settings.System.HAPTIC_FEEDBACK_ENABLED`，以避免 ColorOS 上该键为 0 时静默禁用触感；并在带 `AudioAttributes` 的震动被拒绝时回退。
- `ui/M3eDialog.kt` 注释说明部分手表 ROM 会忽略 show 前的 `setLayout`，因此在 `onShow` 后再次设置。
- 这些是对已观察到行为的防御性代码，不是对所有厂商的兼容性结论。

## 第五章 蓝牙模块适配

### 5.1 当前传输结构

手表端和 Summer Link 共用 `btcore`。当前代码确认存在：

| 能力 | 当前实现 |
| --- | --- |
| BLE L2CAP | `L2capTransport` 支持 `listenUsingL2capChannel()` 的 secure/insecure 监听，拨号时分别使用 `createL2capChannel(psm)` / `createInsecureL2capChannel(psm)` |
| BLE GATT | `GattClientChannel` / `GattServerChannel`，自定义 service 与 RX/TX characteristic；客户端请求 MTU 517，并启用通知 |
| 经典 RFCOMM | `RfcommTransport`，支持 secure 自定义 UUID、SPP UUID、insecure 自定义 UUID 三种拨号；仅在设备已配对时进入拨号队列 |
| 传输通道选择 | `TransportSelector.select()` 按 L2CAP secure → L2CAP insecure → GATT → RFCOMM secure → SPP → RFCOMM insecure 的顺序生成候选 |
| 设备能力广播 | `LinkManager` 使用 BLE service data 广播 `AdvertCodec`；`LinkCaps` 用位标记 L2CAP、GATT、RFCOMM；`AdvertCodec.VERSION = 2`，仍能解析旧版只含 L2CAP 的版本 |
| 通道回退 | 拨号队列逐个尝试，直到某个通道建立握手；已成功连接后不会在同一次连接中继续尝试其他通道 |
| 分包与重组 | 协议帧由 `FrameCodec` 提供 16 字节帧头、长度、CRC32；文件传输按 chunk 分块；GATT 使用 `GattPacket` 的序号与 CRC 检测丢包/乱序 |
| 连接状态管理 | `ConnectionCoordinator` 管理拨号、接收、候选连接、状态和替换活动连接；`BtEngine` 对外暴露连接状态 |
| 断线重连 | `BtReconnectPolicy` 根据手动断开、上次对端、未完成任务和重试次数决定是否自动重连；`BtEngine` 的定时器使用 5 次尝试、5 秒间隔 |
| 前台服务 | 手表端 `BtService` 使用 `connectedDevice` 前台服务；手机端 `LinkService` 同样承载前台服务 |
| 校验与恢复 | 文件发送前计算 SHA-256；接收端按已确认偏移续传；接收完成后校验整文件 SHA-256 再发布 |

关键协议数值来自 `BtConstants`：

- 服务名 `SummerRead-BT`；
- 服务 UUID 与 GATT RX/TX 特征 UUID 固定；
- 协议版本 1；
- 默认 chunk 16 KiB，范围 1 KiB–64 KiB；
- 最大单帧 512 KiB；
- ACK 窗口 8 块，每 4 块确认一次；
- 连接尝试超时、握手超时、ACK 超时和重连参数集中定义。

需要明确的边界：

- 蓝牙通道的回退发生在**建链阶段**；连接成功后不会因为传输慢或某个包丢失而在本次连接内动态切到另一通道。丢包/缺口会通过序号、CRC、ACK 和续传处理。
- 网页传书是独立的 HTTPS/局域网传输路径，不属于蓝牙通道回退。
- 当前没有厂商专有蓝牙协议适配，也没有跨设备的云端中转。
- 当前没有看到在代码中显式调用 `requestConnectionPriority()`、PHY 或连接间隔 API；连接参数由系统和厂商蓝牙栈决定，GATT 的性能受 MTU 与连接参数共同影响。

### 5.2 设备差异与检查方式

| 差异 | 可能表现 | 检查方式 |
| --- | --- | --- |
| 不支持某个通道 | 扫描能看到，但 L2CAP/GATT/RFCOMM 某一步超时或失败 | 看 `LinkManager` 的通道尝试日志、设备能力广播和 `describeChannels()` |
| L2CAP PSM 行为不同 | 广播 PSM 后连接失败，或 secure/insecure 只有一个可用 | 确认 `AdvertCodec` 编码、`LinkCaps.L2CAP` 和实际 PSM；验证 secure/insecure 两条路径 |
| GATT MTU 差异 | MTU 低于 517 时单包变小，传输变慢；极低 MTU 可能影响包尺寸下限 | 记录 `onMtuChanged` 的实际 MTU；检查 `(mtu - 3)` 与 `GattPacket.HEADER_BYTES + 8` 下限 |
| 连接参数/厂商蓝牙栈 | 同样的设备和文件，速度差异很大；写入窗口停滞或通知超时 | 在实际两端记录任务进度、超时、断开和重试；不要只看“扫描成功” |
| 后台连接限制 | 应用切后台或锁屏后连接断开、扫描停止 | 检查前台服务通知、系统省电策略、应用是否在后台被清理 |
| 蓝牙权限差异 | 界面能打开但无法扫描、无法连接或无法被搜索 | 确认 API 级别对应的权限集合已授予；Android 12+ 至少需要扫描、连接、广播权限 |
| 配对与 SDP | 经典 RFCOMM 不可用，或只在系统配对后可连 | 检查系统配对状态和 `TransportSelector` 是否把 RFCOMM 放入队列；OPPO Watch X2 的 SDP 通常没有 SPP |
| 设备名称/地址类型 | 扫描到设备但连接失败，或 LE 随机地址无法用经典地址重建 | 确认对端使用扫描结果中的 `BluetoothDevice`；当前代码已保留扫描结果地址类型 |

### 5.3 推荐排查顺序

1. **确认目标设备支持的蓝牙能力。** 分别确认 BLE 广播、BLE 连接、L2CAP、GATT、经典蓝牙和系统配对状态。不要把“有蓝牙开关”当作支持上述全部能力。
2. **检查设备能力广播。** 在手表端看 `describeChannels()` 的结果；确认 `AdvertCodec` 的 `securePsm`、`insecurePsm`、`LinkCaps` 与实际监听结果一致。旧版只解析 L2CAP 的广播时，要注意兼容语义。
3. **检查通道选择逻辑。** 确认 `TransportSelector` 没有因为 `bleReady`、`bonded`、PSM 或 caps 为 0 而跳过应有通道；确认首条握手成功的连接不会继续打开其他通道。
4. **检查连接建立和断开流程。** 分别验证手表发起、手机发起、双方同时发起、替换活动连接、手动断开和蓝牙关闭。确认失败原因在 UI/日志中可见，而不是只显示“连接失败”。
5. **检查数据分包和完整性。** 用大 TXT、大 EPUB 和多文件队列测试；确认 chunk 大小、GATT 包序号/CRC、ACK 窗口、SHA-256 和同名文件策略都符合预期。只验证推送一条消息不算文件传输验收。
6. **检查异常重连。** 记录重试次数、间隔、失败原因、任务状态；确认手动断开和蓝牙关闭不会触发自动重连，未完成任务在允许的情况下能从接收端持久化偏移继续。
7. **完成手机与手表双向传输测试。** 手机 → 手表和手表 → 手机都要验证；还要验证文件完整性、异常中断、恢复后续传、队列取消和后台切换。

**不能仅凭蓝牙扫描成功就认定传输功能正常。** 扫描、广播、建链、握手、分包、校验、文件发布和恢复是不同阶段；任何阶段失败都可能在表面上留下“设备已发现”的假象。注意当前真机验收边界：仓库没有完成两台真实设备的双向传输、旧版互通、断线续传和实际加密传输验收，其他设备更不能自动视为已验证。

## 第六章 设备专用功能适配

不同设备的硬件差异可能包括表冠、旋转表圈、物理按键、触摸屏、震动马达和特殊传感器。当前原项目对这些能力的处理如下：

| 硬件/输入 | 当前源码情况 | Fork 建议 |
| --- | --- | --- |
| 表冠 | 没有读取专用表冠传感器；通过 `dispatchGenericMotionEvent()` 和 `AXIS_SCROLL` / `AXIS_VSCROLL` 接收旋转事件 | 在目标设备上确认事件轴、方向和每格幅度；通过设置中的灵敏度/反转选项调到可用 |
| 旋转表圈 | 与表冠一样走系统通用旋转/滚动事件，没有单独的表圈 API | 确认目标系统是否把表圈映射到同一事件；不要假设其他设备一定有同样实现 |
| 物理按键 | 阅读页按 `KEYCODE_NAVIGATE_NEXT/PREVIOUS`、`PAGE_DOWN/UP`、`DPAD_*`、`VOLUME_*`、`MEDIA_*` 映射 | 记录目标设备的实际 keycode；不要把某个厂商的按键键值写死为通用行为 |
| 触摸屏 | 依赖 Android 触摸事件；手势判定使用 `ViewConfiguration`、自定义长按阈值和滑动阈值 | 实测触摸区域、滑动冲突、返回手势和误触 |
| 震动马达 | `ui/Haptics.kt` 先检查 `hasVibrator()`，API 31+ 使用 `VibratorManager`；无马达或调用失败时静默跳过 | 缺失马达不应阻断阅读；如果目标马达振幅控制不同，调整强度而非改变阅读流程 |
| 特殊传感器 | 当前主应用没有读取加速度计、心率、气压等专用传感器 | 如需新增，必须与阅读核心解耦，并保证缺失时应用仍可启动 |

适配原则：

1. 不存在的硬件不应成为应用启动的必要条件。
2. 设备专用功能应尽量与阅读核心逻辑分离；不要为了一个表冠或马达，把解析器、进度或备份逻辑改成设备分支。
3. 没有对应硬件时，应提供合理的替代交互，例如实体键、触摸滑动或屏幕按钮；至少要保证基础阅读仍可用。
4. 不要因为某设备缺少特殊硬件而降低基础阅读功能的兼容性评价；更不要把硬件缺失写成应用整体不可用。

本指南不要求原项目增加新的硬件抽象层。Fork 可以用自己的设备判定和输入适配代码解决差异，但应保持阅读、数据、备份和传输的既有接口。

## 第七章 数据与阅读引擎注意事项

设备适配不应该轻易触及阅读核心。TXT 编码与解析、EPUB 文件解析、阅读进度、书签、阅读时长、书籍元数据、书架及合集、设置偏好、数据备份与恢复之间有明确的兼容关系：

| 数据/功能 | 当前存储或实现 | 为什么不能用设备适配随意修改 |
| --- | --- | --- |
| TXT 编码与解析 | `TxtEncoding`、`TxtNormalizer`、`TxtChapterIndexer`、`StreamingTxtBook` / `TxtBook` | 改变编码探测或章节规则会使旧章节下标、进度和书签发生偏移 |
| EPUB 解析 | `EpubBook`、`EpubArchive`、`EpubPackageParser`、`EpubContentParser` | 改变 spine 映射、章节边界或字符坐标会破坏进度、搜索、书签和备份兼容 |
| 阅读进度 | `ReadingProgressStore`，键包含章节、字符偏移、百分比、章节标题和最近阅读时间 | 移动设备或调整 UI 不需要改变这些字段；改变口径会让已有进度丢失定位 |
| 书签 | `BookmarkDataStore`，每本书最多 50 个 | 书签保存章节和偏移，章节规则或坐标改变会影响旧书签 |
| 阅读时长 | `ReadingStatisticsStore`、`ReadingSessionStore` | 统计依赖稳定 `bookId` 和按日键；改名、重建身份或改键名会拆分历史 |
| 书籍元数据/书架/合集 | `ShelfDataStore`、`ShelfMetadataStore`、`ReadingCollectionsStore`、`BookIdentityStore` | 文件名只是别名，`bookId` 是统计/恢复的稳定身份；改变存储规则会影响恢复和后续统计 |
| 设置偏好 | `ReaderStores` 的 `reader` SharedPreferences，键名见 `ReadingPreferenceKeys` | 备份恢复和升级直接依赖这些键；换设备不应重命名或删除 |
| 备份与恢复 | `ReadingBackupManager`、`FullBackup*`、`ReadingBackupFileStore` 等 | ZIP manifest、类别路径、字段和事务日志是跨设备迁移契约；恢复到新设备时必须保持完整性验证 |

如果 Fork 确实需要修改这些模块，至少应满足：

1. 保留原有数据兼容性，明确旧版本如何读取或迁移；
2. 不破坏已有阅读进度、书签和阅读时长；
3. 不改变书籍身份、章节坐标、文件名别名和存储规则，除非同时设计迁移；
4. 处理目标设备文件系统、存储权限和外部应用目录差异，但不要把这些差异扩散到解析器；
5. 备份导出/恢复必须重新验证 manifest、路径、大小、哈希、冲突、临时文件、事务日志和回滚；
6. 用旧数据样本测试升级，而不是只在空数据的新设备上测试。

阅读引擎的格式边界见[阅读引擎与格式边界](architecture/reading-engine.md)，TXT 流式实现见[TXT 流式内核](architecture/txt-streaming.md)，备份格式和恢复事务见[备份与恢复指南](user-guide/backup-guide.md)。

## 第八章 Fork 独立开发流程

### 阶段一：Fork 前评估

在写任何设备适配代码前，先确认：

- 阅读 `README.md`、本指南、`CONTRIBUTING.md` 和 `LICENSE`；
- 确认 Fork 是否符合 GPL-3.0 的要求，是否保留原版权和许可证声明；
- 确认目标手表的 Android API 级别和系统版本；
- 读取目标屏幕的分辨率、物理尺寸、densityDpi、是否圆屏、`smallestScreenWidthDp` 和系统字体缩放；
- 用实际手表确认蓝牙适配器、BLE 广播/连接、L2CAP、GATT、经典蓝牙和配对状态；
- 确认本机 JDK、Android SDK、Build-Tools 和 Gradle Wrapper 能完成基线构建；
- 记录当前目标设备的失败点：安装、启动、屏幕、文件选择、阅读、进度、备份或蓝牙。

### 阶段二：建立独立开发环境

```bash
# 在 GitHub 上 Fork 后，克隆自己的仓库
git clone https://github.com/<your-account>/Summer-Read.git
cd Summer-Read

# 添加上游地址，便于以后查看官方变化
git remote add upstream https://github.com/kanxiaoshuo672-create/Summer-Read.git
git remote -v

# 为设备适配建立独立分支
git switch -c device/<device-name>-api<api-level>
```

建议：

- 保留 fork 仓库的独立提交历史，不要把官方发布签名密钥复制到 Fork；
- 如果 Fork 使用不同的 `applicationId`，不要直接把官方安装包和 Fork 包当成同一数据来源；安装前明确是否会覆盖现有数据和签名；
- 如希望和官方版本并存，使用自己的包名、自己的签名和自己的数据目录，不要复用原签名密钥；
- 在 Fork 的 `CHANGELOG` 或独立版本说明中记录所有修改，不要只写在提交信息里；
- 每次从 upstream 同步前，先保留本地方案和测试记录；屏幕、Manifest、蓝牙权限、备份文件选择器是最容易产生冲突的区域。

### 阶段三：设备适配

建议按以下顺序验证，前一项没有结果时不要直接跳到后一项：

1. **安装及启动**：能安装、打开、退出、再次打开；检查是否集成系统权限和厂商安装限制。
2. **UI 与屏幕**：圆屏/方屏裁切、页面边距、弹窗、长文本、按钮可达性和触摸目标。
3. **文件访问**：文件夹导入、多选导入、外部分享 Intent、MIME 异常、无文件选择器时的提示和备用路径。
4. **TXT 阅读**：打开、章节、翻页、全书滚动、长章分段、搜索、编码样本和退出重进。
5. **EPUB 阅读**：打开、章节跳转、目录、CSS、图片、字体、脚注、表格和 SVG 子集。
6. **阅读进度及书签**：保存/恢复进度、章节跳转、长按菜单、书签添加/读取、阅读时长和跨日。
7. **数据备份**：导出五类数据、保存到 SAF/下载目录、恢复预览、冲突、恢复中断和低存储。
8. **蓝牙传输**：两端权限、双向文件、队列、分包、SHA-256、断线和续传。
9. **长时间运行测试**：后台切换、锁屏、强杀、重启、电量/温度和长时间阅读。

每一步都应记录实际设备和系统版本。不能把“构建通过”写成“该设备已适配”。

### 阶段四：独立发布

发布 Fork 版本时至少说明：

- 已适配的设备型号、系统版本、屏幕规格和蓝牙能力；
- 相比上游版本的修改范围；
- 已修改的文件和仍需注意的兼容性限制；
- 已验证的测试项和未验证的项目；
- 已知问题，尤其是只在一台设备上验证、依赖特定文件选择器或厂商蓝牙栈的部分；
- 独立的版本号、构建方式、签名身份和更新方式。

不要将“未验证设备”写成“支持”。不要直接声称“兼容所有 Android 手表”，也不要复用上游版本的发布说明来描述已修改的 Fork。

建议的构建入口：

```bash
./gradlew assembleStandardDebug
./gradlew assembleStandardRelease
./gradlew :phone:assembleDebug
./gradlew :phone:assembleRelease
```

如果使用开发者诊断，可以构建 FSC flavor：

```bash
./gradlew assembleFscDebug
```

构建要求、签名、输出路径和 Windows 说明见[构建指南](development/build-guide.md)。发布前至少完成[测试指南](development/testing-guide.md)中与你的修改相关的检查；正式包使用 Release 的代码和资源裁剪，不应发布未裁剪包。

## 第九章 兼容性测试清单

以下清单用于设备适配结果记录。测试结果不应在未执行时填写“通过”；硬件确实不存在的项目可以填写“不适用”，但不能因此否定基础阅读兼容性。

| 测试项目 | 测试内容 | 结果 |
| --- | --- | --- |
| 应用启动 | 安装、启动、退出、再次启动 | 待测试 |
| 屏幕显示 | 页面裁切、布局、弹窗、长文本 | 待测试 |
| TXT | 导入、打开、阅读、翻页、长章分段 | 待测试 |
| EPUB | 导入、打开、章节跳转、目录、图片/字体 | 待测试 |
| 书架 | 添加、删除、搜索、合集、排序 | 待测试 |
| 阅读进度 | 保存与恢复、退出重进 | 待测试 |
| 书签 | 添加、读取、长按操作、待匹配 | 待测试 |
| 阅读时长 | 记录、跨日、统计、强杀恢复 | 待测试 |
| 备份 | 导出与恢复、冲突、中断、低存储 | 待测试 |
| 蓝牙 | 双向传输、多文件、完整性、断开重连 | 待测试 |
| 稳定性 | 长时间运行、后台/锁屏、进程被杀 | 待测试 |

补充记录字段：

| 字段 | 示例 |
| --- | --- |
| 设备型号/系统 | OPPO Watch X2 / ColorOS 17 / Android 11 |
| 屏幕 | 466×466，圆屏，densityDpi、是否系统字体缩放 |
| 版本/构建 | Fork 版本号、Debug/Release、standard/fsc |
| 测试前提 | 是否配对、是否授予附近设备/通知权限、是否连接 Wi-Fi |
| 结果 | 通过/失败/未执行/不适用，并附现象或日志 |
| 未验证项 | 例如“无第二台手机，蓝牙双向未执行” |

## 第十章 维护责任与项目边界

1. 原项目主要维护 OPPO Watch X2 环境下的 Summer Read。
2. 第三方 Fork 可以自由进行符合 [GNU GPL v3.0](../LICENSE) 要求的修改。
3. Fork 开发者需要自行维护其修改版本，包括代码、测试、签名、发布和用户反馈。
4. 原项目不保证第三方设备的兼容性。
5. 原项目不承担第三方修改造成的问题。
6. 第三方版本应明确标注其修改内容、目标设备、已知问题和验证范围。
7. 第三方开发者应自行管理其版本、发布和用户反馈，不把 Fork 问题的处理责任转移给原项目维护者。

同时也需要明确：

- 本指南不是对其他设备兼容性的承诺；
- 本指南不意味着原项目今后必须接受所有设备适配需求；
- 原项目的 README 说“欢迎 Fork”，不等于承诺对 fork 版本提供持续兼容维护；
- 如果你只修改了 UI 适配，也应持续关注上游的数据、备份和蓝牙协议变更，避免 Fork 与上游格式漂移。

## 附录 A 设备适配点与源码位置

| 适配点 | 源码位置 | 说明 |
| --- | --- | --- |
| 自定义尺寸单位、DPI 缩放 | `src/com/dsh/watchreader/Ui.kt` | `Ui.unit()` 以 466px/233dp 和 DPI 320 为基准 |
| 圆屏安全半径、弦宽内缩 | `src/com/dsh/watchreader/Ui.kt`、`src/com/dsh/watchreader/ui/library/LibraryGeometry.kt` | 弹窗、列表和页面边距共用 |
| 阅读页圆屏正文安全区 | `src/com/dsh/watchreader/ui/reader/ReaderGeometry.java` | 30/44/48 unit 基础值并按圆弧迭代 |
| 阅读菜单固定行高和边距 | `src/com/dsh/watchreader/ui/reader/ReaderMenuLayout.kt` | 明确避免使用整屏 `bandInset` |
| 卡片/触控尺寸令牌 | `src/com/dsh/watchreader/ui/UiCard.kt` | 48/36/124/96 unit 等视觉规格 |
| 应用入口、依赖装配 | `src/com/dsh/watchreader/app/SummerReadApp.kt`、`src/com/dsh/watchreader/app/AppCompositionRoot.kt` | 启动、恢复事务、依赖图 |
| 页面导航和返回 | `src/com/dsh/watchreader/MainActivity.kt`、`src/com/dsh/watchreader/navigation/AppNavigator.kt` | 返回键、页面生命周期 |
| 系统文件选择器 | `src/com/dsh/watchreader/import/ImportIntentHandler.kt`、`src/com/dsh/watchreader/ui/BackupDocumentPicker.kt` | SAF 树、多选、保存/恢复 |
| 书籍文件目录和冲突发布 | `src/com/dsh/watchreader/data/BookFiles.kt`、`src/com/dsh/watchreader/files/BookFileCoordinator.kt` | 应用专属 `books/`、原子发布 |
| 书籍导入 | `src/com/dsh/watchreader/data/BookImport.kt`、`src/com/dsh/watchreader/import/ImportView.kt` | URI、文件夹、MIME、大小限制 |
| 存储与偏好 | `src/com/dsh/watchreader/data/preferences/ReaderStores.kt`、`src/com/dsh/watchreader/data/preferences/ReadingPreferenceKeys.kt` | 共享 `reader` 文件和兼容键 |
| 书籍身份 | `src/com/dsh/watchreader/data/preferences/BookIdentityStore.kt` | 稳定 `bookId` 与指纹 |
| 备份门面与事务 | `src/com/dsh/watchreader/backup/ReadingBackupManager.kt`、`src/com/dsh/watchreader/backup/FullBackupTransaction.kt` | 五类数据、恢复和回滚 |
| 备份文件存取 | `src/com/dsh/watchreader/backup/FullBackupFileStore.kt`、`src/com/dsh/watchreader/backup/ReadingBackupFileStore.kt` | SAF、MediaStore、下载目录 |
| 权限集合与 Android 版本分支 | `btcore/src/main/java/com/dsh/srbt/model/BtPermissions.kt` | 扫描/连接/广播/通知 |
| 蓝牙能力广播 | `btcore/src/main/java/com/dsh/srbt/link/LinkChannel.kt` | `AdvertCodec`、`LinkCaps`、GATT 包 |
| 蓝牙通道选择与回退 | `btcore/src/main/java/com/dsh/srbt/link/LinkTransport.kt` | L2CAP/GATT/RFCOMM 顺序 |
| 蓝牙监听和状态 | `btcore/src/main/java/com/dsh/srbt/link/LinkManager.kt`、`btcore/src/main/java/com/dsh/srbt/BtEngine.kt` | 前台服务、连接、扫描、重连 |
| 文件分块、ACK、续传和校验 | `btcore/src/main/java/com/dsh/srbt/transfer/` | `FileTransferManager`、`SendTransferWorker`、`ReceiveTransferHandler` 等 |
| 自动重连策略 | `btcore/src/main/java/com/dsh/srbt/model/BtReconnectPolicy.kt` | 次数、任务状态和手动断开限制 |
| 前台服务和通知 | `src/com/dsh/watchreader/bt/BtService.kt`、`src/com/dsh/watchreader/bt/BtNotifications.kt` | connectedDevice 前台服务 |
| 触感 | `src/com/dsh/watchreader/ui/Haptics.kt` | 无马达/属性震动失败时的回退 |
| 设备诊断 | `src-fsc/com/dsh/watchreader/developer/` | FSC flavor 专用 |
| Android 版本和权限声明 | `AndroidManifest.xml`、`btcore/src/main/AndroidManifest.xml`、`phone/src/main/AndroidManifest.xml` | 根 Manifest 与库合并 |
| 构建配置 | `build.gradle.kts`、`btcore/build.gradle.kts`、`phone/build.gradle.kts` | SDK、flavor、源码集和依赖 |
