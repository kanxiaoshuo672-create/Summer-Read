# TXT 流式内核

本文记录 Summer Read 的 TXT 数据读取层，重点说明 9.5.1 按需读取、随机读取、
缓存与预加载的实现。旧 `TxtBook` 仍在源码中保留，作为对照和回退实现；当前
`ReadingEngine.open()` 对 TXT 返回 `StreamingTxtBook`。新实现不引入 WatchReader
源码或依赖，只沿用本工程已有的 `Book` / `Chapter` / `Block`、
`TxtChapterRules`、`PositionMapper` 和生命周期约定。

## 数据流

```text
源 TXT
  │  TxtStreamEncoding：BOM / 无 BOM UTF-16 / 全文 UTF-8 扫描 / GB18030
  ▼
TxtNormalizer
  ├─ 规范化正文：无 BOM、UTF-8、只含 LF
  ├─ 章节标题候选与可见字数
  ├─ 源字符坐标与 UTF-16 字符坐标
  └─ 每 64K 字符的字符→字节检查点
  ▼
.summer-read-txt/
  ├─ <key>.body  规范化正文
  └─ <key>.idx   版本化章节索引（CRC32）
  ▼
TxtNormalizedStore ── TxtChapterReader ── TxtChapterCache
                                                  │
                                                  ▼
                                           StreamingTxtBook
                                                  │
                                                  ▼
 ReadingEngine / BookSearch / 进度 / 书签 / 备份
```

缓存目录位于书籍文件同级的隐藏目录，不会进入 `BookFiles.list()`、书架或全量备份；
删除书籍时由删除路径清理。正文和索引都先写同目录临时文件，再原子改名，异常退出
只留下可丢弃的临时文件，不会留下“半本正文”或半份索引。

## 编码与规范化

- 支持 UTF-8、UTF-8 BOM、UTF-16LE、UTF-16BE、GBK/GB18030；BOM 优先。
- 无 BOM UTF-16 仍通过头部 NUL 结构样本判断；UTF-8 仍做全文合法性扫描，少量坏字节
  保留为替换字符，坏字节过多才回退 GB18030。
- 流式解码使用带跨块状态的 `CharsetDecoder`：UTF-8 多字节边界、UTF-16 代理对和
  CRLF 的 CR/LF 跨缓冲都不会被错误拆开。
- 换行统一为 LF；可见文本的裁剪口径仍由 `Block` 文本决定，与旧 `TxtBlockReader` 一致。
- 规范化正文不是整本 `String`。章节读取一次只解码索引给出的字节区间；章节标题
  候选只保留前 40 字符，超长行不会整行进入内存。
- `TxtUtf8Counter` 按 `OutputStreamWriter(UTF-8)` 的实际规则计算字节数：有效代理对
  计 4 字节，未配对代理项按默认替换计 1 字节。未配对代理项不应来自受支持的解码器，
  但计数规则与真实写入保持一致，检查点才不会漂移。

## 索引

`TxtChapterMeta` 按章节顺序记录：

- 标题；
- 规范化正文的字节起止、UTF-16 字符起止；
- 源文件 UTF-16 字符起止（用于旧进度百分比）；
- 可见字符数。

索引文件包含格式版本、源文件大小/修改时间/inode+ctime/首中尾摘要、规范化正文
长度与采样摘要、全书非空白字符数和章节数。读取时校验 CRC、范围、单调性和首个
检查点必须为 `(字符 0, 字节 0)`；任何一项不符都在下次打开时重建。

字符检查点只在代理对完整结束或换行写入后记录，因此始终落在 UTF-8 字符边界。
章节数、固定分段回退和“单个靠后假标题”的判定沿用旧实现；固定分段额外避开
UTF-16 代理对中间，防止 Emoji 被拆成两半。

## 按需读取与分块

- `TxtNormalizedStore.readChars()` 从最近的 64K 字符检查点起读，按 UTF-16 code unit
  跳过目标偏移；不会为了读取靠后位置重新解码整本书。
- `readChapterChars()` 同时受章节字符范围和章节字节范围约束，并把读取下界收紧到
  章节起点或章节内检查点，不会为了定位章节内偏移先解码上一章。
- 输入流的上界取目标字符附近的检查点与章节/全书字节末尾的较小值，
  `BufferedInputStream` 也不会越过章节预读。
- `BoundedInputStream` 只允许读取声明的字节区间：预定位不足时用单字节读取补齐，
  区间内提前 EOF 抛出 `IOException`，不再静默返回半段正文；并检查线程中断、
  `skip`/`read` 的边界和关闭状态。
- 每次读取都通过 `use` 关闭 `Reader`/`InputStream`；输入流构造失败时也会关闭已打开
  的文件。`readChars` 复用一个按需定长的字符缓冲，代替旧实现每次创建两个 8 KiB
  缓冲的做法。
