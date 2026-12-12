# 蓝牙双向传书测试报告

- 日期：2026-12-12
- 基线：Summer Read 9.0.2（versionCode 89）
- 交付：Summer Read 9.1.0（versionCode 90）+ Summer Link 1.0（versionCode 1）
- 测试环境：Android 手机内的 Ubuntu 24.04 proot，JDK 17，Gradle 8.13，
  AGP 8.12.3，compileSdk 36，build-tools 35.0.0

## 1. 结论摘要

| 项目 | 状态 |
| --- | --- |
| 共享协议库编译 | 通过 |
| 手表端 release 构建 / 签名 | 通过（v3 签名） |
| 手机端 release 构建 / 签名 | 通过（v3 签名） |
| JVM 单元测试 | 24 / 24 通过 |
| APK 组件与权限静态检查 | 通过 |
| 真实 BLE L2CAP 连接 | **未执行：当前环境没有第二台设备** |
| 双向 TXT / EPUB 真机传输（BLE L2CAP） | **未执行** |
| 断点续传真机验证 | **未执行** |
| 性能数据采集 | **未执行，不提供任何推测数字** |
| 后台传输 / 重启恢复真机验证 | **未执行** |

本报告不把编译通过、单元测试通过等同于真机验收。任务书要求的“手机与目标手表
真实双向传输”仍需在两台设备上执行第 6 节步骤。

`adb devices` 在本次开发环境中为空；没有连接手表，也没有 Android 模拟器。
因此无法安装到真机、无法发起真实 BLE L2CAP 传输，也无法采集 CPU、内存、
速度和失败率。

## 2. 构建产物

| 产物 | 大小 | 签名 | 说明 |
| --- | --- | --- | --- |
| `summerread-9.1.0.apk` | 约 1.7 MiB | APK Signature Scheme v3 | 手表端，包名 `github.summer_moon.dsh`，SHA-256 `d666bba3…84783d9` |
| `summerlink-1.0.apk` | 约 1.1 MiB | APK Signature Scheme v3 | 手机伴侣端，包名 `github.summer_moon.link`，SHA-256 `e88e0a30…74e982` |

构建命令：

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export GRADLE_USER_HOME=/root/workspace/.summer-read-toolchain/gradle-home
export ANDROID_HOME=/root/workspace/.summer-read-toolchain/sdk
export DSH_AAPT2=/root/workspace/.summer-read-toolchain/arm-bin/aapt2

./gradlew :btcore:testDebugUnitTest :assembleStandardRelease :phone:assembleRelease \
  -Pandroid.aapt2FromMavenOverride="$DSH_AAPT2"
