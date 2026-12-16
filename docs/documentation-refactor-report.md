# 文档重构与验收报告

- 日期：2026-12-16
- 范围：README 文档重构与文档体系调整
- 业务代码：未修改

## 1. 交付对象

- 重构后的 [README.md](../README.md)
- 新增开发规范：[CONTRIBUTING.md](../CONTRIBUTING.md)
- 文档总览：[docs/README.md](README.md)
- 用户指南：[安装](user-guide/installation.md)、[阅读](user-guide/reading-guide.md)、[Summer Link 与蓝牙](user-guide/summer-link.md)、[备份与恢复](user-guide/backup-guide.md)
- 架构文档：[总览](architecture/overview.md)、[模块依赖](architecture/module-dependencies.md)
- 开发文档：[构建指南](development/build-guide.md)、[测试指南](development/testing-guide.md)
- 安全文档：[安全模型](security/security-model.md)
- 本报告

`CHANGELOG.md`、`LICENSE` 和既有历史报告未改动；没有新增版本条目，因为本次没有发布新版本。所有新增文档链接均指向当前仓库中存在的文件。

## 2. README 结构调整

README 按以下顺序重写：

1. 项目介绍；
2. 注意事项（适配目标、AI 代码/测试边界、格式与封面/TTS 边界、个人维护、Issue 反馈、网页证书、发布验证）；
3. 当前文档导航；
4. 核心功能（阅读、书架、TXT、EPUB、进度/书签、统计、合集、备份、蓝牙、Summer Link、个性化设置）；
5. 安装与快速开始；
6. 设备兼容性（已完成真机测试、理论兼容、已知限制）；
7. 数据备份与恢复；
8. 蓝牙传输与 Summer Link（普通用户说明 + 开发者技术说明）；
9. 技术架构（含 Mermaid 图）；
10. 开发环境与构建；
11. 已知限制；
12. 许可证与致谢。

README 保留摘要和入口，安装步骤、恢复语义、协议细节、安全边界和测试矩阵拆到对应文档。原有“开发约定”“开发优先级”“架构分区”“设备适配矩阵”等内容不再在 README 重复。独立的“注意事项”分区集中放项目范围、维护方式、反馈方式和验证边界；设备兼容性与已知限制仍保留在各自章节。

## 3. 原 README 内容迁移记录

| 原 README 内容 | 迁移位置 | 处理 |
| --- | --- | --- |
| 开头项目定位、TXT/EPUB、M3E、手机端关系 | README 项目介绍、[架构总览](architecture/overview.md) | 重写为适用范围和模块关系；具体实现见架构文档 |
| GitHub 新推送的“注意事项”新增内容 | README 注意事项 | 合入封面缩略图暂不加入及原因、学生个人维护、无固定更新、Issue 反馈所需信息、欢迎建议等；保留测试和验证的事实边界 |
| 原指向 9.3.2 阅读引擎架构/性能报告和 `docs/bt/` 的链接 | [docs/README.md](README.md) 的“重点历史技术记录” | 保留原技术证据入口，并明确这些是历史版本记录 |
| 当前版本号、Release 大小、Summer Link 文件名版本 | README 安装、Release 说明 | 改为“以 Releases/当前 Gradle 版本为准”，避免 README 随发布立刻过期 |
| 功能列表 | README 核心功能、四篇用户指南 | 按行为、操作入口和限制重写；删除单纯技术名词堆叠 |
| 编码/章节/搜索/性能说明 | [阅读指南](user-guide/reading-guide.md)、[架构总览](architecture/overview.md) | 保留有效信息，区分实现与估算值 |
| TXT/EPUB、记忆/性能说明 | README、阅读指南、模块依赖 | 保留格式、限制和解析器分离关系；不把主机性能当设备性能 |
| 导入、备份、蓝牙、Summer Link 功能 | README、安装/备份/Summer Link 指南 | 详细步骤从摘要中拆出 |
| “功能删除要报备”等开发约定及回归原因 | [CONTRIBUTING.md](../CONTRIBUTING.md) | 迁移并扩成可执行规则；保留导致规则产生的回归背景，删除 README 中的重复段落 |
| 开发优先级 | CONTRIBUTING 开发优先级 | 原文保留 |
| 阅读进度持久化格式、备份/蓝牙字段兼容 | CONTRIBUTING 数据与协议兼容性 | 原文保留并拆成提交前检查项 |
| 不重写 main 历史、正式包必须裁剪 | CONTRIBUTING 发布约定 | 原文保留 |
| 架构分区表 | [架构总览](architecture/overview.md)、[模块依赖](architecture/module-dependencies.md) | 改为实际模块/包关系，不再只给目录职责 |
| 阅读引擎三层说明 | 架构总览 | 保留并补充 `BookLease`、解析器分离和布局关系 |
| 设备适配等级 | README 设备兼容性、安装指南 | 重新分类并标注证据；见第 4、5 节 |
| JDK、SDK、Gradle、ADB 命令 | [构建指南](development/build-guide.md)、README 摘要 | 保留有效命令，核对 Gradle 任务和输出路径 |
| 测试命令 | [测试指南](development/testing-guide.md)、README 链接 | 保留并补充报告路径、设备边界、静态检查 |
| 正式签名说明 | [构建指南](development/build-guide.md) | 保留但不公开密钥/密码；补充脚本行为和 Windows 限制 |
| 蓝牙通道、身份、AES、回退、旧版说明 | README 开发者说明、[Summer Link 与蓝牙](user-guide/summer-link.md)、[安全模型](security/security-model.md) | 保留并核对实现；拆分普通用户与开发说明 |
| 已知限制 | README、阅读/备份/Summer Link 指南 | 保留、分类，增加“未验证”标注 |
| GPL-3.0、WatchReader、Material 3 致谢 | README 许可证与致谢 | 保留；补充 ZXing 和运行时/测试依赖归属 |

