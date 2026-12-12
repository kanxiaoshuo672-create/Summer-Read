# Summer Read · 夏阅

在 466×466 圆屏手表上读 TXT / EPUB 的原生阅读器，面向 Wear OS 和 ColorOS 手表。使用 Kotlin 和 Java，M3E 界面接入 Google Material Components，应用运行无需 Google Play 服务。

> 本仓库不保留提交历史：早期提交记录比较混乱，因此 `main` 只保存最新代码快照，
> 版本变化以 tag 和 [Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 为准。

## 功能

- 格式：TXT（UTF-8 / UTF-16 / GBK 自动识别）、EPUB2 / EPUB3（标题、加粗斜体、基础 CSS、图片）
- 阅读：整章滚动、拖拽惯性、点上下半屏翻一屏、表冠与按键滚动、到边自动切章
- 搜索：书内搜索章节与正文，点结果跳转并高亮
- 排版：中文避头尾、连续标点挤压
- 自动滚屏：20–400 px/s，点底部胶囊开关，开启后转表冠调速
- 目录跳章、书签、阅读进度自动保存，后台被杀后重新打开直接续读
- 统计：今日 / 本周 / 累计时长与七日柱状，按自然日拆分；双击统计页的书或合集进入阅读记录，可看每一天读了多少分钟、读了多少字和每分钟字数（永久保留，不再只留 14 天），带柱状图/折线图/进度环
- 合集：同名分卷自动合并、或手动把任意几本归入同一合集；统计页和书架都折成一行，时长/卷数相加，点开看分卷；读完一卷可在末章直接进入下一卷，自动滚屏到末尾会倒计时自动续读
- 字数：书籍详情、书架卡片和阅读菜单显示全书字数（满 1 万按「万字」、满 1 亿按「亿字」）
- 导入：文件夹递归选择或多选文件，TXT 上限 32 MiB、EPUB 上限 200 MiB
- 手机传书：二维码 + 一次性令牌的网页，可上传、查看、导出、删除手表上的书
- 蓝牙传书：与独立的 Summer Link 手机端双向传输 TXT / EPUB，同时开 BLE L2CAP（加密 / 不加密）、BLE GATT、经典 RFCOMM 三条通道，手机按 L2CAP → GATT → RFCOMM 自动回退；支持多文件、进度、SHA-256 校验和断点续传；离线，不经过网络
- 蓝牙文本自检：连接后可在手表发送一条测试消息，用于确认双向链路
- Summer Link 手机端使用 Jetpack Compose + Material 3 Expressive（官方
  `androidx.compose.material3`），与手表端自绘 M3E 视觉分开维护；导入书籍支持系统
  文件选择器（多选）、文件夹递归、下载目录、其他文件管理器、剪贴板文字 / 文件，
  以及在别的应用里分享或用 Summer Link 打开 TXT / EPUB
- 数据备份：全量 / 单项 ZIP 备份五大类数据（真实 TXT/EPUB 书籍文件、阅读时长、书签、阅读进度、设置偏好），可按类别恢复且不影响未选类别；书籍按 SHA-256 校验，同名不同内容不覆盖；9.3 起恢复过程有持久化事务日志，进程被杀/恢复失败后会在下次启动检查并安全回滚，恢复前做空间与目录可写性预检；兼容旧版 v1/v2 JSON 备份，保留 CSV 导出
- 外观：M3E 风格、5 套主题、应用内 DPI 240–440、震动强度可调。M3E 的按钮、搜索框及部分进度条直接使用 Material Components for Android；指示开关自绘并以同一套几何同时供设置页和阅读菜单使用，正文排版与圆屏阅读交互使用原生 Canvas。
- 有 bug 请提 issue

## 注意事项

- 本项目代码完全由 AI 编写，我不逐行审计，但已经过真机测试；如有介意请勿使用。
- 对手表适配要求极高：只针对 466×466 圆屏的 Wear OS / ColorOS 手表调校，非目标设备的排版、圆屏边缘、表冠和性能问题不保证适配。
- 未来不会添加 TTS / 听书功能；需要的话请自行拉取代码修改。
- 这是个人项目：不会添加我个人不需要的功能，也不保证持续更新。

## 手表适配与推荐

| 级别 | 设备 / 条件 |
| --- | --- |
| 完全适配 | OPPO Watch X2、OPPO Watch X3 |
| 理论可用 | 其他 466×466 圆屏、Android 11（API 30）及以上的 Wear OS / ColorOS 手表 |
| 需要自行适配 | 其他分辨率、方形屏或非 Android 手表；圆屏边缘、DPI、表冠、后台传书和续航需实测 |

完全适配指项目按这两款手表的 466×466 圆屏、表冠和 ColorOS / Wear OS 交互调校；理论可用仍需在具体设备上验证。

## 蓝牙传书状态

蓝牙传书需要手表端 Summer Read 9.1.1+ 和手机端 Summer Link 1.2+。两端都可以主动
连接、发送和接收；协议与安全偏移规则见 [docs/bt/protocol.md](docs/bt/protocol.md)。

**连接方式**：两端都会一次开齐 BLE L2CAP（secure / insecure PSM）、BLE GATT 和经典
RFCOMM，并在 BLE 广播里带上 6 字节能力位（版本、两个 PSM、通道位）。拨号端按
L2CAP → GATT → RFCOMM 顺序自动尝试，第一条握手成功的通道胜出，界面上会显示当前
正在试的通道和最终使用的通道，不需要手动一个个试。BLE 连接直接使用扫描结果里的
`BluetoothDevice`，保留随机地址类型；经典 RFCOMM 使用系统配对地址。

**GATT 通道**：每个 GATT 写入 / 通知是一个带序号和 CRC32 的小包，检测到丢包或乱序
会主动断开，重连后按接收端 ACK 的偏移断点续传，不会把错位字节拼进书里。GATT 的
吞吐受 MTU 和连接间隔限制，明显低于 L2CAP 与经典 RFCOMM。

**安全**：9.3.0 起增加 EC P-256 设备身份认证与临时 ECDH 协商的 AES-256-GCM
应用层加密，握手后所有帧加密、带序号防重放；旧版对端仍可按明文 legacy 互通，
但不会被标成安全连接，也不能自动接收文件。细节见
[docs/9.3-bluetooth-security.md](docs/9.3-bluetooth-security.md)。
9.3.1 的依赖方向、备份/蓝牙/UI 拆分与回滚方案见
[docs/9.3.1-architecture.md](docs/9.3.1-architecture.md)，未完成项见
[docs/9.3.1-known-issues.md](docs/9.3.1-known-issues.md)。
9.3.2 的 TXT/EPUB 阅读引擎架构、坐标规范与性能数据见
[docs/9.3.2-architecture.md](docs/9.3.2-architecture.md) 和
[docs/9.3.2-engine-report.md](docs/9.3.2-engine-report.md)，测试边界见
[docs/9.3.2-test-report.md](docs/9.3.2-test-report.md)。

**当前状态**：源码、构建和 JVM 单元测试已完成（含广播能力位、GATT 包编解码、帧
CRC、断点策略、身份认证与加密会话等）。**还没有在两台设备上完成端到端双向文件传输验收**：目标手表
OPPO Watch X2（ColorOS 17 / Android 11）的 SDP 只返回 A2DP/HFP 等音频服务，没有
SPP，经典 RFCOMM 在这台手表上很可能不可用，实际会回退到 BLE L2CAP / GATT。
测试条件、未执行项和真机步骤见 [docs/bt/test-report.md](docs/bt/test-report.md)，
兼容性见 [docs/bt/compatibility.md](docs/bt/compatibility.md)。不要把它当作已经通过
真机验收的版本。

## 下载

最新正式包从 [Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 下载。裁剪构建，约 1.6 MB，适用于 Wear OS 和多数 ColorOS 手表；自 8.9.3 起只提供这一种体积最小的构建，不再另发未裁剪的大包。

Summer Link 手机端是单独 APK（`summerlink-1.2.apk`），负责蓝牙设备管理、发送
书籍和接收书籍；手表端阅读器不要求手机端常驻。手机端导入书籍的方式：系统文件
选择器（多选）、文件夹递归导入、下载目录、其他文件管理器、剪贴板（文件 URI 或
纯文字转 TXT），以及从其他应用分享 / 用 Summer Link 打开 TXT、EPUB。

## 构建

需要完整的 JDK 17 或更新版本、Android SDK Platform 36 和 Build-Tools 35.0.0。Gradle Wrapper 会下载 Gradle 和应用依赖。构建脚本依次读取 `DSH_SDK`、`ANDROID_HOME` 和 `ANDROID_SDK_ROOT`，也可在 Gradle 的 `local.properties` 中设置 `sdk.dir`。手机 ARM Linux 环境可以通过 `DSH_AAPT2` 指定兼容的 `aapt2`，该可执行文件需命名为 `aapt2`。

```bash
./gradlew assembleStandardDebug
./build.sh
adb install -r "$(./build.sh --print-apk)"
```

第一条命令构建调试版。单元测试：`./gradlew testStandardDebugUnitTest`；
蓝牙协议库测试：`./gradlew :btcore:testDebugUnitTest`；手机端：`./build-phone.sh`；
Android 仪器冒烟：`./gradlew assembleStandardDebugAndroidTest`，设备上用
`am instrument` 运行 `DeviceSmokeRunner`（当前环境无设备，未执行）。`build.sh` 使用项目原签名生成正式版，需能从 SDK 或 `PATH` 找到 `apksigner`，也可用 `DSH_APKSIGNER` 指定。
正式包开启 R8 代码与资源裁剪、只保留中英语言资源、dex 压缩存储（见 `proguard-rules.pro`），
standard 约 1.6 MiB；签名只输出 v2/v3（minSdk 30），不生成 v1 清单。

签名用 `signing/release.jks`（正式签名，有效期至 2054 年），口令保存在 `signing/release.pass`；
两者都不入库，丢失私钥后无法再以同一包名发布更新。自定义签名用 `DSH_KEYSTORE`、`DSH_STOREPASS` 等变量，详见 `build.sh`。

## 开发约定

- 没有特殊说明时，正式包一律用**裁剪构建**：`assembleStandardRelease` 开启 R8 代码裁剪、
  资源裁剪，只保留中文和英文资源，dex 压缩存储（见 `build.gradle.kts` 的 release
  配置和 `proguard-rules.pro`）。不要发布未裁剪的大包。
- 本仓库**不保留提交记录**：每次发版都把 `main` 重写成一个只含最新代码快照的提交，
  历史以 tag 和 Releases 为准，不逐次累积提交。

## 已知限制

- EPUB 一章对应一个 spine 文件，整本书塞进单个 XHTML 时首次排版很慢
- EPUB 仅支持基础 CSS（缩进、粗斜体、对齐、外边距），不处理 `@media`、浮动与复杂盒模型
- 没有听书 TTS、封面缩略图
- 部分精简手表没有文件选择器，只能用手机传书
- 蓝牙传书虽然同时开三条通道，但每台的系统限制不同：OPPO Watch X2 的 SDP 没有 SPP，
  经典 RFCOMM 大概率不可用，会回退到 BLE L2CAP / GATT；BLE GATT 速度受 MTU 和连接
  间隔限制，传大 EPUB 比 L2CAP 慢。真机兼容性与性能见 `docs/bt/`
- BLE 通道要求两端都支持 BLE 外设 / 中心角色；不开放 BLE 外设的设备和普通蓝牙耳机
  一样无法被发现
- 经典 RFCOMM 通道需要系统配对；BLE L2CAP（insecure）和 GATT 在未配对时也可能连上，
  但手表端仍可能要求允许连接
- 单次最多 32 个文件、单文件上限 256 MiB；手机端支持 TXT / EPUB，其他扩展名会被忽略
- 蓝牙首次连接需要系统配对；设备重启后不会自动启动后台服务，打开应用后恢复未完成任务

## 许可

Copyright (C) 2026 Summer Read · 夏阅

本项目以 GNU General Public License v3.0（GPL-3.0）发布，见 [LICENSE](LICENSE)。

## 致谢

阅读页的弧形标题与贴边排版参考了 [137458/WatchReader](https://github.com/137458/WatchReader)
（Kotlin/Compose，未复用其代码，按几何参数在 Canvas 上重写）。
视觉规范参考 Material 3 Expressive。
