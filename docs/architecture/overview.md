# 架构总览

Summer Read 由一个 Android 手表应用、一个可选的 Android 手机应用 `Summer Link` 和两端共享的蓝牙库 `btcore` 组成。手表端负责离线阅读的完整链路；手机端只负责传书、接收备份和展示阅读记录。两端的 UI 不共享，二者只共享蓝牙协议、连接和传输核心。

本文描述当前源码的实际组织。平台限制和未验证项见[测试指南](../development/testing-guide.md)与[安全模型](../security/security-model.md)。

## 构建模块

| Gradle 模块 | 源码位置 | 产物 | 依赖关系 |
| --- | --- | --- | --- |
| 根项目（手表应用） | `src/`、`AndroidManifest.xml`、`res/`、`assets/` | `Summer Read` 手表 APK，包名 `github.summer_moon.dsh` | 依赖 `:btcore`，并打包 Material Components、AndroidX Activity/Lifecycle、协程和 ZXing Core |
| `:btcore` | `btcore/` | Android library | 不依赖手表应用或 `:phone`；提供共享蓝牙协议实现 |
| `:phone` | `phone/` | `Summer Link` 手机 APK，包名 `github.summer_moon.link` | 依赖 `:btcore`，使用 AndroidX 和 Jetpack Compose |

根项目只有一个产品 flavor `standard`。主应用把 `src/` 直接配置为 Java/Kotlin 源码目录，而不是使用默认的 `src/main`；主机测试源码集指向 `tests/lifecycle`，AndroidTest 源码集指向 `tests/androidTest`。`tests/`、`tools/` 不是独立的运行时 Gradle 模块。

精确依赖和源码层规则见[模块依赖](module-dependencies.md)。

## 运行结构

```mermaid
flowchart TB
    subgraph Watch["Summer Read 手表端"]
        Activity["MainActivity / ScreenHost"]
        Navigator["AppNavigator / Screen 生命周期"]
        Models["ReaderHostViewModel / 页面 ViewModel"]
        Repo["ReaderRepository / 领域契约"]
        Engine["ReadingEngine<br/>BookLease / Book / Chapter / Block"]
        Txt["StreamingTxtBook<br/>TxtNormalizer / TxtChapterReader / TxtChapterCache"]
        Epub["EpubBook<br/>EpubArchive / EpubPackageParser<br/>EpubContentParser / EpubImageLoader"]
        Stores["ReaderStores / AuxiliaryStores / BookFiles"]
        BackupMgr["ReadingBackupManager<br/>FullBackup* / LegacyBackupCoordinator"]
        BtWatch["BtService / Bt UI / WatchPublish"]
    end

    subgraph Core["btcore"]
        BtEngine["BtEngine"]
        LinkManager["LinkManager / ConnectionCoordinator"]
        Handshake["HandshakeManager<br/>PeerAuth / SecureHandshake / SecureSession"]
        Transfer["FileTransferManager<br/>Send/Receive / TaskStore"]
        Link["LinkTransport<br/>L2CAP / GATT / RFCOMM"]
    end

    subgraph Phone["Summer Link 手机端"]
        PhoneApp["LinkApplication / MainActivity"]
        PhoneUi["ComposeUi / ReadingPage"]
        PhonePublish["PhonePublish / LinkBackups"]
        PhoneService["LinkService / 通知"]
    end

    Activity --> Navigator
    Activity --> Models
    Navigator --> Models
    Models --> Repo
    Repo --> Engine
    Engine --> Txt
    Engine --> Epub
    Repo --> Stores
    BackupMgr --> Stores
    Activity --> BackupMgr
    Activity --> BtWatch
    BtWatch --> BtEngine
    BtEngine --> LinkManager
    BtEngine --> Transfer
    LinkManager --> Handshake
    LinkManager --> Link

    PhoneApp --> BtEngine
    PhoneUi --> BtEngine
    PhoneApp --> PhonePublish
    PhoneApp --> PhoneService
    BtEngine --> PhonePublish
```

图中的箭头表示实际存在的调用或依赖方向，测试与工具不参与运行时调用，因此单独列在下面的测试章节。

