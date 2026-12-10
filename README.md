# Summer Read · 夏阅

在 466×466 圆屏手表上读 TXT / EPUB 的原生阅读器，面向 Wear OS 和 ColorOS 手表。使用 Kotlin 和 Java，M3E 界面接入 Google Material Components，应用运行无需 Google Play 服务。

‼️此项目完全由AI编写，我不审计代码，如有介意请勿使用该项目‼️

当前版本：**9.0.1**（versionCode 88）。

> 本仓库不保留提交历史：早期提交记录比较混乱，因此 `main` 只保存最新代码快照，
> 版本变化以 tag 和 [Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases) 为准。

## 功能

- 格式：TXT（UTF-8 / UTF-16 / GBK 自动识别）、EPUB2 / EPUB3（标题、加粗斜体、基础 CSS、图片）
- 阅读：整章滚动、拖拽惯性、点上下半屏翻一屏、表冠与按键滚动、到边自动切章
- 搜索：书内搜索章节与正文，点结果跳转并高亮
- 排版：中文避头尾、连续标点挤压
- 自动滚屏：20–400 px/s，点底部胶囊开关，开启后转表冠调速
- 目录跳章、书签、阅读进度自动保存，后台被杀后重新打开直接续读
- 统计：今日 / 本周 / 累计时长与七日柱状，按自然日拆分；双击统计页的书或合集进入阅读记录，可看近 14 天每天读了多少分钟、读了多少字和每分钟字数，带柱状图/折线图/进度环
- 合集：同名分卷自动合并、或手动把任意几本归入同一合集；统计页和书架都折成一行，时长/卷数相加，点开看分卷；读完一卷可在末章直接进入下一卷，自动滚屏到末尾会倒计时自动续读
- 字数：书籍详情、书架卡片和阅读菜单显示全书字数（满 1 万按「万字」、满 1 亿按「亿字」）
- 导入：文件夹递归选择或多选文件，TXT 上限 32 MiB、EPUB 上限 200 MiB
- 手机传书：二维码 + 一次性令牌的网页，可上传、查看、导出、删除手表上的书
- 阅读数据备份：统一导出/恢复阅读进度、每本书与每日时长、每日每书的明细（分钟/字数/速度）、累计时长和最近阅读书籍；兼容旧版备份，保留 CSV 导出
- 外观：M3E 风格、5 套主题、应用内 DPI 240–440、震动强度可调。M3E 的按钮、搜索框及部分进度条直接使用 Material Components for Android；指示开关自绘并以同一套几何同时供设置页和阅读菜单使用，正文排版与圆屏阅读交互使用原生 Canvas。
- 有 bug 请提 issue

## 架构

8.7-B 起，导航与页面重建在 `navigation/`，外部导入在 `import/`，阅读会话在
`reading/ReaderSessionCoordinator`，设置/进度/统计/会话/书签分别由
`data/preferences/` 下的 Store 管理。`MainActivity` 只保留生命周期、输入分发和
系统服务协调。完整依赖图、事务策略和测试说明见
[docs/8.7-B-architecture.md](docs/8.7-B-architecture.md)。

8.8-A 起，书籍资源由 `reading/BookLease` 统一持有：章节读取与关闭串行化，关闭任务
放在进程级清理作用域，ViewModel 销毁不会提前取消必要的资源清理；页面与对话框使用
`lifecycle/LifecycleScope` 管理附着期间的收集；传书服务改为有界线程池、连接上限和
整请求总时限。审计结论、并发参数和测试结果见
[docs/8.8-A-stability.md](docs/8.8-A-stability.md)。

8.8-B 继续做渐进拆分：上传体解析移到 `TransferUploadBody`，EPUB 目录解析移到
`epub/EpubNavigation`，书架/设置页的纯几何分别移到 `ui/library/LibraryLayout` 与
`ui/settings/SettingsCardLayout`；HTTP 解析、上传边界、关闭失败兜底和备份回滚提示同步
收紧。`Prefs` 仅保留为兼容门面。架构见
[docs/8.8-B-architecture.md](docs/8.8-B-architecture.md)，稳定性与测试见
[docs/8.8-B-stability.md](docs/8.8-B-stability.md) 和
[docs/8.8-B-test-report.md](docs/8.8-B-test-report.md)，数据兼容见
[docs/8.8-B-compatibility.md](docs/8.8-B-compatibility.md)。