## 4. 删除、合并和纠正

### 合并的重复内容

- “Summer Link 是手机辅助端”的功能列表、架构表和蓝牙说明原来重复出现；现在功能段保存用户入口，指南保存操作，架构/安全文档保存实现。
- 构建命令、JDK/SDK 要求、APK 输出位置原先同时散落在 README 和旧文档；现在集中到构建指南，README 只保留常用命令和链接。
- 蓝牙回退顺序、身份认证、密钥协商和旧版兼容原先分散在 README、历史架构报告和协议文档；现在 README 给摘要，用户指南给操作，安全模型给威胁/边界，历史协议文档保留协议细节。
- 设备兼容性中“目标设备”和“理论兼容”原先重复且证据不一致；现在合并为一张表并分别标注。

### 纠正或删除的不实/无依据说法

1. 原 README 把 OPPO Watch X2、X3 都列为“完全适配”。初期仓库只有维护者对 X2 的测试反馈，X3 没有设备结果；维护者后续确认已在 X2 上完成真机测试，当前 README 标为“已完成真机测试”，X3 仍为“理论兼容，尚未验证”。
2. 原 README 的“正式包默认视为已通过 Host 测试与签名构建验证”会让人误以为设备验收已完成；已删除，改为明确区分构建/JVM 与真机。
3. 原 README 的“已经过真机测试”没有限定设备，和仓库中当时未执行的设备项容易混淆；维护者后续确认在 OPPO Watch X2 上完成测试后，当前 README 标出具体设备，并继续区分其他机型与双设备场景。
4. 删除当时会过期的“约 1.6 MB”包体、精确版本号等数字，版本/产物以 Releases 和构建文件为准。
5. 旧的“Summer Link 1.5”具体产物名改成了 `<版本>` 模式；当前源码版本仍可由 `phone/build.gradle.kts` 和 Release 查到。
6. 纠正了“所有 Summer Link 都能接收不含阅读时长的自定义备份”的模糊印象：较早手机端可能拒绝，需更新两端；手机“记录”页只更新含 `READING_STATS` 的备份。
7. 明确“备份到 Summer Link”只是入队后的异步结果，是否送达看传输任务；不写成即时完成。
8. 原 README 的“EPUB 用户字号/行距优先于书籍样式”没有说明 CSS `font-size` 仍会按用户字号缩放；源码实际在 0.6–1.8 倍之间调整，已改为“用户行距是下限、字号是缩放基准”。

