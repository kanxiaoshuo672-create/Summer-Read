# 阅读引擎与格式边界

本文记录当前 TXT / EPUB 解析、排版和格式限制的实现边界。用户操作见[阅读指南](../user-guide/reading-guide.md)，模块关系见[架构总览](overview.md)，与源码无关的安装和备份说明见对应用户指南。

## 入口和统一模型

`ReadingEngine` 按扩展名选择流式 `StreamingTxtBook` 或 `EpubBook`，两者实现同一套 `Book` 接口；旧 `TxtBook` 仍保留在源码和测试中用于新旧对照，不是当前 TXT 生产入口。`Chapter` 保存标题、字符数、权重、块列表和章节级错误；`Block` 表示正文、标题、图片、分隔线、章节导航卡片、全书结束和错误提示。TXT 与 EPUB 不共用解析器，只共用 `Book`、`Chapter`、`Block`、字符坐标和 `BookLease` 生命周期。

`BookLease` 让读取和关闭使用同一把互斥锁。阅读页持有一个租约，搜索和字数统计通过同一租约复用当前书；一次性路径使用 `use()`，关闭会等待正在进行的读取结束，避免在排版或搜索过程中释放底层资源。

`Book` 的展示章节数/标题与读取入口可以多于物理章节（TXT 长章分段）；`canonicalChapterCount`、`canonicalChapterTitle`、`canonicalChapterChars` 和 `toCanonicalPosition` / `toDisplayPosition` 负责在展示坐标与规范坐标之间换算。EPUB 的默认实现一一对应。

## TXT

### 编码和加载

- 支持 UTF-8、UTF-8 BOM、UTF-16LE、UTF-16BE 和 GB18030 的探测结果；没有手动指定编码的入口。
- 无 BOM 的 UTF-16 通过文件头部采样和 NUL 结构判断；UTF-8 会做全文合法性扫描，少量坏字节保留为替换字符，其余情况回退 GB18030。
- 单文件上限 32 MiB。打开时流式解码为“无 BOM、UTF-8、只含 LF”的规范化正文缓存，并在同一遍扫描中建立章节索引；不再把整本 TXT 解码成常驻 `String`。
- 解码使用 `CharsetDecoder` 的跨块状态，不会在 UTF-8 多字节字符、UTF-16 代理对或换行符边界处错误截断；CRLF、CR、LF 统一为 LF，可见文本与旧实现一致。
- 规范化正文与索引保存在书籍目录的隐藏 `.summer-read-txt/` 下，索引带格式版本、源文件身份与 CRC；源文件大小、时间、inode/ctime 或采样内容变化时，在下次打开时自动重建。章节识别规则变化时通过提升索引版本让旧索引失效并在下次打开时重建。`BookDeletionCleanup` 的删除路径会同步清理旁路缓存。
- 这不是任意编码检测器：没有 BOM、缺少 NUL 结构线索的纯 CJK UTF-16，或混合编码文件，可能被误判或在坏点处显示替换字符。

### 章节索引与按需读取

章节标题按行识别，要求标题独占一行，长度不超过 40 字符。支持“第 N 章 / 节 / 回 / 卷 / 集 / 部 / 篇 / 话 / 話 / 册 / 冊”、带空格的“第 1 章”、全角/中文/大写数字、`卷一` / `卷之一`、序章、序言、楔子、引子、前言、自序、后记、尾声、番外、终章、特别篇、外传，以及 `Chapter` / `Ch.` / `Part` / `Volume` / `Episode`（数字或罗马数字）和 `Prologue` / `Epilogue` 等英文标题；卷和章写在同一行时按一行标题处理。标题候选只保留一行前 40 个字符，不会为了识别标题把超长行整行读入内存。

标题可以包含常见中文标点（如 `、`、`，`、`！`、`？` 和括号），不再仅因标点直接判为正文。索引器仍会过滤缩进的“第X节……”课堂节次、“第X回合”、“第一章节”以及“第一章讲述了……”这类叙述开头；标题长度、首字和缩进继续参与判断。识别不到标题时按固定段回退，并避免把 UTF-16 代理对切在两章中间。索引按顺序记录标题、字节范围、UTF-16 字符范围、源字符范围和可见字数；64K 字符检查点支持章节内任意字符偏移分块读取。

