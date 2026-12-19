# 开发与贡献指南

本 Fork 的工作要求见 [AGENTS.md](AGENTS.md)。只在 GitHub Actions 的 CI 中构建、自动化测试与打包，不在本地运行 Gradle、手动编译或打包，也不搭建本地游戏测试服。普通 CI 不需要发布令牌、Discord 服务或运行中的游戏服务器。

## 接手现有工作

先读[开发交接报告](docs/开发交接报告.md)，确认目标版本、当前分支、提交和未跟踪文件。修复发行版问题时对照相应标签；延续开发时确认所需功能已在当前分支，不要默认切回 `main`。修改前在[架构图](docs/ARCHITECTURE.md)中确认职责与调用方向。

## 云端构建

1. 首次使用 Fork 时，在仓库的 **Actions** 页面按提示启用工作流。普通 CI 只读仓库，不需要配置发布令牌。
2. 推送到 `main`、创建或更新 PR 会触发 `CI`。也可打开 [CI 工作流](https://github.com/GoldenCarrotMCS/Minemories/actions/workflows/ci.yml)，选择 **Run workflow** 和待构建分支。手动触发要求工作流已经合入默认分支，且操作者有写入权限。
3. GitHub 托管的 Ubuntu 运行器使用 Temurin 25 和仓库自带 Wrapper 运行完整测试及打包。成功后打开该次运行，在 **Artifacts** 下载 `minemories-<提交 SHA>`，解压后按平台选用。此操作不会创建 GitHub Release，也不会发布到 Modrinth 或 Hangar。
4. 若失败，在 `build` 作业中查看失败步骤及异常堆栈。若测试已生成 HTML 报告，下载 `test-reports-<提交 SHA>`；依赖下载或配置阶段失败可能没有报告。

## 修改位置与验证

- [按问题定位源码与测试](docs/开发交接报告.md#4-按需求定位源码与测试)。`common` 和 `paper` 有各自的测试目录；`client-common` 的共享测试由 Fabric 接入；三端的加载器适配代码分别构建。
- 代码或资源改动：开发分支仅 push 不会自动构建，按上面的手动方式触发或提交 PR。核对运行详情中的完整提交 SHA、结论与资源检查结果；不要用同名分支上其他提交的绿灯代替。只更新文档时检查相对链接和 `git diff --check`，不为文档单独打包。
- `release` 是 CI 运行器上的 Gradle 汇总任务，不会创建 GitHub Release。`build/release/` 中的六个文件由 CI 上传：

- `minemories-fabric-<version>.jar`
- `minemories-forge-<version>.jar`
- `minemories-neoforge-<version>.jar`
- `minemories-paper-<version>.jar`
- `minemories-resource-pack-<version>.zip`
- `minemories-craftengine-<version>.zip`（解压至 `plugins/CraftEngine/resources/`）

GitHub 发行版由标签触发，见[版本策略](VERSIONING.md)。上游的 Modrinth 和 Hangar 工作流限制了仓库身份。构建日志中若先出现 Wrapper 下载或插件解析失败，应先排查网络和仓库可达性，不要删除模块、跳过测试或改游戏版本来消除错误。

## 提交前

1. 阅读[架构说明](docs/ARCHITECTURE.md)。区分加载器适配与共享逻辑；访问游戏世界、玩家、纹理和界面前确认线程归属。按现有包布局写 Java 和 JUnit 测试，源文件用 UTF-8。
2. 修改消息、持久格式或物品签名前先读[协议](docs/PROTOCOL.md)和[版本策略](VERSIONING.md)，同步评估三端、Paper 与旧存档。不要用生产存档做实验。
3. 改动尽可能聚焦，为行为变化补对应测试。CI 通过不等于完成实机验证。说明尚未确认的游戏内表现，依据服主反馈处理运行问题，不将联调作为交付前提。
4. 不提交世界、日志、数据库、私人截图、生产配置、webhook、令牌或 `security.yml`。保留 MIT 许可与原作者署名。提交 PR 时说明原行为、新行为、测试结果及未验证事项。安全问题使用[私下报告渠道](SECURITY.md)。