### 进程级装配

`SummerReadApp` 懒加载唯一的 `AppCompositionRoot`。该组合根创建 `BookFiles`、`ReaderStores`、`AuxiliaryStores`、`ReaderRepository` 和 `ReadingBackupManager`，并在任何页面读取数据之前：

1. 尝试恢复上次未完成的备份恢复事务；
2. 若恢复需要人工处理，保留现场，不让阅读会话结算覆盖待恢复数据；
3. 否则同步书籍身份、迁移旧统计，并结算崩溃遗留的阅读计时日志。

`MainActivity` 实现 `ScreenHost`，只向页面暴露导航、设置、仓储接口和系统动作，不把整个 Activity 传给页面。`AppNavigator` 负责创建/清理 `Screen`、打开阅读器和恢复 Activity 被重建前的页面。蓝牙监听、权限与接收后刷新由 `BtActivityCoordinator` 成对管理；备份/恢复文件选择与结果分发由 `BackupDocumentPicker` 处理，Activity 只保留入口和页面生命周期。

### 手表端页面

- `ui/` 和 `ui/reader/` 是 Canvas 页面及阅读菜单，使用 Material Components 的按钮/输入控件。
- `navigation/` 只处理页面切换、阅读器视图释放和页面快照恢复。
- `viewmodel/` 连接 UI 与 Repository；阅读内容的搜索和字数统计复用当前阅读器的 `BookLease`，不再独立打开书籍。书架加载、排序/分组组装和后台字数补齐分别由 `ShelfCatalogLoader`、`ShelfWordCountLoader` 承担，ViewModel 只保留取消、generation 校验、发布和页面状态。
- `import/` 处理导入页面、系统文件选择器、外部分享 Intent、HTTPS 传书以及旧版 JSON 阅读数据路由。
- `bt/` 处理蓝牙页面、通知、前台服务和接收后的 `WatchPublish`。

### 阅读引擎

`Book` 是 TXT/EPUB 的统一接口，提供标题、作者、章节数、章节读取、图片解码、进度映射和关闭。展示章节可以多于物理章节（TXT 长章按阈值分段），`canonicalChapterCount` / `canonicalChapterTitle` / `canonicalChapterChars` 与 `toCanonicalPosition` / `toDisplayPosition` 让进度、书签和备份继续使用物理章节坐标。`Chapter` 保存标题、字符数、权重、块列表和章节级错误；`Block` 表示正文、标题、图片、分隔线、章节导航卡片、全书结束和错误提示。

- **TXT**：`StreamingTxtBook` 通过 `TxtStreamEncoding` 做流式编码探测，`TxtNormalizer` 把源文件写成规范化 UTF-8/LF 缓存并同时建立章节索引；章节按索引字节范围由 `TxtChapterReader` 读取，`TxtChapterCache` 提供有界 LRU、并发合并和相邻章节预加载。`TxtChapterSections` 按用户阈值把长章节映射为连续展示分段，`TxtPartBoundsBuilder` 在首次读取后续段时建立段起点表。`ReadingEngine` 读取章节时复制块并计算图片预算；旧 `TxtBook` 仍保留用于对照；如需回退，可由 `ReadingEngine.open()` 切回。
- **EPUB**：`EpubBook` 组装 `EpubArchive`、`EpubPackageParser`、`EpubNavigation`、`EpubContentParser`、`EpubCssParser`、`EpubStyleResolver` 和 `EpubImageLoader`。它按 spine 顺序暴露章节，每章解析一个 XHTML；同章并发请求由 `SingleFlight` 合并。
- **排版**：`ReaderChapterLayout` 根据当前字号、行距、宽度、简洁排版开关和搜索高亮生成布局，并调用 `ChineseTypography` 处理显示层的中文避头尾和连续标点挤压；原文坐标不变。TXT 与 EPUB 共用坐标、块和布局模型，但各自解析器不互相调用。
- **生命周期**：`BookLease` 在读取和关闭之间使用同一把互斥锁。`ReadingViewModel` 持有一个租约，搜索和字数统计通过 `withBook()` 复用；一次性路径使用 `use()`，保证关闭等待正在进行的读取。