TXT 索引同时记录卷层级：`第N卷`、`卷N` 等卷标题会标记为卷候选，后续章节继承所属卷序号。卷标题本身仍作为一条可读章节保留在章节序列里，因此卷首内容、上一章/下一章、进度和搜索都不会丢失。“第X卷毕 / 后记 / 结束”等卷末说明不会新建卷分组，会留在上一卷；其余候选卷标题如果与下一卷之间没有普通章节，也会降级为普通章节，避免空卷和错误分组。`Book` 通过 `isVolumeHeader`、`chapterVolumeIndex` 和 `volumeCount` 暴露这层信息。

章节读取只打开索引给出的字节区间，不会从文件开头重复扫描；TXT 默认每 8,000 个可见字符拆成一段展示章节，设置页可在 1,000–8,000 字间调整，修改后清除旧阈值缓存和段起点表并触发当前章节重排。第一个分段保留原标题，后续段追加“第二段/第三段……”；分段只改变展示，不修改物理索引。底层仍保留 2,000,000 字符与 20,000 个 Block 保护，但单段读取不再把用户阈值当作错误。有界 LRU 默认最多 3 章、单章约 720 KiB、总量约 2 MiB，当前阅读章节不参与淘汰，章节超限时不缓存；相邻章节由单线程后台预加载。同一章节的并发请求合并为一次读取，搜索不会触发当前章节/预加载提示。

阅读位置和书签持久化的是物理章节下标与整章可见偏移（规范坐标），TOC、上一章/下一章、阅读菜单和搜索使用展示分段下标。阈值变化时，`ReaderView` 先按旧阈值把当前偏移换算为规范坐标，再按新阈值映射到对应分段，同时换算书签返回位置。

TXT 目录支持“卷 → 章”两级结构，但数据层仍以章节为阅读单元：卷标题是保留在章节序列和 `chapterCount` 中的分组章节，后续章节通过卷序号归属。目录中卷标题行使用独立样式和折叠箭头；点标题跳到卷首，点箭头折叠或展开该卷章节。折叠只影响目录展示和目录内快滑的候选行，不影响正文阅读、上一章/下一章、进度、书签和搜索。候选卷标题没有普通章节时会降级为普通章节。展示目录仍会列出当前阈值拆出的分段：第一段保留物理章节标题，后续段追加“第N段”；卷标题所在章节被分段时，第一段作为卷标题行，后续段继续作为章节行显示。章节识别规则变化会影响物理章节下标；阅读进度按规范章节标题在当前位置附近 ±4 章内尝试重定位，书签按规范章节和整章偏移读取，不随分段阈值变化重新编号。

### 内容与搜索

TXT 超过用户分段阈值（默认 8,000，范围 1,000–8,000）的章节会拆成连续分段，整章内容可继续阅读，不再以“已截断”结束；EPUB 单章超过 2,000,000 字符或两者超过 20,000 个内容块时截断，并在章节末尾给出提示。搜索不建立全文索引，每次通过 `Book.chapter()` 扫描当前书的可见文本，结果上限 200 条，TXT 按展示分段逐段扫描（跨分段边界的连续词不会命中）；搜索和排版使用同一套 UTF-16 字符坐标。`StreamingTxtBook` 直接把 `charCount` 存在索引中，不再为了字数统计重新扫描全文。

## EPUB

### 容器、目录和章节

支持 EPUB2 / EPUB3，读取 OPF、spine、NCX / nav 目录、书名和作者。一个 spine 项对应一章；同一 XHTML 内的多个锚点只取第一个标题，暂不映射章内 anchor 偏移。

`EpubBook` 组合 `EpubArchive`、`EpubPackageParser`、`EpubNavigation`、`EpubContentParser`、`EpubCssParser`、`EpubStyleResolver` 和 `EpubImageLoader`。章节按需解析，同一章的并发读取由 `SingleFlight` 合并。整本书塞进单个 XHTML 时，首次排版会明显变慢。

### 内容和样式

