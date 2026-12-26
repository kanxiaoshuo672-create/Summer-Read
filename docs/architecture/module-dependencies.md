# 模块与依赖关系

本文记录构建模块的实际依赖、手表端源码的层间约束，以及架构检查器允许的例外。依赖方向来自 `settings.gradle.kts`、各模块的 `build.gradle.kts` 和源码 import；不是根据目录名称推断的。

## Gradle 模块

```mermaid
flowchart LR
    App["根项目 SummerRead<br/>Summer Read 手表端"]
    Bt[":btcore"]
    Phone[":phone<br/>Summer Link 手机端"]
    Third["Material Components<br/>AndroidX / 协程 / ZXing Core"]
    Compose["AndroidX Compose<br/>Core KTX / Activity"]

    App --> Bt
    App --> Third
    Phone --> Bt
    Phone --> Compose
```

- 根项目通过 `implementation(project(":btcore"))` 依赖共享库；主应用本身没有单独建立一个被 `include` 的子工程，图中用根项目名称表示手表 APK。
- `:phone` 只依赖 `:btcore` 和 AndroidX/Compose，不依赖根项目的类或资源。
- `:btcore` 没有项目依赖，也不引用 `com.dsh.watchreader.*`，因此手表端和 Summer Link 可以各自独立加载它。
- `:btcore` 的最低 API 是 29；手表端为 30，手机端为 29。
- `tests/lifecycle`、`tests/androidTest` 和 `tools/` 是测试源码集/脚本，不是运行时模块；它们不属于上面的调用图。

实际依赖声明：

| 位置 | 运行时依赖 |
| --- | --- |
| 根项目 | `:btcore`、`libs/zxing-core.jar`、Material Components、AndroidX Activity、Lifecycle ViewModel、kotlinx.coroutines |
| `:btcore` | 仅 Android/Kotlin 标准运行时；测试使用 JUnit、org.json |
| `:phone` | `:btcore`、AndroidX Core/Activity、Compose Runtime/UI/Foundation/Material3 |

## 手表端源码分层

手表端源码按包和职责分为以下层。`tools/check-architecture.py` 用这些层和 import 做检查。

| 层 | 路径示例 | 主要职责 |
| --- | --- | --- |
| 应用装配 | `app/` | `AppCompositionRoot` 创建具体实现并处理启动顺序 |
| UI | `ui/`、`navigation/`、`import/`、`bt/` | 页面、Canvas 渲染、导航、传输页面、系统动作 |
| 领域与仓储 | `repository/`、根目录的 `Book` / `Chapter` / `Block` 等 | 阅读实体和持久化契约 |
| 用例 | `usecase/` | 跨仓储/备份的独立业务流程，不持有页面状态 |
| ViewModel | `viewmodel/` | 页面状态、异步任务、阅读器宿主协调 |
| 备份 | `backup/` | 五类数据快照、ZIP、恢复事务、旧版 JSON |
| 数据持久化 | `data/`、`data/preferences/` | 书籍文件访问、SharedPreferences、书架、进度、书签、统计和身份 |
| 阅读与支持 | `reading/`、`engine/`、`epub/`、`files/`、`lifecycle/`、`diagnostics/`、`imports/` | 阅读引擎、解析与排版、原子文件发布、生命周期和诊断辅助 |
| 契约 | `contracts/` | 书籍文件和恢复接口 |

实际依赖约束由 `tools/check-architecture.py` 执行：

- `contracts` 不依赖 Android UI，也不依赖 watchreader 的 ViewModel、Repository、导航等上层；允许引用 `Book`、`Bookmark` 这类领域模型。
- `data` 不依赖 ViewModel、导航、备份或 Repository 的具体实现，也不依赖 Activity/Screen。
- `backup` 不依赖 Repository 或 UI，不引用 `BookFiles`、`BookFileCoordinator`、`BookImport`；但可以读取 `data.preferences` 和书架偏好原语，因为备份需要按用户可见的稳定格式保存/恢复设置、进度、书签、书架和统计。这是有意保留的例外，不是遗漏。
- `repository` 不创建或向下强转备份实现，不依赖 ViewModel/UI；它通过注入的文件、Store 和契约完成工作。
- `usecase` 承接不依赖页面状态、但需要组合多个仓储/备份接口的业务流程（如 `BackupWorkflow`）；不依赖 Android UI，也不直接依赖备份具体实现。
- `viewmodel` 不依赖 Android UI、Activity、导航或备份实现；备份接口和模型可以作为状态/任务输入，备份执行流程经 `usecase` 进入。
- `ui` 不引用备份实现或书籍文件实现，不持有 `MainActivity`（`MainActivity`、`AppNavigator`、`ImportIntentHandler` 等明确入口除外），页面从 `ScreenHost` 获得系统能力。
- `btcore` 不引用手表端 UI；它只依赖 Android 蓝牙 API 和自身模块。
- 代码 import 形成的层间图不能有环；Gradle 模块只能 `根项目 -> :btcore`、`:phone -> :btcore`，不能反向或循环依赖。
- 禁止 `GlobalScope`；备份契约不能写 `UnsupportedOperationException` 的默认实现掩盖未实现方法。
- 监听器注册和移除必须在同一文件成对；不得强转 `ReadingBackupManager` 获取备份能力。
- 生产 Kotlin 代码不得使用完全限定名跨层引用；`runBlocking` 只允许出现在 `BookLease.emergencyClose` 和 `OneShotBook` 同步兼容入口；ViewModel/UI 不得直接调用仓储的同步书籍接口；应用层不得显式 `Thread.sleep`/`wait`。

`AppCompositionRoot` 是唯一集中创建具体实现的装配点，所以“装配层向具体类依赖”是有意的。其他层通过接口和 Store 合作，不能为了减少构造参数互相反向引用。

## 为什么这些边界重要

- 阅读页、书架和搜索可能并行访问同一本书；书籍文件的所有权和关闭必须由 `BookLease` 和 `BookFileCoordinator` 统一处理，不能让页面绕过它们直接打开/覆盖文件。
- 备份恢复会涉及书籍文件和 SharedPreferences 两个持久化位置，事务和回滚必须在一个门面内串行化；把备份实现暴露给 Repository 或 UI 会破坏这一约束。
- 传书只在 `btcore` 内完成连接和文件语义；手表端只负责 UI、执行宿主能力和发布结果，Summer Link 只负责手机侧的发布/展示。因此两端可以独立发布，但协议字段必须向后兼容。
- 页面只看到 `ScreenHost` 可以让 Activity 重建、页面切换和测试替身不依赖具体的 `MainActivity` 字段。

## 校验方式

```bash
python3 tools/check-architecture.py
python3 tools/check-style.py
bash tools/check-legacy-facades.sh
```

架构检查同时输出扫描文件数和层间边数；具体数量随源码变化，不作为验收常量。该脚本扫描根项目、`:btcore` 和 `:phone` 的生产源码，不扫描仪器测试源码；AndroidTest 由编译任务覆盖。`tools/ci.sh` 会先版本检查，再运行这些静态检查、lint、主机测试、AndroidTest 构建和 Release 构建。

完整测试边界见[测试指南](../development/testing-guide.md)；模块内部职责见[架构总览](overview.md)。