### 有意保留的内容

- “TXT / EPUB / 不做 TTS / 不做封面的产品范围”保留在项目介绍和已知限制。
- “项目代码完全由 AI 编写，维护者未逐行审计”保留在项目性质中。
- 正式包使用 R8 裁剪、正式签名不可泄露、丢失私钥无法以同一包名升级等约束保留。
- 历史报告不删除；文档总览明确它们是历史状态，当前行为以新文档和源码为准。

## 5. 与源码核对的功能说明

以下功能按源码核对后写入文档，没有新增源码中不存在的功能：

| 功能/声明 | 核对源码 |
| --- | --- |
| 阅读手势、长按菜单、自动滚动、下一卷倒计时 | `ReaderView.kt`、`ReaderGestureHandler.java`、`ReaderInputController.java`、`ReaderAutoScroll.java`、`ReaderNextPrompt.kt` |
| 中文避头尾、连续标点挤压只影响显示 | `ChineseTypography.kt`、`ReaderChapterLayout.kt` |
| 阅读页菜单与返回书签原点 | `ReaderMenuView.kt`、`ReaderMenuLayout.kt` |
| TXT 编码、章节识别、32 MiB、章节块上限 | `TxtEncoding.kt`、`TxtChapterIndexer.kt`、`TxtChapterRules.kt`、`TxtBlockReader.kt`、`Limits.kt` |
| EPUB2/3、spine、NCX/nav、CSS 限制、图片 | `EpubBook.kt`、`EpubPackageParser.kt`、`EpubNavigation.kt`、`EpubContentParser.kt`、`EpubCssParser.kt`、`EpubStyleResolver.kt`、`EpubImageLoader.kt` |
| 进度、书签、会话和章节标题重定位 | `ReadingProgressStore.kt`、`BookmarkDataStore.kt`、`ReadingViewModel.kt`、`ReadingSessionCoordinator.kt` |
| 统计按日拆分、合集分组、下一本 | `ReadingDays.kt`、`ReadingStatisticsStore.kt`、`SeriesTitle.kt`、`BookGrouping.kt`、`CollectionOrder.kt`、`ReadingStatsView.kt`、`ReadingRecordView.kt` |
| 导入、文件夹递归、同名冲突、文件发布 | `BookImport.kt`、`BookFiles.kt`、`BookFileCoordinator.kt`、`BookImportRepository.kt` |
| 备份五类、ZIP 清单、恢复事务、回滚、冲突 | `BackupCategory.kt`、`BackupSnapshotCoordinator.kt`、`FullBackupExporter.kt`、`FullBackupTransaction.kt`、`RestoreJournalRecovery.kt`、`ReadingBackupManager.kt` |
| 备份文件不加密、含 SHA-256 完整性 | `FullBackupManifestCodec.kt`、`FullBackupExporter.kt`；敏感数据范围见 `BackupSnapshotCoordinator.kt` |
| 蓝牙通道、回退、身份、密钥、AES-GCM、旧版 | `BtConstants.kt`、`LinkTransport.kt`、`HandshakeManager.kt`、`PeerAuth.kt`、`SecureHandshake.kt`、`SecureSession.kt`、`PeerRegistry.kt`、`ReceiveTransferHandler.kt`、`FileTransferManager.kt` |
| 蓝牙状态/跨端传输命令和权限 | `BtPermissions.kt`、`AndroidManifest.xml`、`btcore/src/main/AndroidManifest.xml`、`phone/src/main/AndroidManifest.xml` |
| HTTPS 传书、令牌、自签证书 | `TransferServer.java`、`TransferTls.kt`、`TransferAccessToken.java`、`TransferConnectionHandler.java`、`assets/transfer.html` |
| 手机端导入、接收、备份归档、阅读记录 | `phone/.../MainActivity.kt`、`ComposeUi.kt`、`PhonePublish.kt`、`LinkBackups.kt`、`LinkBackupArchive.kt`、`ReadingPage.kt` |
| 构建模块、JDK/SDK、输出、R8、签名 | `settings.gradle.kts`、`build.gradle.kts`、`phone/build.gradle.kts`、`build.sh`、`build-phone.sh`、`AndroidManifest.xml` |
| 测试与检查入口 | `tests/lifecycle`、`tests/androidTest/DeviceSmokeRunner.java`、`tools/ci.sh`、`tools/check-*.py/sh` |

