# Summer Read EPUB 阅读引擎完善报告

日期：2026-12-26

## 基线与范围

- 当前工作区 HEAD 为 `880a491`（AndroidManifest 标记 9.6.6）。9.6.2 标签 `dc74c62` 到 HEAD 之间，任务要求的 `epub/`、`engine/`、`Block.kt`、`Chapter.kt` 没有差异；`ReaderView.kt` / `ReaderCanvasRenderer.java` 只有 9.6.2 之后的小改。本次基于当前 HEAD 增量实现，没有回退到旧快照，以免丢失 9.6.2 后的修复。
- 未修改 TXT 专用解析、布局、编码、缓存逻辑。共享类只增加 EPUB 空数据字段/无副作用分支；TXT 回归子集 98 项通过。
- 以增量接入现有两遍流式 XHTML 解析、`Chapter`/`Block`、布局和 Canvas 渲染链路为原则，没有引入 DOM 全树或 WebView。

## 本次修改的现有文件

| 文件 | 修改说明 |
| --- | --- |
| `src/com/dsh/watchreader/Block.kt` | 新增表格块类型、表格/内嵌 SVG 工厂、字体/间距/white-space/padding/列表/SVG/表格元数据；`copyForLayout()` 保留 EPUB 元数据、不复制运行时布局缓存。 |
| `src/com/dsh/watchreader/Chapter.kt` | 新增链接范围列表和脚注表；继续使用既有 `anchors`。 |
| `src/com/dsh/watchreader/engine/ReadingEngine.kt` | 章节从缓存复制时保留链接/脚注/锚点；EPUB 图片块支持内嵌 SVG 解码；TXT 分支保持原逻辑。 |
| `src/com/dsh/watchreader/engine/ReaderChapterLayout.kt` | 测量表格并计入正文字符坐标；应用字体回退、padding、块级字间距/词间距、列表缩进；增加链接下划线和链接点击命中检测。 |
| `src/com/dsh/watchreader/epub/EpubBook.kt` | 用 spine 路径映射分类正文链接；同章脚注目标识别；持有并释放字体加载器；提供字体 Typeface 与内嵌 SVG 解码入口；章节解析传入章节号。 |
| `src/com/dsh/watchreader/epub/EpubContentParser.kt` | 第一遍收集 CSS `@font-face` 和脚注目标；第二遍解析链接、脚注排除、表格、列表、行内字体/上标、white-space 和内嵌 SVG 捕获；增加单章链接/脚注/内嵌 SVG 上限。 |
| `src/com/dsh/watchreader/epub/EpubCssParser.kt` | 新增 9 个计算样式属性、padding 简写展开、值校验和 `@font-face`/本地字体 URL 解析；非法声明仍局部跳过。 |
| `src/com/dsh/watchreader/epub/EpubStyleResolver.kt` | 定长计算样式槽位从 12 扩到 21，增加新字段的继承/初始值/访问器。实际 `ComputedStyle` 类一直定义在本文件，仓库没有独立的 `ComputedStyle.kt`。 |
| `src/com/dsh/watchreader/epub/EpubPackageParser.kt` | 解析 OPF 唯一标识符、字体资源声明；`encryption.xml` 先解析算法，字体混淆放行、DRM 明确拒绝，不再因存在该文件就拒绝整本书。 |
| `src/com/dsh/watchreader/epub/EpubImageLoader.kt` | `.svg` 资源走 SVG 渲染；内嵌 SVG 使用内容哈希共享有界 LRU 缓存；普通图片解码路径未改。 |
| `src/com/dsh/watchreader/epub/EpubTextCounter.kt` | 全书字符统计跳过脚注目标/脚注容器和 SVG 子树，与章节解析保持一致；仍流式扫描。 |
| `src/com/dsh/watchreader/ui/reader/ReaderCanvasRenderer.java` | Canvas 绘制列表标记、表格表头底色、单元格文本和简单边框。 |
| `src/com/dsh/watchreader/ui/reader/ReaderView.kt` | 点击优先命中链接；HTTP/HTTPS 外部链接经宿主打开，其他 scheme/本地路径拒绝；内部链接异步定位锚点；跨章脚注异步加载后进入脚注页；返回保留原阅读位置。 |
| `CHANGELOG.md` | 增加未发布章节，记录超链接、脚注、CSS、字体、表格、列表和 SVG 功能。 |

## 新增文件

| 文件 | 说明 |
| --- | --- |
| `src/com/dsh/watchreader/epub/EpubLinkSpan.kt` | 链接范围、原始 href、分类、目标章节/锚点、noteref 标记；纯逻辑分类器只允许书内链接和校验后的 http/https。 |
| `src/com/dsh/watchreader/epub/EpubFootnote.kt` | 脚注 id、纯文本内容、内容章节、返回章节/偏移；流式脚注文本收集器。 |
| `src/com/dsh/watchreader/epub/EpubEncryptionParser.kt` | 解析 `META-INF/encryption.xml`，区分 IDPF、Adobe、DRM；实现两种字体前缀解混淆，DRM 不尝试解密。 |
| `src/com/dsh/watchreader/epub/EpubFontLoader.kt` | OPF/`@font-face` 字体注册、TTF/OTF/TTC 加载、WOFF1 转 SFNT、WOFF2 安全回退、Typeface 有界缓存、临时文件清理、字体大小限制。 |
| `src/com/dsh/watchreader/epub/EpubTable.kt` | 表格行列/单元格模型、纯文本基线、行列上限和独立流式表格收集器。 |
| `src/com/dsh/watchreader/engine/EpubTableLayout.kt` | 按当前正文 Paint/视口测量单元格换行、内边距、行高和表格宽度；超过 6 列时逐行降级。 |
| `src/com/dsh/watchreader/epub/EpubSvgRenderer.kt` | 静态 SVG 子集解析和 Canvas 渲染，限制文件/节点/深度/像素，支持 path/基本图形/viewBox/基础样式和 transform；不执行脚本或外部资源。 |
| `src/com/dsh/watchreader/ui/reader/ReaderFootnoteView.kt` | 全屏脚注页面：标题、可滚动脚注文本、返回阅读按钮。 |

