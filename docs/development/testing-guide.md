# 测试指南

本文列出当前工程可执行的测试、静态检查和设备验收边界。自动检查只能证明它实际覆盖的内容；JVM 测试、构建成功或模拟器运行都不能替代目标手表和手机上的真机结论。

## 测试原则

- 报告“通过”前必须实际运行对应命令，并能看到结果或报告文件；
- 没有连接设备时，设备项写“未执行”，不能写成“通过”；
- AndroidTest APK 能构建不等于已在设备上执行；
- 蓝牙身份认证、加密传输、断点续传和旧版互通需要两台设备；
- 性能结论必须注明设备型号、系统版本、构建类型、数据条件、屏幕状态和测量方法；
- 不编造测试数量、耗时、速度、内存或安全验证结论。

## 主机 JVM 测试

主机测试不启动 Android 模拟器，不加载 Android 系统服务，使用 Gradle 的 JVM 测试任务：

```bash
./gradlew testStandardDebugUnitTest
./gradlew :btcore:testDebugUnitTest
./gradlew :phone:testDebugUnitTest
```

普通 JVM 回归默认不执行性能基准。`PerformanceBaselineTest`、`ReadingPerformanceTest`、
`ShelfPerformanceTest`、`TxtKernelBenchmarkTest`、`TxtStreamingPerformanceTest` 共 7 项
由根项目显式排除；需要记录趋势时单独运行：

```bash
./gradlew testStandardDebugUnitTest -Pperformance --rerun-tasks
```

该任务只选择上述基准类并打开标准输出（`PERF` 行），数值仍只是 Host JVM 记录，
不是目标手表指标。新增基准类时需同步 `build.gradle.kts` 的
`performanceBenchmarkClasses` 清单；原 `TxtKernelOptimizationTest` 已按实际职责
重命名为 `TxtStreamingRegressionTest`，是普通功能回归，不在该清单中。测试专用依赖中
`kxml2` 只作为 JVM 测试运行期 XMLPull 实现，不进入正式依赖；`org.json` 和
`kotlinx-coroutines-test` 仍为测试期直接依赖。`tests/lifecycle` 与 `tests/androidTest`
同时明确绑定 java/kotlin 目录，避免测试源码落入未配置的默认目录。

### 按改动选择 JVM 测试

本地和 CI 可只执行受本次改动影响的模块，完整回归仍是默认值：

```bash
bash tools/test-targeted.sh
DSH_TEST_BASE=origin/main bash tools/test-targeted.sh
DSH_TEST_SCOPE=targeted bash tools/ci.sh --quick
```

- 工作区有未提交改动时，从工作区和未跟踪文件选择；工作区干净时默认对比 `origin/main`，当前就在 `origin/main` 时对比 `HEAD~1`；可用 `DSH_TEST_BASE` 或 `--base` 指定基线。
- 只改主应用源码或 `tests/lifecycle`：只运行 `testStandardDebugUnitTest`。
- 只改 phone 源码或 `phone/src/test`：只运行 `:phone:testDebugUnitTest`；只改 `btcore/src/test` 只运行 `:btcore:testDebugUnitTest`。
- 改 btcore、根构建配置、settings 或 wrapper：btcore 被主应用和 phone 依赖，因此运行三模块测试。
- 只改 `tests/androidTest`：只构建 `assembleStandardDebugAndroidTest`，不把它当作 JVM 测试。
- 只改文档、工具或仓库元数据：不触发测试。
- 无法分类的文件按保守策略运行三模块测试；`--dry-run` 可先查看选择结果，`--rerun` 强制 Gradle 重新执行。
- CI 可用换行分隔的 `DSH_TEST_FILES` 复用外部已经计算好的变更文件列表。
- `tools/ci.sh` 默认仍执行全量测试；设置 `DSH_TEST_SCOPE=targeted` 才启用定向测试。Lint、AndroidTest 构建和 Release 流程不在这个开关的缩减范围内。

