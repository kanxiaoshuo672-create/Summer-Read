# Summer Read · 夏阅

## 项目介绍

Summer Read 是一个面向 Android 智能手表的本地离线阅读器，内置 TXT / EPUB 阅读引擎。手表端负责书籍解析、排版、阅读、书架、进度、书签、阅读统计、备份和传书；[Summer Link](docs/user-guide/summer-link.md) 是可选的手机辅助端，用于蓝牙收发书籍、接收手表备份并查看阅读记录。看书本身不依赖手机、网络、账号或 Google Play 服务。

项目按 **466×466 圆屏、Android 11（API 30）及以上**的 Wear OS / ColorOS 手表调校；目前确认完成真机测试的设备是 OPPO Watch X2。手表端使用 Kotlin/Java，界面按 Material 3 Expressive（M3E）规范自绘并使用 Material Components 控件；手机端使用 Jetpack Compose。阅读数据默认保存在本机，不提供账号、云同步或在线阅读服务；设备间的数据移动只在用户操作时通过蓝牙或局域网传书发生。

当前源码版本：手表端 **9.6.1**，Summer Link **1.5**；正式 APK 以 [GitHub Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 为准，版本号也可在 `AndroidManifest.xml` / `phone/build.gradle.kts` 中核对。

**9.5.2 已发布**：[Release 页面](https://github.com/kanxiaoshuo672-create/Summer-Read/releases/tag/9.5.2) · [下载标准 APK](https://github.com/kanxiaoshuo672-create/Summer-Read/releases/download/9.5.2/summerread-9.5.2.apk)（1,883,785 字节，SHA-256 `c2f41f9109e3e3972eef3da99219d1ee36bd5f5c0fbada503b2faae9d1511f83`）。本版把 TXT 长章节按阈值拆成连续分段（「原章节名 第二段」等），设置项「TXT 章节截断」改为「TXT 章节分段」，旧进度和书签保持兼容；Summer Link 1.5 未变化。逐条变更见 [CHANGELOG.md](CHANGELOG.md)。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [安装指南](docs/user-guide/installation.md) | APK 获取、手表与手机安装、首次启动、导入、删除与卸载 |
| [阅读指南](docs/user-guide/reading-guide.md) | 手势、目录、搜索、排版、统计、合集和本地设置 |
| [备份与恢复指南](docs/user-guide/backup-guide.md) | 五类数据、ZIP 格式、恢复事务、冲突和兼容性 |
| [Summer Link 与蓝牙](docs/user-guide/summer-link.md) | 配对、连接、收发文件、备份接收、排障和开发说明 |
| [阅读引擎与格式边界](docs/architecture/reading-engine.md) | TXT/EPUB 编码、章节、CSS、图片和排版实现边界 |
| [架构总览](docs/architecture/overview.md) | 运行模块、阅读引擎、持久化和数据流 |
| [模块依赖](docs/architecture/module-dependencies.md) | Gradle 模块、源码分层和实际依赖约束 |
| [安全模型](docs/security/security-model.md) | 本地数据、蓝牙身份与加密、HTTPS、备份加密和隐私 |
| [构建指南](docs/development/build-guide.md) | JDK/SDK、Gradle 命令、签名、输出和 Windows 说明 |
| [测试指南](docs/development/testing-guide.md) | Host、AndroidTest、静态检查和设备验收边界 |
| [第三方依赖与许可证](docs/third-party-licenses.md) | 运行时、测试和构建依赖及许可证归属 |
| [CONTRIBUTING.md](CONTRIBUTING.md) | 提交要求、兼容性规则、功能变更和文档维护 |
| [CHANGELOG.md](CHANGELOG.md) / [LICENSE](LICENSE) | 版本变更与项目许可证 |

历史版本实现记录和测试报告保留在 `docs/` 下，描述的是当轮状态；当前行为以本表文档、源码和 Release 构建为准。

## 注意事项

- **设备适配范围**：维护者目前只有 OPPO Watch X2 可用于真机测试，没有其他设备，也没有额外时间做跨机型适配，因此**不提供其他设备的适配支持，也不承诺兼容更多机型**。其他设备即使可以安装，也需要使用者自行验证或自行修改；设备支持边界见[设备兼容性](#设备兼容性)。
- **Issue 处理范围**：主要处理 OPPO Watch X2 / X3 用户的 bug 反馈，以及评估较好的功能建议。X3 没有真机测试设备，涉及 X3 的问题可能需要反馈者协助验证；其他机型的问题可能无法复现或确认。提 Issue 时请说明手表型号、Android 系统版本、问题表现和复现条件。

## 内容与版权声明

Summer Read 仅提供本地电子书文件的解析、排版及阅读功能，不提供任何电子书、小说资源的下载、分发或在线获取服务。用户需自行获取并导入 TXT / EPUB 文件，并对所使用内容的来源及版权合法性负责。本项目不存储、托管或主动传播任何电子书资源。

## 安装与首次使用

### 获取安装包

正式 APK 从 [GitHub Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 获取。手表端文件名为 `summerread-<版本>.apk`，Summer Link 为 `summerlink-<版本>.apk`；没有应用商店分发，应用内也没有自动更新。请优先使用同一发布系列的两个包。

### 安装手表端

1. 下载手表端 APK。能使用 ADB 时执行：

   ```bash
   adb install -r summerread-<版本>.apk
   ```

   也可以把 APK 复制到手表，在支持 APK 安装的文件管理器中打开。部分手表没有文件管理器，这类设备需要使用 ADB 或其他系统级安装方式；手机传书不能替代 APK 安装。
2. 首次打开后完成四页 Canvas 新手引导，了解导入、手势、排版和数据管理；引导可以跳过，之后可在 **设置 → 使用引导** 重新查看。涉及传书时，再按界面提示授予蓝牙和通知权限。

阅读本地文件不需要网络；只有手机网页传书需要手表和手机连接同一 Wi-Fi。

### 安装 Summer Link（可选）

在手机安装 `summerlink-<版本>.apk`，首次打开时授予蓝牙和通知权限。Summer Link 需要 Android 10（API 29）及以上，不依赖 Google Play 服务；只有蓝牙传书和接收备份时才需要它，看书本身不需要手机。

### 首次导入书籍

手表进入 **书架 → 导入**，可以使用：

- **文件夹导入**：递归扫描最多 500 个文件、6 层目录；
- **选择文件（可多选）**：通过系统文件选择器选取 TXT / EPUB；
- **其他文件管理器导入**：兼容把 EPUB 标成 ZIP 或 `application/octet-stream` 的机型；
- **手机网页传书**：手表和手机连接同一 Wi-Fi，扫描手表二维码，在浏览器中信任本次自签 HTTPS 证书后上传；证书只在本次服务存活期间有效，离开传书页即停止服务；
- **蓝牙传书**：通过 Summer Link 或手表端页面收发，见[蓝牙传输](#蓝牙传输)。

同名书籍导入时会询问“跳过”或“保留两本（另存副本）”。本地和蓝牙导入上限为 TXT 32 MiB、EPUB 200 MiB，网页上传 EPUB 上限 50 MiB；文件管理器给 EPUB 的 MIME 类型不准确时，应用仍按扩展名识别。操作步骤和权限要求见[安装指南](docs/user-guide/installation.md)。

### 升级、卸载与数据保留

- **升级**：请覆盖安装同一发布系列的 APK，并优先让两端使用同一版本。Android 升级要求签名一致；不要通过卸载旧包来绕过签名不一致。应用内没有自动更新。
- **卸载与清除数据**：Android 会移除应用私有数据和书架文件，阅读进度、书签、统计、设置、蓝牙身份和传输任务也会丢失。应用设置了 `android:allowBackup="false"`，不会自动上传到 Google 云备份；跨安装保留的手工方式是导出的备份文件，或保留原始书籍后重新导入。
- **备份建议**：升级、卸载、恢复出厂设置或送修前，先在 **设置 → 数据备份** 导出全量备份，并保存到个人可访问的存储位置。备份 ZIP 不加密，请不要放在不受设备锁屏保护的位置。

## 核心功能

- **格式与阅读**：支持 TXT 和 EPUB；自动编码探测、章节识别、目录、书内搜索、整章滚动、惯性拖动、点按上下半屏翻页、表冠和实体按键滚动、章节边缘自动切章、阅读菜单、自动滚动、中文避头尾和连续标点挤压。TXT 使用持久化章节索引、规范化正文缓存和按需章节读取，不再把整本正文常驻内存；超过分段字数的长章节会拆成连续的展示章节（如「第二段」），不再丢弃后文；具体边界见[阅读引擎与格式边界](docs/architecture/reading-engine.md)。
- **书架与合集**：按书名搜索、书籍详情、置顶、删除、全书字数、跨书书签；可选择最近阅读、阅读进度、阅读时长或书名拼音排序，也可关闭排序保持默认顺序；支持手动合集和按文件名识别同系列分卷，合集内按卷号排序，读完一卷后可手动或按倒计时进入下一卷。
- **进度、书签与统计**：自动保存阅读位置和最近阅读时间；每本书最多 50 个书签；阅读会话按自然日拆分，统计今日、本周、累计、七日柱状图和按书时长，记录页显示每日分钟、估算字数和估算速度。
- **数据备份**：书架书籍、阅读时长、书签、阅读进度和设置偏好五类数据彼此独立，支持全量备份、自定义备份、按类别恢复，以及把选中的类别经蓝牙发送到 Summer Link。
- **蓝牙与 Summer Link**：手表和 Summer Link 共用 `btcore`，支持 BLE L2CAP、BLE GATT 和经典 RFCOMM，多文件队列、进度、SHA-256 校验和断点续传；手机端可导入文件、文件夹、下载目录或剪贴板。
- **个性化**：5 套主题、系统/黑体/宋体 3 种字体、字号、行距、应用内 DPI、亮度、震动、表冠灵敏度与方向、触摸灵敏度、点按翻页、排版净化、纯净阅读，以及 1,000–8,000 字的 TXT 章节分段阈值（长章自动拆成连续分段）。

## 设备兼容性

本节只说明设备的验证状态，不是官方支持承诺。未列出的设备不默认兼容。

### 已完成真机测试

| 设备 | 系统与屏幕 | 已确认的测试范围 | 未被该记录确认的内容 |
| --- | --- | --- | --- |
| OPPO Watch X2 | ColorOS 17 / Android 11，466×466 圆屏 | 维护者已确认在该设备上完成真机测试。仓库中可核对的具体范围是 [9.3.2 测试报告](docs/9.3.2-test-report.md) 对应的 9.3.2 阅读引擎改动：TXT/EPUB 解析、编码探测、章节识别、书内搜索和 CSS/样式边界；该报告同时说明自动化环境当时没有连接设备，真机结论来自维护者确认。仓库没有保存逐项设备日志。 | 当前 9.6.1 的统计筛选、书架排序方式与分卷修复改动、真机排版帧率、表冠和触摸、图片解码内存、后台和杀进程、Release 包安装、两台真实设备的蓝牙与备份恢复边界等，未逐项记录，不能据此标记为通过。 |

“已完成真机测试”只适用于表中列出的 OPPO Watch X2；其他同规格设备不自动归入此类。

### 未验证设备（不承诺兼容）

其他 Android 手表，包括 OPPO Watch X3 和其他 466×466 圆屏、Android 11 及以上的 Wear OS / ColorOS 手表，均属于未验证设备。

- 从代码条件看，可能满足安装和运行前提的设备为 Android 11（API 30）及以上、466×466 圆屏，并具备至少一条 BLE L2CAP、BLE GATT 或经典 RFCOMM 通道；Summer Link 需要 Android 10（API 29）及以上和蓝牙硬件。
- 满足上述条件只表示“可能可以安装和运行”，不表示圆屏边缘、DPI、表冠、字体、后台、性能或传输已经验证。
- 这些设备尚未经过实际验证；维护者不承诺兼容性、稳定性或性能，也不提供专门的适配支持。OPPO Watch X3 等型号不得视为已适配，需要使用者自行验证或修改。
- 设备验证范围以外的问题可能无法复现或确认；Issue 处理范围见[注意事项](#注意事项)。

### 已知存在适配限制

**已确认的实现或系统限制：**

- **屏幕布局**：界面只按 466×466 圆屏和 M3E 尺寸留安全区；非 466×466、方形屏或其他 DPI 需要额外适配，应用没有运行时的“仅 466×466 可安装”限制。
- **文件访问**：没有 DocumentsUI/SAF 的手表不能从本地选择完整 ZIP 恢复；没有文件管理器的手表安装 APK 只能使用 ADB 或其他系统级方式。
- **蓝牙连接**：至少需要一条可用通道，经典通道还要求系统已配对。OPPO Watch X2 的 SDP 记录中没有 SPP，该设备的经典 RFCOMM 通常不可用，会回退到 BLE；只支持经典通道的设备可能需要额外适配。BLE GATT 的速度受 MTU 和连接间隔影响。
- **后台与重启**：两端由前台服务承载传输，但部分 ROM 会限制后台启动、清理进程或终止长传输；设备重启后传输服务不会自动启动，需要重新打开应用。
- **权限与系统版本**：Android 12 及以上使用附近的设备/蓝牙权限；Android 11 及以下经典蓝牙发现会请求位置权限；Android 13 及以上通知权限被拒绝时，后台进度提醒可能不可见。这些是系统行为，不是应用能绕过的限制。

**尚未验证的风险：**

- 其他 466×466 手表（含 OPPO Watch X3）的圆屏边缘、表冠、字体、后台和性能。
- 两台真实设备之间的双向传输、旧版互通、实际加密传输、断线续传和后台续传。
- 没有 SAF、低存储、强杀恢复、跨设备迁移等场景下的备份行为。
- Android 11/12/13/14 多版本手机、厂商省电策略、Windows 原生签名脚本等。
- Release/R8 包已签名并通过 APK 验证，但没有逐项设备记录；不能把构建或 JVM 测试等同于真机验收。

设备验收项目和检查方法见[测试指南](docs/development/testing-guide.md)。

## 数据备份

入口是手表的 **设置 → 数据备份**。备份是带 `manifest.json` 的 ZIP，五类数据彼此独立：

| 类别 | 备份内容 |
| --- | --- |
| 书架书籍 `BOOKS` | 真实 `.txt` / `.epub` 文件、书架顺序、置顶、手动合集、自动合并豁免等书架元数据 |
| 阅读时长 `READING_STATS` | 累计、每日、按书时长，以及每日 × 单书明细；时长单位为秒 |
| 书签 `BOOKMARKS` | 每本书的书签、待匹配书签 |
| 阅读进度 `READING_PROGRESS` | 章节、字符偏移、百分比、章节标题、最近阅读时间和待匹配进度 |
| 设置偏好 `SETTINGS` | 字号、行距、主题、DPI、字体、排版净化、纯净阅读、亮度、点按翻页、触感、自动滚动、表冠和触摸灵敏度 |

- **全量或自定义**：全量备份包含五类；自定义备份可以任意勾选类别。支持的是“类别级”选择，不支持只备份一本书、一个书签或单日统计。
- **保存与恢复**：选择类别并预览后保存到系统文件选择器；系统没有文件选择器时可能提示保存到下载目录。恢复前会校验格式、路径、大小、哈希和压缩比并展示预览，只覆盖勾选的类别，未勾选类别保持原样；同名同内容书籍跳过，同名不同内容书籍保留本机文件并报告冲突。恢复使用临时文件、事务日志、回读校验和回滚，失败时不会把“部分写入”报告成成功。
- **兼容性**：完整备份格式为 `summer-read-full`、`formatVersion: 1`；旧版 JSON format 1 只恢复阅读时长，format 2 恢复时长和进度；未知的新版本会拒绝，不当空数据恢复。较早的 Summer Link 可能无法接收不含阅读时长的自定义备份，升级两端后再试。
- **发送到 Summer Link**：Summer Link 会保存收到的备份文件，但只更新最近一份包含阅读时长的数据供“记录”页展示；它不提供恢复到手表或导出备份的界面。手表端不接收备份 ZIP，备份方向为手表 → 手机。
- **重要限制**：备份 ZIP 没有应用层加密，也没有密码、盐或密钥封装；`manifest.json` 中的 SHA-256 只用于完整性校验，不是来源认证。完整格式、冲突处理和恢复事务见[备份与恢复指南](docs/user-guide/backup-guide.md)。

## 蓝牙传输

手表和 Summer Link 分别安装后，可先在系统蓝牙设置中配对。手表进入 **导入 → 蓝牙传书**，点“允许连接”；手机打开 Summer Link 的“设备”页，点“允许手表连接”或“搜索附近设备”，任一端都可以发起连接。首次连接按界面提示完成系统配对，配对完成后再次点按连接。

- **手机 → 手表**：手机点“导入并发送书籍”，选择 TXT / EPUB，手表确认接收。手机也可以从文件、文件夹、下载目录或剪贴板导入；剪贴板纯文本会作为 TXT 发送。
- **手表 → 手机**：手表点“选择书籍发送”，选择书架中的书，手机确认接收。手机接收的书籍保存在 `下载/SummerRead`。
- **接收备份**：手表在 **数据备份 → 备份到 Summer Link** 发送，文件会进入蓝牙传输队列；是否送达以传输任务为准。Summer Link 保存备份文件并更新“记录”页中的阅读时长。
- **文件与队列**：支持 `.txt` / `.epub`，手机还可以接收文件名以 `SummerRead-` 开头并以 `.zip` 结尾的备份；普通 ZIP 不会被当作备份接收。单次队列最多 32 个文件、单文件上限 256 MiB，手表端再按 TXT 32 MiB / EPUB 200 MiB 限制。
- **首次接收**：新设备首次发送文件需要用户确认；在应用层加密连接下接受文件会建立信任关系，旧版明文连接不会提升为可信设备。之后是否自动接收由用户开关决定，默认关闭。

**安全提示**：传输对端身份和链路保护分开判断。支持身份字段的新版本在握手后使用应用层 AES-256-GCM；旧版对端可以明文互通，但界面会显示“旧版未加密”，不会当作安全连接，也不会自动接收或自动续传。当前没有完成两台真实设备的端到端验收，安全边界和残余风险见[安全模型](docs/security/security-model.md)，完整操作和排障见[Summer Link 与蓝牙](docs/user-guide/summer-link.md)。

## 技术架构

工程由一个根项目（Summer Read 手表应用）和两个 Gradle 子模块 `:btcore`、`:phone` 组成：根项目依赖 `:btcore`，`:phone`（Summer Link）也依赖 `:btcore`，手机端没有反向依赖手表端。主应用分为 UI/Activity、ViewModel、Repository/领域模型、备份、数据持久化和阅读引擎，`AppCompositionRoot` 是唯一的进程级装配入口。TXT 与 EPUB 不共用解析器，只共用 `Book`、`Chapter`、`Block`、字符坐标和 `BookLease` 生命周期。

```text
Summer Read（手表端，src/） ──┐
Summer Link（手机端，phone/） ─┼──> btcore（共享蓝牙库）
                              └──> 各自 UI、数据持久化和备份模块
```

架构、模块依赖、阅读引擎、蓝牙协议和备份机制分别见[架构总览](docs/architecture/overview.md)、[模块依赖](docs/architecture/module-dependencies.md)、[阅读引擎与格式边界](docs/architecture/reading-engine.md)、[安全模型](docs/security/security-model.md)和[备份与恢复指南](docs/user-guide/backup-guide.md)。蓝牙协议帧和消息定义的参考文档保留在 [docs/bt/protocol.md](docs/bt/protocol.md)。

## 构建方法

要求 JDK 17 或更新版本（CI 使用 JDK 17）、Android SDK Platform 37.2、Build-Tools 37.0.0；项目使用 Gradle Wrapper 9.9.4。没有 `local.properties` 时，可通过 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 指定 SDK。

```bash
# 手表 Debug / Release（Release 为未签名的裁剪包）
./gradlew assembleStandardDebug
./gradlew assembleStandardRelease

# Summer Link Debug / Release
./gradlew :phone:assembleDebug
./gradlew :phone:assembleRelease
```

`./build.sh` 生成并验证已签名的 `summerread-<版本>.apk`，`./build-phone.sh` 生成并验证 `summerlink-<版本>.apk`；两个脚本都需要本地发布签名密钥，支持 `DSH_KEYSTORE`、`DSH_STOREPASS`、`DSH_KEYPASS`、`DSH_SIGNING_PASS_FILE` 等环境变量。签名文件、密码不入库，丢失私钥后无法以同一包名继续升级。正式手表包必须保持 Release 的 R8 代码/资源裁剪，不要发布未裁剪包。

Windows 上可用 `gradlew.bat` 完成 Gradle 构建；`build.sh` / `build-phone.sh` 是 Bash 脚本，Windows 下尚未验证。完整环境配置、APK 输出路径、签名方式和常见错误见[构建指南](docs/development/build-guide.md)；测试命令和验收边界见[测试指南](docs/development/testing-guide.md)。

## 已知限制

### 设备与后台

设备验证状态以及屏幕、文件访问、蓝牙、后台和未验证项见[设备兼容性](#设备兼容性)。

### TXT 与 EPUB

- TXT 单文件上限 32 MiB；打开或重新打开时使用持久化章节索引和规范化正文缓存按需读取，不再把整本正文常驻内存。只有自动编码探测，没有手动指定编码。无 BOM、缺少换行的纯 CJK UTF-16 文件可能被误判为 GB18030；混合编码文件在坏点附近只能显示替换字符。
- TXT 标题必须独占一行，标题长度上限 40 字符；没有“卷 → 章”两级目录。章节识别规则变化可能造成旧章节下标偏移，进度只会按章节标题在 ±4 章内重定位，书签不会自动重算章节号。
- TXT 默认每 8,000 个可见字符拆成一段展示章节，可在设置中调整为 1,000–8,000 字；超过阈值的章节依次显示为「原章节名」「原章节名 第二段」……，整章内容都可以读完。TXT 单段与 EPUB 单章还受 20,000 个块上限约束，EPUB 仍受 2,000,000 字符上限约束；只有底层保护超限时才截断并提示。分段只影响显示，不改写原文件；进度与书签仍按物理章节和整章偏移保存。
- EPUB 一个 spine 项就是一章；整本书塞进单个 XHTML 时首次排版会变慢。同一 XHTML 的多个锚点只取第一个标题，不映射章内 anchor 偏移。
- EPUB CSS 不支持子选择器、伪类、属性选择器、`@media` 内部规则、`padding`、`border`、背景、多栏和复杂盒模型；SVG 只提取 `<image>` 引用，不渲染矢量图形。外部 CSS 超过 512 KiB、单章超过 4096 条规则或超过 256 层嵌套时，部分样式或内容会被忽略。
- 搜索不建立全文索引，每次扫描整本可见文本，结果上限 200 条。TXT 搜索按展示分段逐段扫描，跨分段边界的连续词不会命中。

### 蓝牙与安全

- 没有完成两台真实设备的双向传输、旧版互通、断线续传和实际加密传输验收；单靠 JVM 测试不能证明这些行为。
- 经典 RFCOMM 在 OPPO Watch X2 上通常不可用，因为其 SDP 没有 SPP；BLE GATT 的速度受 MTU 和连接间隔影响，大文件比 L2CAP 慢，且链路是否加密在协议层无法确认。
- 身份字段为兼容旧版而可选，主动降级仍可能把连接带入明文模式；当前只通过明确标记、手动确认、禁止自动接收和禁止自动续传来缓解。没有独立的可信设备管理/撤销界面，长期私钥没有 Android Keystore 硬件保护，也没有连接内密钥轮换。
- 文本测试消息和厂商蓝牙栈差异仍需真机确认；传输任务中的蓝牙权限和提示文字可能因系统版本不同而不同。

### 备份与恢复

- 备份 ZIP 不加密；SHA-256 清单用于检测损坏，不是加密或来源认证。
- 只支持类别级选择，不支持单本书、单条书签或单日数据的独立备份。
- 同名不同内容的书籍不覆盖，会保留本机文件并报告冲突；本机独有文件不删除，但恢复书架类别时，置顶、合集和顺序会按备份整体替换。
- 没有系统文件选择器的手表不能从本地选择完整 ZIP；手机浏览器页面提供阅读数据 JSON/CSV 导出，但只能恢复旧版 JSON，不能恢复完整 ZIP。Summer Link 也没有把备份恢复到手表或导出 ZIP 的界面。
- 完整备份格式版本不受支持时会拒绝；旧版 JSON format 1 只恢复时长，format 2 恢复时长和进度。蓝牙接收备份受 256 MiB 单文件限制。

### 功能范围

- 当前不提供 TTS / 听书、封面缩略图、PDF / MOBI / AZW3、账号、云同步或自动更新；封面缩略图和 TTS 不在当前计划内，TXT / EPUB 之外的电子书格式也不在计划内。
- Summer Link 是传书和备份接收辅助端，不是第二套阅读器，也不会替手表持久保存阅读进度。

## 项目声明与维护

项目在开发和文档整理过程中使用 AI 辅助。维护者负责需求设计、代码整合、测试和发布，但未对全部代码逐行人工审计；测试范围、设备覆盖和未验证项以本文档、[测试指南](docs/development/testing-guide.md)和[设备兼容性](#设备兼容性)为准。使用者应根据自身需求评估风险，并自行做好重要数据备份；对代码审计有要求的用户请自行评估。

这是学生利用课余时间维护的个人项目，不会添加维护者个人不需要的功能，也没有固定的更新节奏；项目目前以稳定性、问题修复和兼容性维护为主。Issue 的处理范围见[注意事项](#注意事项)。

正式包使用 `assembleStandardRelease` 的 R8 裁剪构建，并通过项目签名脚本和 CI 检查；Host 测试、裁剪和签名构建不能代替设备测试。真机测试范围和未覆盖场景见[设备兼容性](#设备兼容性)和[测试指南](docs/development/testing-guide.md)。

## 许可证与致谢

Copyright (C) 2026 Summer Read · 夏阅。项目使用 GNU General Public License v3.0，见 [LICENSE](LICENSE)。第三方组件和依赖保留各自的版权与许可证，不因本项目采用 GPL-3.0 而改变；完整清单见[第三方依赖与许可证](docs/third-party-licenses.md)。

- 阅读页弧形标题与贴边排版参考 [137458/WatchReader](https://github.com/137458/WatchReader)，未复用其代码；按几何参数在 Canvas 上重写。
- 视觉规范参考 Material 3 Expressive；手表端界面按该规范自绘，手机端使用 Jetpack Compose 的 Material 3 Expressive API。
- 二维码使用 ZXing Core；Android 组件、Compose、Kotlin 和测试依赖的许可证归属见上述第三方文档。
