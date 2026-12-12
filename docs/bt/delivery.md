# Summer Link 蓝牙传书交付说明

## 1. 产物

| 文件 | 说明 |
| --- | --- |
| `summerread-9.1.1.apk` | 手表端，含蓝牙传书入口 |
| `summerlink-1.2.apk` | 手机伴侣端 |
| `btcore/` | 两端共享的协议、连接与文件传输库 |
| `phone/` | 手机伴侣端源码 |
| `docs/bt/protocol.md` | 通信协议 |
| `docs/bt/test-report.md` | 测试报告（含未执行项） |
| `docs/bt/performance.md` | 性能测试方法（未采集数据） |
| `docs/bt/compatibility.md` | 兼容性与已知问题 |

APK 也复制到了手机上：

```text
/sdcard/Download/DSH-Go/summerread-9.1.1.apk
/sdcard/Download/DSH-Go/summerlink-1.2.apk
```

最终 SHA-256：

```text
f69b3f8c13777e05a3447a9e2e4c563968cb7ed4dabfbcee9ca83927169f537d  summerread-9.1.1.apk
bce3a023a383423226748f3c22b3da6cde66e8e3bfc6dc5887d6f2c97bf396a3  summerlink-1.2.apk
```

## 2. 安装

```bash
adb install -r summerread-9.1.1.apk   # 手表
adb install -r summerlink-1.2.apk     # 手机
```

也可以在手机/手表文件管理器里点 APK 安装。两个 APK 使用同一正式签名，可直接覆盖
旧版 Summer Read（`versionCode` 90 > 89）。

## 3. 首次使用

1. 手机与手表在系统蓝牙设置中配对。
2. 手表：书架 → 导入书籍 → “蓝牙传书” → “允许手机连接”，按提示授予权限。
3. 手机：打开 Summer Link → “允许手表连接” → “搜索附近设备” → 点手表连接。
4. 手表 → 手机：手表中点“搜索并连接手机”，选择手机。
5. 手机 → 手表：手机点“发送书籍”，选 TXT/EPUB；手表收到确认后接收。
6. 手表 → 手机：手表“选择书籍发送”，可多选；手机接收后保存到
   `下载/SummerRead`。
7. 断开/重连：传输中断后任务保留；重新连接会自动从接收端确认偏移继续。

## 4. 源码结构

```text
summer-read/
├── btcore/                     # Android library，两端共享
│   └── src/main/java/com/dsh/srbt/
│       ├── BtConstants.kt      协议常量、UUID、超时
│       ├── FrameCodec.kt       帧格式 + CRC32
│       ├── Messages.kt         JSON/二进制消息
│       ├── ConnectionManager.kt RFCOMM 服务端/客户端/竞争
│       ├── PeerConnection.kt   单连接发送与读线程
│       ├── BtEngine.kt         对外门面、发现、状态、重连
│       ├── FileTransferManager.kt 文件发送/接收/续传
│       ├── TaskStore.kt        任务持久化
│       ├── Models.kt           任务模型、文件名安全、断点策略
│       └── BtPermissions.kt    分版本权限
├── src/com/dsh/watchreader/bt/  # 手表端 UI、服务、通知、入库
├── phone/                      # 手机伴侣端
├── docs/bt/                    # 协议、测试、兼容性
├── build.sh                    # 手表正式包
└── build-phone.sh              # 手机正式包
```

## 5. 构建

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export GRADLE_USER_HOME=/root/workspace/.summer-read-toolchain/gradle-home
export ANDROID_HOME=/root/workspace/.summer-read-toolchain/sdk
export DSH_AAPT2=/root/workspace/.summer-read-toolchain/arm-bin/aapt2

./gradlew :btcore:testDebugUnitTest --offline
./gradlew :assembleStandardRelease :phone:assembleRelease
# 手机端首次构建需要联网下载 Compose Material3；依赖缓存后可加 --offline
./build.sh
./build-phone.sh
```

`build.sh` 与 `build-phone.sh` 使用 `signing/release.jks` 正式签名；签名文件不入库。

## 6. 当前完成度

已完成：

- 共享协议、RFCOMM 服务端/客户端、超时、重连、同时连接收敛；
- 文本消息；
- 文件 OFFER/ACCEPT/CHUNK/ACK/DONE/VERIFIED；
- 16 KiB 分块、累计 ACK、窗口流控、CRC32、SHA-256；
- 任务持久化、安全偏移续传、暂停/取消/重试；
- 两端前台服务、通知入口；
- 手表 466×466 自绘页面、手机 Compose Material 3 Expressive 页面；
- 传输通道：BLE L2CAP（secure/insecure PSM）、BLE GATT、经典 RFCOMM 一次全开；手机按 L2CAP → GATT → RFCOMM 自动回退
  源码但不再作为默认通道；
- 手机端使用 `androidx.compose.material3:material3:1.5.0-alpha01`（兼容当前
  AGP 8.12 / compileSdk 36 的 Expressive 版本；稳定版 1.5.0 需要 AGP 9.1 / SDK 37）；
- 手表入库不覆盖、书架刷新；
- 24 项 JVM 单元测试；
- 两个正式签名 APK。

未完成 / 待真机：

- 手机 ↔ 手表真实 RFCOMM 连接；
- 双向 TXT/EPUB、多文件、同名文件真机验证；
- 断蓝牙、离范围、杀进程、重启的端到端恢复；
- 性能与耗电数据；
- 目标手表（OPPO Watch X2/X3 或用户实际手表）上的圆屏观感与表冠操作。

**因此当前不能宣称“最终验收 14 项全部通过”。** 真机执行步骤见
`test-report.md` 第 6 节。