更细的编码、章节规则、CSS 支持和资源限制见[阅读引擎与格式边界](reading-engine.md)。

### 持久化

- **偏好文件**：`ReaderStores` 组合进度、统计、书签、设置、书架、合集、书籍身份和会话 Store；它们共享同一个 `PreferenceAccess` 锁。`AuxiliaryStores` 另外管理字数统计和书架视图偏好。`ReadingStatisticsStore` 仍是唯一写入与协调入口，只读查询、旧版迁移、备份/恢复转换分别由 `ReadingStatisticsQuery`、`ReadingStatisticsMigration`、`ReadingStatisticsBackupAdapter` 实现，键协议和备份格式不变。
- **仓库**：`CatalogRepository`、`ReadingProgressRepository`、`BookmarkRepository`、`ReadingCollectionRepository`、`ReadingStatsRepository`、`BookImportRepository`、`ShelfPreferencesRepository` 独立成文件；`ShelfBook`/`ReadingProgress` 模型独立。书籍文件操作提供 `*Suspend` 协程入口，页面/ViewModel 不再调用同步书籍接口；同步入口只保留给已确认不在主线程的旧调用方。
- **书籍文件**：`BookFiles` 使用应用专属外部文件目录下的 `books/`。导入、网页上传、蓝牙接收和备份恢复最后都通过 `BookFileCoordinator` 在同一锁下发布，避免同名书被并发覆盖。
- **会话与身份**：`ReaderSessionCoordinator` 把阅读时长写入统计/会话 Store，并在跨日、暂停和销毁时结算；`BookIdentityStore` 把统计身份与展示文件名分开。备份和 ReaderRepository 都能读取这些稳定存储原语。

### 备份

`ReadingBackupManager` 是统一门面，按职责委托给旧版 JSON 协调器、全量导出协调器、全量恢复协调器、校验服务、事务和启动恢复日志。`BackupCategory` 定义五类数据及其 ZIP 路径；`BackupSnapshotCoordinator` 从一次偏好快照和一次书籍扫描建立快照；`FullBackupTransaction` 负责写入、验证和回滚。`BackupWorkflow`（`usecase/`）负责把备份/恢复调用和 Summer Link 发送前检查串起来；`BackupViewModel` 只维护阶段、进度、错误和待确认准备状态。

备份模块允许依赖 `data.preferences` 的稳定存储原语来读写设置、进度、书签、书架和统计，但不应反向依赖 Repository 或 UI，也不直接依赖书籍文件的具体实现。具体规则见[模块依赖](module-dependencies.md)。

### 蓝牙核心与传输

`btcore` 被手表端和 Summer Link 各自以独立进程加载，每个进程持有自己的 `BtEngine` 单例：

- `BtEngine` 聚合扫描、监听、连接状态、任务和监听器；设备发现目录与合并规则在 `BtDeviceDirectory`，自动重连的纯策略在 `BtReconnectPolicy`；
- `LinkManager` / `ConnectionCoordinator` 管理传输通道、候选连接、重连和读线程；
- `HandshakeManager` 进行 `HELLO` 互验、身份可信等级判断和安全会话建立；协议版本统一由 `BtProtocolVersion` 判定，手机端和手表端共用同一套 `btcore` 实现；
- `PeerAuth`、`SecureHandshake`、`SecureSession` 实现长期身份、临时 ECDH、HKDF 和加密帧；
- `FileTransferManager` 组合发送、接收、ACK 窗口、任务存储、文件发布和恢复规则；
- `LinkTransport` 提供 L2CAP、GATT 和经典 RFCOMM 三种字节流适配。

蓝牙协议字段和旧版兼容规则见[Summer Link 与蓝牙](../user-guide/summer-link.md)、[安全模型](../security/security-model.md)和 `docs/bt/protocol.md`。

### Summer Link 手机端

`LinkApplication` 创建进程级 `BtEngine`，把文件接收后的发布动作绑定到 `PhonePublish`。`MainActivity` 把引擎状态和任务暴露给 Compose UI；`LinkService` 承载前台服务；`LinkBackups` 将备份拷贝到应用私有 `link-backups/`，并在有阅读时长时更新最新阅读快照。`ReadingPage` 只读该快照，`LinkBackupArchive` 负责核对 ZIP 的 manifest 和统计字段。

