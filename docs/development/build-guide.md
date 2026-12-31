# 构建指南

本文列出手表端和 Summer Link 的开发环境、构建命令、输出位置、签名方式和平台差异。命令以仓库当前 Gradle 配置为准。

## 环境要求

| 项目 | 要求 |
| --- | --- |
| JDK | JDK 17 或更新版本；CI 使用 JDK 17，源码和目标字节码为 Java 17 |
| Android SDK | Platform 37.2 |
| Build-Tools | 37.0.0 |
| Gradle | 仓库自带 Wrapper 9.9.4，不需要全局安装 |
| Android Gradle Plugin | 9.5.3（根项目） |
| Kotlin | 2.5.0 |
| 手表端 | `minSdk 30`，`targetSdk 34` |
| Summer Link | `minSdk 29`，`targetSdk 34`，使用 Jetpack Compose/Material3 Expressive |

`./gradlew` 会读取 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT`，也可以通过未提交的 `local.properties` 指定 `sdk.dir`。不要把本机 SDK 路径、签名或 IDE 配置提交进仓库。

确定 SDK 中已经安装 Platform 37.2 和 Build-Tools 37.0.0：

```bash
sdkmanager "platforms;android-37.2" "build-tools;37.0.0"
```

SDK 的管理器路径和受许可协议约束的安装步骤以 Android SDK 官方工具为准。若 `sdkmanager` 已在 PATH 中，上述命令可以直接执行。

## 构建命令

```bash
# 手表 Debug
./gradlew assembleStandardDebug

# 手表 Release（未签名、R8 裁剪）
./gradlew assembleStandardRelease

# Summer Link Debug
./gradlew :phone:assembleDebug

# Summer Link Release（未签名、R8 裁剪）
./gradlew :phone:assembleRelease
```

`standard` 是当前唯一的产品 flavor。主应用的 Kotlin/Java 源码在根目录 `src/`，不是默认的 `src/main`；Gradle 已配置这个源集。Summer Link 的源码在 `phone/src/main`。

可以按需添加 `--offline`，依赖已缓存时不需要网络；首次解析依赖或升级依赖仍需联网。不要在普通开发中手工替换 Wrapper 版本。

### 输出位置

| 任务 | 产物 | 位置 |
| --- | --- | --- |
| `assembleStandardDebug` | 手表 Debug APK | `build/outputs/apk/standard/debug/SummerRead-standard-debug.apk` |
| `assembleStandardRelease` | 手表 Release 未签名 APK | `build/outputs/apk/standard/release/SummerRead-standard-release-unsigned.apk` |
| `:phone:assembleDebug` | Summer Link Debug APK | `phone/build/outputs/apk/debug/phone-debug.apk` |
| `:phone:assembleRelease` | Summer Link Release 未签名 APK | `phone/build/outputs/apk/release/phone-release-unsigned.apk` |
| `assembleStandardDebugAndroidTest` | 设备冒烟测试 APK | `build/outputs/apk/androidTest/standard/debug/SummerRead-standard-debug-androidTest.apk` |

包名分别为：

```text
github.summer_moon.dsh        # 手表端
github.summer_moon.link       # Summer Link
github.summer_moon.dsh.test   # 设备冒烟测试 APK
```

版本以 `AndroidManifest.xml`（手表）和 `phone/build.gradle.kts`（手机）为准。`build.sh` / `build-phone.sh` 每次真正构建前会调用 `tools/next-version.py`：`versionName` 按「当天日期 + 当天编译序号」生成，例如 2026-12-31 的第一个包是 `2026123101`，两个应用各自计数，同一天连续构建依次为 `…01`、`…02`；`versionCode` 沿用原来的递增数字，每次构建加一（手表端从 115 起、Summer Link 从 6 起）。`--print-apk` 只预览下一个文件名，不占用序号；构建或签名失败时会恢复版本文件，下次构建仍使用同一序号。

## 正式签名

Gradle 配置没有声明 `signingConfigs`，所以上面的 `assemble...Release` 产物是未签名 APK。正式包由 Bash 脚本在 Gradle 构建后调用 `apksigner` 签名：

```bash
# 手表：构建、签名并验证
./build.sh