支持标题、粗体、斜体、下划线、缩进、对齐、字号、行距和图片。CSS 支持标签、`id`、`.class`、后代选择器、特异性、`!important`、继承和内联样式；当前只解析引擎认识的有限属性集合，未知属性会被忽略。

`font-size` 以用户字号为基准缩放，并限制在相对倍率范围内；用户行距是下限，书籍的 `line-height` 不能把正文压得比用户设置更密。这些处理只影响显示，不改写保存和搜索使用的原文。

### 资源与防御性边界

- 单章同样受 2,000,000 字符和 20,000 个块限制，超出后截断并提示。
- XHTML 嵌套超过 256 层时跳过该子树；外部 CSS 源文件超过 512 KiB 时跳过，内联 `<style>` 超过 256 KiB 时截断；单章超过 4096 条 CSS 规则后停止追加。
- CSS 不支持子选择器、伪类、属性选择器、`@media` 内部规则、`padding`、`border`、背景、多栏和复杂盒模型。SVG 只提取 `<image>` 引用，不渲染矢量图形。
- 图片按章节按需解码，并受像素预算限制；具体阈值以 `EpubBook` 和 `EpubImageLoader` 的常量为准。

## 排版与生命周期

`ReaderChapterLayout` 根据当前字号、行距、宽度、排版净化、纯净阅读和搜索高亮生成布局，并调用 `ChineseTypography` 处理显示层的中文避头尾和连续标点挤压；原文坐标不变。TXT 和 EPUB 共用坐标、块和布局模型，但解析器互不调用。

阅读位置、章节标题和最近阅读时间自动保存；切章、退出阅读器和生命周期节点会同步落盘，滚动等高频率操作先写入同一份 SharedPreferences。阅读会话按自然日拆分，跨午夜时间分别记入两天；暂停、切后台、退出和进程恢复都会结算会话。无法结算的日志会被隔离，不会静默覆盖其他阅读数据。

## 源码入口

- 引擎入口：[ReadingEngine.kt](../../src/com/dsh/watchreader/engine/ReadingEngine.kt)
- 统一模型：[Book.kt](../../src/com/dsh/watchreader/Book.kt)
- TXT 流式内核：[StreamingTxtBook.kt](../../src/com/dsh/watchreader/reading/txt/StreamingTxtBook.kt)、[TxtNormalizer.kt](../../src/com/dsh/watchreader/reading/txt/TxtNormalizer.kt)、[TxtChapterReader.kt](../../src/com/dsh/watchreader/reading/txt/TxtChapterReader.kt)、[TxtChapterCache.kt](../../src/com/dsh/watchreader/reading/txt/TxtChapterCache.kt)、[TxtChapterSections.kt](../../src/com/dsh/watchreader/reading/txt/TxtChapterSections.kt)、[TxtPartBounds.kt](../../src/com/dsh/watchreader/reading/txt/TxtPartBounds.kt)；样式规则仍复用 [TxtChapterRules.kt](../../src/com/dsh/watchreader/reading/TxtChapterRules.kt)
- TXT 旧实现（保留对照）：[TxtBook.kt](../../src/com/dsh/watchreader/reading/TxtBook.kt)、[TxtEncoding.kt](../../src/com/dsh/watchreader/reading/TxtEncoding.kt)
- EPUB：[EpubBook.kt](../../src/com/dsh/watchreader/epub/EpubBook.kt)、[EpubCssParser.kt](../../src/com/dsh/watchreader/epub/EpubCssParser.kt)、[EpubContentParser.kt](../../src/com/dsh/watchreader/epub/EpubContentParser.kt)
- 排版：[ReaderChapterLayout.kt](../../src/com/dsh/watchreader/engine/ReaderChapterLayout.kt)、[ChineseTypography.kt](../../src/com/dsh/watchreader/engine/ChineseTypography.kt)

## 相关文档

- [TXT 流式内核](txt-streaming.md)：规范化缓存、索引格式、LRU 与兼容边界；
- [阅读指南](../user-guide/reading-guide.md)：用户操作、菜单、统计和合集；
- [安装指南](../user-guide/installation.md)：导入方式、文件和章节级大小限制；
- [架构总览](overview.md)：进程装配、持久化和数据流；
- [安全模型](../security/security-model.md)：本地数据与传输边界。