手机端没有 Internet 权限，也不包含对手表主应用的引用；它只通过 `btcore` 和蓝牙协议与手表通信。

## 关键数据流

### 打开一本书

1. 书架选择书籍后，`ReaderHostViewModel` 打开书籍并建立阅读会话。
2. `ReadingViewModel` 通过 `BookLease` 持有 `Book`；`ReadingEngine` 根据扩展名创建 `StreamingTxtBook` 或 `EpubBook`。
3. 当前章节由引擎读取，`ReaderChapterLayout` 负责排版，`ReaderView` 负责滚动、手势和自动滚动。
4. 进度写入 `ReadingProgressStore`；会话和 `ReaderSessionCoordinator` 共同计算时长，按日拆分并持久化。

### 备份

1. `ReadingBackupManager` 先结算当前阅读会话，再取得一次偏好快照和书籍列表。
2. 生成五类数据的 JSON，计算书籍文件 SHA-256，写入临时 ZIP，再重新打开 ZIP 校验 manifest 与每个条目。
3. 用户通过系统文件选择器保存，或写入下载目录回退路径；经 Summer Link 发送时由蓝牙任务读取同一个 ZIP。
4. 恢复时先把文件复制到缓存并校验，再展示计划；用户确认后经过空间预检、事务写入、回读和回滚。

### 传书

1. 发送端准备源文件、计算 SHA-256、持久化任务。
2. 握手完成后，接收端在 OFFER 和可选的手动确认后返回安全偏移。
3. 发送端按窗口发送分块，接收端校验、写入并持久化后回 ACK。
4. 完成后校验整文件 SHA-256，再原子发布到书架或手机下载目录。

## 测试与工具

- `tests/lifecycle`：主机 JVM 测试，覆盖阅读引擎、布局、备份事务、恢复、导入、传书 HTTP 逻辑、状态迁移等。
- `btcore/src/test`：协议帧、连接协调、身份认证、密钥协商、加密帧、任务与恢复策略。
- `phone/src/test`：手机端备份归档解析和文件名策略。
- `tests/androidTest`：`DeviceSmokeRunner`，通过框架 Instrumentation 在 Android 运行时检查存储、偏好、文本/EPUB 打开和基础发布路径；不驱动 UI。
- `tools/`：架构依赖、旧接口、样式/复杂度和 CI 检查；`tools/ci.sh` 还执行 lint、主机测试、AndroidTest 编译和 Release 构建。

自动化测试的实际运行边界和命令见[测试指南](../development/testing-guide.md)。

## 源码入口

- 应用装配：[AppCompositionRoot.kt](../../src/com/dsh/watchreader/app/AppCompositionRoot.kt)
- 阅读引擎：[ReadingEngine.kt](../../src/com/dsh/watchreader/engine/ReadingEngine.kt)、[Book.kt](../../src/com/dsh/watchreader/Book.kt)
- TXT 引擎：[StreamingTxtBook.kt](../../src/com/dsh/watchreader/reading/txt/StreamingTxtBook.kt)、[TxtBook.kt](../../src/com/dsh/watchreader/reading/TxtBook.kt)（旧实现）
- EPUB 引擎：[EpubBook.kt](../../src/com/dsh/watchreader/epub/EpubBook.kt)
- 持久化组：[ReaderStores.kt](../../src/com/dsh/watchreader/data/preferences/ReaderStores.kt)
- 备份门面：[ReadingBackupManager.kt](../../src/com/dsh/watchreader/backup/ReadingBackupManager.kt)
- 蓝牙门面：[BtEngine.kt](../../btcore/src/main/java/com/dsh/srbt/BtEngine.kt)
- 手机端装配：[LinkApplication.kt](../../phone/src/main/java/com/dsh/link/LinkApplication.kt)
- 手机端备份：[LinkBackups.kt](../../phone/src/main/java/com/dsh/link/LinkBackups.kt)
