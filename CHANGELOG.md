# Changelog

## 2027010103 — 2027-01-01

### TXT 章节识别

- TXT 章节规则支持带空格的“第 1 章”、全角/中文/大写数字、`卷一` / `卷之一`、第N话/節/册，以及 `Prologue`、`Part 2`、`Volume 1`、`Chapter IV` 等英文标题；带分隔符的标题可使用到文档约定的 40 字符。
- 标题中的常见中文标点（`、`、`，`、`！`、`？`、括号等）不再一律按正文过滤；缩进的“第X节……”课堂节次、“第X回合”、“第一章节”和“第一章讲述了……”等叙述开头仍会排除。
- TXT 索引缓存版本随识别规则与卷结构更新递增，已有书籍首次打开时会按新规则重建章节索引；旧进度仍按既有章节标题在附近重定位，书签不会自动重算章节号。

### TXT 卷—章目录

- TXT 章节索引新增卷标题与卷序号；卷标题保留为可读章节，同卷后续章节继承卷归属。“第X卷毕 / 后记 / 结束”等卷末说明不会新建卷分组；与下一卷之间没有普通章节的候选卷标题也会降级为普通章节，避免空卷和错误分组。
- 目录按卷分组：卷标题行使用独立配色和折叠箭头；点卷标题跳到卷首，点箭头折叠或展开该卷。折叠只隐藏目录中的章节行，不影响阅读、中心松手快滑、上一章/下一章、进度、书签和搜索。
- 卷标题章节被长章分段时，第一段作为卷标题行，后续分段继续作为章节行；目录和阅读菜单的统计改为显示“N 卷 · M 章”。
- TXT 索引缓存版本提升到 4，旧索引会在首次打开时重建；卷标题仍占用章节下标和阅读坐标，现有进度/书签格式不需要迁移。

### 蓝牙传输稳定性

- 蓝牙传书任务状态改由独立规则校验：CANCELLED 不再回到 QUEUED，COMPLETED 不再被迟到的 REJECT 或断连回调覆盖；只有最终 VERIFIED 成功证据可以把取消竞态收敛为完成。
- 修复 PREPARING 期间取消与 SHA-256 计算 / URI 复制竞态：准备线程完成后再次确认任务仍处于 PREPARING，取消中的任务不会重新入队；准备缓存与发送缓存只在准备线程和发送线程都结束后清理。
- 断连时进行中的任务统一进入 INTERRUPTED 并保留接收端确认偏移；关闭接收端 FileChannel、唤醒发送 worker、清理旧会话；重新连接后只恢复符合条件的任务，不重建任务。
- 新增旧连接帧过滤；`PeerConnection.send()` 保留异常类型、消息、通道、消息类型、对端标识和关闭状态；连接协调器区分本地断开、对端关闭、Socket IO、读取异常、发送异常和未知异常。
- 新增条件任务更新、状态转换、取消/暂停资源释放、单调耗时和结构化诊断事件；事件不含文件正文、完整路径、密钥或认证 Token，不在每个分块上同步写盘。
- GATT 通知/写入检查 status，通知超时不误报成功，写入窗口正确释放，丢包、CRC 或序号错误形成明确异常。协议版本、UUID、CHUNK_SIZE、WINDOW_CHUNKS、ACK_EVERY_CHUNKS、ACK 前落盘和 SHA-256 校验均未改变。

### 手机端流体云 / 实时传输状态

- Summer Link 适配 Android 16+ 实时活动 / ColorOS 流体云：传输中显示发送/接收方向、文件名、进度和简短状态；使用系统公开的 ProgressStyle 与 promoted ongoing notification 接口，不依赖 OPPO 私有 SDK。
- 新增 `POST_PROMOTED_NOTIFICATIONS` 权限与设置页「流体云 / 实时传输状态」授权入口；未授权、旧系统或系统不支持时自动降级为普通常驻进度通知；接收确认通知保持独立高优先级。
- 已在 OnePlus PJZ110（Android 17）验证流体云显示；其他系统版本、其他 ColorOS/OxygenOS 机型和厂商 ROM 的适配性不保证。

### 验收与文档

- README 将蓝牙从「未验收」改为「已基础验收」，覆盖双向传输、旧版互通、实际加密传输、断线续传和后台续传；同时明确蓝牙仍是不稳定功能，速度不如本地导入和手机网页传书，推荐优先使用本地导入（文件夹/文件选择器）或手机网页传书。
- 新增交付报告 `docs/9.6.8-ble-stability-report.md`，记录修改文件、竞态修复、自动化测试、构建结果和未解决问题。

### 版本与构建

- 手表端 `2027010103`（versionCode 124），Summer Link `2027010103`（versionCode 9）。
- APK：`summerread-2027010103.apk`（SHA-256 `56d6eaf818aa075d409b36c186bf3e4ed882cb21db8a45bc35567765ae9779bf`）、`summerlink-2027010103.apk`（SHA-256 `0d89e5026c6c657a565c1aab7e3b3e6aa7ce4ee9a1a5c79b113142ab6808d0c8`）。
- Host 测试：主模块 **740/740**、btcore **126/126**、phone **9/9**；架构与样式检查通过；Release/R8 构建通过。
- GitHub Releases：`2027010103`、`summerlink-2027010103`。

## 2027010101 — 2027-01-01

### 目录章节快速跳转

- 目录页左右边缘的流光引导区长按进入章节快滑，不新增按钮、不挤压目录卡片；按住后沿弧线拖动时中央标题、百分比和「当前 / 总数」同步更新，快速移动自动加大步进，接近目标后可慢速微调，表冠也可继续微调。
- 拖到中心进入确认态，松手即跳转；中心外松手停在预览态，中心双击同样可以确认跳转。未确认时返回键或切出目录取消。双击判定按按下时刻计算，窗口 450ms、位移容差 12dp；单章书籍不启用。
- 跳转后底部显示「返回原位」胶囊，3.5 秒后淡出，原位覆盖「自动滚屏」；阅读菜单保留「返回跳转前位置」，该位置只保留 2 分钟。
- 目录 LIST 态使用双侧不对称羽化呼吸流光；快滑态使用首尾羽化底轨、连续高斯凸起光弧、异色原点光段和中央三层排版，系统关闭动画时保持静态。
- 修复目录 LIST 流光遮挡卡片 / 触摸安全圆、侧边长按入口失效、覆盖层关闭状态未重置、返回键被吞、中心确认时跨章跳变、表冠缓存导致误双击、覆盖层每帧小数组分配等问题。
- 阅读页按需保持屏幕常亮，移除全局常亮；Wi-Fi 传书和备份等后台任务使用有作用域 CPU WakeLock，结束后释放。

### 统一阅读定位

- 新增统一阅读定位基础：EPUB 使用轻量级 CFI，TXT 使用既有规范章节坐标；提供定位类型、编码、校验和失效回退。
- 现有阅读进度、书签与备份格式保持兼容；定位失效时回退到 chapter + offset，不替换既有阅读引擎和坐标体系。

### UI 与构建

- 通过 `UiCard` 统一卡片绘制，修复书架 / 统计页卡片宽度、书籍菜单内边距与统计点击行为。
- 构建脚本改为按日期生成 `versionName`、`versionCode` 自动递增；README 补充章节快速跳转入口，新增 Fork 开发与设备适配指南。

### 版本与构建

- 手表端 `2027010101`（versionCode 122），Summer Link 保持 `1.5`（versionCode 6，未变化）。
- APK：`summerread-2027010101.apk`（SHA-256 `752238a74c831c9962feabf4d4e392f081b33650ae380758a49bd881593be8e2`）。
- GitHub Releases：`2027010101`。

## 9.6.7 — 2026-12-26

### EPUB 中文排版共享化与表格补齐

- 普通 EPUB 正文和章节标题继续只调用一次共享 `ChineseTypography.apply()`；不复制标点引擎、不改变 `Block.text`、`chapter.chars`、链接/脚注/书签/搜索/进度使用的 UTF-16 坐标。
- 补齐全角句点、波浪线、间隔号、破折号、全角方括号/花括号、中文引号和省略号变体等标点覆盖；组合不再跨越 LF、CR、NEL、U+2028、U+2029，UTF-16 代理对保持完整。
- 连续标点仍使用原有 `ScaleXSpan(.8f)` 与原子 `ReplacementSpan`；新增按实际可用宽度和字号限制异常长串的原子组合长度，避免窄表格/小屏上把整段标点压缩成不可读的细条。
- EPUB 表格的正常网格和超过 6 列后的逐行降级都改用独立显示 `SpannableStringBuilder` 调用同一算法，传入每个单元格的实际文本宽度、原 TextPaint、表头粗体和取消检查；`EpubTableCell.text`、`EpubTable.plainText` 与行列结构不变。
- 搜索高亮、字体/粗体/斜体/下划线、上下标、字号与 `LeadingMarginSpan` 继续保留；CSS 显式缩进优先，没有声明时仍只使用一次阅读器默认缩进；表格高度按真实单元格布局计算。
- `TypographyTest` 扩展为 26 个宿主机结构用例；新增 `EpubChineseTypographyTest` 宿主机合同测试；`DeviceSmokeRunner` 新增 `smokeEpubChineseTypography()`，在真实 Android `StaticLayout`、`ReplacementSpan`、`Canvas` 上覆盖中文正文、标题、CSS、混合 Span、搜索高亮、链接、正常表格和降级表格。设备测试需要连接真机后执行。

### 正文交互、CSS 与脚注

- 解析正文 `<a href>`，区分同章锚点、跨章内部链接、脚注、http/https 外部链接与不支持的本地/危险链接；链接文字范围随章节缓存保留，布局时生成下划线并在点击时先于翻页命中。外部链接只允许经过校验的 http/https，本地路径与任意 URI scheme 不会交给系统。
- 支持 EPUB 2/3 的 noteref、脚注/尾注目标与脚注容器；脚注正文独立存入章节数据，不进入正文块、章节字符数或全书字符统计，点击后可查看内容并返回原阅读位置。
- CSS 计算样式新增 `font-family`、`vertical-align`、四个 padding、`letter-spacing`、`word-spacing`、`white-space` 与 `padding` 简写；保持现有定长槽位、级联、继承与非法声明局部降级。
- 内联字体、上标/下标、块级字间距/词间距与 `white-space` 进入布局；padding 进入块尺寸与缩进，列表与表格复用同一套长度换算。

### 字体、表格、列表与 SVG

- 新增 IDPF/Adobe 字体解混淆与 DRM 区分：`META-INF/encryption.xml` 不再一刀切拒绝，字体混淆正常加载，未知加密仍明确提示且不尝试绕过。
- 解析 OPF 字体资源和 CSS `@font-face`；支持 TTF/OTF/TTC，WOFF1 转换为 SFNT 后加载，WOFF2 明确回退系统字体；字体有大小、缓存和临时文件释放限制。
- 表格保留行列与 colspan/rowspan 数据，单元格自动换行、内边距和简边框；超过手表可读列数时降级为逐行内容，不丢数据。
- 无序/有序列表支持嵌套缩进、起始编号与独立标记，标记不覆盖正文。
- 新增静态 SVG 子集渲染器，支持 viewBox、缩放、常见路径/基本图形、填充、描边、透明度和基础 transform；限制文件大小、节点数、嵌套深度和像素数，不执行脚本、外部网络和 `<use>` 外部引用；普通图片路径不变。
- Host JVM 回归补充链接分类、字体混淆/DRM、字体容器、CSS 新属性、脚注字符统计与 SVG 跳过用例；设备冒烟新增富文本 EPUB 覆盖。

### 书架与统计页展开性能

- 书架展开/收起动画不再每帧重建 `ShelfLayout`：`heights`、`gaps`、`offsets` 与 `keys` 在结构变化时分配，动画只对旧/新展开合集及其后续行原地更新；命中测试、可见范围和滚动锚点继续共用同一套几何。
- 统计页动画帧不再调用 `rebuild()` 重建 `Entry` 列表，改为原地更新每行 `top`/`height`，`entryAt()` 与绘制使用同一份几何；合集头单击立即展开/收起，不再经过 300ms 双击窗口。该取舍移除「双击合集头进入合集汇总记录」，单本与分卷仍保留双击进阅读记录详情。
- 卡片极细内描边改为向内缩半个线宽直接描边，去掉每张卡片每帧的 `clipPath`；书架书卡、合集头、统计主卡片移除内容裁剪，展开过渡中的分卷行只在未完全展开时使用 `clipRect`。`Ui.ellipsis()` 改为二分测量并保护代理对边界，循环内不再截子串或拼字符串。
- 书架缓存每组元信息、卷号标签和 Tab 文本宽度；统计页缓存分卷标题/时长、筛选计数以及三列指标文案与自适应字号；绘制入口只取一次尺寸单位和色板并向下透传。动画重绘改用 `postInvalidateOnAnimation()`。

## 9.6.6 — 2026-12-26

### M3E 动效与视觉收口

- 新增统一 `M3eMotion` 工具，收敛 Expressive 插值器、按压/状态/展开/进度时长与颜色插值；系统关闭动画时直接落到终值。
- 书架合集展开/收起接入高度插值、分卷淡入、箭头 90° 连续旋转与合集头底角圆角形变；书架按压增加轻量缩放反馈。
- 书签待删态改为 180ms 颜色过渡，添加书签按钮增加状态色过渡与弹性缩放；滚动或超时会立即撤销待删目标。
- 修复阅读菜单因整屏 `bandInset` 误算导致的卡片过窄、章节名与按钮文字截断。
- 阅读统计页收紧左右边距、紧凑行改用 `R_MEDIUM`，合集展开接入 Grouped List、连续圆角、组内 2.5dp 缝隙与展开动画；统一合集/周切换/底部提示箭头并修正百分比胶囊居中。
- 书架 TXT / EPUB 格式角标升级为语义色 Tonal Tag。