## 新增依赖

无。新增实现只使用现有 Android 框架（Canvas、Path、Typeface、XmlPullParser）和 JDK 能力；没有引入 SVG 库、字体转换库或 WebView。

## 测试结果

### Host JVM

- 最终运行：`./gradlew testStandardDebugUnitTest`，**692 项，0 失败，0 跳过**。
- TXT/共享阅读回归子集：`TxtEncodingTest`、`TxtStreamingCoreTest`、`TxtCacheAndFallbackTest`、`TxtChapterTest`、`TxtStreamingRegressionTest`、`ReadingEngineTest` 共 **98 项通过**。
- 本次新增/扩展的测试：
  - `EpubEncryptionTest`：IDPF/Adobe/DRM 算法识别、两种前缀解混淆、DRM 不返回明文。
  - `EpubFontFormatTest`：TTF/OTF 通过、WOFF2 拒绝、WOFF1 重建 SFNT。
  - `EpubLinkResolverTest`：同章锚点、跨章、noteref 脚注、http/https 外部链接、file/javascript/data/mailto/协议相对链接拒绝、无效字符和缺失目标。
  - `EpubCssParserTest`：新属性、padding 简写顺序、非法声明局部降级、`@font-face` 本地/远程源筛选。
  - `EpubStyleResolverTest`：新属性继承/初始值、padding 简写覆盖顺序。
  - `EpubPackageParserTest`：字体混淆放行、字体资源与唯一标识符、真实 DRM 拒绝。
  - `EpubTextCounterTest`：脚注目标排除但保留 noteref 标记、SVG 文本排除。

### EPUB 真机

- **未执行。** 当前环境 `adb devices` 无设备连接；按用户最新要求，最终阶段没有重新编译或安装 APK。
- 已加入 `tests/androidTest/DeviceSmokeRunner.java` 的 `smokeEpubRichContent`，覆盖链接分类、脚注、列表、表格、内嵌/外部 SVG、异常/过大 SVG 降级和普通章节回归；需连接设备后另行运行。

### TXT 回归

- Host JVM 全量通过，TXT 相关 98 项无失败。
- 没有修改 TXT 阅读引擎的解析、布局、渲染、编码、缓存实现；共享 `Block` 的 EPUB 字段对 TXT 为空，不影响阅读行为。

## 已知兼容性限制

1. WOFF2 需要 Brotli 和 WOFF2 表重建，本次不引入未经评估的大型依赖，因此明确回退系统字体；WOFF1 已转换后加载。
2. SVG 只支持静态常见子集：`path`、`rect`、`circle`、`ellipse`、`line`、`polyline`、`polygon`、viewBox、填充/描边/透明度、部分 transform。`text`、`use`、渐变、pattern、clipPath、mask、动画和脚本不执行；外部网络资源不加载。
3. 表格局部的 `rowspan` 数据被保留，但当前渲染按行独立布局；超过 6 列时按源行降级为逐行文本，避免手表宽度下的不可读多列。
4. 表格内不生成正文链接范围；表格中的搜索/书签位置按块粒度近似。
5. 行内元素上的 padding、letter-spacing、word-spacing 未单独排版；块级/继承到块的这些属性会生效。`vertical-align` 支持 super/sub，数值型基线上移/下移安全忽略。`white-space: nowrap` 按普通换行处理，`break-spaces` 按 pre 处理。
6. 字体按 family 缓存一个 Typeface，未按 `@font-face` 的 weight/style 分别选择；粗体/斜体通过系统合成。
7. 脚注识别以 EPUB 语义（noteref、footnote/endnote、role、class）、脚注容器和有 id 的脚注容器项为主；没有语义/class 且不在容器内的任意尾部段落不会被猜成脚注。
8. 脚注页面未纳入进程死亡后的导航页快照；阅读页本身的位置由阅读状态保存恢复。
9. 按要求未实现 Ruby、图片点击放大、彩色字体、WebView 或浏览器内核。

## 内存与性能风险

- 解析仍是两遍流式 XHTML，不建 DOM；新增功能主要增加流式状态和内嵌输出。
- 单章上限：正文链接 4096、脚注 256、每个内嵌 SVG 256 KiB、内嵌 SVG 合计 512 KiB；表格限制 512 行/4096 单元格/64 KiB 文本；SVG 文件 512 KiB、节点 4096、深度 32、输出像素 1M。
- 图片继续使用既有 2 MiB LRU；SVG 输出与普通图片共用缓存和 SingleFlight，关闭书籍时清空。
- 字体源文件上限 4 MiB；Typeface 缓存最多 6 个/4 MiB；临时字体文件在 close 时删除；失败 family 有 32 项上限。
- 共享 `Block` 增加了 EPUB 元数据字段，TXT 块这些字段为 null/0，但会增加少量每块内存占用；未新增 TXT 分支或解析逻辑。若后续在超长 TXT 章节上观察到明显内存回退，可把这些字段收敛到仅 EPUB 使用的旁路对象/子类。
- 首次使用内嵌字体会在排版线程触发 ZIP 读取、解混淆和 Typeface 创建，可能带来一次性延迟；失败后按 family 缓存失败结果，避免重复尝试。
- 表格和内嵌 SVG 的首次布局会增加 Cell `StaticLayout` 或 Bitmap 分配，均受上述上限约束；表格超过手表列数时主动降级以控制布局宽度和绘制成本。