## 6. 命令验证结果

验证环境使用仓库内的 Gradle Wrapper 8.13、JDK 17、Android SDK Platform 36、Build-Tools 35.0.0；ARM 用户态环境需要的 aapt2 override 已通过本机工具链指定，属于环境配置，不是源码改动。

| 命令/检查 | 结果 |
| --- | --- |
| `./gradlew testStandardDebugUnitTest :btcore:testDebugUnitTest :phone:testDebugUnitTest --offline` | 通过；`--rerun-tasks` 后主模块 538、btcore 102、phone 5，均 0 failures/0 errors/0 skipped |
| `./gradlew lintStandardDebug :btcore:lintDebug :phone:lintDebug --offline` | 通过（使用已有 baseline） |
| `python3 tools/check-architecture.py` | 通过：248 个文件，20 条层间依赖，无违规 |
| `python3 tools/check-style.py` | 通过：260 个文件 |
| `bash tools/check-legacy-facades.sh` | 通过：无生产调用 |
| `./gradlew assembleStandardDebug :phone:assembleDebug` | 通过 |
| `./gradlew assembleStandardDebugAndroidTest assembleStandardRelease :phone:assembleRelease` | 通过 |
| `./build.sh` | 通过；生成 `summerread-9.4.4.apk`，v3 签名验证通过 |
| `./build-phone.sh` | 通过；生成 `summerlink-1.5.apk`，签名验证通过 |
| `bash tools/ci.sh --quick` | 通过（含版本检查、静态检查、lint、主机测试、AndroidTest 编译、Release 构建、空白检查） |
| `./build.sh --print-apk` | 输出 `summerread-9.4.4.apk` |
| `git diff --check` | 通过 |

`adb devices` 当时为空，文档自动化环境没有安装到真实手表或手机，也没有执行设备冒烟 instrumentation；维护者另行确认已在 OPPO Watch X2 上完成真机测试。Windows 原生 PowerShell/cmd 构建未执行；因此构建指南明确标注 Windows 的签名脚本未验证。

## 7. 链接与格式检查

- 对仓库中 65 份 Markdown（README、CONTRIBUTING、`docs/**`）的 124 个内部相对链接和标题锚点做了检查：无失效文件、无失效锚点。
- 复查了 README 项目仓库、Releases、Issues、WatchReader 和 ZXing 外部链接，均返回 HTTP 200。
- 新增文档没有截图、图片、GIF、图片占位符或徽章。
- 新增和重写的文档没有尾随空白；`git diff --check` 通过。历史报告保留原始格式，未修改。
- 原有历史报告未删除，且其本地链接检查通过。
- 新增文档没有使用不存在的 Mermaid 模块或目录关系；架构图按源码调用/依赖关系绘制。

## 8. 尚未验证或无法确认

- 维护者后续确认已在 OPPO Watch X2 上完成真机测试；本文早期“只有反馈”的判断已被这一确认更新。OPPO Watch X3 和其他 Wear OS / ColorOS 型号没有仓库内真机验证；X2 的 SDP 没有 SPP 仍来自既有蓝牙文档记录，本次没有重新在设备上测量。
- 两台真实设备的蓝牙互连、双向 TXT/EPUB、旧版明文互通、实际 AES-GCM 传输、断线续传和后台续传未执行。
- 备份在本机 DocumentsUI/SAF、无 SAF 设备、低存储、强杀恢复、跨设备迁移下的真实行为未执行；只验证了主机逻辑和构建。
- Release/R8 包已完成签名和 APK 验证，但没有安装到设备；不能把它写成“R8 路径已验证”。
- Android 12+ 权限、Android 11 经典蓝牙位置权限、厂商省电与后台限制、屏幕/表冠/圆屏视觉、性能/内存/温度未实测。
- Windows 的 Gradle 构建和签名脚本未执行。
- HTTPS 自签证书手工信任、实际局域网证书警告和各浏览器行为未做设备/浏览器矩阵测试。
- 没有独立安全审计或渗透测试；安全模型中的残余风险不因文档完成而消失。
- 部分第三方依赖许可证只核对了已提供的 POM 元数据或上游归属；README 没有对无法在本地确认的 kxml2 许可证做绝对声明，标明“以上游为准”。

