# Summer Read · 夏阅

在 466×466 圆屏手表上读 TXT / EPUB 的原生阅读器，面向 Wear OS 和 ColorOS 手表。
使用 Kotlin 和 Java，M3E 界面接入 Google Material Components，运行无需 Google Play 服务。

当前版本：**9.3.8**（「下一本」按钮改为画布绘制，修复闪烁与点不到）。
阅读引擎的坐标规范、编码/章节/搜索优化与性能数据见
[docs/9.3.2-architecture.md](docs/9.3.2-architecture.md) 和
[docs/9.3.2-engine-report.md](docs/9.3.2-engine-report.md)。

> 提交历史：早期提交记录过于混乱，之前的 `main` 历史不再保留；从 9.3.2 起
> 正常保留提交历史，不再重写 `main`，版本仍以 tag 和 Releases 为准。

## 功能

- TXT：UTF-8 / UTF-8 BOM / GB18030 / UTF-16LE/BE 自动识别，32 MiB 上限
- EPUB2 / EPUB3：OPF、spine、NCX / nav 目录、标题、粗斜体、基础 CSS、图片
- 阅读：整章滚动、惯性拖动、点半屏翻页、表冠/按键滚动、到边自动切章
- 搜索：章节与正文搜索，结果跳转并高亮；阅读进度、书签自动保存
- 排版：中文避头尾、连续标点挤压；EPUB 用户字号/行距优先于书籍样式
- 自动滚屏：20–400 px/s，底部胶囊开关，表冠调速
- 统计：今日 / 本周 / 累计时长与七日柱状，按自然日拆分；可查看每日分钟、字数、速度
- 合集：按卷号或同名自动合并，也可手动归入；合集内按卷号排序，读完一卷自动接下一卷
- 字数：书架、详情和阅读菜单显示全书字数
- 导入/传书：文件夹递归、多选文件；手机网页上传；Summer Link 蓝牙传书
- 备份：全量 / 单项 ZIP，含书籍文件、时长、书签、进度、设置；恢复有事务日志和回滚
- 引导：四页 Canvas 新手引导，每页两张卡片，覆盖导入、阅读手势、排版与数据管理
- 外观：M3E、5 套主题、应用内 DPI、震动强度；手机端为 Compose Material 3

完整变更见 [CHANGELOG.md](CHANGELOG.md)。

## 注意事项

- 本项目代码完全由 AI 编写，我不逐行审计，但已经过真机测试；如有介意请勿使用。
- 对手表适配要求极高：只针对 466×466 圆屏的 Wear OS / ColorOS 手表调校，非目标设备的排版、圆屏边缘、表冠和性能问题不保证适配。（仓库所有者手表为 OPPO Watch X2，系统版本 ColorOS 17）
- 未来不会添加 TTS / 听书功能；需要的话请自行拉取代码修改。（为什么不加？一不确保 ColorOS 有无魔改系统 TTS，二实用性不高）
- 这是个人项目：不会添加我个人不需要的功能，也不保证持续更新。

## 开发约定

### 功能变更要报备

- **删除功能必须报备。** 不管是删掉入口、按钮、开关，还是重构时把功能挪到别处、
  暂时关掉，都要在当次版本的 `CHANGELOG.md` 里单开一条写清楚：删了什么、为什么删、
  有没有替代入口。只写在提交信息里不算数；版本说明里没写，就默认这个功能还在。
- **搬走也要写。** 功能只是换位置（页面、菜单、长按菜单）而不删，同样要在 CHANGELOG
  写明「从哪搬到哪」，并同步更新本 README 的功能列表。
- **重构前先确认没顺手删行为。** 把同步逻辑改成异步、把一段代码拆到新类时，要对照
  旧行为逐条确认可见行为不变；确认不了就先保留，不要默默减少功能。
- **行为变化要有测试兜底。** 删改功能的同时补一条用例；确实没法测的，在 CHANGELOG
  里标注「未覆盖」，不要默认它不会坏。

