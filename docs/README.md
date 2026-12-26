# Summer Read 文档

本页是当前文档和历史实现记录的入口。当前行为以本页表格中的文档、源码和 Release 构建为准；`docs/` 下的版本号报告是开发过程记录，描述的是当轮状态。

## 当前文档

| 类别 | 文档 | 适用内容 |
| --- | --- | --- |
| 用户 | [安装指南](user-guide/installation.md) | APK 获取、安装、首次启动、导入 |
| 用户 | [阅读指南](user-guide/reading-guide.md) | 手势、菜单、搜索、排版、统计、合集、设置 |
| 用户 | [Summer Link 与蓝牙](user-guide/summer-link.md) | 手机端、配对、收发、备份接收、排障 |
| 用户 | [备份与恢复指南](user-guide/backup-guide.md) | 五类数据、ZIP、恢复事务、冲突和兼容性 |
| 架构 | [架构总览](architecture/overview.md) | 运行模块、阅读引擎、持久化、数据流 |
| 架构 | [阅读引擎与格式边界](architecture/reading-engine.md) | TXT/EPUB 编码、章节、CSS、图片和排版边界 |
| 架构 | [TXT 流式内核](architecture/txt-streaming.md) | 规范化缓存、章节索引、分块读取与 LRU 缓存 |
| 架构 | [模块依赖](architecture/module-dependencies.md) | Gradle 与源码层级的实际依赖约束 |
| 开发 | [构建指南](development/build-guide.md) | 环境、构建命令、签名、输出、Windows |
| 开发 | [测试指南](development/testing-guide.md) | Host、AndroidTest、静态检查和设备验收 |
| 安全 | [安全模型](security/security-model.md) | 本地数据、蓝牙安全、HTTPS、备份加密、隐私 |
| 维护 | [第三方依赖与许可证](third-party-licenses.md) | 运行时、测试、构建依赖及许可证归属 |
| 维护 | [CONTRIBUTING.md](../CONTRIBUTING.md) | 提交、兼容性、功能变更和文档规范 |
| 维护 | [项目 README](../README.md) | 项目概览和快速开始 |
| 维护 | [CHANGELOG.md](../CHANGELOG.md) | 版本变化 |
| 维护 | [LICENSE](../LICENSE) | 项目许可证 |

## 历史实现与测试记录

`docs/` 根目录下的 `8.*`、`9.*` 报告记录当时的架构决策、重构范围、测试结果和已知问题。它们包含旧版本号、旧依赖版本和当轮尚未完成的验收项，不能当作当前版本的安装、安全或兼容性说明。

`docs/bt/` 是蓝牙协议设计、兼容性、性能和验收记录。协议帧与消息定义的参考价值仍在，但当前安全边界和未验证项以[安全模型](security/security-model.md)和[Summer Link 与蓝牙](user-guide/summer-link.md)为准。

保留这些文件是为了保留实现证据、回滚信息和历史决策背景，而不是继续维护多套并行的“现状说明”。

重点历史技术记录：

- 阅读引擎坐标、编码、章节和搜索优化：[9.3.2 架构](9.3.2-architecture.md)、[9.3.2 引擎报告](9.3.2-engine-report.md)、[9.5.1 TXT 流式内核报告](9.5.1-txt-kernel-report.md)；
- 架构治理交付与验证边界：[9.6.2 架构治理报告](9.6.2-architecture-governance.md)；
- 备份字段、事务和回滚：[9.2 备份格式](9.2-backup-format.md)、[9.3 恢复事务](9.3-backup-recovery.md)；
- 蓝牙架构、身份和加密：[9.3 蓝牙架构](9.3-bluetooth-architecture.md)、[9.3 蓝牙安全](9.3-bluetooth-security.md)、[蓝牙协议](bt/protocol.md)；
- 设备反馈与验证边界：[9.3.2 已知问题](9.3.2-known-issues.md)、[蓝牙兼容性](bt/compatibility.md)、[蓝牙测试报告](bt/test-report.md)。

这些链接保留历史细节；它们包含旧版本号和当轮未完成项，不能替代当前 README、安全模型和用户指南。

## 文档维护规则

- 用户行为变化时，先更新对应指南，再更新 README 摘要。
- 阅读格式边界、编码、章节规则或 CSS 支持变化时，同步更新[阅读引擎与格式边界](architecture/reading-engine.md)和[阅读指南](user-guide/reading-guide.md)。
- 依赖或许可证变化时，更新[第三方依赖与许可证](third-party-licenses.md)与 `build.gradle.kts` / `phone/build.gradle.kts`。
- 协议、备份格式、数据格式或安全机制变化时，同步更新[安全模型](security/security-model.md)、[架构总览](architecture/overview.md)和[模块依赖](architecture/module-dependencies.md)。
- 删除或迁移功能时，必须在对应的 CHANGELOG 版本条目中写明原因和替代入口，并同步文档。
- 文档里的命令应在当前工程上可执行；无法验证的设备场景要标注“尚未验证”，不能把构建或 JVM 测试结果写成真机结论。
- 内部链接必须指向存在的文件；历史报告链接不作为当前文档的前置依赖。
- 文档变更的验收记录见[文档重构报告](documentation-refactor-report.md)。