# 手机：构建、签名并验证
./build-phone.sh

# 查看手表脚本本次会使用的文件名；这个参数不执行构建
./build.sh --print-apk
```

手表脚本默认使用 `signing/release.jks` 和 `signing/release.pass`，手机脚本也使用默认路径。已有密钥时用环境变量指定；手机脚本不会在默认密钥缺失时自动创建新的签名身份。

常用变量：

| 变量 | 作用 |
| --- | --- |
| `DSH_KEYSTORE` | 密钥库路径，覆盖默认 `signing/release.jks` |
| `DSH_STOREPASS` | 密钥库密码 |
| `DSH_KEYPASS` | 私钥密码；未指定时沿用 store password |
| `DSH_SIGNING_PASS_FILE` | 从文件读取 store password，避免把密码写在命令行 |
| `DSH_KEY_ALIAS` | 私钥别名；手表脚本使用 `watch`，手机脚本默认也是 `watch` |
| `DSH_APKSIGNER` | 指定 `apksigner` 可执行文件 |
| `DSH_SDK` / `ANDROID_HOME` | SDK 路径 |
| `DSH_GRADLE` | 自定义 Gradle 命令 |
| `DSH_AAPT2` | ARM/特殊工具链环境下的 aapt2 覆盖路径 |
| `DSH_GRADLE_OFFLINE=1` | 让脚本添加 `--offline` |

签名注意事项：

- 两个 APK 都应使用同一套本地发布签名；不一致的签名不能覆盖安装。
- `build.sh` 在默认路径既没有密钥库也没有签名密码文件时，会先生成随机密码，并在构建后生成 RSA 2048 密钥库。这是新签名身份的引导行为。已有发布身份时必须明确提供原密钥，丢失私钥后不能以同一包名更新已安装版本。
- `build-phone.sh` 要求密钥库已经存在，并会验证签出的 APK。
- `.gitignore` 排除 `*.jks`、`*.keystore`、APK 和 `signing/*.pass`。不要把密钥、密码、`.pass` 内容或可恢复的签名材料提交、截图或贴在 issue 中。
- 签名使用 v2/v3，关闭 v1（`minSdk 30` 的系统支持 v2/v3）；签名后脚本会执行 `apksigner verify`。
- 正式手表包必须来自 `assembleStandardRelease` 的 R8 裁剪结果。不要发布未裁剪大包；Summer Link 的 Release 也开启代码和资源裁剪。

## 安装到设备

设备通过 USB 或无线 ADB 连接后：

```bash
adb devices
adb install -r build/outputs/apk/standard/debug/SummerRead-standard-debug.apk
adb install -r phone/build/outputs/apk/debug/phone-debug.apk
adb install -r summerread-<版本>.apk
# 已经执行过 build.sh 时，也可以让脚本打印本次文件名
adb install -r "$(./build.sh --print-apk)"
```

多台设备同时连接时用 `adb -s <设备序列号>`。安装正式包前确认它已由本地签名脚本生成并通过验证。没有文件管理器的手表通常需要 ADB；手机可以直接在系统文件管理器中打开 APK。

## 构建脚本与 CI

- `tools/ci.sh`：版本检查、旧接口检查、架构检查、样式检查、lint、三个模块的主机测试、AndroidTest 编译、Release 构建和 `git diff --check`。默认路径指向仓库所有者的本机工具链，其他环境需先设置 `JAVA_HOME`、`ANDROID_HOME`、`GRADLE_USER_HOME`、`DSH_GRADLE`、`DSH_AAPT2` 等变量。
- `tools/check-architecture.py`、`tools/check-style.py`、`tools/check-legacy-facades.sh`：分别检查依赖方向、复杂度/风格和旧接口调用。
- `build.sh` / `build-phone.sh`：面向正式签名包的脚本；`--print-apk` 只打印手表脚本的输出文件名，不做构建。

`tools/ci.sh` 使用 `--offline` 并依赖本机缓存；在缺少缓存的环境需要先联网解析依赖。CI 的路径默认值不是可移植配置，不要照抄到 README 或提交到构建文件。

## Windows

Windows 上使用仓库自带的 `gradlew.bat`：

```powershell
.\gradlew.bat assembleStandardDebug
.\gradlew.bat assembleStandardRelease
.\gradlew.bat :phone:assembleDebug
.\gradlew.bat :phone:assembleRelease
```

设置 `JAVA_HOME` 和 `ANDROID_HOME` 后即可执行 Gradle 构建。`build.sh` 和 `build-phone.sh` 是 Bash 脚本，不能在原生 PowerShell/cmd 中直接运行；如需正式签名，请使用 WSL/Git Bash，或把同样的 Gradle 构建和 `apksigner` 步骤接到 Windows 工具链。Windows 下的签名脚本路径尚未在本仓库中验证，不要把本页的命令声称为已验证的 Windows 流程。


## 依赖升级的约束

Summer Link 当前锁定 Jetpack Compose Material3 `1.5.0-alpha01`，因为项目使用的是它提供的 Expressive API；当前工具链为 Android Gradle Plugin 9.5.3 / compileSdk 37.2。不要把 Material3 单独升到要求更高 AGP/compileSdk 或 Kotlin 的版本；这类升级需要同时调整 Gradle、Android SDK 和手表端编译配置，并重新验证 R8、Compose 和两端安装。

ZXing 通过本地 `libs/zxing-core.jar` 打包，不通过 Gradle 依赖解析。升级它应同时检查二维码生成、许可证和打包体积。运行时依赖版本来自 `build.gradle.kts` / `phone/build.gradle.kts`，文档不复制整份版本清单，避免与构建文件漂移。 依赖和许可证归属见[第三方依赖与许可证](../third-party-licenses.md)。

## 特殊工具链与离线构建

在 ARM 用户态环境或自定义 SDK 中，默认 `aapt2` 可能不能执行。此类环境的构建脚本可用 `DSH_AAPT2` 指定兼容的 aapt2；直接运行 Gradle 时使用等价属性：

```bash
./gradlew assembleStandardDebug \
  -Pandroid.aapt2FromMavenOverride=/path/to/compatible/aapt2
```

这只是开发环境工具链的替换，不改变应用构建逻辑。不要把它写死进仓库；普通 x86_64 开发环境应优先使用 Android SDK 自带的 aapt2。

Gradle 的 `--offline` 只在依赖已缓存时使用。`build.sh` 和 `build-phone.sh` 支持 `DSH_GRADLE_OFFLINE=1`；CI 默认离线，所以在没有缓存的机器上直接运行会失败，应先做一次在线依赖解析。

## 常见错误

| 现象 | 处理 |
| --- | --- |
| `SDK location not found` | 设置 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 或创建未提交的 `local.properties` |
| 缺 Platform 37.2 / Build-Tools 37.0.0 | 安装对应 SDK 组件，不要通过改 `compileSdk` 规避 |
| `aapt2` 无法执行 | 检查主机架构；必要时用 `DSH_AAPT2` 指定兼容的 aapt2，不要修改业务源码 |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | APK 与原安装签名不同；确认来源，不要随意用未知签名包覆盖已有数据 |
| 签名脚本找不到密钥 | 设置 `DSH_KEYSTORE`/`DSH_STOREPASS`，或按发布身份恢复密钥；不要伪造新身份覆盖发布 |
| 依赖或 Gradle 下载失败 | 去掉 `--offline` 重试一次；仍失败则检查网络、代理和 Android SDK 仓库访问权限 |
| 构建成功但设备行为异常 | 检查是否安装了 Release/R8 包，并按[测试指南](testing-guide.md)做设备验证 |

测试命令和验收边界见[测试指南](testing-guide.md)；模块关系见[模块依赖](../architecture/module-dependencies.md)。