# 手机端首次构建需要联网拉取 Compose Material3 依赖；之后可加 --offline。
./build.sh
./build-phone.sh
```

R8 裁剪后的正式包通过 `apksigner verify`；两个 APK 都只使用 v3 签名（minSdk ≥ 29）。

## 3. 自动化测试

### 3.1 JVM 单元测试（24 项，全部通过）

文件：`btcore/src/test/java/com/dsh/srbt/ProtocolTest.kt`

| 测试类 | 覆盖 |
| --- | --- |
| `FrameCodecTest` | 帧 round-trip、CRC 损坏、版本不匹配、超长声明、截断帧、CHUNK 二进制布局、OFFER 大小/哈希校验 |
| `ResumePolicyTest` | 已确认偏移、临时文件偏短、非对齐偏移、末尾偏移、非法 chunkSize、文件指纹 |
| `DuplicateResolverTest` | 双方同时拨号时两端选择同一 socket、空列表与单候选 |
| `MessageRoundTripTest` | VERIFIED 空字段、ACK round-trip、超长文本拒绝 |
| `FileNamePolicyTest` | 目录穿越、Windows 路径、非法字符、扩展名白名单、长文件名截断、进度上限 |
| `TaskStoreTest` | 任务 JSON 全字段/空值 round-trip、崩溃恢复保留偏移、临时文件偏短归零、完成态不重开、损坏 JSON 不崩溃 |

运行：

```bash
./gradlew :btcore:testDebugUnitTest --offline
```

结果：`24 tests completed, 0 failed`。

### 3.2 静态检查

- `aapt2 dump badging`：两个 APK 的包名、versionCode、minSdk/targetSdk 正确。
- 仪器冒烟测试 `DeviceSmokeRunner` 已扩展蓝牙检查：适配器存在、BtEngine 初始化、
  任务持久化 round-trip、校验后入库、同名不覆盖；已构建
  `SummerRead-standard-debug-androidTest.apk`，但**未执行**（无设备）。
- `aapt2 dump xmltree`：`BtService` / `BtActionReceiver`（手表）与
  `LinkService` / `LinkActionReceiver`（手机）均已注册，
  `foregroundServiceType=connectedDevice`。
- 权限合并：`BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`、`POST_NOTIFICATIONS`、
  `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`、
  API 30 及以下的 `BLUETOOTH` / `BLUETOOTH_ADMIN` / `ACCESS_FINE_LOCATION` 均存在。
- release 构建开启 R8 代码裁剪与资源裁剪，构建成功。

## 4. 实现覆盖（代码层面）

| 任务书要求 | 实现位置 |
| --- | --- |
| 蓝牙状态检测 / 权限 | `BtPermissions.kt`、`BtEngine.kt` |
| 已配对设备 / 附近搜索 | `BtEngine.pairedDevices()/scan()` |
| BLE L2CAP 广播/扫描/连接 | `BleConnectionManager.kt` |
| 经典 RFCOMM 代码（保留不用） | `ConnectionManager.kt` |
| 连接超时 / 重连 | `ConnectionManager` + `BtEngine.scheduleReconnect()` |
| 同时连接竞争 | `DuplicateResolver`、700 ms 收敛窗口 |
| 文本消息 | `MessageType.TEXT`、`BtEngine.sendText()` |
| 多文件队列 | `FileTransferManager.enqueueFiles/enqueueUris` |
| 分块 / ACK / 流控 | 16 KiB、累计 ACK、窗口 8 |
| 进度 / 速度 | `TransferTask.confirmedOffset`；UI 显示字节与百分比 |
| SHA-256 校验 | `BtUtil.sha256`、`DONE/VERIFIED` |
| 同名文件 | `BookFileCoordinator.publishUnique` 路径 / MediaStore |
| 不完整文件不入书架 | 只有校验通过才调用 `publish` |
| 断点续传 / 持久化 | `TaskStore`、`ResumePolicy`、`FileChannel.force` 顺序 |
| 暂停 / 取消 / 重试 | `PAUSE`、`CANCEL`、`retryTask()` |
| 后台传输 | 两端 `connectedDevice` 前台服务 |
| 手表圆屏 / 手机屏幕 | 自绘 466×466 页面 / 手机 Compose Material 3 Expressive 页面 |
| 书架刷新 | 手表发布后 `LibraryView.refreshShelfNow()`；回到书架时重建 |
| 二维码传书不受影响 | 未修改 `TransferServer` / `UploadView`；新入口独立 |

## 5. 未验证项与原因

| 未验证项 | 原因 |
| --- | --- |
| 手机 ↔ 手表 BLE L2CAP 连接 | 没有第二台 Android 设备 / 手表；`adb devices` 为空 |
| 双向 TXT / EPUB | 同上 |
| 多文件、同名文件真机行为 | 同上 |
| 传输中断恢复、重复数据、损坏文件 | 同上 |
| 后台 / 锁屏 / 切换应用 | 同上 |
| 设备重启恢复 | 同上 |
| 存储空间不足 | 同上 |
| 权限拒绝矩阵（Android 11/12/13/14） | 没有多版本设备 |
| 速度 / CPU / 内存 / 失败率 | 不编造；需真机采集 |
| 手表圆屏实际观感 | 没有手表；页面按 466×466 布局，未上屏 |

## 6. 真机验收步骤（待执行）

### 6.1 准备

1. 手机与手表在系统蓝牙中完成配对。
2. 手表安装 `summerread-9.1.0.apk`，手机安装 `summerlink-1.0.apk`。
3. 两端打开应用并授予“附近的设备”、通知权限；Android 11 及以下还需位置权限。
4. 确认手表支持 BLE 外设/L2CAP；X2 的 SDP 已确认没有 SPP，因此本版走 BLE。

### 6.2 基础连接

1. 手表：导入书籍 → 蓝牙传书 → “允许手机连接”。
2. 手机：设备页 → “允许手表连接” → 搜索并点手表 → 连接。
3. 反向：手表中点手机 → 连接。
4. 双方同时点连接，确认最终只有一条连接，任务列表不重复。
5. 断开、重连各 3 次，观察没有崩溃、没有重复 Socket、没有重复任务。

### 6.3 文本

1. 手表点“发送测试消息”，手机弹出/显示消息。
2. 手机在设备页输入文字并点“发送”，手表显示收到消息。

### 6.4 文件

分别用 1 MiB、5 MiB、20 MiB 的 TXT 和 EPUB：

1. 手机 → 手表：手机发送书籍，手表接收，确认进度、完成通知、书架出现新书。
2. 手表 → 手机：手表选择书籍发送，手机接收，确认 `下载/SummerRead` 出现文件。
3. 多选 3 个文件，确认串行传输、顺序与进度正确。
4. 发送同名文件，确认不覆盖，出现 `-1` / `(1)` 后缀。
5. 传输前后在两端计算 SHA-256 并比对：

```bash
adb shell sha256sum /sdcard/Android/data/github.summer_moon.dsh/files/books/<name>
adb shell sha256sum /sdcard/Download/SummerRead/<name>
```

### 6.5 异常

1. 传输中关闭手机蓝牙，再打开，重新连接，确认任务从接收端确认偏移继续。
2. 传输中让手表离开范围，再回来，确认重连与续传。
3. 传输中杀掉一端应用，重开，确认任务标记中断并可继续。
4. 传输中重启手表，重开应用，确认已确认偏移未丢失。
5. 接收端填满存储，确认 OFFER 阶段被拒绝，不产生损坏文件。
6. 拒绝权限，确认有明确提示且不崩溃。
7. 人为破坏临时文件，确认从头恢复或校验失败后可重试。
8. 传输完成后检查书架没有 `.part` / 临时文件。

### 6.6 性能

按 `performance.md` 的方法记录，不预估、不补填。

## 7. 已知风险

1. **手表 RFCOMM 支持未知**：部分 Wear OS / RTOS 手表只暴露 BLE；若目标手表不支持
   经典蓝牙 SPP/RFCOMM，本方案无法工作，需要改用 BLE L2CAP/自定义 GATT，属于
   架构级变更。
2. **系统配对是前置条件**：未配对时只能弹出系统配对，不能静默配对。
3. **后台限制**：Android 14 对前台服务启动有约束；从通知接收入口启动服务可能被
   系统拒绝，最稳妥是从应用内开始接收。
4. **广播/发现差异**：部分手表系统限制经典蓝牙发现；已配对列表和主动连接是可
   用的兜底路径，但未在目标手表验证。
5. **UI 未上屏**：手表页面按 466×466 圆屏计算，尚未在真实手表检查边缘、字号和表冠。
6. **手机文本输入已补**：设备页有消息输入框；仍需真机验证输入法与发送。
7. **性能未知**：RFCOMM 实际吞吐受手表蓝牙栈、CPU、省电策略影响，必须实测。

## 8. 验收对照

| 最终验收标准 | 当前状态 |
| --- | --- |
| 1. 真实双向连接 | 代码完成，真机未验证 |
| 2. 双向 TXT | 代码完成，真机未验证 |
| 3. 双向 EPUB | 代码完成，真机未验证 |
| 4. 多文件 | 代码完成，真机未验证 |
| 5. 实时进度 | 代码完成，UI 未上屏 |
| 6. 数据确认 | 累计 ACK + force/持久化顺序 + 单元测试 |
| 7. 完整性校验 | SHA-256 + 单元测试 |
| 8. 异常中断恢复 | 持久化 + 偏移策略 + 重连，真机未验证 |
| 9. 后台传输 | 前台服务，真机未验证 |
| 10. 不覆盖已有书 | 发布使用不覆盖路径 |
| 11. 书架更新 | 发布后刷新入口已接 |
| 12. 不影响阅读 | 未改阅读/排版核心；仅新增入口 |
| 13. 不影响二维码传书 | 未改 `TransferServer`/`UploadView` |
| 14. 真机测试通过 | **未满足** |

结论：**源码、构建、单元测试与静态检查已完成；最终真机验收未完成，不能宣称
“真机测试通过”。**

## 9. 测试环境命令记录

```text
$ adb devices -l
List of devices attached
（空）

$ adb mdns services
List of discovered mdns services
（空）
```

因此本报告没有真机截图、没有传输日志、没有速度/CPU/内存数据。