### 残余 Bug 修复

- 书籍详情移除 `fileLayout!!` 强解包，文件名布局未就绪时安全跳过。
- 全局书签子页返回时恢复外层分组列表滚动位置。
- 书签标题在极窄宽度下跳过绘制，避免与右侧警示文案重叠。

## 9.6.2 — 2026-12-26

### EPUB 安全边界

- ZIP 元数据/样式读取改为 8 KiB 分块累计限流，声明大小造假也会立即中止，并补 CRC 校验；`openStream()` 流式正文/图片路径保持原样。
- 同一 XHTML 的多个 `<style>` 共用单章 4096 条规则预算；外部 CSS 缓存返回前缀，不改变级联顺序。
- 内部引用解析保留 query 与 fragment，支持多锚点导航数据；不对 ZIP 查找路径追加 query，百分号编码、父目录和越界路径继续安全降级。
- EPUB 目录可展示同一 XHTML 的多个 `#fragment`；点击后在后台解析 `id` 对应的章节内字符偏移，再沿用章节 + 偏移跳转，书签和进度格式不变。

### EPUB 阅读体验

- 章节缓存复用 TXT 的有界 LRU/SingleFlight/当前章保护；新增相邻章节单守护线程预加载，`close()` 取消旧 generation 并阻止迟到写入。
- EPUB 读取与关闭共用读写锁：关闭会等待正在进行的 ZIP/图片/字数读取，释放顺序和 BookLease 语义不变。
- 行内 `<span>` 的局部下划线生成 `UnderlineSpan`，显式字号变化生成 `RelativeSizeSpan`（0.6–1.8 clamp）；粗体/斜体与相邻同样式合并保持原有行为。
- 同一图片的并发解码请求通过 SingleFlight 合并，不同图片仍串行解码以限制临时 Bitmap 峰值；页面关闭时清空 in-flight 与图片 LRU。
- `BackupSnapshotCoordinator` 的按类别快照构造移入独立 `BackupSnapshotBuilders`；统一协调入口、全量/单项格式和现有备份测试保持不变。

### 手表 UI 与卡片层级

- 五套主题调整底色与卡片色阶，深色主题背景/常规卡片反差提升到约 1.20–1.28:1，浅色主题改为极浅底色配纯白/近白卡片；新增 `OUTLINE_CARD` 与无分配的 `Ui.drawSurfaceStroke()` 极细内描边，书架、设置、统计、阅读菜单、备份卡片统一使用。
- 进度条底轨从 `outline@64` 提升到 `OUTLINE_STRONG`，避免在卡片上近乎不可见；次要文字统一使用 `TEXT_SECONDARY_ALPHA`，满足浅色主题 WCAG AA。
- 圆屏弹窗按标题栏/按钮栏实际 Y 区间动态收窄左右内边距；说明文字移除四行截断并支持滚动，主/次按钮补 12dp 水平内边距。`ReaderGeometry` 修正四角距离的绝对值计算；`BackupView` 导出/恢复详情改贴上按钮栏并随安全弦宽收窄，状态卡改用圆角裁剪并缓存省略结果。
- 书架独立书卡从 98dp 瘦身到 72dp，左右留白 13dp、统一 20dp 外圆角与 7dp 间距；移除常驻置顶/删除芯片，改由长按进入书籍详情操作，并在书籍详情新增置顶/取消置顶。合集头保留芯片，按压反馈只高亮被按下的芯片；EPUB/TXT 角标改为无底色文字。
- 书架 Tab 条增加两侧滚动渐隐，搜索态正确高亮「搜索」，拉开摘要与 Tab 间距；设置页标题固定，卡片改用主表面加描边，仓库地址最小 10dp，统一字号/行距与 DPI 文案，区分亮度调节与亮度模式副标题。
- 全站微字号下限统一到 10dp，抬升阅读记录、书架、蓝牙、备份和菜单中的 7.5–9.5dp 文字；阅读页章节名/侧边时间、书架字数标签提高对比度。跨页标题统一 `T_TITLE` 与 25dp 视觉中心，阅读页/菜单的播放、暂停、上一章、下一章改为矢量绘制。
- 侧滑返回增加左右方向校验与轻量位移反馈；传书网页移除禁止缩放，接入 `prefers-color-scheme` 与 toast/成功色 CSS 变量。
- 新增 `ThemeContrastTest` 作为五套主题卡片反差、文字对比度与进度条可见度的 Host JVM 门禁；补 `ReaderGeometry` 非对称边距、`LibraryLayout` 芯片全高内缩和合集行高测试。

### TXT 稳定性和缓存

- 长章分段边界落在 UTF-16 低位代理项时回退一个 code unit，避免拆开 Emoji；显示/规范坐标、搜索、百分比和缓存读取使用实际段边界，持久化坐标不变。
- 正文与索引改为 generation 命名配对文件，加载校验 generation、正文摘要和源文件身份；先完成新配对再清理旧代，索引发布失败保留旧缓存。
- 索引格式 v2 兼容读取 v1，构建时保存完整 SHA-256；构建前后与编码探测后再次校验源文件，日常热打开只走 stat/样本快路径。
- 补充 UTF-8 损坏字节、不完整 UTF-16、GB18030 和 ASCII 的流式 TXT 测试。

### 架构治理

- `ReadingStatisticsStore` 保留为写入与协调入口，查询、旧版迁移、备份/恢复转换拆到 `ReadingStatisticsQuery`、`ReadingStatisticsMigration`、`ReadingStatisticsBackupAdapter`；统计键、迁移 ledger 和备份格式不变。
- `BackupViewModel` 的 Summer Link 文件检查与发送流程下沉到 `BackupWorkflow`；`MainActivity` 的蓝牙监听/权限和备份文件选择拆到 `BtActivityCoordinator`、`BackupDocumentPicker`；`LibraryViewModel` 使用独立书架加载与字数补齐组件。
- `RepositoryServices.kt` 拆为独立 Repository 文件，书籍操作新增 suspend 入口；`runBlocking` 只保留在 `BookLease.emergencyClose` 和同步兼容入口 `OneShotBook`。
- 书籍删除统一走 `BookDeletionService`（文件 → TXT 缓存 → 元数据，失败可幂等重试），书架和局域网删除共用同一入口。
- `btcore` 抽出 `BtDeviceDirectory`、`BtReconnectPolicy`、`BtProtocolVersion`；协议版本、设备和重连策略由手机/手表共享，协议字段与版本 1 保持不变。
- `check-architecture.py` 增加模块方向/循环、完全限定名、runBlocking、同步书籍调用、阻塞等待和监听器成对检查；`check-style.py` 增加重复函数体检查。Host 默认回归主模块 **671**、btcore **106**、phone **5** 全部通过；5 个性能基准类由 `-Pperformance` 显式执行。

## 9.6.1 — 2026-12-25

### 阅读统计筛选

- 统计页「按书籍」右侧新增循环筛选胶囊：`全部 → 在读 → 读完 → 全部`，不增加行高；窄屏放不下数字时自动省略数量。
- `StatsFilter` 与 `StatsGroups.filter()/countBooks()` 为纯函数：合集只保留匹配分卷并重算平均进度与已读卷数，全部失配时丢弃整行；未打开但已有阅读时长的书算「在读」，只有 100% 才算「读完」。
- 顶部「今日 / 本周 / 累计」继续读取未过滤数据，切换筛选或历史周不会跳变；筛选状态在刷新后保留。

### 书架排序方式

- 设置页原「最近在读靠前」升级为「书架排序方式」开关（复用 `recentOnTop` 键，默认关闭）：关闭显示「默认顺序」，开启显示「已启用 · 按所选方式排序」。下方新增可循环点选的「排序方式」行，依次为最近阅读优先、阅读进度优先、阅读时长优先、书名排序（`Collator.getInstance(Locale.CHINA)` 按中文首字拼音/本地字母序）；开关关闭时也可预先切换偏好。
- 排序设置改为每次书架刷新时动态读取，开关或模式切换后返回书架立即重排，无需重启。置顶书始终优先；排序只作用于书架顶层展示，合集内卷号顺序与「下一本」续读逻辑不变。新增偏好 `shelfSortMode` 随设置备份与恢复，旧备份缺少该键时保留本机值。

### 备份完成跳转

- 「备份到 Summer Link」完成且任务已交给蓝牙时，主按钮变为「前往蓝牙传输」，点击直接进入蓝牙传输页；本地备份与恢复流程不变。

### 中文句号分卷修复

- `SeriesTitle` 抽取统一分隔符常量 `SEP_CHARS`，供 `TAIL_JUNK`、`AUTHOR_COLON`、`STATUS_TAIL`、`SEP_TAIL` 共用；`朔与茉莉。1/2/3.epub` 可正确剥出卷号，中文句号与英文句号混用也能归入同一系列。
- 新增中文句号与混用归组测试；`1Q84`、`1984`、`86-不存在的战区`、`一人之下` 等保护规则保持不变。

## 9.5.3 — 2026-12-25

### 阅读统计周切换

- 统计页新增周偏移查询：`ReadingDays` 支持按周取周一至周日日期键与范围文案，`ReadingStatisticsStore` / 仓库接口在不改既有 `DAY_PREFIX + yyyy-MM-dd` 存储结构的前提下读取历史周。
- 顶部仪表盘可左右滑动切换历史周，最多回到本周，不会滑到未来；第二列标签随当前浏览周显示「本周」「上周」或 `MM/dd–MM/dd`，第一列始终显示真实今日时长，第三列保持累计时长。
- 点击柱图可选中某一天并在固定摘要行显示星期与时长，再次点击取消；未选中时显示峰值或暂无阅读。柱顶浮动「XX分」标签已移除，避免重叠和裁切；摘要行左右箭头复用 `Ui.drawChevron()` 提供点按切周兜底。
- 切周会清空日期选中；竖向滚动仍作用于下方书籍列表，只有从仪表盘内开始的横向手势才锁定为切周。

### 全站视觉精修

- 书架 EPUB / TXT 标签改为按文字宽度自适应的小胶囊；未选中底部 Tab 改用极淡底色，仅选中项保留实心主色。
- 书架、设置、统计三页标题统一为 `Ui.T_TITLE` 与同一视觉中心；统计页顶部留白下移，仪表盘去掉三列竖分割线并为 7 根柱子补上满高淡底轨。
- 统计页合集展开箭头改用 `Ui.drawChevron()`，进度胶囊与标题文字用 `Ui.baseline()` 对齐；书架与统计展开子项增加低对比左侧引导线。
- 书架百分比、统计数值/副信息、设置副标题以及阅读页侧边时间和进度启用等宽数字 `tnum`；阅读页底部自动滚屏胶囊改用缓存 `FontMetrics` 与 `Ui.baseline()` 精确居中。

### 版本与构建

- 手表端 `9.5.3`（versionCode 108），Summer Link 保持 `1.5`（versionCode 6，未变化）。
- Host：主模块 **616/616**、btcore **102/102**、phone **5/5**；新增 `ReadingDaysTest`（4 个）与 `ReadingStatsViewModelTest`（5 个），覆盖跨周/跨月/跨年日期键、周范围文案、禁止滑到未来、切周清空选日、选日切换/取消以及历史周下 `today` 仍为真实今日。
- `tools/ci.sh --quick` 通过：旧接口与架构/样式检查、Android Lint、三模块主机测试、AndroidTest 编译、Release/R8 和 `git diff --check`；Lint 未新增需要基线豁免的错误。

## 9.5.2 — 2026-12-22

### TXT 长章分段阅读

- TXT 超过分段阈值的物理章节不再以「本章内容超过阅读器上限，已截断」结束并丢弃后文：按可见字符拆成连续展示章节，第一段保留原标题，后续段追加「第二段」「第三段」……，整章正文可以顺序读完。原文件、规范化缓存和物理章节索引不变。
- 设置页的「TXT 章节截断」改名为「TXT 章节分段」，副标题改为「每段 N 字」；范围仍为 1,000–8,000 字、默认 8,000、每步 500。阈值变化会清空旧阈值缓存、预加载和段起点表，并立即重排当前章节。
- 新增 `TxtChapterSections` 维护物理章节与展示分段的映射；后续段由 `TxtPartBoundsBuilder` 首次读取时扫描一次正文得到的起点定位。段读取按可见字数上限停止，不再把用户阈值当作错误；底层 2,000,000 字符/20,000 Block 保护仍保留。
- 阅读进度、书签和备份仍保存物理章节下标与整章可见偏移（规范坐标），阅读页、目录、上一章/下一章和搜索使用展示分段下标。`Book` 新增 `canonicalChapterCount/Title/Chars` 与 `toCanonicalPosition/toDisplayPosition` 换算接口；旧进度和旧书签无需迁移仍落在同一处内容。
- 阈值变化时，阅读页按旧阈值找回规范位置，再换算到新阈值的对应分段；书签返回位置同步换算，搜索高亮清除。进度保存的标题仍是物理章节名，书签列表显示创建时的段名。
- 搜索覆盖原来被截断的正文；搜索按展示分段逐段扫描，跨两个分段边界的连续词不会命中。
- 分段边界按可见 UTF-16 code unit 计算，可能落在一行中间；读取和行尾裁剪保留行内空白，拼接所有分段可还原完整可见正文。