- `TxtChapterReader` 以章节字节范围为起点，不会为了读取末章重新扫描整本书。
- 单章仍受 2,000,000 字符 / 20,000 个 Block 限制；超限时按旧行为截断并显示
  “本章内容超过阅读器上限，已截断”。只有后面确实还有下一行时才报超限，与旧
  `TxtBlockReader` 的 EOF 边界一致。
- 行首/行尾只裁剪 `<= ' '` 的 ASCII 空白，行内空格、Tab 和全角/不换行空格原样
  保留。行尾空白暂存在同一个有界 `StringBuilder`，提交时只截到最后一个可见字符，
  因此超长尾随空白不会误触发章节截断，也不会再分配第二个长缓冲。
- 章节正文解码失败或读取取消会抛出取消异常；取消的章节不会写入缓存，下一次
  按需读取可以重试。

## 缓存与并发

`TxtCacheConfig` 默认值保持保守且未提高：

- 最多 3 章；
- 单章估算上限 720 KiB；
- 总估算上限 2 MiB；
- 预加载半径 1（前后各一章）。

缓存字节是估算值，不是 JVM/ART 的真实堆占用统计。9.5.1 把固定开销从“Entry
128 + 每 Block 64”调整为“Entry 224 + 标题 48 + 每 Block 128 + 每 Block 文本
48”，字符内容仍按每 UTF-16 code unit 2 字节计算。`chapter.chars` 与标题长度
参与 O(1) 估算，不再为每次写缓存扫描所有 Block。该模型覆盖章节对象、Block、
String、ArrayList 和哈希节点的保守常驻开销，只用做有界淘汰，不用于宣称真实
内存占用。

并发和生命周期约定：

- 当前阅读章节由 `TxtReadingHint.onReadingChapter()` 标记，不参与 LRU 淘汰；
  搜索只调用 `Book.chapter()`，不会把搜索扫描到的每章误当作当前章节，也不会触发
  预加载。
- 超过单章估算上限的章节仍正常返回，只是不进入缓存。
- 同一章节的并发 `chapter()` 请求由 `SingleFlight` 合并。失败或取消时先移除
  in-flight key 再唤醒等待者，避免等待者立即重试时再次拿到同一个失败结果。
- 预加载最多使用一个守护线程。每次阅读提示只保留最新的相邻章节请求；旧请求
  通过 generation 作废，正在读取的请求会被中断。前后台共用同一个 SingleFlight，
  已缓存章节不会重复加载。
- 预加载的普通失败、取消和 OOM 都转换成专用取消结果，不会冒充前台读取失败；等待
  同一请求的前台 `chapter()` 会自行重试。后台加载只写缓存，不修改当前章节标记。
- `clear()` / `close()` 递增缓存 epoch 并作废预加载；已经在途的旧加载完成后不能再
  写回缓存。`close()` 还会清空条目、当前章节和后台请求，之后 `chapter()` 拒绝读取。
- `fitsCache()` 只是预加载前的粗筛：索引没有记录 Block 数，所以先按一个 Block
  估算，真正是否进入缓存仍由读取后的完整估算决定。粗筛失败不会影响当前章节，
  只有读完整章才能确定 Block 数，粗筛可能多读一章但不会绕过单章上限。

## 坐标与兼容

- 阅读、书签、搜索和高亮仍使用 UTF-16 code unit；Emoji 和代理对占 2 个 code unit。
- `Chapter.chars`、`Block.text` 和 `BookSearch.Result.offset` 与旧实现保持同一口径。
- `percent()` 对正常章节索引继续使用源文件字符范围，因此 LF / CRLF 文件与旧实现
  一致；CR-only 文件现在能正确识别章节和换行，这是有意的兼容修复。
- `charCount()` 直接读取索引中累计的非空白字符数，不再重新扫描全文。
- 现有备份只处理书籍原文件、进度、书签、统计和设置，不包含旁路缓存；恢复后若
  源文件身份变化会自动重建缓存。
- 本次没有修改 `Book` / `Chapter` / `Block` 公共接口、EPUB 引擎或旧
  `TxtBlockReader`；超长章节截断文本与旧实现保持同一口径。

## 验证边界

Host 测试覆盖 UTF-8/UTF-16LE/BE/GB18030、BOM 与无 BOM、CRLF/LF/CR、Emoji/代理对、
坏字节、章节规则、无标题回退、超长章节、索引持久化与损坏、同 stat 文件替换、缓存
上限、当前章节保护、并发合并、后台预加载、取消与关闭、文件截断、线程中断、文件
描述符复用，以及 32 MiB 大文件随机读取。分项结果、Host 基准和真机未执行项见
[9.5.1 TXT 内核报告](../9.5.1-txt-kernel-report.md)。

Host JVM 数字不等同于手表真机。当前自动化环境没有连接 Android 设备，真机帧率、
实际堆占用、温度、后台和低内存复测仍需按[测试指南](../development/testing-guide.md)
在目标设备完成。
