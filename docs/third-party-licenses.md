# 第三方依赖与许可证

Summer Read 项目本身使用 GNU General Public License v3.0，见仓库根目录的 [LICENSE](../LICENSE)。第三方组件保留其各自的版权和许可证，不因本项目采用 GPL-3.0 而改变。本文列出当前构建直接声明的主要依赖和归属；版本以 `build.gradle.kts`、`phone/build.gradle.kts` 和 `libs/` 中的产物为准，传递依赖及其许可证以上游项目发布信息为准。

## 运行时依赖

| 组件 | 使用位置 | 许可证归属 |
| --- | --- | --- |
| Kotlin 标准库 | 手表端、手机端 | Apache License 2.0 |
| kotlinx.coroutines | 手表端 | Apache License 2.0 |
| AndroidX Activity、Lifecycle | 手表端 | Apache License 2.0 |
| Google Material Components | 手表端 | Apache License 2.0 |
| ZXing Core（本地 `libs/zxing-core.jar`） | 手表端二维码生成 | Apache License 2.0 |
| AndroidX Core KTX、Activity | Summer Link | Apache License 2.0 |
| Jetpack Compose（Runtime、UI、Foundation） | Summer Link | Apache License 2.0 |
| Compose Material 3（含 Expressive API 版本） | Summer Link | Apache License 2.0 |

Android 组件、Kotlin 和 ZXing 的许可证文本以上游项目发布为准：

- Apache License 2.0：<https://www.apache.org/licenses/LICENSE-2.0>
- ZXing：<https://github.com/zxing/zxing>

## 测试依赖

| 组件 | 许可证归属 |
| --- | --- |
| JUnit 4 | Eclipse Public License 1.0 |
| org.json | Public Domain |
| kxml2 | 以上游项目许可证为准 |
| kotlinx-coroutines-test | Apache License 2.0 |

JUnit 4 的许可证文本见 <https://www.eclipse.org/legal/epl-v10.html>。本仓库没有把无法在本地确认的上游许可证改写成本项目许可证；分发或再发布时请核对所使用版本的上游声明。

## 构建与工具

| 工具 | 许可证归属 |
| --- | --- |
| Gradle（含 Wrapper） | Apache License 2.0 |
| Android Gradle Plugin | Apache License 2.0 |
| Kotlin Gradle Plugin | Apache License 2.0 |
| Android SDK / Build-Tools | Android 官方许可条款 |

Android SDK 组件的使用和再分发受 Android 官方许可约束，本仓库只通过本地 SDK 或开发者环境调用，不把 SDK 源码复制进项目。

## 设计与参考致谢

- 阅读页弧形标题与贴边排版参考 [137458/WatchReader](https://github.com/137458/WatchReader)，未复用其代码；当前实现按几何参数在 Canvas 上重写。
- 视觉规范参考 Material 3 Expressive；手表端按该规范自绘，手机端使用 Jetpack Compose 的 Material 3 Expressive API。
- 项目许可证为 [GPL-3.0](../LICENSE)。

第三方项目的作者和版权声明不因本仓库的文档整理而更改。若发现依赖清单与构建文件不一致，以构建文件和上游发布信息为准，并同步更新本页。