### 测试

- Host 主模块 602/602 通过，相对 9.5.1 的 591 新增 11 个用例：`TxtChapterSectionsTest` 覆盖 10,000 字拆成两段与标题后缀、跨行内空白/行尾边界、三段编号、空白裁剪、搜索后段、规范/展示坐标换算和阈值切换；`ReadingViewModelTest` 覆盖旧物理位置恢复、规范坐标保存、书签映射、阈值切换与书签返回位置。
- 更新旧的截断断言：默认 8,000 字和 2,000,000 字保护下，超长章节改为无错误提示的多段展示；底层 20,000 Block 保护仍保留。
- btcore / phone / lint / Release 构建结果在下方「版本与构建」记录。

### 版本与构建

- 手表端 `9.5.2`（versionCode 107），Summer Link 保持 `1.5`（versionCode 6，未变化）。
- Host：主模块 **602/602**、btcore **102/102**、phone **5/5**；`tools/ci.sh` 完整门禁通过（版本检查、旧接口与架构/样式检查、Android Lint、三模块主机测试、AndroidTest 编译、Release/R8）；正式 v3 签名 APK 验证通过。
- 正式包 `summerread-9.5.2.apk`（1,883,785 字节，SHA-256 `c2f41f9109e3e3972eef3da99219d1ee36bd5f5c0fbada503b2faae9d1511f83`）。
- 尚未连接 Android 手表/手机，真机排版、分段翻页、阈值切换重排和内存/帧率未执行；Host 测试与构建结果不能替代真机验收。

## 9.5.1 — 2026-12-21

### TXT 流式读取内核重构

- 新增独立 TXT 数据层：`TxtStreamEncoding` 流式探测编码，`TxtNormalizer` 边解码边写“无 BOM、UTF-8、LF”的规范化正文缓存并建立章节索引，不再把整本 TXT 解码成常驻字符串。
- 索引记录标题、顺序、字节范围、UTF-16 字符范围、源字符范围、可见字数和每章字数；索引文件带版本、源文件身份、正文采样摘要和 CRC，源文件大小/时间/inode+ctime/采样内容变化时在下次打开时自动重建。损坏索引、截断正文和异常退出临时文件都有恢复路径。
- 章节读取按索引字节范围进行；64K 字符检查点支持章节内分块读取。保留 2,000,000 字符 / 20,000 个 Block 的底层安全上限，TXT 的实际字符截断由本版新增的设置项控制（默认 8,000 字，见下）。
- 新增可配置有界 LRU：默认最多 3 章、单章约 720 KiB、总量约 2 MiB；当前阅读章节不参与淘汰，超限章节不缓存。同一章节的并发请求合并，相邻章节后台预加载，阅读排版路径不会让搜索扫描改变当前章节。
- 保留旧 `TxtBook` / `TxtEncoding` / `TxtChapterIndexer` / `TxtBlockReader` 与新内核并存对照；`ReadingEngine` 的 TXT 默认入口切到 `StreamingTxtBook`。EPUB 引擎未改。
- 删除书籍时清理 `.summer-read-txt` 旁路缓存，避免规范化文件长期占用存储。

### TXT 按需读取、缓存与超长章节深化

- 随机读取从字符检查点或章节起点开始，字节上界收紧到目标字符附近检查点与章节末尾的较小值；`readChapterChars()` 不再为了章节内偏移读取上一章，章节读取也会在声明的字节区间结束。
- `BoundedInputStream` 补齐 `read(byte[], off, len)` 的边界/零长度语义，预定位不足时用单字节读取补齐，区间内提前 EOF 改为抛出 `IOException`，不再把截断正文当成正常结尾；输入流构造失败也会关闭文件，所有 `Reader` 通过 `use` 释放。
- `readChars` 每次只创建一个按需定长的字符缓冲（旧实现每次创建两个 8 KiB 缓冲），并检查线程中断。
- 修复 `TxtChapterReader` 的行内 Tab 被折叠成空格、行尾大量空白参与章节截断判断的问题；行首/行尾只裁剪 `<= ' '` 的 ASCII 空白，行内空白原样保留。行缓冲改为单个有界 `StringBuilder`，不再为尾随空白再分配第二个长缓冲。
- 对齐 `TxtBlockReader` 的章节上限 EOF 边界：字符/Block 恰好到达上限时，只有确实还有下一行才标记截断错误；章节内容顺序、标题 Block、可见计数、`error` 文本和旧实现一致。
- `TxtUtf8Counter` 与实际 UTF-8 写入对齐未配对代理项的替换字节数，首个检查点必须为 `(0, 0)`；有效代理对仍按 4 字节、每 64K 字符记录检查点，Emoji 附近不会读偏。
- 缓存估算改为更保守的 Entry 224 + 标题 48 + 每 Block 128 + 每 Block 文本头 48 字节，字符内容仍按 2 字节/UTF-16 code unit；`chapter.chars` 参与 O(1) 估算。该数值只用于有界淘汰，不是真实 JVM/ART 堆占用。
- 预加载改为单个守护线程加最新请求合并：新翻页通过 generation 作废旧请求并中断旧读取；只保留最新一组待处理章节；前后台共用 `SingleFlight`，已缓存章节跳过；预加载异常、取消或 OOM 不会暴露成前台 `chapter()` 失败，等待者会自行重试；后台只写缓存，不更新当前章节保护位。`clear()` / `close()` 递增 epoch，旧加载完成后不能回写缓存。
- `SingleFlight` 失败时先移除 in-flight key 再唤醒等待者，避免前台从失败预加载重试时再次拿到同一个失败结果。
- `StreamingTxtBook.fitsCache()` 与缓存共用同一估算公式；索引缺少 Block 数时只做单 Block 粗筛，真正的单章限制在读取后由缓存执行。
- `ReadingEngine`、`Book` / `Chapter` / `Block` 公共接口、EPUB 引擎、旧 `TxtBlockReader`、阅读进度和书签坐标未改；没有引入 WatchReader 源码或依赖，没有提高章节/缓存上限。

### TXT 超长章节截断阈值设置

- 设置页新增「TXT 章节截断」步进卡片：达到用户设定的字数后截断 TXT 章节并显示原有提示；可调范围 **1,000–8,000 字**，默认 **8,000 字**，每步 500 字，超出范围时由存储层夹紧。
- 新增偏好 `txtChapterLimit`，纳入设置读取、写入、全量备份与恢复范围校验；旧安装没有该键时使用 8,000 字默认值，旧备份缺少该键时保留本机值。
- `ReadingSettings`、`ReadingEngine.open()` 和 `StreamingTxtBook` 支持实时阈值提供器；阈值变化会清除旧阈值下的章节缓存、作废旧预加载，并重新读取当前章节。
- `ReaderView` 与 `ReadingViewModel` 把截断阈值纳入布局判断和布局缓存 key，从设置页返回阅读页后当前章节立即按新阈值重排。
- 底层 2,000,000 字符保护、20,000 Block 上限、旧 `TxtBlockReader` 和 EPUB 引擎保持不变；备份恢复校验继续按原始 2,000,000 字符上限检查旧进度/书签偏移，避免调低阅读阈值后误删仍可恢复的数据。
- 字号/行距/截断阈值修改后不会改写原文件或章节索引，只影响阅读显示与搜索读取。

### 版本与构建

- 手表端 `9.5.1`（versionCode 106），Summer Link 保持 `1.5`（versionCode 6，未变化）。
- 正式包 `summerread-9.5.1.apk`（1,879,689 字节，SHA-256 `cb03b66c872732fd4817a57d90bdcb574db1177ffb302139053a1af7b7bdf798`，v3 签名验证通过）。

### 测试

- Host：主模块 **591/591** 通过、btcore **102/102** 通过、phone **5/5** 通过；相对 9.4.4 主模块新增 53 个用例，覆盖 TXT 随机读取/截断/中断/文件描述符、超长章节边界、缓存预算/当前章节保护、并发合并、预加载取消与失败重试、关闭后停止、主机基准、空白兼容回归，以及章节截断设置的默认值、范围夹紧、偏好/备份恢复和实时重排。
- Host 新增 `TxtKernelOptimizationTest`（24 个）和 `TxtKernelBenchmarkTest`（1 个分项基准），并扩展 `TxtStreamingCoreTest`、`PreferenceStoresTest`、`SettingsCardTextTest` 与备份恢复用例；覆盖 UTF-8/UTF-16LE/BE/GB18030、BOM 与无 BOM、CRLF/LF/CR、Emoji 与代理对、坏字节、章节规则、固定分段、索引持久化/损坏、同 stat 替换、缓存上限、当前章节保护、并发、预加载取消/失败/OOM、关闭、截断、线程中断、文件描述符复用和 32 MiB 随机读取。
- Host JVM 32 MiB 样本（同机 3 次中位数）：9.5.1 默认 8,000 字时首次打开 632 ms（含构建规范化正文+索引）、重开 2 ms、末章读取 3 ms、GC 后保留 <0.1 MiB；9.4.4 旧 TxtBook 为 297 ms / 191 ms / 1 ms / 26.9 MiB（重开需再次整本解码）。9.5.1 放开到旧 2M 上限时为 559 ms / 2 ms / 5 ms / <0.1 MiB。首开较慢来自额外写规范化缓存，换来重开和常驻堆显著下降；不是手表真机结果。
- 分项基准（相对 9.5.1 第一阶段 `104320e`，不是 9.4.4）：4 KiB 检查点随机读中位数 175 → 152 µs；无预加载的 440 次顺序缓存读取 56 → 40 ms；预加载等待下一章后 159 页命中率 99.4%（前后相同），但预加载场景总耗时 844 → 887 ms，属于宿主噪声与每轮线程启动成本，不能据此宣称手表上的预加载延迟改善。完整数据见 `docs/9.5.1-txt-kernel-report.md`。
- `tools/ci.sh` 完整门禁在 TXT 内核阶段通过；加入章节截断设置后再次通过 `tools/ci.sh --quick`（版本检查、legacy facade、架构、样式、lint、三模块主机测试、AndroidTest 编译和 Release/R8），并用 `build.sh` 完成标准 APK 正式签名与 apksigner v3 验证；`git diff --check` 通过。
- 本次没有连接 Android 手表/手机，真机安装、内存、帧率、温度、后台和预加载耗时未执行；Release APK 能构建不等于真机验收通过。

## 9.4.4 — 2026-12-15

### 备份到 Summer Link · 自定义类别

- 「备份到 Summer Link」不再固定生成全量备份：先进入类别选择（默认全选），
  可任意勾选五类数据，查看预览后点「发送到手机」。原一键全量发送入口改为这个
  选择流程，仍保留 256 MiB 蓝牙单文件上限提示。
- 备份首页五张入口卡片从 32 高度恢复到 38，列表改为可上下滑动，第五张卡片露出
  顶部提示；点击位置会按滚动偏移计算。
- Summer Link 1.5 接受不含 `READING_STATS` 的自定义备份 ZIP 并保存；只有含阅读
  时长的备份才更新「记录」页。声明包含阅读时长却缺少统计文件的备份仍被拒绝。
- 手机端 `Summer Link 1.5`（versionCode 6），手表端 `9.4.4`（versionCode 105）。
  旧版 Summer Link 1.4 仍可接收含阅读时长的备份；不含阅读时长的自定义备份需要
  升级到 1.5。

### 测试

- Host：538 个主模块测试、102 个 btcore 测试、5 个 phone 测试通过。
- `tools/ci.sh --quick`、完整 lint、架构 / 样式检查和 Release 构建通过。

### 构建

- 手表端：`summerread-9.4.4.apk`（1,867,401 字节，SHA-256
  `8d8398bca862c9a9c0a689450b8fc69866479e4222ebfd60ce4e105dacb98d25`）。
- Summer Link：`summerlink-1.5.apk`（1,186,524 字节，SHA-256
  `7ef58be49c47dcab3e1556ec4fc315ecb1a87df048784361738a2aab064650d3`）。

## 9.4.3 — 2026-12-15

### Summer Link 阅读记录与直接备份

- Summer Read 的「数据备份」首页新增「备份到 Summer Link」：一次生成全量 ZIP，经蓝牙
  发送到手机；超过蓝牙单文件 256 MiB 上限时直接提示改用文件备份。
- Summer Link 新增「记录」标签：展示最近一份备份的今日 / 本周 / 累计时长、本周每日
  柱状图、每日明细（点日期展开当天的每本书）和按书籍汇总。
- 蓝牙传输协议字段不变，文件名策略新增 `SummerRead-*.zip` 备份；TXT / EPUB 书籍过滤
  保持不变。手机端校验备份 manifest 与阅读时长后在 Summer Link 内原子保存，并写入
  最近快照；「清理已完成记录」不会删除备份。
- 新增备份解析、文件名策略和备份页发送队列测试。
- 手表端 versionCode 104 / versionName 9.4.3，Summer Link versionCode 5 / versionName 1.4；
  两端都需要更新，旧版 Summer Link 仍会拒绝 `.zip` 备份报价。

### 审计修复

