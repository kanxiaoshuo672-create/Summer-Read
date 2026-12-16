# Summer Read · 夏阅

## 项目介绍

Summer Read 是一个面向 Android 智能手表的本地离线阅读器，内置支持 TXT 与 EPUB。手表端负责书籍解析、排版、阅读、书架、进度、书签、阅读统计、备份和传书；[Summer Link](#summer-link-手机端) 是可选的手机辅助端，用于蓝牙收发书籍、接收手表备份并查看阅读记录。看书本身不依赖手机，也不依赖 Google Play 服务。

项目按 **466×466 圆屏、Android 11（API 30）及以上**的 Wear OS / ColorOS 手表设计，主要调校目标是 OPPO Watch X2。手表端使用 Kotlin/Java，界面按 Material 3 Expressive（M3E）规范以 Canvas 自绘并使用 Material Components 控件；手机端使用 Jetpack Compose。详细适配范围和实际验证情况见[设备兼容性](#设备兼容性)。

阅读数据默认保存在本机，不提供账号、云同步或在线阅读服务；手机与手表之间只在用户操作时通过蓝牙或局域网传书交换数据。

## 注意事项

- **适配目标**：项目只针对 466×466 圆屏、Android 11 及以上的 Wear OS / ColorOS 手表调校，作者使用的设备是 OPPO Watch X2（ColorOS 17）。其他分辨率、方形屏或非目标系统不保证圆屏边缘、DPI、表冠、后台和性能表现，可能需要自行适配。
- **代码来源和测试范围**：项目代码完全由 AI 编写，维护者未逐行审计，介意请勿使用。维护者反馈在 OPPO Watch X2 上做过真机测试，但仓库没有所有功能、所有机型的逐项验收记录；实际覆盖和未验证项见[设备兼容性](#设备兼容性)。
- **格式与功能边界**：只支持 TXT / EPUB，未来不会添加其他电子书格式。封面缩略图暂时不计划加入：手表屏幕较小，维护者尚未确定如何在有限空间内保持符合现有界面的观感。TTS / 听书也不会加入：不能保证 ColorOS 的系统 TTS 行为，而且实用性有限；需要这些能力请自行拉取代码修改。
- **个人维护方式**：这是学生利用课余时间维护的个人项目，不会添加维护者个人不需要的功能，也没有固定的更新节奏。项目目前趋于稳定，后续以问题修复和兼容性维护为主；不保证持续更新。
- **问题与建议**：欢迎在 [Issues](https://github.com/kanxiaoshuo672-create/Summer-Read/issues) 提意见，维护者会先评估可行性和兼容性再决定是否修改。报告 bug 时请说明手表型号、Android 系统版本、问题表现，以及是否能稳定复现。
- **手机网页传书**：使用每次服务启动时生成的本机临时自签 HTTPS 证书，浏览器打开本次页面时需要手动信任；证书只在本次服务存活期间有效，离开传书页即停止服务。详见[安全模型](docs/security/security-model.md)。
- **发布验证**：正式包使用 `assembleStandardRelease` 的 R8 裁剪构建，并通过项目签名脚本和 CI 检查；Host 测试、裁剪和签名构建不等于真机验收。README 不单列“全部验证通过”的分区，设备覆盖和缺口以[设备兼容性](#设备兼容性)和[测试指南](docs/development/testing-guide.md)为准。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [文档总览](docs/README.md) | 当前文档与历史设计、测试报告的边界 |
| [安装指南](docs/user-guide/installation.md) | APK 获取、手表与手机安装、首次启动和导入 |
| [阅读指南](docs/user-guide/reading-guide.md) | 手势、目录、搜索、排版、统计、合集和本地设置 |
| [Summer Link 与蓝牙](docs/user-guide/summer-link.md) | 配对、连接、收发文件、备份接收和排障 |
| [备份与恢复指南](docs/user-guide/backup-guide.md) | 五类数据的导出、恢复、冲突和兼容性 |
| [架构总览](docs/architecture/overview.md) | 运行模块、阅读引擎、持久化和数据流 |
| [模块依赖](docs/architecture/module-dependencies.md) | Gradle 模块、源码分层和实际依赖约束 |
| [构建指南](docs/development/build-guide.md) | JDK/SDK、Gradle 命令、签名、输出和 Windows 说明 |
| [测试指南](docs/development/testing-guide.md) | Host、AndroidTest、静态检查和设备验收边界 |
| [安全模型](docs/security/security-model.md) | 本地数据、蓝牙身份与加密、HTTPS、备份加密和隐私 |
| [CONTRIBUTING.md](CONTRIBUTING.md) | 提交要求、兼容性规则、功能变更和文档维护规范 |
| [CHANGELOG.md](CHANGELOG.md) / [LICENSE](LICENSE) | 版本变更与许可证 |

历史版本实现记录和测试报告保留在 `docs/` 下，描述的是当轮状态；当前行为以上表列出的文档、源码和 Release 构建为准。

## 核心功能

### 阅读

支持整章纵向滚动、惯性拖动、点按上下半屏翻页、表冠和实体按键滚动，以及滚到章节边缘自动切章。轻点正文可按设置翻页，长按打开阅读菜单；菜单提供上一章、下一章、目录、书内搜索、书签入口、自动滚动、字号和表冠灵敏度等操作。自动滚动速度为 20–400 px/s，点底部胶囊开关，滚动时可用表冠调速。排版会处理中文避头尾和连续标点挤压，这些调整只影响显示，不改写保存和搜索使用的原文。

阅读入口支持文件夹递归导入、多选文件、系统分享/打开 Intent、同网 HTTPS 网页上传和 Summer Link 蓝牙传入。搜索不建立全文索引，结果上限 200 条。

### 书架管理

书架以“全部 / 搜索 / 书签 / 统计 / 设置 / 导入”为入口。可以按书名搜索、打开书籍详情、置顶、删除、查看全集字数，也可以查看跨书书签和 7 天阅读记录。删除书籍会删除书籍文件及进度、书签、字数缓存、合集关系和置顶状态；为保留历史记录，既有阅读时长统计不会随书删除。

### TXT 阅读引擎

TXT 按 UTF-8、UTF-8 BOM、UTF-16LE/BE 和 GB18030 的探测结果解码，支持无 BOM 的 UTF-16 采样识别；单文件上限 32 MiB。章节识别支持“第 N 章/节/回/卷/集/部/篇”、序章、楔子、引子、前言、后记、尾声、番外、终章和 `Chapter N` 等标题，识别失败时按固定段回退。

TXT 只处理纯文本，不解析富文本样式。单章超过 2,000,000 字符或 20,000 个内容块时会截断并显示提示，避免在手表上耗尽内存。没有手动指定编码的入口。

### EPUB 阅读引擎

支持 EPUB2 / EPUB3：读取 OPF、spine、NCX / nav 目录、书名与作者，解析标题、粗体、斜体、下划线、缩进、对齐、字号、行距和图片；CSS 支持标签、`id`、`.class`、后代选择器、特异性、`!important`、继承和内联样式。用户行距设置是下限，书籍样式不能把正文压得比用户设置更密；CSS `font-size` 以用户字号为基准缩放，并限制在相对倍率范围内。

一个 spine 项对应一章。同一 XHTML 内的多个锚点只取第一个标题，暂不映射章内 anchor 偏移。CSS 不支持子选择器、伪类、属性选择器、`@media` 内部规则、`padding`、`border`、背景、多栏和复杂盒模型。完整边界见[阅读指南](docs/user-guide/reading-guide.md)。

### 阅读进度与书签

阅读位置、章节标题和最近阅读时间自动保存；切章、退出阅读器、生命周期节点会同步落盘，滚动等高频率操作先写入同一份 SharedPreferences。新版本会先尝试按保存的章节标题在当前位置附近 ±4 章内重定位旧进度，找不到时保留原章节下标。

每本书最多保存 50 个书签（同一章节、偏移相差不超过 20 的位置视为同一书签），可添加当前位置、从菜单或阅读器跳转、长按删除，并在“书签”页集中查看。章节识别规则变化导致章下标变化时，旧书签仍按保存的章节和字符偏移读取，可能无法完全对应新标题。

### 阅读时长统计

阅读会话会按自然日拆分，跨午夜的时间分别记入两天；统计页提供今日、本周、累计时长、七日柱状图和按书时长，记录页可查看每日分钟、估算字数和估算阅读速度。暂停、切后台、退出阅读器和进程恢复都会结算会话；无法结算的日志会隔离，不静默覆盖其他阅读数据。

“估算字/分”由已记录的进度增量和时长估算，不是逐字计时结果。统计使用稳定的书籍身份，删除书籍后历史时长仍保留。

### 合集

支持手动合集，也支持按文件名自动识别同系列分卷；自动归类需要文件名中确实有卷号，或两本书只差扩展名。仅发布标签、作者后缀或“精校”等噪声不同，不会被自动并成一个合集；导入器生成的副本名（如 `书名-1.epub`）也不会被当作不同分卷。

合集内按卷号从小到大排序，读到一卷末尾后可以手动打开下一本；有下一卷时会显示“下一本”并按 3 秒倒计时自动续读（手动翻页不会让下一本突然自动滚动）。合集可以手动移出、解除自动合并或设置为不自动合并。

### 数据备份与恢复

“设置 → 数据备份”提供五类独立数据：书架书籍、阅读时长、书签、阅读进度和设置偏好。支持一次全量备份、任意类别组合的自定义备份，以及按类别恢复；还可以把选中的类别生成 ZIP 后经蓝牙发送到 Summer Link。

备份是带 `manifest.json`、书籍文件和数据 JSON 的 ZIP，默认不加密。恢复会先校验并预览，只修改勾选的类别；同名不同内容的书籍不会被覆盖，而是报告冲突。恢复过程使用临时文件、事务日志、完成校验和回滚，失败时不会把“部分写入”报告成成功。详见[数据备份与恢复](#数据备份与恢复)和[备份指南](docs/user-guide/backup-guide.md)。

### 蓝牙传输

手表端和 Summer Link 共用 `btcore`，支持 BLE L2CAP（安全 / 非安全 PSM）、BLE GATT 和经典 RFCOMM，拨号时按 **BLE L2CAP secure → insecure → GATT → RFCOMM secure → SPP → RFCOMM insecure** 的顺序尝试并自动回退。支持多文件队列、进度、SHA-256 校验和断点续传；单文件上限 256 MiB，手表端再按格式限制 TXT 32 MiB、EPUB 200 MiB。

传输对端身份和链路保护分开判断。支持身份字段的新版本在握手后使用应用层 AES-256-GCM；旧版对端可明文互通，但界面显示“旧版未加密”，不会当作安全连接，也不会自动接收或自动续传。当前没有完成两台设备的端到端真机验收，详见[蓝牙传输与 Summer Link](#蓝牙传输与-summer-link)。

### Summer Link 手机端

Summer Link 可以搜索或监听手表，导入并发送 TXT / EPUB，也可以接收手表传出的书籍并保存到手机的 `下载/SummerRead`。它能接收 Summer Read 备份 ZIP，仅保存最近一份含阅读时长的备份供“记录”页展示今日、本周、累计、每日明细和按书汇总；它不提供把备份恢复回手表的入口。

手机端也可以从文件、文件夹、下载目录或剪贴板导入，剪贴板纯文本会作为 TXT 文件发送。首次接收新设备文件需要用户确认；接受文件会把该设备标记为可信，之后是否自动接收由用户开关决定。

### 个性化设置

手表端提供 5 套主题、系统/黑体/宋体 3 种字体、字号、行距、应用内 DPI、亮度（跟随系统或指定百分比）、震动开关与强度、表冠灵敏度与方向反转、触摸灵敏度、点按翻页、排版净化和纯净阅读。纯净阅读只保留正文，隐藏章节名、侧边进度和时间，但保留自动滚动胶囊。

首次启动显示四页 Canvas 新手引导；之后可在“设置 → 使用引导”重新查看。手机端使用 Compose Material 3 Expressive，跟随系统深浅色。

## 安装与快速开始

正式 APK 从 [GitHub Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 获取。手表端和手机端是独立 APK，文件名分别为 `summerread-<版本>.apk` 和 `summerlink-<版本>.apk`；没有应用商店分发，应用内也没有自动更新。升级时请覆盖安装同一发布系列的 APK，并优先让两端使用同一版本。

### 1. 安装手表端

1. 在 Releases 下载手表端 APK。
2. 能使用 ADB 时，在电脑上执行：

   ```bash
   adb install -r summerread-<版本>.apk
   ```

   也可以把 APK 复制到手表，在支持 APK 安装的文件管理器中打开。部分手表没有文件管理器；这类设备应使用 ADB 或其他系统级安装方式，手机传书功能不能替代 APK 安装。
3. 首次打开后完成系统蓝牙/通知权限授予（涉及传书时），按四页引导了解导入、手势、排版和数据管理。引导可以跳过。

完整步骤、权限和兼容要求见[安装指南](docs/user-guide/installation.md)。

### 2. 安装 Summer Link（可选）

在手机安装 `summerlink-<版本>.apk`，首次打开时授予蓝牙和通知权限。手机端需要 Android 10（API 29）及以上；不需要安装 Google Play 服务。看书本身不需要 Summer Link，只有蓝牙传书和接收备份时才需要它。

### 3. 导入 TXT / EPUB

手表上进入 **书架 → 导入**，可以选择：

- **文件夹导入**：递归扫描文件夹，最多 500 个文件、6 层目录；
- **选择文件（可多选）**：通过系统文件选择器选取 TXT / EPUB；
- **其他文件管理器导入**：兼容把 EPUB 标成 ZIP 或 `application/octet-stream` 的机型；
- **手机传书**：手表和手机连接同一 Wi-Fi，用手机相机扫描手表上的二维码，在浏览器中接受本次自签 TLS 证书后上传；
- **蓝牙传书**：通过 Summer Link 或手表端页面收发，详见下一节。

同名书籍导入时会询问“跳过”或“保留两本（另存副本）”。TXT 上限 32 MiB；通过文件夹/文件选择器导入 EPUB 上限 200 MiB，网页上传 EPUB 上限 50 MiB。文件管理器给 EPUB 的 MIME 类型不准确时，应用仍按扩展名识别。

### 4. 开始阅读

在书架点按书籍后进入阅读页。轻点屏幕下半部翻到下一页、上半部翻到上一页（可在设置关闭）；拖动或旋转表冠滚动，长按正文打开阅读菜单。书到章末会自动进入下一章；合集读到卷末且存在下一卷时会显示自动续读倒计时。

### 5. 手机与手表之间传输

手机打开 Summer Link 的“设备”页，手表打开 **导入 → 蓝牙传书 → 允许连接**，搜索并连接后，手机点“导入并发送书籍”或在手表点“选择书籍发送”。首次连接按界面提示完成系统蓝牙配对。双方都会显示连接状态和应用层安全状态；“旧版未加密”表示当前不是应用层加密连接，见[蓝牙传输与 Summer Link](#蓝牙传输与-summer-link)。

### 6. 备份与恢复

手机与手表不要求同网即可使用本地备份：手表进入 **设置 → 数据备份**，选择“全量备份”或“自定义备份”，勾选类别、预览后保存到系统文件选择器；系统没有文件选择器时会提示保存到下载目录。恢复时选择“从文件恢复”，预览后确认；也可以从“备份到 Summer Link”把选中的类别经蓝牙送到手机。手机端的“记录”页只展示备份中的阅读时长，不能替代备份恢复。

详细步骤、恢复冲突和文件格式见[数据备份与恢复](#数据备份与恢复)。

## 设备兼容性

设备支持情况分为三类。仓库没有可复核的逐项设备验收报告，因此不把同规格设备、维护者个人反馈或“代码能安装”写成“完全适配”。

| 类别 | 设备或条件 | 当前依据与边界 |
| --- | --- | --- |
| 已完成真机测试（维护者反馈） | OPPO Watch X2，ColorOS 17 / Android 11，466×466 圆屏 | 维护者反馈做过真机测试；仓库没有保留逐项设备日志或测试清单，不能把这个反馈扩展成所有功能、所有系统版本均验收通过。 |
| 理论兼容，尚未验证 | 其他 466×466 圆屏、Android 11 及以上 Wear OS / ColorOS 手表；OPPO Watch X3 等相近型号 | 应用只按 466×466 圆屏和 M3E 尺寸调校，不在运行时强制限制分辨率。没有仓库内真机测试记录，实际圆屏边缘、表冠、字体、后台和性能需要自行验证。 |
| 存在已知限制，需要额外适配 | 非 466×466、方形屏、非 Android 设备；只支持经典 RFCOMM、没有 BLE 外设能力或厂商关闭后台传输的设备 | 布局、DPI、圆屏安全区、表冠和传输通道均可能需要修改；部分手表没有 SAF 文件选择器。蓝牙至少需要一条可用通道。 |

维护者反馈的仓库内出处是[这份历史说明](docs/9.3.2-known-issues.md)。该说明同时写明自动化环境当时没有连接设备，因此它不是逐项设备验收报告。

技术要求：

- **手表**：`minSdk 30`（Android 11），`targetSdk 34`；APK 按手表界面设计，虽然清单没有强制声明 `hardware.type.watch`，但不应当作普通手机阅读器使用。
- **手机 Summer Link**：`minSdk 29`（Android 10），`targetSdk 34`；清单要求设备具有蓝牙硬件。电脑端不是目标平台。
- **屏幕**：所有布局按 466×466 圆屏留出安全区；没有运行时的“仅 466×466 可安装”限制，因此其他屏幕能看到界面不等于已适配。
- **蓝牙**：至少需要 BLE L2CAP、BLE GATT 或经典 RFCOMM 之一。经典通道要求设备已系统配对；OPPO Watch X2 的 SDP 记录中没有 SPP，因此该设备的经典 RFCOMM 通道通常不可用，会回退到 BLE。
- **后台**：两端用前台服务承载传输，但部分 ROM 仍会限制后台启动或清理进程。设备重启后不会自动启动传输服务，需要重新打开应用。
- **系统权限**：Android 12 及以上使用附近的设备/蓝牙权限；Android 11 及以下经典蓝牙发现会请求位置权限，搜索没有结果时还要确认系统定位开关已开。详情见[Summer Link 与蓝牙](docs/user-guide/summer-link.md)。

## 数据备份与恢复

入口是手表的 **设置 → 数据备份**。备份是带 `manifest.json` 的 ZIP：五个数据类别彼此独立，`BOOKS` 还会包含 `books/` 下的真实书籍文件，而不是只记录文件名。

| 类别 | 备份内容 |
| --- | --- |
| 书架书籍 `BOOKS` | 真实 `.txt` / `.epub` 文件、书架顺序、置顶、手动合集、自动合并豁免等书架元数据 |
| 阅读时长 `READING_STATS` | 累计、每日、按书时长，以及每日 × 单书明细；时长单位为秒 |
| 书签 `BOOKMARKS` | 每本书的书签、待匹配书签 |
| 阅读进度 `READING_PROGRESS` | 章节、字符偏移、百分比、章节标题、最近阅读时间和待匹配进度 |
| 设置偏好 `SETTINGS` | 字号、行距、主题、DPI、字体、排版净化、纯净阅读、亮度、点按翻页、触感、自动滚动、表冠和触摸灵敏度 |

- **全量或自定义**：全量备份包含五类；自定义备份可任意勾选类别。支持的是“类别级”单项，不支持只备份一本书、一个书签或单日统计。
- **文件格式**：ZIP 的 `manifest.json` 声明 `format: "summer-read-full"`、`formatVersion: 1`、类别、数量、每个条目的路径、大小和 SHA-256；数据在 `data/` 下，书籍在 `books/` 下。旧版阅读数据 JSON（format 1/2）仍可通过“从文件恢复”读取。
- **恢复行为**：先校验 ZIP、路径、条目、大小、压缩比和哈希，再展示预览。只覆盖勾选的类别；未勾选的类别不写入。同名同内容书籍跳过，同名不同内容书籍保留本机文件并报告冲突，不覆盖。
- **故障处理**：恢复前有空间与可写性预检，写入中有临时文件和恢复日志；失败会回滚并在不能确认回滚时明确提示。启动时会恢复未完成的事务；无法自动恢复时保留日志并提示，不会静默继续覆盖。
- **版本兼容**：旧版 JSON format 1 只恢复阅读时长，format 2 同时处理进度；未知的完整备份版本会直接拒绝，不当作空数据。旧版 Summer Link 可能无法接收不含阅读时长的自定义 ZIP，升级两端后再试。
- **重要限制**：备份 ZIP 没有应用层加密，也没有密码、盐或密钥封装；其 SHA-256 只用于完整性校验，不是来源认证。备份到 Summer Link 后，手机只保存并展示阅读时长，不提供恢复到手表或导出界面。完整 ZIP 的本地恢复依赖系统文件选择器；没有 SAF 的手表只能使用网页端的旧版 JSON 恢复路径。蓝牙单文件上限 256 MiB。

完整操作、冲突处理和数据覆盖范围见[备份与恢复指南](docs/user-guide/backup-guide.md)。

## 蓝牙传输与 Summer Link

### 普通用户说明

1. 两端分别安装对应 APK，可先在系统蓝牙设置中配对。手表进入 **导入 → 蓝牙传书**，点“允许连接”；手机打开 Summer Link 的“设备”页，点“允许手表连接”或“搜索附近设备”。
2. 在手机点手表连接，或在手表点“连接手机”后选择手机。首次连接可能触发系统配对，配对完成后再次点按连接。
3. **手机 → 手表**：手机点“导入并发送书籍”，选 TXT / EPUB，手表确认接收。**手表 → 手机**：手表点“选择书籍发送”，选择书架中的书，手机确认接收。
4. 手机接收的书籍保存在 `下载/SummerRead`；手表接收的书籍进入书架，同名文件不覆盖，会使用数字后缀。手机接收 Summer Read 备份后，在“记录”页查看最新一份含阅读时长的数据；备份文件本身保存在 Summer Link 的应用目录。
5. 连接失败时检查：两端蓝牙已打开、已授予附近设备/通知权限、Android 11 及以下定位开关可用、当前页面允许连接、设备已在系统中配对、两端应用是否被系统后台限制；仍失败可点手机设备页的“诊断”重新扫描手表的多通道广播（L2CAP PSM / GATT / RFCOMM），或换一个方向发起连接。

支持的传输文件是 `.txt` / `.epub`，以及文件名以 `SummerRead-` 开头并以 `.zip` 结尾的 Summer Read 备份。普通 ZIP 不会被当作备份接收；手表端只接收 TXT / EPUB，备份 ZIP 的方向是手表 → Summer Link。单次队列最多 32 个文件、单文件上限 256 MiB；手表按 TXT 32 MiB / EPUB 200 MiB 再次限制。传输中断后保留任务，重新连接可从接收端确认的偏移续传；旧版明文连接需要用户手动继续，不会自动续传。当前仓库没有完成“两台真实设备、双向、旧版互通、断线续传”的端到端验收，不能据此宣称所有蓝牙组合都已通过。

Summer Link 的详细操作、接收位置、记录页和排障见[Summer Link 与蓝牙](docs/user-guide/summer-link.md)。

### 开发者技术说明

- **共享协议**：`btcore/` 同时被打包进手表端和 Summer Link，承载 SRBT 帧、消息、连接仲裁、握手、文件传输、任务持久化和安全会话。协议帧版本仍是 1；应用层加密握手后切换为加密帧格式。
- **传输层与回退**：两端都可监听和主动连接。拨号顺序是 BLE L2CAP secure → insecure → BLE GATT → 经典 RFCOMM secure → SPP → insecure；只有已系统配对的设备才尝试经典通道。各通道有各自的连接超时，握手总预算 8 秒，连接阶段有并发候选收敛。
- **文件传输**：16 KiB 默认分块、8 块发送窗口、逐块 CRC32、累计 ACK、完整文件 SHA-256 和接收端安全偏移续传。接收端只在数据落盘后确认；任务按 UUID 持久化，重复的 OFFER 不会无限创建任务。
- **身份认证**：每个安装生成 EC P-256 长期身份密钥，通过签名绑定角色、双方 `deviceId`、随机 nonce 和临时公钥；`deviceId` 是索引，不是凭证。可信设备注册表区分未确认、已信任、已撤销和身份换钥，撤销或换钥在建立安全会话前拒绝。
- **密钥协商与加密**：身份互验后使用临时 EC P-256 ECDH，经 HKDF-SHA256 派生双向 AES-256-GCM 密钥、方向 nonce 前缀和 finish key；握手用 HMAC-SHA256 完成最终确认。握手完成后每帧使用 AES-256-GCM，帧头作为 AAD，序号防重放。任何签名、密钥或 MAC 失败会断开，不会回退明文。
- **旧版与降级边界**：没有身份字段的旧版 `HELLO` 可进入 legacy 明文模式；只带部分字段会拒绝，新版本安全握手失败也不会退回明文。legacy 连接显示“旧版未加密”，不能自动接收、不能被提升为可信设备，也不能自动续传未完成的发送任务。由于身份字段为兼容旧版而可选，主动攻击者仍可能剥离字段造成降级；当前缓解是明确的界面标记和“明文不自动接收”。
- **通道安全**：系统链路加密只保护当前物理链路，不等于对端身份。BLE L2CAP secure / RFCOMM secure 是链路加密，BLE L2CAP insecure / SPP / RFCOMM insecure 是链路明文，BLE GATT 的链路是否加密取决于绑定状态，协议层标记为“未知”；应用层 AES-GCM 与这些等级分开显示。
- **范围边界**：身份私钥保存在应用私有 SharedPreferences，未使用 Android Keystore 硬件封装；没有独立的可信设备管理界面，撤销目前只有内部 API；没有连接内密钥轮换。JVM 测试覆盖握手、会话加密、篡改、重放和通道降级策略，但不能替代真机互操作测试。

协议帧、通道和消息细节见[蓝牙架构记录](docs/bt/protocol.md)；当前安全边界和残余风险见[安全模型](docs/security/security-model.md)。

## 技术架构

工程由一个根项目（Summer Read 手表应用）和两个 Gradle 子模块 `:btcore`、`:phone` 组成：根项目依赖 `:btcore`，`:phone`（Summer Link）也依赖 `:btcore`。主应用内部分为 UI/Activity、ViewModel、Repository/领域模型、备份、数据持久化和阅读引擎；`AppCompositionRoot` 是唯一的进程级装配入口。TXT 与 EPUB 不共用解析器，只共用 `Book`、`Chapter`、`Block`、字符坐标和 `BookLease` 生命周期。

```mermaid
flowchart TB
    subgraph Watch["Summer Read 手表端（src/）"]
        WUi["Activity / Screen / Canvas UI"]
        WApp["AppCompositionRoot / ViewModel"]
        WRepo["Repository / BookLease"]
        WRead["ReadingEngine<br/>TXT / EPUB 解析与排版"]
        WStore["ReaderStores / BookFiles"]
        WBackup["BackupViewModel / 备份模块"]
        WBT["蓝牙 UI / BtService"]
        WUi --> WApp
        WUi --> WRepo
        WApp --> WRepo
        WRepo --> WRead
        WRepo --> WStore
        WBackup --> WStore
        WUi --> WBackup
        WUi --> WBT
    end

    subgraph Shared["共享库（btcore/）"]
        Core["BtEngine / LinkManager<br/>握手、认证、传输"]
    end

    subgraph Phone["Summer Link 手机端（phone/）"]
        PApp["LinkApplication"]
        PUi["Compose UI / MainActivity"]
        PEngine["BtEngine 手机端实例"]
        PStore["PhonePublish / LinkBackups"]
        PRecord["ReadingPage"]
        PApp --> PEngine
        PUi --> PEngine
        PEngine --> PStore
        PUi --> PRecord
        PRecord --> PStore
    end

    subgraph Checks["测试与工具（不参与运行时调用）"]
        Test["tests/ Host 与 AndroidTest"]
        Tools["tools/ 静态检查与 CI"]
    end

    WBT --> Core
    PEngine --> Core
    Core --> Channels["BLE L2CAP / GATT / RFCOMM"]
```

- **手表端**：`src/com/dsh/watchreader/` 包含阅读页、自绘界面、书架、统计、导入、备份和蓝牙页面；`MainActivity` 通过 `ScreenHost` 暴露导航和仓储能力，`AppNavigator` 管理页面与阅读器生命周期。
- **阅读引擎**：`ReadingEngine` 按扩展名选择 `TxtBook` 或 `EpubBook`，再统一通过 `Book` / `Chapter` / `Block` 交给 `ReaderChapterLayout` 和 `ReaderView`。TXT 的编码、章节索引和块读取分层在 `reading/`，EPUB 的容器、OPF、HTML、CSS、导航和图片分层在 `epub/`。
- **持久化**：`ReaderStores` 让进度、统计、书签、设置、书架和合集共用同一把偏好文件锁；`BookFiles` 管理应用专属 `books/` 目录，导入和传书都通过 `BookFileCoordinator` 原子发布。备份模块通过契约读取书籍和偏好，不直接依赖 UI 或 Repository 实现。
- **手机端**：`phone/` 只依赖 `btcore`，没有反向依赖手表端；`LinkApplication` 配置接收后的发布回调，`LinkService` 承载前台传输，`LinkBackups` 保存备份快照。
- **测试**：`tests/lifecycle` 是主机 JVM 测试源码集，`tests/androidTest` 是设备冒烟测试，`tools/` 保存架构、样式、旧接口和 CI 检查；它们不是运行时模块。

完整说明见[架构总览](docs/architecture/overview.md)和[模块依赖](docs/architecture/module-dependencies.md)。

## 开发环境与构建

要求 JDK 17 或更新版本（CI 使用 JDK 17）、Android SDK Platform 36、Build-Tools 35.0.0。项目使用 Gradle Wrapper 8.13；没有 `local.properties` 时可通过 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 指定 SDK。

```bash
# 手表 Debug / Release（Release 为未签名的裁剪包）
./gradlew assembleStandardDebug
./gradlew assembleStandardRelease

# Summer Link Debug / Release
./gradlew :phone:assembleDebug
./gradlew :phone:assembleRelease

# Debug 产物
adb install -r build/outputs/apk/standard/debug/SummerRead-standard-debug.apk
adb install -r phone/build/outputs/apk/debug/phone-debug.apk
```

`./build.sh` 生成并验证已签名的 `summerread-<版本>.apk`，`./build-phone.sh` 生成并验证 `summerlink-<版本>.apk`；它们需要使用本地签名密钥，脚本支持 `DSH_KEYSTORE`、`DSH_STOREPASS`、`DSH_KEYPASS`、`DSH_SIGNING_PASS_FILE` 等环境变量。签名文件、密码不入库，丢失私钥后无法以同一包名继续升级。正式手表包必须保持 Release 的 R8 代码/资源裁剪，不要发布未裁剪包。

Windows 上可用 `gradlew.bat` 完成 Gradle 构建；`build.sh` / `build-phone.sh` 是 Bash 脚本，Windows 下未验证。完整 JDK/SDK 配置、APK 路径、签名方式、构建脚本和 Windows 说明见[构建指南](docs/development/build-guide.md)。

测试命令、Android 设备冒烟测试、静态检查和“JVM 通过不等于真机通过”的边界见[测试指南](docs/development/testing-guide.md)。

## 已知限制

### 设备与后台

- 只为 466×466 圆屏调校。其他分辨率、方形屏、其他 DPI 或非 Android 设备需要自行适配；安装成功不代表可正常阅读。
- 圆屏边缘、表冠方向、字体、后台传输和性能没有对所有目标 ROM 的系统性验证。
- 仓库没有完整的两台真机蓝牙验收；部分厂商 ROM 会限制前台服务、后台启动或长时间传输。
- 设备重启后传输服务不会自动启动；重新打开应用后，持久化的未完成任务才能恢复。

### EPUB 格式

- 一个 spine 项就是一章；整本书塞进单个 XHTML 时首次排版会变慢。
- 同一 XHTML 的多个锚点只取第一个标题，不映射章内 anchor 偏移。
- 不支持子选择器、伪类、属性选择器、`@media` 内部规则、`padding`、`border`、背景、多栏和复杂盒模型；SVG 只提取 `<image>` 引用，不渲染矢量图形。
- 单章超过 2,000,000 字符或 20,000 个块时截断并提示；过深的 XHTML 嵌套会跳过子树。外部 CSS 超过 512 KiB、单章超过 4096 条规则或超过 256 层嵌套时，部分样式或内容会被忽略。

### TXT 格式

- 只有自动编码探测，没有手动指定编码。无 BOM、缺少换行的纯 CJK UTF-16 文件可能被误判为 GB18030；混合编码文件在坏点附近只能显示替换字符。
- 单文件上限 32 MiB，打开时保留整本文本；没有手动编码或按需分段方案。
- 标题必须独占一行，标题长度上限 40 字符；没有“卷 → 章”两级目录。规则变化可能造成旧章节下标偏移，进度只会按章节标题在 ±4 章内重定位，书签不会自动重算章节号。
- 没有全文索引，搜索每次扫描整本可见文本，结果上限 200 条。

### 蓝牙与安全

- 没有完成两台真实设备的双向传输、旧版互通、断线续传和实际加密传输验收；单靠 JVM 测试不能证明这些行为。
- 经典 RFCOMM 在 OPPO Watch X2 上通常不可用，因为其 SDP 没有 SPP；BLE GATT 的速度受 MTU 和连接间隔影响，大文件比 L2CAP 慢，且链路是否加密在协议层无法确认。
- 单次最多 32 个文件、单文件最多 256 MiB；手表端再按 TXT 32 MiB / EPUB 200 MiB 限制。手机只接收 TXT / EPUB 和 `SummerRead-*.zip`，普通 ZIP 不接受；手表端蓝牙只接收 TXT / EPUB，不接收备份 ZIP。
- 身份字段为兼容旧版而可选，主动降级仍可能把连接带入明文模式；当前只通过明确标记、手动确认、禁止自动接收和禁止自动续传来缓解。没有独立的可信设备管理/撤销界面，长期私钥没有硬件 Keystore 保护。
- 文本测试消息和厂商蓝牙栈差异仍需真机确认；传输任务中的蓝牙权限和提示文字可能因系统版本不同而不同。

### 备份与恢复

- 备份 ZIP 不加密；SHA-256 清单用于检测损坏，不是加密或来源认证。
- 只支持类别级选择，不支持单本书、单条书签或单日数据的独立备份。
- 同名不同内容的书籍不覆盖，会保留本机文件并报告冲突；本机独有文件不删除，但恢复书架类别时，置顶、合集和顺序会按备份整体替换，预览可能提示本机书籍的置顶信息丢失。
- 没有系统文件选择器的手表不能从本地选择完整 ZIP；手机浏览器页面只提供旧版 JSON 的导出/恢复，Summer Link 也没有把备份恢复到手表或导出 ZIP 的界面。
- 完整备份格式版本不受支持时会拒绝；旧版 JSON format 1 只恢复时长，format 2 恢复时长和进度。蓝牙接收备份受 256 MiB 单文件限制；超过时需改用本地文件备份。

### 功能范围

- 当前不提供 TTS / 听书、封面缩略图、PDF / MOBI / AZW3、账号、云同步或自动更新；封面缩略图暂时不计划加入，TXT / EPUB 之外的电子书格式不在计划内。具体边界见[注意事项](#注意事项)。
- Summer Link 是传书和备份接收辅助端，不是第二套阅读器，也不会替手表持久保存阅读进度。

## 许可证与致谢

Copyright (C) 2026 Summer Read · 夏阅。项目使用 GNU General Public License v3.0，见 [LICENSE](LICENSE)。第三方组件和依赖保留各自的版权与许可证，不因本项目采用 GPL-3.0 而改变。

- 阅读页弧形标题与贴边排版参考 [137458/WatchReader](https://github.com/137458/WatchReader)，未复用其代码；按几何参数在 Canvas 上重写。
- 视觉规范参考 Material 3 Expressive；手表端界面按该规范自绘，手机端使用 Jetpack Compose 的 Material 3 Expressive API。
- 二维码使用 [ZXing](https://github.com/zxing/zxing) Core（Apache License 2.0）。
- Android 组件使用 AndroidX（Activity、Lifecycle、Compose 等，Apache License 2.0）和 Google Material Components（Apache License 2.0）；语言与协程使用 Kotlin 和 kotlinx.coroutines（Apache License 2.0）。
- 测试依赖包括 JUnit 4（Eclipse Public License 1.0）、org.json（Public Domain）和 kxml2；许可证以上游项目为准。
- Gradle 构建系统：Gradle（Apache License 2.0）。Android SDK 的许可由 Android 官方提供。

任何第三方项目的作者或版权声明不因本仓库的文档重构而更改。