## 9. 是否修改业务代码

**没有修改业务代码。** 提交前 `git status` 中只有 `README.md` 和新增文档/目录；没有修改：

- `src/`、`btcore/`、`phone/` 的生产源码；
- 蓝牙协议、UUID、消息类型、分块/ACK 语义；
- 阅读进度、书签、统计、备份 ZIP/JSON 的持久化格式；
- `build.gradle.kts`、`settings.gradle.kts`、构建脚本或 CI 逻辑；
- 签名文件、签名密码或任何密钥材料；
- 任何测试源码或测试数据。

签名脚本运行只更新了工作区中被忽略的 APK 产物，没有把密钥、密码或 APK 加入版本控制。

## 10. GitHub 新 README 推送合并

本轮开始前，GitHub 的 `origin/main` 已从 `97da127` 前进到 `86037bf`（3 个仅修改 README 的提交）。本地在保留未提交文档改动的前提下，将 `main` 快进到 `86037bf`，再覆盖回重构后的 README；因此当前分支与 GitHub 最新历史一致，本次文档改动基于该基线提交。

新推送的内容已并入：

- 首句“原生阅读器”改为“原生本地阅读器”的语义；当前重构版使用“本地离线阅读器”，并明确阅读数据保存在本机。
- 封面缩略图暂时不计划加入；原因是手表屏幕较小，维护者尚未确定如何在有限空间维持观感。
- 学生课余维护、项目趋于稳定、没有固定更新节奏、仍会尝试修复 bug。
- 欢迎在 Issues 提建议，会评估可行性和兼容性；报告 bug 需提供手表型号、Android 版本、问题表现和稳定性复现信息。
- 网页传书的临时自签证书说明继续保留；发布包验证说明保留为“Host/构建/签名不等于真机验收”的事实边界。

新推送中的“已经过真机测试”在维护者进一步确认 OPPO Watch X2 测试后，已写入 README；“正式包默认视为已通过 Host 测试与签名构建验证”仍拆成构建/签名检查与真机覆盖说明，避免被理解为所有设备都已验证。新推送没有修改业务源码，因此不触发代码构建或测试重跑。

## 11. README 第二轮精简（2026-12-16）

本节记录后续一次精简。第 2 节保留的是第一轮结构，README 的当前结构以本节为准。

### 结构

README 从 360 行缩减到 218 行，按普通用户优先的顺序组织：

1. 项目介绍与当前版本；
2. 文档导航；
3. 注意事项（设备适配范围、Issue 处理范围）；
4. 安装与首次使用（获取、手表安装、Summer Link、首次导入、升级/卸载/备份建议）；
5. 核心功能；
6. 设备兼容性；
7. 数据备份；
8. 蓝牙传输；
9. 技术架构；
10. 构建方法；
11. 已知限制；
12. 项目声明与维护；
13. 许可证与致谢。

### 内容迁移与合并