- 旧 JSON 恢复现在会清理 `stats.legacy.migrated.v1:*` 与 `stats.id.migration.v1`，避免
  已经迁移过的设备恢复旧书名数据后被“迁移完成”标记跳过；回滚会恢复原标记。
- 带 bookId 的同名多书 JSON 恢复按各自身份写入，不再都折到当前文件的本地别名。
- 全量备份恢复校验的每日明细按 `(date, bookId, name)` 排序，与备份解析保持一致；
  修复同一天有多本书、标题顺序与 ID 顺序不同时恢复必然校验失败的问题。
- 身份模式下旧 JSON / CSV 导出只使用 id 统计，不再把保留用于回滚的旧书名键
  重复计入分书时长与累计。
- 阅读记录详情按当前 bookId 过滤，避免同名但历史身份不同的记录合并显示。
- 新增 6 条回归测试覆盖上述恢复、导出和详情过滤场景。

### 同时包含

- 阅读时长记录系统优化：统计改用稳定 bookId、旧版数据幂等迁移、待结算日志先落盘
  再结算并隔离损坏日志、备份保留可选 bookId 身份；详见
  [docs/9.4.2-reading-stats-optimization.md](docs/9.4.2-reading-stats-optimization.md)。
- UI 美观性与圆屏视觉体验优化：重调 OLED 色阶与圆角/描边令牌、统一 Material 与
  Canvas 控件按压反馈、阅读器辅助信息降噪、统计柱状图顶部圆角与高亮、手机端青瓷
  主题对齐；详见 [docs/9.4.2-ui-visual-polish.md](docs/9.4.2-ui-visual-polish.md)。

### 测试

- Host：536 个主模块测试、102 个 btcore 测试、4 个 phone 测试通过。
- `tools/ci.sh --quick`、完整 lint、架构 / 样式检查和 Release 构建通过。

### 构建

- 手表端：`summerread-9.4.3.apk`（1,867,401 字节，SHA-256
  `28540ee717a4dbc3c4838c3fa8a186d4a5e76bd1f32b8de6185fa186b2bb7220`）。
- Summer Link：`summerlink-1.4.apk`（1,186,524 字节，SHA-256
  `0f9064848010aa50009e8f44b0d63fd64919ae2d5ddfd51724bf3fb6aea6651a`）。

## 9.4.2 — 2026-12-15

### 修复 · 合集内续读

- 末章末尾的「— 全书完 —」块被当成导航卡片吞掉点击，点屏翻页的用户无法触发
  3 秒续读倒计时；现在只屏蔽上一章/下一章卡片，全书完区域可正常翻到续读。
- 书架页按「置顶 + 持久化书架顺序」排序，而续读查询此前直接使用目录扫描顺序；
  没有卷号的手动合集或同名合集会把下一卷选错。现在两边共用同一份书架排序。
- 下一卷的书名和“是否查询结束”原来是两个独立 StateFlow，查询完成但没有下一卷、
  或下一卷晚到时会漏掉提示；全书末尾也不会再用 2.5 秒超时误报最后一章并丢掉自动
  续读。现在改为一个原子的 `NextBookState`。
- 倒计时期间下一卷快照变化会重新计时或取消，不会打开已经过期的书；表冠、按键输入
  也会取消倒计时，避免用户已经离开末页还被自动切到下一卷。
- 新增续读状态机、书架排序、手势和宿主时序的回归测试。
- versionCode 103，versionName 9.4.2。

### 测试

- Host：509 个主模块测试 + 98 个 btcore 测试通过。
- `tools/ci.sh --quick`、完整 lint、架构/风格检查通过。

## 9.4.1 — 2026-12-14

### 安全与稳定性

- EPUB CSS 注释移除改为线性扫描，去掉会回溯的正则；长段未闭合 `/*` 不再把解析线程
  拖住数分钟，解析取消也能继续生效。
- 蓝牙手动接受文件时要求任务仍处于等待确认状态且来自当前连接；断线时清空待确认
  报价。修复了“旧设备报价 + 新设备连接”被错误信任、以及 OFFER 可无限产生任务和
  定时器的问题；接收任务达到上限后淘汰最久的中断/失败记录。
- 手机网页传书改为 HTTPS，每次服务启动生成一张本机自签证书；浏览器打开本次页面
  时需手动信任。未知设备刷满 Bluetooth 信任注册表时改为淘汰最旧的未确认记录。
- TXT 单章与 EPUB 共用 2,000,000 字符 / 20,000 块上限，超限显示提示并截断，避免
  单个超长章节在手表上把排版内存拉爆。
- 旧版 JSON 恢复统一检查未完成的恢复事务并结算会话；备份准备在读取后被取消时会
  释放预留和临时 ZIP。删除书籍时同时清理置顶键。

### 备份与文件名

- 导入/传书文件名统一规范为 NFC；全量备份不再因为历史 NFD 文件名直接拒绝，重名
  比较仍按 NFC + 大小写不敏感进行。
- EPUB OPF 标题/作者截断到 512 字符，manifest/spine 最高 20,000 条，目录标签截断到
  200 字符。

### 兼容性

- 传书地址从 `http://` 变为 `https://`；浏览器会出现自签证书警告，确认后页面/令牌
  流程与原版一致。证书不落盘，离开传书页后服务停止。
- 旧版 JSON 备份和全量 ZIP 格式字段不变；非 NFC 的旧书名可以正常导出/恢复。

### 工程

- CI 在样式检查后运行完整 Android lint（手表 / btcore / 手机）；既有告警通过各模块的
  `lint-baseline.xml` 冻结，新增问题会直接阻断构建。
- versionCode 102，versionName 9.4.1。

## 9.3.8 — 2026-12-13

### 修复 ·「下一本」按钮闪烁且点不到

- 根因：按钮是 `MaterialButton` 子 View，几何却在 `onDraw` 里手动 `measure`/`layout`。
  `setText` 或切换可见性会触发 `requestLayout`，父布局按 `0×0` 的 LayoutParams 重新摆放它，
  下一帧再在 `onDraw` 里摆回来；结果按钮一直闪，点按也落不到按钮上，被底下的翻页手势吃掉。
  9.3.7 起手动读到末尾也会倒计时、文案每秒变化，问题变成必现。
- 改法：不再用子 View。`ReaderView` 算好矩形和文案，`ReaderChromeRenderer.drawNext()`
  直接画在画布上，`onTouchEvent` 先判断按下点是否落在按钮矩形内，命中就整段手势交给按钮；
  点击区域和绘制区域完全一致，按下态用 primary 反色。
- 按钮出现/消失、倒计时文案刷新、按下反馈都只触发一次 `invalidate`，不再有布局往返。

### 测试

- Host：491 个应用测试通过；Release / R8 / 签名 APK 构建通过。

### 构建

- versionCode 101，versionName 9.3.8。

## 9.3.7 — 2026-12-13

### 修复 · 震动反馈

- 触感时长从 8/14ms 提到 15/22ms，振幅下限抬到 32：8ms 的 one-shot 在手表上短到
  基本感觉不到，这是“震动失效”的主因。
- API 31+ 改用 `VibratorManager.defaultVibrator`；带 `AudioAttributes` 的调用被系统
  拒绝时，去掉属性再试一次。
- 不再读已废弃的 `Settings.System.HAPTIC_FEEDBACK_ENABLED`：ColorOS 上常见写 0，
  会把整个 App 的触感静默关掉；总开关只认 App 自己的设置。
- 设置页的「测试」按钮仍然无视总开关和节流，按当前强度给一次 60ms 的明确反馈。

### 重新实现 · 合集内续读

- **行为变化**：读完一卷不再要求开着自动滚屏才续读。手动翻到末章末尾同样进入 3 秒
  倒计时，到点自动打开下一卷；9.3.6 及以前手动翻页只亮按钮、不自动切书。
- 自动滚屏读完时下一卷继续自动滚屏；手动翻页读完时下一卷不会突然自己滚起来。
- 下一卷还在后台查询时，末尾先等 2.5 秒，查到就接上倒计时，不再直接说“最后一章”。
- 任意触摸、返回、打开阅读菜单都会取消倒计时。

### 继续优化 · 自动合集归类

- **行为变化**：同名书现在也归成一个合集（`书.epub` + `书.txt`、`书 01.epub` +
  `书 01.txt`）。9.3.6 及以前同名不同格式是刻意分开的，书架上会出现两行一模一样的书。
- 只是标签/作者不同的版本（`书【精校】` vs `书`）仍不合并，避免把同一本书的不同版本
  算成两个分卷。
- 合集选择页的「自动合并」判断改为复用 `BookGrouping`，不再维护第二套规则。

### 测试

- `BookGroupingTest`、`ReadingStatsGroupsTest` 更新同名书用例（原来断言“同名不合并”）。
- Host：491 个应用测试通过；Release / R8 / 签名 APK 构建通过。

### 构建

- versionCode 100，versionName 9.3.7。

## 9.3.6 — 2026-12-13

### 合集自动归类

- 卷号识别扩到更多写法：`卷2`、`2卷`、`第2話`、`第2巻`、`十二冊`、`上册`、`下巻`、
  `前篇`、`Ep.3`、`Episode 3`、`Book 3`、`Part 2`、`Season 2`、`#3`、`（二）`、
  `①②`、`Ⅲ`、`刀剑神域：上`。同系列不会再因为卷号写法不同而漏合成一个合集。
- 归类标准更严格：只有真的剥到卷号才算“分卷”。`【精校】`、`(epub)`、`_作者：xx`、
  `某某著`、`全本/完结` 这类噪声只负责清洗名字，不再让同一本书的不同校对版或不同
  格式并成一个合集。
- 重复副本识别补充 `书名（副本）.epub`、`书名 -1.epub`、`书名 (1).epub`；副本依旧
  保持单本，不算分卷，同名不同格式（`书.epub` + `书.txt`）也仍然各自独立。
- 全角数字、全角空格与半/全角括号、冒号在比较前统一；只差 `０１`/`01`、`（）`/`()`
  的分卷现在能合到一行。
- 反例仍然不拆：`1Q84`、`1984`、`86-不存在的战区` 这类以数字开头/结尾的真书名，
  以及 `一人之下` 这类把 `下` 当字用的书名。
- 合集选择页「不归入合集」的详情从“按书名合并”改为“按卷号合并”。

### 合集内顺序与续读

- 合集内改为按卷号从小到大排：`xxxx.1.epub` → `xxxx.2.epub` → … → `xxxx.10.epub`，
  数字按数值比较（2 在 10 前面）；没有卷号的书保持书架顺序、排在前面。
- 书架展开的分卷行、统计页分卷列表、阅读记录的分卷列表和「下一本」共用这一顺序，
  手动合集的成员也按卷号排；没有任何卷号的手动合集保持原来的顺序。
- 合集内自动续读恢复：自动滚屏读到末章末尾会亮「下一本」并进入 3 秒倒计时，倒计时
  结束自动打开下一卷并保持自动滚屏；手动翻到末尾只亮按钮、不自动切书。
- 9.3.4 把下一卷查询改成异步后，读到末尾时可能还没查到：现在先等 2.5 秒，查到就接上
  倒计时，确实没有下一卷才提示「已经是合集最后一本了」。

### 实现

- 新增 `ReaderNextPrompt`：把「下一本」文案、3 秒倒计时和末尾等待从 `ReaderView`
  拆出来，`ReaderView.kt` 从 919 行回落到 896 行，`tools/style-baseline.json` 清空。
- `SeriesTitle.Candidate` 新增 `index`（卷号数字），`BookGrouping` 用它给合集内排序。

### 约定

- README 新增「开发建议」：以后删除或搬走功能，必须在当次版本的 CHANGELOG 里写明
  删了什么、为什么删、替代入口在哪；只写在提交信息里不算数。

### 测试

- `SeriesTitleTest` 5 组、`BookGroupingTest` 7 组、`CollectionOrderTest` 1 组新用例：
  卷号写法、噪声不算卷号、反例、重复副本、卷号排序和「下一本」顺序。
- Host：490 个应用测试 + 95 个 btcore 测试通过；Release / R8 / 签名 APK 构建通过。

### 构建

- versionCode 99，versionName 9.3.6；`summerread-9.3.6.apk`（1,846,921 字节），
  SHA-256 `30f5c1d59daba3b4206daa3fc83f81de54ffad212869237e8a57c0ab093f71b7`。

## 9.3.5 — 2026-12-13

基于 9.3.4 的引导页体验版本；阅读引擎、书架缓存、蓝牙协议和备份格式未改。

### 四页新手引导

- 首次启动引导从两页扩为四页，每页只放两张功能卡片，避免圆屏上塞三行以上内容：
  开始使用、自在阅读、舒适阅读、打造你的阅读空间。
- 第一页说明手机传书（扫码或蓝牙发送 TXT / EPUB）和本地文件导入，本地卡明确
  “加入书架”；第二页说明轻点翻页、长按正文，并提示轻点翻页可在设置中关闭；
  第三页说明表冠滚动和阅读设置；第四页说明书架/合集/阅读记录与备份恢复，底部
  提示更多功能在设置页。
- 页面内容抽到 `OnboardingContent` 数据表，标题、副标题、卡片标题/说明和补充提示
  全部使用字符串资源；绘制层不再用零散 `if/else` 选择中文文案。

### 视觉与圆屏适配

- 保留自定义 Canvas 绘制和 Material 按钮，统一标题层级、卡片圆角、间距和进度圆点。
- 每页卡片从三张降为两张，卡片内边距和间距加大，正文/卡片标题字号略增，让
  466 圆屏上的内容不再挤在一起。