> 这条约定是 9.3.6 补上的：9.3.4 把「下一卷」查询改成异步以后，自动滚屏到末章末尾
> 偶发不再自动续读，但当时没有在版本说明里报告，直到 9.3.6 才补回来。

### 开发优先级

功能、性能和视觉发生冲突时，严格按以下顺序取舍：

1. **稳定性**：不崩溃、不卡死、不丢阅读进度/书签/数据；异常要能恢复或至少可诊断。
2. **性能**：打开、章节切换、翻页、搜索和内存占用；不能为功能牺牲大文件和低内存场景。
3. **美观**：排版、动画、主题和交互质感，在前两项满足后再打磨。

不接受为了美观牺牲稳定性或明显性能，也不接受为了性能牺牲数据正确性。

- 正式包一律用裁剪构建 `assembleStandardRelease`，不要发布未裁剪大包。
- 从 9.3.2 起保留 `main` 的提交历史，不再每次发版重写；此前历史因过于混乱未保留，版本变化以 tag 和 Releases 为准。
- 阅读进度持久化格式保持 `(chapter, offset, percent)`；改坐标口径必须同时提供旧数据
  兼容方案和回归测试。
- 不修改备份/蓝牙协议字段、UUID、分块/ACK 语义，除非单独升级格式版本。

## 架构分区

| 分区 | 职责 |
| --- | --- |
| `src/` | 手表端：阅读引擎、自绘 M3E、书架、统计、备份、传输 UI |
| `btcore/` | 蓝牙协议、连接与传输核心，手表端与手机端共用 |
| `phone/` | Summer Link 手机端：Compose UI、导入、收发与通知 |
| `tests/`、`tools/` | Host/设备测试、CI、架构依赖检查 |

阅读引擎内部分三层：`TxtBook` / `EpubBook` 各自解析，`ReadingEngine` 统一调度，
`ReaderChapterLayout` / `ReaderView` 共享排版与展示。TXT 与 EPUB 不共用解析器，
只共享 `Book`、`Chapter`、`Block`、字符坐标和 `BookLease` 生命周期。

## 手表适配与推荐

| 级别 | 设备 / 条件 |
| --- | --- |
| 完全适配 | OPPO Watch X2、OPPO Watch X3（仓库所有者使用 X2 / ColorOS 17） |
| 理论可用 | 其他 466×466 圆屏、Android 11（API 30）及以上的 Wear OS / ColorOS 手表 |
| 需要自行适配 | 其他分辨率、方形屏或非 Android 手表；圆屏边缘、DPI、表冠、后台传书和续航需实测 |

## 下载