三类测试分别位于：

- `tests/lifecycle`：根项目的主机测试。测试范围包括 TXT 编码和章节、EPUB 解析/CSS/导航/图片限制、布局和手势、阅读会话与统计、书架分组、备份格式/恢复事务/回滚、导入和 HTTPS 服务器逻辑等；
- `btcore/src/test`：协议帧、连接协调、传输策略、任务存储、身份认证、密钥协商、加密帧、重放/篡改和旧版接收策略；
- `phone/src/test`：手机端备份归档和阅读数据解析。

测试报告位于：

```text
build/reports/tests/testStandardDebugUnitTest/index.html
btcore/build/reports/tests/testDebugUnitTest/index.html
phone/build/reports/tests/testDebugUnitTest/index.html
```

这些报告是当次执行结果。数量随测试变化，不要把它们写死进 README 或验收结论。

## 静态检查

```bash
bash tools/check-legacy-facades.sh
python3 tools/check-architecture.py
python3 tools/check-style.py
```

- `check-legacy-facades.sh`：`Prefs` / `Bookmarks` 只作为历史兼容门面，生产源码不得有新调用；
- `check-architecture.py`：检查 import 分层、备份/书籍实现边界、页面与 Activity 解耦、层间与 Gradle 模块循环、监听器成对释放、旧接口、`GlobalScope`、Kotlin 完全限定名依赖、未批准的 `runBlocking`、应用层 `Thread.sleep`/`wait` 以及 ViewModel/UI 对同步书籍接口的直接调用；
- `check-style.py`：检查文件/函数规模、嵌套、复杂度和足够长的重复函数体（基线只冻结已有的旧版/新版 TXT 编码探测重复）；
- 架构检查扫描根项目、`:btcore` 和 `:phone` 的生产源码，不扫描 AndroidTest/主机测试；协程取消、`BookLease` 关闭等待和真实文件事务仍由主机测试与代码审查补充，静态字符串规则不能替代运行验证。

静态脚本通过不代表所有 Android 行为已在设备上验证。

## Android Lint

```bash
./gradlew lintStandardDebug :btcore:lintDebug :phone:lintDebug
```

当前各模块都有 lint baseline，已有告警通过基线冻结，新告警仍应阻断构建。报告位置：

```text
build/reports/lint-results-standardDebug.html
btcore/build/reports/lint-results-debug.html
phone/build/reports/lint-results-debug.html
```

报告有告警不代表已安全或已兼容；基线也不能代替对新增问题的判断。

## 设备冒烟测试

先构建 Debug 主应用、Debug Summer Link 和 AndroidTest APK：

```bash
./gradlew assembleStandardDebug :phone:assembleDebug assembleStandardDebugAndroidTest
```

设备连接后安装：

```bash
adb install -r build/outputs/apk/standard/debug/SummerRead-standard-debug.apk
adb install -r build/outputs/apk/androidTest/standard/debug/SummerRead-standard-debug-androidTest.apk
```

用当前测试 APK 的包名执行：

```bash
adb shell am instrument -w \
  github.summer_moon.dsh.test/com.dsh.watchreader.DeviceSmokeRunner
```

设备没有列出这个 instrumentation 时，先执行 `adb shell pm list instrumentation` 确认实际包名；不要套用旧文档里的 `com.dsh.watchreader.test`。`DeviceSmokeRunner` 是框架 `Instrumentation`，不是 AndroidX Test/JUnit runner，也不驱动 UI。它检查 Context/API、缓存读写、SharedPreferences、打包的传书页面、TXT 打开/章节/字数、EPUB 打开/标题/章节/图片解码和基础发布路径，不检查用户书架内容。

其他 Android 设备测试平台（例如某种模拟器）可能缺少 BLE 外设、真实 SAF、厂商后台限制或圆屏输入；通过这些平台不代表目标手表通过。

## 手动设备验收矩阵