- 去掉卡片左侧的圆形图标位，标题和说明直接从卡片左侧起排，不再用前置图形挤占
  文字宽度。
- 去掉引导内容区外层的大圆角面板和描边，卡片直接落在页面背景上，只保留不可见
  裁剪区；视觉上少一层“框”，更接近应用其他页面的开放布局。
- 内容裁剪区向下延伸到按钮上方，减少底部文字被提前截断/遮蔽。
- 不引入图片资源；所有背景、卡片和进度点仍由 Canvas 基本图元绘制。
- 面板、按钮和进度点按 `Ui.roundScreenRadius()` 的圆屏安全区重新计算；标题宽度按
  标题上沿弦长收紧，各页共用同一标题/副标题字号，避免翻页字号跳动。

### 交互与状态

- 左右滑动切页、上下滑动/表冠滚动保留；页码统一经 `OnboardingPager` 夹取，
  每页保存自己的滚动位置，尺寸变化后重新夹取。
- 第一页右滑和最后一页左滑无操作；返回键逐页后退，第一页仍退出引导；
  跳过/开始阅读通过一次性 `finished` 守卫防止重复完成。
- 设置页重新查看引导时传入 `revisit = true`，完成回调只重建设置页，不写
  `onboardingDone`；Activity 重建时重新查看页恢复为设置页，不恢复成首次启动引导。
- 首次启动仍由 `MainActivity` 调用 `hostModel.finishOnboarding()`，随后消费最新
  外部导入 Intent 或恢复原启动流程；`ImportIntentHandler` 未改。

### 测试

- 新增 `OnboardingContentTest`、`OnboardingGeometryTest`、`OnboardingPagerTest`，
  覆盖四页结构、每页两张卡片、资源完整性、圆屏边界、页码越界、分页滚动恢复和尺寸变化夹取。
- Host：476 个应用测试 + 95 个 btcore 测试通过；Release/R8/签名 APK 构建通过。
- 真机圆屏、表冠、浅/深色主题与外部 Intent 场景未执行（当前环境无 adb 设备），
  见 `docs/9.3.5-onboarding.md`。

## 9.3.4 — 2026-12-13

基于 9.3.3-shelf-performance 的架构与稳定性版本；书架缓存、可见区绘制、阅读引擎
接口和备份格式保持不变。

### 阅读器打开流程

- `ReaderHostViewModel` 不再在 `OpenState.Ready` 发布前查询下一卷：当前书打开后
  立即初始化 `ReadingViewModel` 并发布 Ready，下一卷查询改为独立后台任务。
- 下一卷改为独立的 `nextBook: StateFlow<NextBook?>`；`ReaderView` 附着期间只更新
  “下一本”按钮，晚到、失败或被取消的查询不会触发阅读器重建。
- 打开任务与下一卷查询都带 generation 校验，快速切书时旧结果不能覆盖新书；
  `closeBook()` 会同时取消查询并清空下一卷状态。
- 下一卷查询改用 `ReadingCollectionSource.snapshot()`，一次读取 manual collections
  和 auto-ignore，不再分别解码同一份 JSON。

### 书架与合集批量事务

- `BookCatalog.updatePinned(names, pinned)`：`ShelfDataStore.updatePinned()` 在同一个
  事务内合并当前置顶集合，只改目标书，不会误取消其他置顶书籍。
- `LibraryViewModel.updatePinned()` 整组置顶改为一次事务；失败时重新读取真实书架，
  不再先提交本地快照。
- `ReadingCollectionsStore.removeFromCollections()`：一次读取、解码、批量移除、
  清理空合集、编码、提交；`setAutoIgnored(books, ignored)` 同样一次提交。
- `LibraryViewModel.detach()` 的手动合集解散和自动合集解散都改为单次批量操作；
  持久化失败时重新校验，成功后统一提交书架快照。

### 资源生命周期与删除一致性

- `BookLease.use()` 的释放与关闭等待改在 `NonCancellable` 区间执行：调用方取消后
  仍会完成 close，且原始异常/取消信号不会被清理吞掉。
- 书籍文件删除成功后统一清理进度位置键、书签、手动合集关系、自动合并豁免和
  字数缓存；删除失败时不会提前清理元数据。传输端删除复用同一套清理。

### 测试

- 新增/扩展 `ReaderHostViewModelTest`、`LibraryViewModelTest`、
  `ReadingCollectionsStoreTest`、`ShelfDataStoreTest`、`BookLeaseTest`、
  `RepositoryServicesTest`、`BookDeletionCleanupTest`、`PreferenceStoresTest`。
- 覆盖：当前书不等待下一卷、下一卷失败/晚到、快速切书、单次合集快照、整组置顶、
  批量解散、空合集清理、重复/不存在成员、提交失败、CancellationException 下关闭、
  延迟关闭、并发读取、删除元数据清理。
- Host JVM 468 个测试通过（76 个测试类）；btcore 95 个测试通过。真机 466×466 验收未执行
  （当前环境无 adb 设备），见 `docs/9.3.4-audit.md`。

## 9.3.3 — 2026-12-13

基于 9.3.2 阅读引擎的手表端修复版本，阅读排版、编码、章节和搜索逻辑未改。

### 蓝牙接收

- 修复蓝牙接收书籍「保存失败」：接收临时文件在应用内部存储，书库在外部存储，
  跨挂载点 `renameTo` 必定返回 EXDEV；书籍发布改为在目标目录写隐藏暂存文件、
  fsync 后再原子改名，成功后清理源临时文件。此前接收完成的文件实际从未入库。
- 传输任务页重排：卡片高度 46→62，文件名、方向/状态、字节/百分比和操作分层，
  进度条改为整宽；卡片收窄到圆屏安全宽度，增加滚动渐隐、按压高亮和更大的字号。

### 蓝牙弹窗与设置页

- 手表端「接收文件」「连接/配对设备」「取消传输」统一改用 `M3eDialogs`：
  全屏 surfaceContainerHigh 容器、居中标题与说明、底部整宽胶囊按钮（主操作填充、
  次操作文字），取消任务用 error 语义色；页面不再各自拼 `AlertDialog`。
- 接收弹窗的拒绝与返回键都会回绝对方请求，避免弹窗关掉后任务一直停在等待确认。
- 设置页「纯净阅读」补齐标题和说明；开关文案集中到 `SettingsCardText`，绘制层与
  控件层共用一份，修复只有开关、没有文字的空白设置项。

### 测试

- 新增 `SettingsCardTextTest`、`BookFileCoordinatorTest` 跨分区发布/冲突用例；
  Host JVM 419 个测试通过，btcore 95 个测试通过。
- Release APK 版本 9.3.3 / versionCode 96，v3 签名验证通过；真机弹窗与长文件名
  滚动排版仍建议安装后复验。

## 9.3.2 — 2026-12-13

### 阅读引擎基础规范

- 新增 `engine.PositionMapper`：TXT/EPUB 章内偏移统一为 UTF-16 code unit 的
  可见文本坐标，整书百分比统一走 Long/Double 计算并 clamp 到 0..100。
- TXT 打开时计算每章可见字数（与 `chapter()` 的 Block 口径一致），把原文
  章节区间与章内可见偏移显式换算，修复空白行/缩进导致的章内进度偏低和
  章尾跳变；持久化仍是 `(chapter, offset, percent)`，旧数据无需迁移。
- EPUB 的 spine 权重改成 Long 累计，避免大书 `bytesBefore` 溢出；百分比与
  TXT 共用 `PositionMapper`。

### TXT

- 打开改为“样本采样 + 全文 UTF-8 合法性扫描 + 流式解码”，不再把整份
  32 MiB 文件读成 `ByteArray`；同一 32 MiB 样本的 Host JVM 打开分配从
  约 153 MB 降到约 78 MB，保留整本 String 以维持随机章节访问。
- 编码识别覆盖 UTF-8/UTF-8 BOM/GB18030/UTF-16LE/BE（含无 BOM 双端序）；
  只在 UTF-8 少数坏字节时保留 UTF-8 并统计替换字符，不再整本改判。
- 章节规则抽到 `TxtChapterRules`：支持 `第001章`、`Chapter 001`、`第一卷 第一章`
  等，按行首字过滤，拒绝“第一章讲述了……”“第二章内容简介”等正文误判；
  单个早期标记不再丢掉，单个靠后假标记仍回退固定分段。
- 全文搜索改为按 Block 流式扫描，复用 tail/context/window 缓冲，不再为每章
  拼完整字符串；跨段匹配、重叠命中、Emoji/代理对偏移与 200 条上限保持。

### EPUB

- container 支持多个 rootfile（优先 `application/oebps-package+xml`）、URL 编码
  OPF 路径、路径夹回 ZIP 根目录和 NUL 拒绝。
- nav 只取 `epub:type="toc"`（缺失时退回第一个无类型 nav），不再把
  landmarks/page-list 当章节；NCX 修复 navPoint 文本串用；无效 spine idref
  跳过并记录，缺资源章节给出明确错误而不是静默空白。
- XHTML 增加 256 层嵌套上限、单章 200 万字符 / 2 万 Block 上限、内联 CSS
  256 KiB 与单章 4096 条规则上限；超限保留已解析内容并显示提示。
- CSS 新增 `font-size`、`line-height`、`text-decoration`、`display:none`，
  保留 tag/id/class/后代选择器、特异性、`!important`、继承和内联样式；
  用户字号/行距仍是基准，书籍样式只能相对调整。
- 图片采样用 Long 计算并拒绝非法尺寸，避免超大图片/尺寸溢出；图片缓存与
  关闭路径加同步保护。

### 测试

- 新增 `ReaderPositionTest`、`TxtEncodingTest`、`BookSearchTest`、
  `EpubCompatibilityTest`、`ReadingPerformanceTest`；扩展 CSS、样式级联、
  ReadingEngine、设备冒烟测试。
- Host JVM 404 + 93 个测试通过；9.3.2 真机/模拟器验证尚未执行，见
  `docs/9.3.2-known-issues.md`。

## 9.3.1 — 2026-12-13

### 架构治理与依赖方向

- 新增 `contracts.BookFileAccess`：书籍目录、原子发布、同名冲突、删除和查询统一走
  `BookFileCoordinator` 的进程级锁；Data 实现协议，Backup/Repository 只依赖协议。
- 备份契约移出 `repository` 包，消除 Repository → Backup 与 Backup → Repository
  的包级循环；新增 `app.AppCompositionRoot` 作为唯一装配入口，Repository 不再
  实例化备份实现，也不再向下强转 `ReadingBackupManager`。
- `ReadingBackupStore` 拆为 `LegacyBackupService` / `FullBackupService` /
  `CategoryBackupService` / `RestoreRecoveryService`，并保留兼容门面；删除所有
  `UnsupportedOperationException` 默认实现。
- `ReadingBackupManager` 从 600+ 行的全职责类收敛为门面：锁/检查点
  (`BackupOperationGate`)、旧版格式 (`LegacyBackupCoordinator`)、ZIP 导出
  (`BackupExportCoordinator`)、ZIP 恢复 (`BackupRestoreCoordinator`)、
  校验/计划 (`BackupValidationService`) 分离；恢复事务、日志顺序和回滚语义不变。
- 新增 `tools/check-architecture.py` 并接入 `tools/ci.sh`：检查依赖方向、层间循环、
  UI 持有 MainActivity、备份契约默认实现、监听器配对和 `GlobalScope`。

### 蓝牙传输架构

- `FileTransferManager` 拆为发送 worker、接收 handler、会话注册表、ACK/窗口控制器、
  文件发布器；公开 API、协议字段、UUID、ACK 语义和续传规则保持不变。
- `GattLink.kt` 拆为 `GattStream` / `GattServerChannel` / `GattClientChannel`，
  明确 GATT 客户端与服务端、字节流和数据流边界。
- `BtEngine` 的监听器管理收敛到 `ListenerRegistry`：重复注册去重、移除幂等、
  回调异常隔离。
- 修复 `MainActivity.btShelfListener` 只移除未注册的问题：`onStart` 注册、
  `onStop` 移除，`onDestroy` 兜底移除；书架收到蓝牙接收完成事件后刷新。

### UI 解耦

- 新增 `ScreenHost`，页面只访问导航、设置、仓储接口、模型工厂和系统动作；
  `Screen` 不再持有 `MainActivity`，所有 `act.xxx` 调用已迁移。
- Java 阅读页、阅读 chrome、Material 控件、设置/书架渲染器和弹窗同步迁移；
  自绘 UI、动画、触摸与页面行为不变。

### 兼容性与边界

- 备份 ZIP `formatVersion: 1`、旧版 v1/v2 JSON 字段与读取逻辑不变；
- 蓝牙消息结构、UUID、分块/ACK 语义不变；
- 自动化测试与 CI 通过；真实手表/手机的双向传输、备份恢复和 SAF 仍需真机验收，
  见 `docs/9.3.1-known-issues.md`。

## 9.3.0 — 2026-12-12

### 全量备份事务可靠性（第一阶段）

- 新增持久化恢复事务日志 `RestoreJournal`：记录事务 ID、备份 ID、开始/更新时间、
  阶段、状态、已完成类别、原始 reader/书架视图快照、计划新增书籍、临时文件和
  错误原因；日志与快照使用临时文件、fsync 和原子替换写入。
