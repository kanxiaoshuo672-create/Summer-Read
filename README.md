# Summer Read · 夏阅

在 466×466 圆屏手表上读 TXT / EPUB 的轻量阅读器。不依赖 Gradle / AndroidX / Google 服务，
一个 APK 同时能装在 Wear OS 和 ColorOS 手表上。

‼️此项目完全由AI编写，我不审计代码，如有介意请勿使用该项目‼️

## 功能

- 格式：TXT（UTF-8 / UTF-16 / GBK 自动识别）、EPUB2 / EPUB3（标题、加粗斜体、基础 CSS、图片）
- 阅读：整章滚动、拖拽惯性、点上下半屏翻一屏、表冠与按键滚动、到边自动切章
- 搜索：书内搜索章节与正文，点结果跳转并高亮
- 排版：中文避头尾、连续标点挤压
- 自动滚屏：20–400 px/s，点底部胶囊开关，开启后转表冠调速
- 目录跳章、书签、阅读进度自动保存，后台被杀后重新打开直接续读
- 统计：今日 / 本周 / 累计时长与七日柱状，按自然日拆分
- 导入：文件夹递归选择或多选文件，TXT 上限 32 MiB、EPUB 上限 200 MiB
- 手机传书：二维码 + 一次性令牌的网页，可上传、查看、导出、删除手表上的书
- 阅读时长备份：导出 JSON 到 `Download/SummerRead`，或从 JSON 恢复
- 外观：M3E / MIUIX 双风格、5 套主题、应用内 DPI 240–440、震动强度可调（不保证完全复现，因为不是直接引库）
- 有 bug 请提 issue

## 构建

依赖 `openjdk-17-jdk-headless`、`aapt`、`apksigner`、`zipalign`，以及 Android SDK 平台（默认 API 35）和 build-tools 里的 `d8.jar`。
SDK 路径依次读取 `DSH_SDK`、`ANDROID_HOME`、`ANDROID_SDK_ROOT`，最后尝试项目旁的 `../sdk`。

```bash
./build.sh
adb install -r "$(./build.sh --print-apk)"
```

签名用 `signing/release.jks`（正式签名，有效期至 2054 年），口令保存在 `signing/release.pass`；
两者都不入库，丢失私钥后无法再以同一包名发布更新。自定义签名用 `DSH_KEYSTORE`、`DSH_STOREPASS` 等变量，详见 `build.sh`。

## 已知限制

- EPUB 一章对应一个 spine 文件，整本书塞进单个 XHTML 时首次排版很慢
- EPUB 仅支持基础 CSS（缩进、粗斜体、对齐、外边距），不处理 `@media`、浮动与复杂盒模型
- 没有听书 TTS、封面缩略图
- 部分精简手表没有文件选择器，只能用手机传书

## 许可

MIT，见 [LICENSE](LICENSE)。

## 致谢

阅读页的弧形标题与贴边排版参考了 [137458/WatchReader](https://github.com/137458/WatchReader)
（Kotlin/Compose，未复用其代码，按几何参数在 Canvas 上重写）。
视觉规范参考 Material 3 与 [compose-miuix-ui](https://github.com/compose-miuix-ui/miuix)。