正式包从 [Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 下载。
只发布 R8 裁剪后的最小构建（约 1.6 MB）。Summer Link 手机端是单独 APK
（`summerlink-1.3.apk`）；手表端阅读不要求手机端常驻。

## 验证

- 9.3.2 功能已在 OPPO Watch X2 手表上通过测试。
- Host：476 个应用测试 + 95 个 btcore 测试通过；Release / R8 / 签名 APK 构建通过。
- 9.3.5 的四页引导、圆屏边界和分页/滚动状态由 Host 测试覆盖；真机圆屏与表冠验收
  未执行（当前环境无 adb 设备），详见 [docs/9.3.5-onboarding.md](docs/9.3.5-onboarding.md)。
- 9.3.6 的合集归类、卷号排序与「下一本」顺序由 Host 测试覆盖（490 应用 + 95 btcore
  全部通过），Release / R8 / 签名 APK 构建通过；真机圆屏验收未执行，详见
  [docs/9.3.6-collection-grouping.md](docs/9.3.6-collection-grouping.md)。
- 9.3.7 的震动修复、同名合集与合集内续读重做由 Host 测试覆盖（491 应用测试通过），
  Release / R8 / 签名 APK 构建通过；震动强度与续读手感仍需真机确认，详见
  [docs/9.3.7-haptics-continuation.md](docs/9.3.7-haptics-continuation.md)。
- 9.3.8 把「下一本」按钮从子 View 改成画布绘制 + 命中测试，修复闪烁和点不到；
  Host 测试与签名构建通过，真机点按仍待确认，详见
  [docs/9.3.8-next-button-fix.md](docs/9.3.8-next-button-fix.md)。
- 自动化环境没有连接设备；仪器冒烟测试 `DeviceSmokeRunner` 已提供，需在手表上执行：
  `./gradlew assembleStandardDebugAndroidTest`，再通过 `am instrument` 运行。
- 阅读引擎的编码、章节、EPUB 兼容性、进度、搜索与 Host 性能数据见
  [docs/9.3.2-test-report.md](docs/9.3.2-test-report.md)。

## 构建

需要 JDK 17+、Android SDK Platform 36、Build-Tools 35.0.0。Gradle Wrapper 会下载
Gradle 和依赖；也可通过 `DSH_SDK` / `ANDROID_HOME` / `ANDROID_SDK_ROOT` 指定 SDK。

```bash
./gradlew assembleStandardDebug
./build.sh
adb install -r "$(./build.sh --print-apk)"
```

测试：

```bash
./gradlew testStandardDebugUnitTest
./gradlew :btcore:testDebugUnitTest
./gradlew assembleStandardDebugAndroidTest
```

`build.sh` 使用 `signing/release.jks` 和 `signing/release.pass` 生成正式包；两者都不入库，
丢失私钥后无法再以同一包名更新。自定义签名用 `DSH_KEYSTORE`、`DSH_STOREPASS` 等变量。
Release 开启 R8 代码/资源裁剪、只保留中英文、dex 压缩存储。

## 蓝牙传书

手表端与 Summer Link 手机端共用 `btcore`，同时开 BLE L2CAP（加密 / 不加密）、BLE GATT
和经典 RFCOMM，按 L2CAP → GATT → RFCOMM 自动回退；支持多文件、进度、SHA-256 和断点续传。
9.3.0 起握手使用 EC P-256 身份认证 + ECDH + AES-256-GCM 应用层加密，旧版可明文互通
但不会标成安全连接。

协议、安全、兼容性与真机步骤见 [docs/bt/](docs/bt/)。当前没有完成两台设备的端到端
双向传输验收；OPPO Watch X2 的 SDP 没有 SPP，经典 RFCOMM 大概率不可用，会回退到
BLE L2CAP / GATT。

## 已知限制

- EPUB 一章对应一个 spine 文件，整本书塞进单个 XHTML 时首次排版较慢
- EPUB CSS 支持 tag/id/class/后代选择器、特异性、`!important`、继承、内联样式，
  以及缩进/粗斜体/对齐/外边距/字号/行高/下划线/`display:none`；不支持子选择器、伪类、
  `@media`、浮动、背景和复杂盒模型
- 同一 XHTML 的多个锚点只取第一个标题，暂不映射章内 anchor 偏移
- 没有 TTS 听书和封面缩略图
- 部分精简手表没有文件选择器，只能用手机传书
- 蓝牙三条通道受系统限制；BLE GATT 速度受 MTU/连接间隔影响，大文件比 L2CAP 慢
- 单次最多 32 个文件、单文件上限 256 MiB；手机端只处理 TXT / EPUB
- 设备重启后不会自动启动后台服务，打开应用后恢复未完成任务

更多边界见 [docs/9.3.2-known-issues.md](docs/9.3.2-known-issues.md)。

## 许可

Copyright (C) 2026 Summer Read · 夏阅。GPL-3.0，见 [LICENSE](LICENSE)。

## 致谢

阅读页弧形标题与贴边排版参考 [137458/WatchReader](https://github.com/137458/WatchReader)
（未复用代码，按几何参数在 Canvas 重写）。视觉规范参考 Material 3 Expressive。