- 恢复阶段覆盖 `PREPARING / SNAPSHOTTED / RESTORING_BOOKS / RESTORING_DATA /
  VERIFYING / COMMITTING / COMPLETED / ROLLING_BACK / ROLLED_BACK /
  FAILED_RECOVERY_REQUIRED`，每阶段都落盘。
- 应用启动时先处理未完成事务，再结算阅读会话日志：未写数据的安全清理；
  已写书籍/偏好则按快照和内容 SHA-256 幂等回滚；验证/提交阶段摘要一致才继续
  提交，否则回滚；无法判断时保留日志和快照并明确提示。
- 回滚只删除有发布记录或临时文件记录、且内容与记录一致的书；同名不同内容的
  本机文件不会被删除。
- 恢复结果统一使用书籍落盘后的 `effectivePlan`，修正冲突书籍、待匹配书签/
  进度混入成功数量的问题，新增 `failedItems` 字段。
- 正式恢复前检查书籍/日志目录可写性，并按“书籍字节 + 快照字节 + 安全余量”
  检查可用空间；空间不足在写入前终止。
- ZIP 校验增强：NFC/控制字符/首尾空白路径拒绝、大小写不敏感重名书籍拒绝、
  ZIP 方法与 CRC/元数据检查、截断错误、压缩比上限、Long 溢出保护。
- 保持备份 ZIP `formatVersion: 1` 和旧版 v1/v2 JSON 备份兼容；旧版本仍可读取
  9.3.0 备份。

### 阅读会话一致性（第四阶段，部分）

- 全局只允许一个活动计时会话；后启动的书籍在旧会话结束前不能注册计时，避免
  备份/恢复只结算其中一个会话而静默丢失时长。
- `ReadingViewModel` 关闭后忽略延迟滚动/跳章回调，旧书位置不会覆盖新书进度。
- 待结算日志读写都校验 id、书名、单条时长、开始时间、百分比，损坏日志不再
  直接进入统计。
- 统计写入先检查累计、分书、每日、每日单书四类目标键的 Int 溢出，再统一写
  Editor，避免部分更新；负的旧值按 0 处理。
- 新增墙钟跳变、uptime 倒退、余量保留、并发会话、关闭后保存等 JVM 测试。
- 真机后台计时、系统杀进程、自动滚屏退出仍未验收。

### EPUB 资源边界（第六阶段，部分）

- EPUB 的 container/OPF/NCX/nav/CSS 一次性读取上限为 8 MiB；超出时元数据解析
  失败并关闭 ZIP，正文仍可读；NCX/nav/CSS 过大时跳过可选资源，不阻断正文。
- 新增 `EpubArchiveTest`，验证超限读取拒绝、流式读取仍可用、关闭幂等。
- 真实 EPUB 排版、图片和极端嵌套仍需设备验证。

### 蓝牙安全：身份认证与认证加密（第二阶段）

- 每个安装生成 EC P-256 长期身份密钥；Hello 可选携带公钥、随机 nonce 和签名，
  双方互相验证身份；旧版对端仍按 legacy 兼容。
- 新增持久化可信设备注册表：首次只登记为未确认；用户手动接受文件后才可信；
  同 deviceId 换公钥拒绝；支持撤销信任。信任判定在建立会话之前执行。
- 身份验证通过后立即做一次临时 EC P-256 ECDH，双方用长期密钥签名绑定临时公钥，
  HKDF-SHA256 派生双向 AES-256-GCM 密钥；应用层不使用硬编码密钥。
- 握手后所有帧切换为 v2 加密帧：GCM nonce = 4 字节方向前缀 + 8 字节序号，
  header 前 12 字节作为 AAD；认证标签失败直接断开，绝不回退明文。
- 防重放：接收序号只在解密成功后前进，重放旧帧因 nonce 不匹配被拒绝；每条连接
  重新握手、重新生成临时密钥，会话 ID 只用于日志。
- 通道等级统一建模：L2CAP secure / RFCOMM secure 为链路加密，GATT 为保护未知，
  insecure L2CAP / SPP / insecure RFCOMM 为链路明文；连接状态同时显示应用层
  结论（设备已认证 · 加密 / 加密会话 · 身份未确认 / 旧版未加密）。
- 降级策略：legacy 明文连接永不进入可信、永不自动接收（即使开启 autoAccept 或
  存在续传任务），也不会自动续传未完成的发送任务，只能由用户手动操作；握手
  安全失败时连接失败提示带具体原因。
- 新增 `SecureSessionTest`、`SecureHandshakeTest`、`ConnectionSecurityTest`：
  覆盖加密往返、密文/header 篡改、跨会话帧、重放、截断、超限、错误身份、
  finish MAC、通道等级与降级策略。
- **尚未在两台真机上验证**；身份字段被整体剥离的主动降级仍只能靠“明文不自动
  接收 + 明确提示”缓解，详见 `docs/9.3-bluetooth-security.md` 第 10 节。

### 蓝牙架构解耦（第三阶段）

- `LinkManager` 拆分为门面 + `HandshakeManager`（身份与安全会话）、
  `ConnectionCoordinator`（连接生命周期、候选收敛、读线程、断开）、
  `TransportSelector`（拨号顺序与可用性）、L2CAP/GATT/RFCOMM `LinkTransport`
  （建链与超时，统一返回 `LinkOpenResult`）；握手、仲裁、状态机不再混在同一个类里。
- 新增 `LinkState` 显式状态机：DISCONNECTED / SCANNING / CONNECTING /
  AUTHENTICATING / CONNECTED / TRANSFERRING / RECONNECTING / CLOSING / FAILED；
  迁移在锁内、phase 在锁外发布，对外 `ConnectionPhase` 与 9.2.0 一致。
- 线程池收敛：监听 accept 固定 4 线程，拨号/握手工作池 1–6 线程 + 16 队列，
  池满关闭 socket 并提示，替代无界 CachedThreadPool；超时统一走 `LinkDeadline`。
- 断点续传与重试判断移入 `TransferRecoveryManager`（纯函数），
  `FileTransferManager` 只负责传输会话、分块与落盘。
- 新增 `HandshakeManagerTest`、`TransportSelectorTest`、`ConnectionCoordinatorTest`、
  `TransferRecoveryManagerTest` 共 23 个 JVM 用例；btcore 13→17 套件、57→80 测试。
- **仍未在两台真机上验证**；`FileTransferManager` 的传输会话循环与
  `GattLink` 大文件尚未继续拆分，详见 `docs/9.3-bluetooth-architecture.md`。

### 核心类职责拆分（第五阶段）

- `FullBackupCodec` 787 行拆为门面 + `BackupJson` 校验原语、清单 codec、
  书架/统计/书签/进度/设置五个类别 codec、书籍身份 codec；公开入口与参数名不变。
- `FullBackupValidator` 拆出 `FullBackupZipInspector`（ZIP 结构/路径/CRC/元数据/
  受限读取）与 `FullBackupVerifier`（整块与流式 SHA-256），只留清单一致性、
  压缩比预算与编排。
- `FullBackupTransaction` 671→189 行，只保留预检、日志阶段、effectivePlan 与
  回滚入口；书籍发布、五类偏好写入、写入后复核、结果构建分别独立。
- `BackupViewModel` 的结果展示移到 `BackupResultFormatter`，新增 2 个格式化测试。
- `FileTransferManager` 抽出 `TransferChunkPolicy`（越界/重复/缺口/连续判定与
  窗口在途数）与 `TransferSessions`（发送/接收会话状态）；发送/接收循环保留在
  管理器并记录边界理由。
- 新增 `TransferChunkPolicyTest` 4 例；btcore 17→18 套件、80→84 测试，app 350→352。
- **仍未真机验证**；`GattLink`、`GattServerChannel`、`ReadingBackupManager`
  尚未拆分，见 `docs/9.3-core-classes.md` 第 5 节。

### 验证

- JVM 单元测试：77 个套件 / 436 个测试，0 失败 / 0 错误 / 0 跳过（app 59/352，
  btcore 18/84），详见 `docs/9.3-test-report.md`。
- 新增日志/崩溃恢复/幂等回滚/空间预检/ZIP 安全测试；真机 SAF、低存储、
  进程强杀和跨设备迁移**尚未执行**，不能把 JVM 结果当作真机结果。
- 蓝牙侧新增加密往返、密文/header 篡改、跨会话与重放、截断/超限、错误身份、
  finish MAC、通道等级与降级策略测试；两台真机互操作、旧版互通、断线续传仍
  **未在真机验证**。
- 第五阶段已完成备份编解码/校验/事务/展示与传输分块规则拆分，传输会话循环、
  `GattLink`、`ReadingBackupManager` 与阅读会话重构、EPUB 专项仍未完成，详见
  `docs/9.3-known-issues.md`。

### 构建

- 手表端 versionCode 93，versionName 9.3.0。
- 说明见 `docs/9.3-backup-recovery.md`、`docs/9.3-test-report.md`。

## 9.2.0 — 2026-12-12

### 全量 / 单项数据备份

- 新增五类数据的 ZIP 备份与恢复：书架书籍（真实 TXT/EPUB 文件）、阅读时长、
  书签、阅读进度、设置偏好。
- 备份首页提供全量备份、自定义备份、从文件恢复和备份预览；自定义页可任意勾选、
  全选/全不选；恢复前展示文件信息、类别、数量、书籍匹配/缺失/冲突数，并可重新
  勾选本次要恢复的类别。
- 恢复严格按类别隔离：只写选中类别，未选类别不受影响；设置、书签、进度、统计、
  书架各有独立 DataStore 整体替换入口。
- 书籍文件与元数据分开打包；manifest 记录路径、大小、SHA-256 和类别。恢复时
  先写临时文件、校验后原子重命名；已存在同内容跳过，同名不同内容提示冲突且不覆盖。
- 恢复事务保存 reader/书架视图快照，失败时回滚；书籍写入失败会删除本次新增文件，
  回滚失败会明确提示。
- 保持旧版 v1/v2 JSON 备份导入和原阅读进度 pending 机制不变。

### 验证

- 新增完整备份编解码、ZIP 完整性、五类单项隔离、组合恢复、冲突、回滚和格式兼容
  的 JVM 单元测试；`./gradlew testStandardDebugUnitTest` 通过。
- **未在 Android 手表真机上验收**：SAF 选择器、大文件、低存储和跨设备迁移仍需
  按真机清单验证。

### 构建

- 手表端 versionCode 92，versionName 9.2.0。
- 备份格式说明见 `docs/9.2-backup-format.md`，数据映射见
  `docs/9.2-backup-architecture.md`。

## Summer Link 1.3 — 2026-12-13

与 Summer Read 9.3.3 配套的手机伴侣端。

- 传输页支持「全部 / 进行中 / 已完成 / 失败」筛选，可展开或收起已完成，
  一键重试全部失败任务。
- 传输记录可删除（带确认）：只删除列表记录和发送临时缓存，不删除已保存文件；
  进行中的任务需先取消。设置页可清理已完成记录。
- 首屏更安静，浅色主题跟随系统；通知、导入和分享入口保持原样。
- 与手表端共用的连接、身份校验和多通道回退逻辑同步到 9.3.3。
- versionCode 4，versionName 1.3（`summerlink-1.3.apk`）。

## Summer Link 1.2 — 2026-12-12

手机端导入书籍方式补全（手表端代码不变，仍是 9.1.1）：

- 新增「导入书籍」面板：选择文件（多选）、从文件夹导入、从下载目录导入、
  其他文件管理器、从剪贴板导入。
- 文件夹导入走 SAF 目录授权，递归扫描子文件夹里的 `.txt` / `.epub`，
  单次最多入队 32 本，扫描上限 400 个文件。
- 下载目录导入把文件夹选择器直接定位到 `Download`。
- 其他文件管理器入口用 `ACTION_GET_CONTENT`，兼容把 EPUB 标成 zip /
  octet-stream 或没有 DocumentsUI 的机型。
- 剪贴板导入：剪贴板里是文件 URI 就直接入队；是纯文字就保存成 TXT 再发送，
  超过 4 MB 会提示改用文件；每次导入用独立临时目录，同名文字不会互相覆盖。
- 分享/打开方式补全：`ACTION_SEND` / `ACTION_SEND_MULTIPLE` 放开到 `*/*`，
  新增 `ACTION_VIEW`；分享纯文字也会转成 TXT 入队。
- 底部按钮改为「导入并发送书籍」，传输页空状态也加了导入入口。

### 构建

- 手机端 versionCode 3，versionName 1.2（`summerlink-1.2.apk`）。


## 9.1.1 — 2026-12-12

### 蓝牙传书（多通道）

- **修复“连上又立刻被判失败”的根因**：连接超时看门狗和“取消看门狗”共用了同一个
  标志位，`connect()` 成功后调用取消会把标志置为 true，调用方据此关掉刚连上的
  socket。9.1.0 里“扫描能看到 secure=131 / insecure=132，但每次连接都报
  BLE 连接失败”正是这个原因；RFCOMM 路径也存在同样的判断。
- **新增 BLE GATT 数据通道**：手表端运行 GATT 服务（RX 写入 / TX 通知），手机端
  运行 GATT 客户端；每个 GATT 包带序号与 CRC32，丢包或乱序时主动断开，重连后
  按接收端 ACK 的偏移续传，不会把错位字节拼进书里。
- **新增经典 RFCOMM 双向通道**：手表同时监听 SummerRead 服务 UUID 和独立的不加密
  UUID；手机依次尝试加密自定义 UUID、经典 SPP、不加密 UUID。