8.9 把传书拆为 Session/Token/Connection/Router/File/Upload/Stats 处理器，阅读页拆出
Geometry/State/ChromeRenderer/GestureHandler，EPUB 拆出 Package/Dom/Style/Content/
Image/Text 模块，书架与设置各自拆出 Renderer/TouchController；阅读数据移除旧的直写
接口，备份文件 I/O 与指纹独立。架构、重构、测试、兼容与设备验证见
[docs/8.9-architecture.md](docs/8.9-architecture.md) 等 8.9 文档。

8.9.1 修复圆屏设置页的 Material 子控件在整页重建后消失、点一次才恢复的问题，并避免
点按开关时整页重建。8.9.2 给设置页开关加上 M3E 状态图标：选中显示勾、未选中显示叉，
图标取轨道色形成镂空效果，并随开关动画同步换色。8.9.5 修复读完整本仍显示 99%：
末章滚到底即记为 100%，重新打开仍停在全书末尾。8.9.6 把阅读菜单的自动滚动开关换成
与设置页同一个 M3E 指示开关。8.9.7 给阅读统计加入自动/手动合集，分卷时长不再被拆散，
合集随阅读数据备份一起恢复。8.9.8 把合集带进书架：合集头显示卷数和已读本数，
点开分卷、长按进详情；合集行可整组置顶或就地解散，搜索时自动拍平。8.9.9 加入合集内续读：
末章末尾的 M3E「下一本」按钮可直接进入下一卷，自动滚屏到末尾时 3 秒倒计时自动切换。
9.0 汇总 8.9.10 的全部更新并作为新的正式版发布：设置页和阅读菜单的开关统一为同一个
自绘 M3E 开关（52×44 布局、完整胶囊轨道，阅读菜单不再缩放和贴边）；合集进度收紧为
只有读到 100% 才算读完一卷、合集总进度取各卷进度平均值；阅读统计新增每天每本书的
时长与进度明细，双击书籍/合集进入阅读记录页，可看近 14 天分钟柱状图、每分钟字数
折线图和完成度进度环。9.0 同时包含 8.9.10 合并进来的省电与落盘改动。
9.0.1 把阅读记录页的每日每书明细纳入 JSON 备份/恢复，旧版备份和旧版 App 仍可互相读取。
注意：旧数据只能补上从 9.0 开始的新增进度，升级前的字数速度无法回溯。

## 下载

正式包发布在 [Releases](https://github.com/kanxiaoshuo672-create/Summer-Read/releases)：

- `summerread-9.0.1.apk`：裁剪构建，约 1.6 MB，适用于 Wear OS 和多数 ColorOS 手表。
  自 8.9.3 起正式包只提供这一种体积最小的构建，不再另发未裁剪的大包。

## 构建

需要完整的 JDK 17 或更新版本、Android SDK Platform 36 和 Build-Tools 35.0.0。Gradle Wrapper 会下载 Gradle 和应用依赖。构建脚本依次读取 `DSH_SDK`、`ANDROID_HOME` 和 `ANDROID_SDK_ROOT`，也可在 Gradle 的 `local.properties` 中设置 `sdk.dir`。手机 ARM Linux 环境可以通过 `DSH_AAPT2` 指定兼容的 `aapt2`，该可执行文件需命名为 `aapt2`。

```bash
./gradlew assembleStandardDebug
./build.sh
adb install -r "$(./build.sh --print-apk)"
```

第一条命令构建调试版。单元测试：`./gradlew testStandardDebugUnitTest`（9.0.1 基线 291 项）；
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

## 许可

Copyright (C) 2026 Summer Read · 夏阅

本项目以 GNU General Public License v3.0（GPL-3.0）发布，见 [LICENSE](LICENSE)。

## 致谢

阅读页的弧形标题与贴边排版参考了 [137458/WatchReader](https://github.com/137458/WatchReader)
（Kotlin/Compose，未复用其代码，按几何参数在 Canvas 上重写）。
视觉规范参考 Material 3 Expressive。