每次发布前，至少在目标手表和一台实际手机上逐项检查。仓库不是每个版本都能连接设备；没有执行的项目必须保持“未执行”。

| 类别 | 检查项 |
| --- | --- |
| 安装与升级 | 设计/目标设备上安装 Debug 和 Release；已有版本覆盖安装后数据是否保留；R8 包关键路径 |
| 阅读 | TXT/EPUB 打开、章节跳转、图片、字体/主题/DPI、滚动和惯性、点按翻页、长按菜单 |
| 输入 | 466×466 圆屏边缘、表冠、实体键、触摸灵敏度、长按和返回键 |
| 内容 | 编码探测样本、超长章节限制、搜索、书签、字数、章节末尾/合集续读 |
| 书架 | 文件夹递归/多选导入、同名跳过/保留、删除清理、手动合集和自动合并 |
| 统计 | 会话开始/暂停/退出、跨午夜拆分、强杀恢复、逐书/合集记录 |
| 网页传书 | 同 Wi-Fi 二维码、自签证书确认、上传、同名冲突、令牌失效、无 Wi-Fi/端口占用提示 |
| 备份 | 五类导出、单项导出、恢复预览、冲突、恢复中断/重启恢复、无 SAF 回退、低存储 |
| 蓝牙 | 两端配对、L2CAP/GATT/RFCOMM 回退、双向 TXT/EPUB、多文件、同名、暂停/恢复、断线续传 |
| 版本兼容 | 旧版对端 legacy 明文标记、手动接收、禁止自动续传；旧版备份 JSON 恢复 |
| 后台 | 切后台、锁屏、厂商省电清理、前台服务通知、进程被杀后的任务/会话恢复 |
| 网络 | 关闭 Wi-Fi/开启飞行模式/端口占用；只依赖蓝牙的路径不要求 Wi-Fi |
| 性能 | 大 TXT/EPUB 首开、章节切换、图片内存、长书搜索、传输速度、CPU/内存/温度（有设备时按同一数据/构建对比） |

维护者已确认在 OPPO Watch X2 上完成真机测试。仓库没有保存自动化的逐项设备日志；其他机型、其他系统版本和本文未覆盖的项目仍需设备验证。

## 完整本地检查脚本

```bash
bash tools/ci.sh
# 只跳过正式签名步骤、仍运行完整检查与 Release 构建
bash tools/ci.sh --quick
```

`tools/ci.sh` 依次执行版本检查、旧接口检查、架构检查、样式检查、lint、三个模块的主机测试、AndroidTest 编译和 Release 构建；完整模式还会调用正式签名脚本并验证 APK。脚本默认使用仓库所有者的本机 Java/SDK/Gradle 路径，并在开头检查当前版本为 `9.5` / versionCode 至少 106；在其他版本或机器上使用前要设置环境并更新该版本守卫。脚本默认 `--offline`，首次或依赖变化后需要先在线构建。

`--quick` 不是“跳过测试”：它仍运行 lint、主机测试和 AndroidTest 编译，只是不执行最终的签名与签名验证。

## 当前验证边界

- 没有 Android 手表/手机连接时，设备冒烟 APK 只能证明可构建；
- 没有两台设备时，蓝牙端到端、旧版互通、实际 AES-GCM 传输、断线续传和旧连接回调污染不能完成验证；
- 没有 SAF/DocumentsUI 的环境无法覆盖完整 ZIP 恢复；
- Host 测试不能证明 Java/Native Heap、帧率、温度、后台计时和厂商系统行为；
- Release/R8 包必须在设备上安装并走关键路径，Debug 通过不代表混淆后没有裁剪/反射问题；
- 本工程的安全实现没有独立审计；安全测试报告只证明测试断言，不证明完整威胁模型。

发布前如果某项没有执行，请按测试指南在最终说明中保留“未执行/未验证”，并写清缺口；不要用“构建通过”替代。