- **统一 LinkManager**：两端一次开齐 BLE L2CAP（加密/不加密）、BLE GATT、经典
  RFCOMM；BLE 广播增加到 6 字节能力位（版本、两个 PSM、能力位），拨号端据此
  按 L2CAP → GATT → RFCOMM 自动回退，不再需要用户一个个通道手动试。
- 连接过程在状态卡实时显示“第 N 个通道：正在尝试 …”，成功和失败都写出所用通道；
  已连接时状态卡、通知都显示具体通道名（如“BLE GATT”）。
- BLE 连接改用扫描结果里的 `BluetoothDevice`（保留随机/公有地址类型），不再用
  `getRemoteDevice(字符串)` 猜地址类型；经典 RFCOMM 仍使用系统配对地址。
- 未配对设备也能走 GATT / 不加密 L2CAP 连接；经典 RFCOMM 仍要求系统配对。
- 手机端设备行显示对端广播的通道（如 `BLE+GATT+RFCOMM`），“诊断”会列出可用通道。

### 验证状态

- 新增广告能力位与 GATT 包编解码的 JVM 单元测试；`btcore` 测试全部通过。
- 两个正式包通过 R8 裁剪、v3 签名与静态检查。
- **仍未在真机手表上验收**：开发环境没有连接手表，L2CAP 修复与 GATT/RFCOMM 通道
  需要在 OPPO Watch X2 上实测；验证步骤见 `docs/bt/test-report.md`。

### 构建

- 手表端 versionCode 91，versionName 9.1.1（`summerread-9.1.1.apk`）。
- 手机端 Summer Link versionCode 2，versionName 1.1（`summerlink-1.1.apk`）。


## 9.1.0 — 2026-12-12

### 蓝牙传书（实验）

- 新增 BLE L2CAP CoC 双向传书：两端都可广播、扫描、发起连接、发送和接收。
  OPPO Watch X2（ColorOS 17 / Android 11）的 SDP 只有 A2DP/HFP，没有 SPP，
  经典 RFCOMM 不可用，因此主通道切换为 BLE L2CAP 字节流；原有 DRBT 帧、ACK、
  SHA-256 与断点续传逻辑不变。
- 统一协议 v1：`SRBT` 帧、CRC32、HELLO 握手、文本消息、任务/文件指纹、16 KiB
  分块、累计 ACK、窗口流控、SHA-256 校验。
- 同时拨号竞争：两端用 `initiator|responder` 键在 700 ms 收敛窗口内选择同一条
  连接，其余候选关闭，不会把重复连接的字节拼进文件。
- 任务持久化与断点续传：接收端先 `force` 再记录偏移再 ACK；恢复只从接收端确认
  的安全偏移开始，重新核验 `size + sha256` 指纹。
- 暂停、取消、重试、连接超时、异常重连；传输中断保留临时文件。
- 手表端新增“导入书籍 → 蓝牙传书”页面：设备列表、允许连接、书籍多选、任务
  进度、接收确认、前台服务与通知。
- 接收文件走现有 `BookFileCoordinator` 原子发布路径，同名自动加后缀，不覆盖；
  校验失败或未完成不会进入书架。
- 新增独立手机伴侣端 Summer Link（`github.summer_moon.link`）：设备搜索/配对/
  连接、允许手表连接、多选发送 TXT/EPUB、接收进度、保存到 `下载/SummerRead`、
  文本消息、前台服务。手机端 UI 重写为 Jetpack Compose，使用官方
  `Material3 1.5.0-alpha01` 的 Material 3 Expressive：`MaterialExpressiveTheme`、
  表达性动效、分段按钮、波浪进度条；不引入第三方 UI 库。稳定版 Material3 1.5.0
  要求 AGP 9.1 / compileSdk 37，当前工程仍使用 AGP 8.12 / compileSdk 36，因此先锁
  在兼容的 alpha01。
- 共享库 `btcore`，两端同一协议实现；新增 24 项 JVM 单元测试。
- 未修改阅读、排版、导入、书架、备份和二维码传书的核心逻辑。

### 连接诊断

- 手表的“蓝牙传书”页打开且权限/蓝牙就绪后自动开始监听，不再要求先手动点“允许连接”，
  避免手机发起连接时手表没有 SDP 服务记录而报
  `read failed, socket might closed or timeout, read ret: -1`。
- 手机设备行新增“诊断”：通过 `fetchUuidsWithSdp` 查看手表是否暴露
  SummerRead/经典 SPP，用来区分“未监听”“旧版本”“BLE-only”。
- 手表连接前增加单设备确认对话框，不再一次点击就无条件尝试配对/连接。
- 手机连接失败时不再直接显示 Android 原始错误，改为提示检查手表版本、配对与允许连接。
- SDP 快速失败会重试一次；真正超时（10 s）不再重复等待。
- 新增 `SummerBT` logcat 标签，便于定位连接/握手阶段。

### 验证状态

- 两个正式包均通过 R8 裁剪、v3 签名与 APK 组件/权限静态检查。
- **真机 RFCOMM 连接、双向文件传输、断点恢复和性能数据尚未执行**：开发环境
  没有连接第二台 Android 设备/手表（`adb devices` 为空）。不能宣称真机验收通过；
  测试步骤见 `docs/bt/test-report.md`，性能数据见 `docs/bt/performance.md`。

### 构建

- versionCode 90，versionName 9.1.0（手表端）。
- 新增手机端 `phone/`，versionCode 1，versionName 1.0。


## 9.0.2 — 2026-12-11

### 阅读记录

- 每日 × 单书明细永久保留，不再按 30 天裁剪；阅读记录页的「每日明细」列出全部
  历史日期（图表仍显示最近 7 天），并只绘制可见行，长历史滚动不额外开销。
- JSON 备份的 `dayBooks` 随之包含全部历史；旧版本已经被裁掉的 30 天以前记录
  无法找回，从 9.0.2 起永久累积。
- 详情页顶部「共 N 天」直接反映全部记录天数。

### EPUB 解析

- 样式级联改为选择器预编译 + 按最右标签分桶，只对可能命中的规则做匹配。
- 计算样式改用定长槽位数组，不再为每个元素新建两个 HashMap。
- XHTML 改成两遍流式解析，不再构建整棵 DOM；整本书塞进单个 XHTML 时峰值内存
  和重新排版开销明显下降。
- 全书字数按章断点续算，超时或中断后从断点继续，不再每次从头重扫。
- 小图一次读入后解码两次，避免同一个 ZIP 条目被解压两遍。
- 合并相邻同样式 span、复用 XmlPullParser 工厂、NCX 与 nav 目录合并取标题。

### 关于

- 设置页「Summer Read」卡片增加 GitHub 仓库地址，点按直接打开仓库。

### 构建

- versionCode 89，versionName 9.0.2（beta）。


## 9.0.1 — 2026-12-10

### 备份

- 阅读数据 JSON 备份新增可选的 `dayBooks`：每天的每本书都会带上时长和当天新增
  百分点，恢复后阅读记录页的分钟/字数/速度明细一起回来。
- 旧版备份没有该字段时仍按原逻辑只恢复聚合数据；新备份在旧版 9.0 上也能读取
  （旧版会忽略不认识的 `dayBooks`）。
- 导出前会校验并修平明细：明细日期必须落在每日统计内，同一天各书秒数之和不会
  超过该天总时长。
- 备份/恢复预览显示「每日明细 N 条」；恢复成功提示包含明细数量。
- 291 项 JVM 测试（新增明细 round-trip、非法引用、落盘和截断用例）。

### 构建

- versionCode 88，versionName 9.0.1（beta）。


## 9.0 — 2026-12-10

首个 9.0 正式版，汇总并发布 8.9.10 的全部内容：

- 阅读记录页：统计页双击书籍/合集进入，近 14 天每天多少分钟、多少字、
  每分钟多少字，配分钟柱状图、速度折线图、完成度进度环与 M3E 指标卡。
- 合集进度严格化：只有读到 100% 才算读完一卷；合集总进度改为各卷进度平均值，
  只有每卷都 100% 才显示 100%。
- 设置页与阅读菜单共用同一个自绘 M3E 指示开关（52×44、完整胶囊轨道）、
  同一套右侧留白和接口；阅读菜单开关不再缩放贴边。
- 包含 8.9.10 合并的省电与落盘改动：自适应自动滚屏节拍、绘制缓存、
  进度落盘降频和传书 Wi-Fi 锁降级。
- 每日字数从本版开始累积；升级前没有明细的旧数据无法回溯速度。

### 构建

- versionCode 87，versionName 9.0；standard 正式包 `summerread-9.0.apk`。


## 8.9.10 — 2026-12-10

### 阅读记录

- 统计页双击书籍行或合集行进入阅读记录详情；双击分卷进入单本记录。
- 每本书每天记录时长和新增进度，详情页显示近 14 天每天读了多少分钟、
  读了多少字、每分钟多少字（字/分钟），未统计字数的书显示「—」并在后台补字数。
- 详情页使用 M3E：primaryContainer 主卡 + 完成度进度环、surfaceHigh 图表卡、
  今日/本周/平均速度三栏指标、近 7 天分钟柱状图、每分钟字数折线图与每日明细。
- 合集详情把各分卷的时长/字数相加，显示卷数、已读本数和分卷列表；点分卷看单本。
- 每日字数按「新增百分点 × 全书字数」估算，只统计向前的新进度；回看/跳章不重复计数。
  升级前没有明细的旧数据无法回溯，从本版开始累积。

### 合集进度

- 只有读到 100% 才计入「已读 N 本」，打开过或读到 1% 不再算读完一卷。
- 合集总进度改为各分卷进度的平均值（向下取整），只有每卷都 100% 才显示 100%，
  不再按「已读卷数 / 总卷数」整卷跳变。

### 界面

- 设置页和阅读菜单统一使用自绘 M3E 指示开关：同一份 `M3eControls.toggle` 与
  `switchBounds`，52×44 布局、32 高完整胶囊轨道、选中勾/未选中叉、220ms 过渡。
- 阅读菜单不再把开关缩到 0.8，也不再贴住行卡和圆屏边缘；开关改为和设置页同尺寸，
  右侧留白统一为 14，整体向右让出位置，左端不会再被裁成直边。
- 开关支持无障碍 Switch 角色、按压态和状态回读；设置页仍只原地更新状态，不重建控件。

### 省电与落盘（随 8.9.10 合并）

- 自动滚屏按速度自适应 tick：慢速降到 10–16fps，快速最多约 30fps，每个 tick 至少移动
  1.2px 才重绘；不再固定每 30ms 全屏刷新一次。
- 阅读页每帧不再新建主题色板、边缘渐隐 Shader 和时间格式化结果；章节名、侧边时间与
  底部胶囊按输入缓存；`onDraw` 里不再给「下一本」按钮做 measure/layout。
- 自动滚屏进度保存 5s→15s；表冠滚动进度按 300ms 节流；表冠调速改为内存草稿，
  停自动滚屏/退出阅读时写一次设置；阅读会话 checkpoint 30s→60s。
- Wi-Fi 锁从 `WIFI_MODE_FULL_HIGH_PERF` 降为普通全功率锁；传书页连接状态轮询 2s→5s。
- 加载动画固定 30fps，不再跟随 60/120Hz 屏幕满速重绘。

### 构建

- versionCode 86，versionName 8.9.10；基于 main 的省电提交合并后构建。


## 8.9.9 — 2026-12-10

### 阅读

- 合集内续读：读完一卷后，末章末尾显示 M3E「下一本」按钮，点一下进入合集下一卷。
- 自动滚屏到末章末尾时显示 3 秒倒计时，结束后自动打开下一卷并保持自动滚屏；
  任意触摸、返回或打开阅读菜单都会取消倒计时。
- 下一本会跳过已读完的分卷；后面没有可读分卷时提示「已经是合集最后一本」，
  不再停留在「已经到最后一章」。
- 手动翻页到末章末尾只亮按钮，不会自动切书；下一本打开失败仍回到书架，进度已保存。

### 合集界面

- 书架合集头改用 M3E surfaceContainerHigh，进度改为 primaryContainer 胶囊，
  标题/说明/动作字号按 M3E 字阶收齐；展开后的分卷行改成 12dp 中圆角并显示卷序号。
- 合集选择页改成 52dp M3E 列表行：选中行 primaryContainer，新建合集为 primary
  填充按钮，标题和说明字号一并调整。
- 统计页合集行的进度胶囊/字号与书架对齐；书籍详情的「归入合集」改为
  secondaryContainer tonal 按钮。

### 实现

- 新增 `CollectionOrder`：按 `BookGrouping` 的合集顺序找当前书之后的第一本未读分卷。
- `ReaderHostViewModel` 打开书时一并计算 next/nextTitle；`OpenRequest` 带 `auto`，
  自动续读在新阅读页由 `setAuto(true)` 接上。
- 新增合集顺序、宿主 next 字段测试；原有 269 项测试保持通过。

### 构建

- versionCode 85，versionName 8.9.9。

## 8.9.8 — 2026-12-10

### 书架

- 书架支持合集：同名分卷和手动合集折成一行，显示卷数、已读本数与合计字数；
  点合集展开分卷，点分卷打开，长按分卷进书籍详情。
- 合集行的「置顶」作用于整组；自动合集的「取消合并」、手动合集的「移出合集」
  可就地解散，解散后分卷回到普通书卡。