| 原 README 内容 | 迁移/合并位置 | 处理 |
| --- | --- | --- |
| TXT 编码、章节识别、章节截断；EPUB 容器、CSS、嵌套和图片边界 | [阅读引擎与格式边界](architecture/reading-engine.md)（新增） | 详细实现和阈值拆到独立文档；README 保留功能摘要和已知限制 |
| 备份 ZIP 字段、事务、回滚和格式版本细节 | [备份与恢复指南](user-guide/backup-guide.md) | README 保留五类数据表、关键操作和重要警告；细节链接到指南 |
| 蓝牙回退顺序、身份、密钥协商和旧版兼容开发者说明 | [安全模型](security/security-model.md)、[Summer Link 与蓝牙](user-guide/summer-link.md) 开发者说明、[蓝牙协议](bt/protocol.md) | README 只保留用户操作和一段安全提示；不再重复完整开发说明 |
| 架构 Mermaid 图、模块内部职责和关键数据流 | [架构总览](architecture/overview.md)、[模块依赖](architecture/module-dependencies.md) | README 保留三个模块关系和链接 |
| 第三方运行时/测试依赖及许可证清单 | [第三方依赖与许可证](third-party-licenses.md)（新增） | 许可证归属拆到独立文档；README 保留 GPL-3.0 和致谢 |
| 注意事项中的发布验证、Issue 反馈、维护方式、网页证书 | README「项目声明与维护」「安装与首次使用」、[安全模型](security/security-model.md) | 合并到对应章节；另保留精简的「注意事项」分区，写明设备适配范围与 Issue 处理范围 |
| 设备兼容性、后台限制、双设备蓝牙未验证项 | README「设备兼容性」「已知限制」、[测试指南](development/testing-guide.md) | 保留真机/理论/需适配三类，并集中列出未验证项 |

### 与源码核对后的修正

- Summer Link 接收备份的表述从“仅保存最近一份含阅读时长的备份”改为“保存收到的备份文件，只用最近一份含阅读时长的备份更新记录页”；源码 `LinkBackups.publish` 会按唯一文件名保存每个备份，仅在包含统计时更新 `link-reading.json`。
- 维护者声明从“项目代码完全由 AI 编写，介意请勿使用”调整为客观说明：开发使用 AI 辅助，维护者负责需求设计、代码整合、测试和发布，未对全部代码逐行人工审计。
- 安装章节明确当前源码版本（9.4.4 / 1.5）和 Release 入口，并补充升级、卸载、数据保留与备份建议。
- 注意事项明确维护者只有 OPPO Watch X2 可做真机测试，没有其他设备或额外时间做跨机型适配；不提供其他设备适配支持。Issue 主要处理 X2 / X3 用户反馈和较好的功能建议。
- 远端提交 `4797bfd` 的 AI 辅助声明与“重要数据自行备份”提醒已保留在 README 的「项目声明与维护」。
- 网页传书的临时自签证书警告保留在首次导入流程，完整安全边界链接到安全模型。

### 检查结果

- 对 71 份 Markdown 的 172 个内部链接和标题锚点做了检查，无失效文件、无失效锚点。
- `git diff --check` 通过，README 和新文档没有尾随空白。
- README 与新增文档没有截图、图片、GIF 或图片占位符。
- 本轮未修改业务源码；Git 工作区只包含 `README.md`、文档和本报告。

### 业务代码

**未修改业务代码。** 没有改动 `src/`、`btcore/`、`phone/`、Gradle 构建逻辑、蓝牙协议、数据格式或测试源码。

## 12. 设备兼容性说明优化（2026-12-16）

- 范围：[README](../README.md) 的「设备兼容性」章节；未改业务代码。
- 将原先的“理论兼容，尚未验证”改为“未验证设备（不承诺兼容）”，并明确 OPPO Watch X3 等未验证型号不得视为已适配。
- “已完成真机测试”只保留 OPPO Watch X2；已验证范围限定为 [9.3.2 测试报告](9.3.2-test-report.md) 对应的 9.3.2 阅读引擎改动，并明确当前 9.4.4 后续改动、实际排版/输入、图片内存、后台、Release 安装、双设备蓝牙和备份恢复边界等未逐项记录，不能标记为通过。
- “已知存在适配限制”拆分为“已确认的实现或系统限制”和“尚未验证的风险”，覆盖屏幕布局、文件访问、蓝牙通道、后台重启、权限系统版本，以及多机型、双设备、无 SAF、低存储、强杀恢复、Windows 和 Release 设备记录等未验证项。
- 删除 README“已知限制”中重复的“设备与后台”明细，改为指向设备兼容性章节，避免两处表述不一致。
- 仓库没有保存 X2 的逐项设备日志；9.3.2 报告自身也注明自动化环境没有连接设备，真机结论来自维护者确认。未把该确认扩大为所有功能、所有系统版本或双设备场景。

检查：71 份 Markdown、177 个内部链接和标题锚点，0 个失效；`git diff --check` 通过；README 共 236 行；业务代码零修改。
