# TXT 流式内核

本文记录 Summer Read 新的 TXT 数据读取层。旧 `TxtBook` 仍在源码中保留，作为对照和回退实现；当前 `ReadingEngine.open()` 对 TXT 返回 `StreamingTxtBook`。新实现不引入 WatchReader 源码或依赖，只沿用本工程已有的 `Book` / `Chapter` / `Block`、`TxtChapterRules`、`PositionMapper` 和生命周期约定。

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

缓存目录位于书籍文件同级的隐藏目录，不会进入 `BookFiles.list()`、书架或全量备份；删除书籍时由删除路径清理。正文和索引都先写同目录临时文件，再原子改名，异常退出只留下可丢弃的临时文件，不会留下“半本正文”或半份索引。

## 编码与规范化

- 支持 UTF-8、UTF-8 BOM、UTF-16LE、UTF-16BE、GBK/GB18030；BOM 优先。
- 无 BOM UTF-16 仍通过头部 NUL 结构样本判断；UTF-8 仍做全文合法性扫描，少量坏字节保留为替换字符，坏字节过多才回退 GB18030。
- 流式解码使用带跨块状态的 `CharsetDecoder`：UTF-8 多字节边界、UTF-16 代理对和 CRLF 的 CR/LF 跨缓冲都不会被错误拆开。
- 换行统一为 LF；可见文本的裁剪口径仍由 `Block` 文本决定，与旧 `TxtBlockReader` 一致。
- 规范化正文不是整本 `String`。章节读取一次只解码索引给出的字节区间；章节标题候选只保留前 40 字符，超长行不会整行进入内存。

## 索引

`TxtChapterMeta` 按章节顺序记录：

- 标题；
- 规范化正文的字节起止、UTF-16 字符起止；
- 源文件 UTF-16 字符起止（用于旧进度百分比）；
- 可见字符数。

索引文件包含格式版本、源文件大小/修改时间/inode+ctime/首中尾摘要、规范化正文长度与采样摘要、全书非空白字符数和章节数。读取时校验 CRC、范围与单调性；任何一项不符都在下次打开时重建。

章节数、固定分段回退和“单个靠后假标题”的判定沿用旧实现；固定分段额外避开 UTF-16 代理对中间，防止 Emoji 被拆成两半。

## 按需读取与分块

- `TxtChapterReader` 以章节字节范围为起点，不会为了读取末章重新扫描整本书。
- `TxtNormalizedStore.readChapterChars()` 用 64K 字符检查点定位章节内任意 UTF-16 字符偏移，按块读取，不复制整章。
- 单章仍受 2,000,000 字符 / 20,000 个 Block 限制；超限时按旧行为截断并显示“本章内容超过阅读器上限，已截断”。
- 章节正文解码失败或读取取消会抛出取消异常；取消的章节不会写入缓存。

## 缓存与并发

`TxtCacheConfig` 可配置，默认保守值：

- 最多 3 章；
- 单章估算上限约 720 KiB；
- 总估算上限约 2 MiB；
- 预加载半径 1（前后各一章）。

实际占用按 Block 文本、章节标题和 Block 对象开销估算，不是把“字符数 × 2”当作唯一内存。当前阅读章节由 `TxtReadingHint.onReadingChapter()` 标记，不参与 LRU 淘汰；超过单章上限的章节仍会返回，但不进入缓存。同一章节的并发 `chapter()` 请求通过 `SingleFlight` 合并；预加载由单线程后台执行，过期请求用 generation 取消，搜索路径不触发当前章节/预加载提示。

`ReadingEngine.readChapter()` 是排版路径，负责发送阅读章节提示；`BookSearch` 只调用 `Book.chapter()`，不会把搜索扫描到的每章误当作当前阅读章节。

## 坐标与兼容

- 阅读、书签、搜索和高亮仍使用 UTF-16 code unit；Emoji 和代理对占 2 个 code unit。
- `Chapter.chars`、`Block.text` 和 `BookSearch.Result.offset` 与旧实现保持同一口径。
- `percent()` 对正常章节索引继续使用源文件字符范围，因此 LF / CRLF 文件与旧实现一致；CR-only 文件现在能正确识别章节和换行，这是有意的兼容修复。
- `charCount()` 直接读取索引中累计的非空白字符数，不再重新扫描全文。
- 现有备份只处理书籍原文件、进度、书签、统计和设置，不包含旁路缓存；恢复后若源文件身份变化会自动重建缓存。

## 验证边界

主机测试覆盖 UTF-8/UTF-16LE/BE/GB18030、BOM 与无 BOM、CRLF/LF/CR、Emoji/代理对、坏字节、章节规则、无标题回退、超长章节、索引持久化与损坏、同 stat 文件替换、缓存上限、当前章节保护、并发合并、后台预加载、取消与 32 MiB 大文件随机读取。

Host JVM 数字不等同于手表真机。当前仓库没有为本次重构构建 APK，也没有在真实手表设备上执行新的帧率、内存和发热复测；真机结论仍需按[测试指南](../development/testing-guide.md)在目标设备完成。