- 分卷是 54dp 紧凑行，展开后一屏能看到更多卷；展开状态跟书架页保留，从阅读页
  返回或切到统计页再回来不会收起。
- 搜索时拍平显示匹配书籍，不折合集；滚动位置按「顶部行 + 行内偏移」恢复。

### 实现

- 分组规则抽到 `BookGrouping`，统计页和书架共用同一套手动合集/自动合并规则；
  统计页行为不变，仍按秒数排序。
- 书架行模型支持 98dp 书卡/合集头与 54dp 分卷，命中与滚动范围改为按行高前缀和
  计算；删除书、字数补齐都不会让视口跳走。
- 新增 `BookGrouping`、`ShelfRows`、行高几何测试，更新书架触摸测试；原有统计页
  分组测试保持通过。

### 构建

- versionCode 84，versionName 8.9.8。

## 8.9.7 — 2026-12-10

### 统计

- 「按书籍」支持合集：同一本轻小说的多个分卷折成一行，时长相加；点合集展开
  分卷，点分卷直接打开阅读。
- 自动合并：文件名去掉卷号（`01`、`反文字的数秘术师5`、`第3卷`、`Vol.2`、
  `上/下` 等）和 `_作者：…` 后缀后同名的书自动成组。括号里的篇名（如
  「（进击篇）」）会保留，不会把外传并进正传；`1Q84`、`1984` 这类以数字结尾
  的书名不会被误剥离。
- 手动合集：书籍详情新增「归入合集」，可以把文件名完全不同的书归到同一合集。
  一本书只属于一个手动合集，手动合集优先于自动合并。
- 误判退路：合集选择页可对单本书关闭自动合并；手动合集可随时移出，移出最后一
  本后合集自动消失。
- 导入时「保留两份」生成的 `书名-1.epub`、系统复制产生的 `书名 (1).epub`
  不会被并成一个分卷；同名不同格式的文件也各自独立。
- 阅读统计页的合集行显示总时长、卷数和「已读 N 本」，进度条按已读卷数计算。

### 备份

- 阅读数据备份新增 `collections` 字段：导出/恢复都携带手动合集；旧备份没有该
  字段时保留本机合集，恢复成功提示会带合集数量。
- 合集随 reader 文件的事务一起回滚，恢复失败不会留下半套合集。

### 测试

- 新增系列名剥离、合集存储、统计分组、备份合集字段 4 组单元测试；全套 255 项通过。

### 构建

- versionCode 83，versionName 8.9.7。
- 正式包仍为 R8 代码/资源裁剪构建。

## 8.9.6 — 2026-12-10

### 界面

- 阅读菜单的「自动滚动」开关改用与设置页同一个 M3E 指示开关：拇指内是状态图标
  （选中勾、未选中叉，图标取轨道色），轨道/拇指颜色、52×32 dp 尺寸、切换动画与
  设置页完全一致。开关是真实的 `MaterialSwitch`，随菜单滚动移动、滚出视口时隐藏。
- 开关构造抽到 `M3eControls.toggle`，设置页 `SettingsMaterialControls` 与阅读菜单
  共用同一份代码，以后改样式只改一处。
- 整行点按和直接点开关都走阅读菜单的 `setAuto`，菜单状态与开关状态不会不一致。
- 删除只有阅读菜单用过的自绘 `Ui.drawSwitch`。

### 构建

- versionCode 82，versionName 8.9.6。
- 正式包仍为 R8 代码/资源裁剪构建。

## 8.9.5 — 2026-12-10

### 修复

- 修复整本书读完后进度仍是 99%：进度一直按可见区域**顶行**的字符位置计算，
  末页顶行离全书结尾还差 1%–3%，滚到末章末尾也到不了 100%。现在阅读页把
  「末章已经滚到底」视为读完整本，进度直接记 100%，书架、阅读菜单和统计页
  的百分比与进度条同步更新。
- 读完时的续读位置记成末章末尾：重新打开这本书会停在全书最后，不会再按
  顶行位置算回 99%。
- 读完后再改字号/行距重新排版，仍停在末章末尾并保持 100%。

### 测试

- `ReadingViewModelTest` 新增 3 项：末章末尾的百分比固定为 100、保存时写入
  100%、书内位置仍按书籍实现计算。

### 构建

- versionCode 81，versionName 8.9.5。
- 正式包仍为 R8 代码/资源裁剪构建。

## 8.9.4 — 2026-12-10

### 修复

- 修复 EPUB 图片全部不显示、只剩占位块：`EpubImageLoader` 在
  `inJustDecodeBounds` 模式下误用 `BitmapFactory.decodeStream()` 的返回值判断
  ZIP 流是否打开成功，而该模式按设计返回 `null`，导致每次解码都在读取尺寸前
  提前返回 `null`。改为直接打开流并读取 `outWidth`/`outHeight`，流缺失时由尺寸
  检查兜底；图片采样、缓存和章节图片预算不变。
- 该回归由 8.9 的 EPUB 模块拆分引入；8.8-B 的旧实现没有这个提前返回。
- EPUB 图片解析同时补上 SVG 包装的 `<image xlink:href="…">`（常见于日文轻小说的
  彩页/插图页），与 `<img src>` 一样生成图片块；`#片段`、`data:` 等非归档图片引用
  仍然跳过。

### 构建

- versionCode 80，versionName 8.9.4。
- 正式包仍为 R8 代码/资源裁剪构建。

## 8.9.3 — 2026-12-10

### 性能

- TXT 打开去掉了一次性整流 UTF-8 校验：改为只校验开头 64 KiB 样本并截到
  字符边界，32 MiB 的 TXT 不再把全文解码两遍。
- TXT 读取改用 `File.readBytes()` 一次分配，不再经 `ByteArrayOutputStream`
  扩容复制。
- TXT 章节索引由「全书多行正则 `findAll`」改为按行线性扫描，只用首字白名单
  把正则限制在极少数候选行；大纲与原实现一致。
- TXT 章节切块直接在全书字符串上按行扫描，不再先复制整章子串。
- EPUB 章节增加 3 条 LRU 缓存（超长章节不缓存），翻回上一章、改字号重排、
  退出菜单再进入不再重新解压解析 XHTML。
- EPUB 段落 flush 用字符扫描判断空块，去掉每个段落一次整块 `toString()`。
- 书架刷新（列目录、读每本书的字数缓存）移到 IO 线程，书多时首屏不再卡主线程。

### 构建

- versionCode 79，versionName 8.9.3。

## 8.9.2 — 2026-12-10

### 界面

- 设置页开关按 M3E 加状态指示图标：选中显示勾、未选中显示叉，图标取轨道色
  形成镂空效果，随开关动画同步换色。

### 构建

- versionCode 78，versionName 8.9.2。
- 正式包开启 R8 代码与资源裁剪、只保留中英语言资源、dex 压缩存储：standard 包从
  12.6 MiB 降到 1.6 MiB。裁剪后 dex 由 7988 类 / 75489 方法降到 1385 类 / 10513 方法
  （自有代码 632 类）。未上机做冒烟验证。
- 签名只输出 v2/v3（minSdk 30），不再生成 v1 的 JAR 签名清单。

### 许可

- 项目协议由 MIT 改为 GNU General Public License v3.0（GPL-3.0）。


## 8.9.1 — 2026-12-10

### 修复

- 设置页子控件改为“布局完成后再创建、交互时原地更新”：修复圆屏设置页里卡片
  和文字还在、按钮/开关却消失，点一次才恢复的问题。
- 开关、步进器、亮度分段不再在每次点按时整页重建 Material 控件，点开关不再卡顿。

### 构建

- versionCode 77，versionName 8.9.1。

## 8.9 — 2026-12-10

### 架构

- `TransferServer` 1006 → 222 行：拆出 `TransferSessionManager`、`TransferSession`、
  `TransferAccessToken`、`TransferConnectionHandler`、`TransferRouter`、
  `TransferFileHandler`、`TransferUploadHandler`、`TransferStatsHandler`、
  `TransferEvents`、`TransferNames`；保留 `TransferHttpCodec`/`TransferUploadBody`。
- `ReaderView` 765 → 646 行：拆出 `ReaderGeometry`、`ReaderViewState`、
  `ReaderChromeRenderer`、`ReaderGestureHandler`；保留 `ReaderCanvasRenderer`/
  `ReaderInputController`/`ReaderAutoScroll`。
- `EpubBook` 669 → 220 行：拆出 `EpubPackageParser`、`EpubDom`、`EpubHtmlNode`、
  `EpubStyleResolver`、`EpubContentParser`、`EpubImageLoader`、`EpubTextCounter`；
  `EpubArchive` 退回只管理 ZIP entry/stream/close。
- `LibraryView` 625 → 327 行、`SettingsView` 570 → 295 行：拆出 Renderer/
  TouchController/Geometry/CardBuilder。
- `MainActivity` 428 → 359 行：传书服务生命周期移到 `TransferServerController`；
  WifiLock 在服务重启和启动失败时也释放。
- `ReadingBackupManager` 422 → 277 行：文件 I/O 与指纹移到
  `ReadingBackupFileStore`/`BookFingerprint`。

### 数据

- 移除未被生产调用的 `ReadingStateStore.startReading/stopReading/recordReading`，
  阅读时长只能经 `ReaderSessionCoordinator` 幂等结算。
- `Bookmarks` 标记 `@Deprecated`；新增旧门面 CI 检查。`Prefs`/`Bookmarks` 历史方法保留。
- 未改变 SharedPreferences 键名、备份 v1/v2、书签 JSON、CSV 列、上传限制。

### 测试与文档

- 单元测试 145 → **221 项**，44 个套件，全部通过；原有断言未弱化。
- 新增 Reader/Library/Settings 纯逻辑、Transfer 路由/令牌/Session、EPUB 包/DOM/CSS/
  字数、指纹、旧门面/数据入口、性能基线测试。
- 扩展 `DeviceSmokeRunner`（TXT/EPUB/图片/偏好/资源），修复 `check(false)` 未计入失败；
  仪器 APK 已构建，**当前无设备，未执行**。
- 新增 `docs/8.9-*.md`、`tools/check-legacy-facades.sh`、`tools/ci.sh`。
- Host 基线：12MB TXT open 163ms / chapter 9ms / count 36ms；200 章 EPUB open 5ms
  （host JVM，不是手表性能结论）。

### 构建

- versionCode 76，versionName 8.9。
- Standard APK：`summerread-8.9.apk`（13,207,076 字节，SHA-256 `7b4d4c24…de4f1b2`）
- `apksigner verify` 通过，v3=true，versionCode 76 / versionName 8.9

## 8.8-B — 2026-12-09

### 稳定性

- `BookLease` 关闭失败增加一次有界重试；清理调度器不可用时改用守护线程兜底关闭，
  仍保留幂等 `release()` 和可等待的关闭 Job。
- HTTP 请求解析改为严格 origin-form：拒绝绝对 URI、非 HTTP/1.x、重复的
  `Content-Length`/`Host`/`Transfer-Encoding`、同时出现 `Content-Length` 与
  `Transfer-Encoding`、带符号长度、非法头字段和控制字符。
- 上传体读取拆到 `TransferUploadBody`：拒绝负 chunk、坏分块分隔符、空文件、超限 chunk；
  服务停止后不再发布最后一段上传；临时文件在所有失败路径删除。
- 恢复失败结果新增 `rollbackFailed`，恢复页不再把“回滚未确认”误报成“数据保持原样”；
  备份事务失败和回滚失败补充 WARN 日志。
- 页面收集协程增加统一异常日志；搜索对话框创建失败时关闭窗口；Wi-Fi 锁异常路径释放。

### 可维护性

- `TransferServer` 渐进拆出 `TransferUploadBody`。
- `EpubBook` 渐进拆出 `EpubNavigation`。
- `LibraryView` 渐进拆出 `LibraryLayout`（标签条与书卡操作区几何）。
- `SettingsView` 渐进拆出 `SettingsCardLayout`（步进器/模式分段/窄屏开关几何）。
- 源码内 UI 不再调用 `Prefs`：时长改用 `ReadingDuration`、字体名改用
  `readingFontName`、DPI 基准改用 `SettingsDataStore`；`Prefs` 保留并标记为兼容门面。

### 测试与文档

- 单元测试从 111 项增加到 145 项，全部通过。
- 新增 `TransferHttpCodecTest`、`TransferUploadBodyTest`、`EpubNavigationTest`、
  `LibraryLayoutTest`、`SettingsCardLayoutTest`、`PreferenceKeysCompatibilityTest`。
- 新增无外部测试依赖的 Android 仪器冒烟 `DeviceSmokeRunner`，仪器 APK 可构建；
  当前无连接设备，**未执行**。
- 新增 `docs/8.8-B-stability.md`、`docs/8.8-B-architecture.md`、
  `docs/8.8-B-compatibility.md`、`docs/8.8-B-test-report.md`。

### 构建

- versionCode 75，versionName 8.8-B。
- Standard APK：`summerread-8.8-B.apk`

## 8.8-A — 2026-12-09

- 书籍资源所有权、传书并发限制、页面生命周期、EPUB 关闭与异常日志治理。
- 111 项单元测试通过；Standard 正式包构建。

## 8.7 — 2026-12-09

- 导航、导入、阅读会话、Preference Store 分层；备份格式 v2 与回滚策略。
- 80 项单元测试通过。
