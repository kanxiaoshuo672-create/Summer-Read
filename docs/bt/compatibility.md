# 蓝牙传书兼容性说明

## 1. 系统范围

| 端 | minSdk | targetSdk | 说明 |
| --- | --- | --- | --- |
| Summer Read 手表端 | 30（Android 11） | 34 | 与现有阅读器一致 |
| Summer Link 手机端 | 29（Android 10） | 34 | 覆盖主流手机 |
| 共享协议库 `btcore` | 29 | 34 | 两端复用 |

已按 API 30 / 31 / 33 / 34 的分支处理权限与前台服务差异，但没有多版本真机矩阵
验证，不能宣称所有系统版本都已通过。

## 2. 权限

| 权限 | Android 11 及以下 | Android 12+ | 用途 |
| --- | --- | --- | --- |
| `BLUETOOTH` / `BLUETOOTH_ADMIN` | 安装时授予 | 不再使用（maxSdk 30） | 旧版蓝牙 |
| `ACCESS_FINE_LOCATION` | 运行时授予 | 不再请求（maxSdk 30） | Android 11 经典蓝牙发现 |
| `BLUETOOTH_SCAN` | — | 运行时授予 | 搜索附近设备 |
| `BLUETOOTH_CONNECT` | — | 运行时授予 | 配对设备、名称、连接 |
| `POST_NOTIFICATIONS` | — | Android 13+ 运行时授予 | 前台服务/接收提醒 |
| `FOREGROUND_SERVICE` | 安装时授予 | 安装时授予 | 后台传输 |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Android 14 需要 | 安装时授予 | `connectedDevice` 类型 |

`BLUETOOTH_SCAN` 使用 `neverForLocation`：搜索不用于推断位置。Android 11 及以下
仍需打开系统定位服务，否则经典蓝牙发现可能没有结果；这是系统限制，不是应用
可以绕过的。

## 3. 硬件前提

1. 两台设备只要**至少有一条通道可用**即可：BLE L2CAP CoC（Android 10+）、BLE GATT
   （两头都是 Android 5+ 的 BLE 外设/中心即可）、经典 RFCOMM（需系统配对）。
   手表端会一次开齐三条，手机端按 L2CAP → GATT → RFCOMM 自动回退。
2. 两端都需要安装对应应用：手表端 Summer Read 9.1.0+，手机端 Summer Link 1.0+。
3. 首次连接必须在系统蓝牙中完成配对；应用只能发起 `createBond()`，配对确认由
   系统负责。
4. 目标手表为 466×466 圆屏、Android 11+ 的 Wear OS / ColorOS 手表；当前按
   OPPO Watch X2 / X3 的屏幕与交互调校。其他分辨率/方形屏需要自行适配。

## 4. 已知兼容性问题

| 问题 | 影响 | 处理 |
| --- | --- | --- |
| 手表不支持 BLE 外设/L2CAP | 自动改用 BLE GATT 或经典 RFCOMM | 9.1.1 起多通道自动回退 |
| 手表不暴露 SPP/自定义 SDP | RFCOMM 失败，改用 BLE 通道 | 广播能力位会跳过 RFCOMM |
| 手机蓝牙栈不支持 MESH/L2CAP CoC | L2CAP 失败，改用 GATT | 状态卡会显示回退过程 |
| 未配对设备 | 无法连接 | 点按未配对设备会触发系统配对，完成后再次连接 |
| 手表未打开蓝牙传书/未广播 | 手机扫描不到 BLE 服务 | 9.1.0 起手表打开蓝牙传书页会自动广播；旧版或未打开时手机端会提示先允许连接 |
| 部分手表限制经典蓝牙发现 | 搜索不到手机 | 使用“已配对设备”列表主动连接；手机端也可主动连接手表 |
| Android 14 后台启动前台服务受限 | 从通知接受文件可能失败 | 尽量在应用内开始接收；服务启动失败会提示，不崩溃 |
| 通知权限被拒绝（Android 13+） | 后台进度/接收提醒不可见 | 前台服务仍在任务管理器可见；设置页可补授权 |
| 手表省电/后台清理 | 长传输被系统终止 | 前台服务 + 持久化任务 + 重连；仍可能被厂商策略终止，重启应用后续传 |
| 设备重启 | 不自动恢复服务 | 打开应用/服务后按持久化任务恢复；未做 BOOT_COMPLETED 自启 |
| 存储空间不足 | 接收失败 | OFFER 阶段检查剩余空间并拒绝；传输中写入失败会 CANCEL 并保留可重试状态 |
| BLE-only 手机/手表 | 不能用 | 同上 |
| 厂商蓝牙协议栈差异 | 连接/握手超时 | 15 s 连接超时、8 s 握手超时、最多 5 次重连；失败会显示原因 |
| 同名文件 | 不覆盖 | 手表加 `-1` 后缀；手机由 MediaStore 生成 `(1)` |
| 大文件 | 耗时长、发热 | 单文件上限 256 MiB；手表按格式限制（TXT 32 MiB、EPUB 200 MiB） |

## 5. 手机端 Compose 版本

Summer Link 使用 Jetpack Compose + 官方 Material 3 Expressive：

- `androidx.compose.runtime:runtime:1.9.0`
- `androidx.compose.ui:ui:1.8.2`
- `androidx.compose.foundation:foundation:1.8.1`
- `androidx.compose.material3:material3:1.5.0-alpha01`
- Kotlin Compose 编译器插件 2.2.21

选择 `1.5.0-alpha01` 不是随意的：它是包含 `MaterialExpressiveTheme`、
`LinearWavyProgressIndicator` 等 Expressive API，同时 AAR 元数据仍允许
AGP 8.6+/compileSdk 35+ 的最后一个版本。稳定版 `1.5.0` 要求 AGP 9.1.0+ 和
compileSdk 37；当前工程是 AGP 8.12.3 / compileSdk 36，直接升稳定版会牵动整个
手表工程（Gradle、Kotlin、SDK 37），本次没有做这项迁移。

因此：

- 当前手机端是 Compose Material3 Expressive，但依赖的是 alpha 版；
- 手表端最低 Android 11；OPPO Watch X2 的 ColorOS 17 / Android 11 的 SDP 已确认
  只有 A2DP/HFP 等音频服务，没有 SPP；当前改用 BLE L2CAP，手机端“诊断”会显示
  BLE secure/insecure PSM；
- 如果以后把工程升级到 AGP 9.1 / SDK 37，应把 material3 换成 1.5.0 稳定版并重测；
- 手表端仍是 466×466 自绘 M3E，不使用 Compose，两者独立维护。

## 6. 与现有功能的关系

- 阅读、排版、EPUB/TXT 导入、书架、统计、备份、二维码传书均未重写；
- 只在“导入书籍”页新增“蓝牙传书”入口；
- 接收文件走现有 `BookFileCoordinator` 的原子发布路径，同名不覆盖；
- 发布完成后书架页重新挂载时刷新；如果书架正在前台，通过
  `LibraryView.refreshShelfNow()` 立即刷新；
- 二维码传书服务 `TransferServer` 未改动。

## 6. 未验证的设备

本次交付没有连接真实手表，也没有连接第二台 Android 设备。因此：

- 没有在 OPPO Watch X2 / X3 上验证；
- 没有在 Wear OS 其他型号上验证；
- 没有在 Android 11/12/13/14 多版本手机上验证；
- 没有验证厂商省电策略对前台服务的影响。

上述项目必须在目标设备上按 `test-report.md` 第 6 节执行，不能以“编译通过”替代。
