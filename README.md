# Minemories

> NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

[3.0 开发路线与验收清单](docs/ROADMAP-3.0.md) · [兼容、隐私、许可与升级回退](docs/RELEASE-CHECK.md)

**摄影社区**　用 `/minemories press` 办报、`/minemories capsule` 寄送时光胶囊、`/minemories festival` 参加每周主题摄影节。[玩法与权限](docs/GUIDE.md#摄影社区)

**职业委托**　输入 `/minemories commission`，点击下排望远镜接单。完成动物、村民等题材拍摄，查看构图、合焦、曝光评分并领取游戏内奖励。[操作与服主配置](docs/GUIDE.md#职业摄影委托)

**简体中文** | [English](README.en.md) | [Español](README.es.md)

[![CI](https://github.com/GoldenCarrotMCS/Minemories/actions/workflows/ci.yml/badge.svg)](https://github.com/GoldenCarrotMCS/Minemories/actions/workflows/ci.yml)
[![上游版本](https://img.shields.io/github/v/release/Becerritoo/Minemories)](https://github.com/Becerritoo/Minemories/releases)
[![MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

在 Minecraft 里合成 MIRA 数码相机，给冒险拍照或录像。照片可以保存在本机、打印成地图、拼成壁画，也可以分享给朋友。

**2.2.0-review.1.dev.75 · Minecraft Java 26.3 · Java 25 · 协议 6**

[数码修图和相册](docs/GUIDE.md#数码修图和相册)支持拍后对比、五种风格、裁切、预设和本地收藏轮播。背屏按 E 选择成片风格，F6 查看本地 PNG。升级时同步更新 Paper 和 Java 模组，服主按[高清归档和分块墙贴](docs/GUIDE.md#高清归档和分块墙贴)核对 4K 配置。

Java 模组默认将相机本地副本保存为 [RAW+PNG](docs/GUIDE.md#本地-linear-dng)。回放可选「仅保存本地」或「打印相纸」。Linear DNG 仅存本机，单帧源为游戏已渲染的 8 位画面，多帧保留线性合成值。旧存档见[旧片取回](docs/GUIDE.md#旧片取回和打印)。

相机成片默认增强细节，自然 AUTO 会随场景调整明暗。RAW 保留处理前数据。手机端优先保留窗口裁切后的原生像素，点「兼容尺寸」查看预计分辨率。

桌面优先 UHD，FCL、Pojav 和 MobileGlues 默认启用[兼容拍摄](docs/GUIDE.md#手机上的-java-版兼容拍摄)。背屏按 O 调整方向，支持[独立 HD/UHD、单张 4320p、七种画幅和多帧](docs/GUIDE.md#背屏摄影与多帧)。GPU 实时预览曝光、白平衡、滤镜与景深。降噪与光照包围使用首帧对齐和逐帧深度。取景辅助线不进入成片。

[摄影工坊](docs/GUIDE.md#摄影工坊)支持合成四种 CE 滤镜、副手换镜、调曝光和设置定时快门。Java 模组玩家在第一人称主手拿起相机或按右键，经 Paper 确认后打开[二维背屏](docs/GUIDE.md#二维背屏)。在背屏内拖动构图、轻点对焦，用上下参数栏和右侧拨轮调整 16 项参数，方向键中央 OK 翻页，可切换全屏取景。按 `Esc` 收起，右键重新打开，按 `R` 打开器材面板。机背支持对焦、测光、白平衡与 24–200 mm 镜头选择。[镜头规格](docs/GUIDE.md#镜头规格)会限制光圈、最近对焦距离，并影响成片散景与画面边缘。主手持照片输入 `/minemories info` 查看档案。

**[摄影工作室](docs/GUIDE.md#摄影工作室)**：`/minemories studio` 打开棚拍、连拍、长曝光、双重曝光和 HDR 快门。放置灯具布光，用展览台浏览作品墙。三脚架合影前先邀请好友，对方通过 `/minemories consent` 同意后才会入镜。工作室与三脚架只在游戏内交付。

**本地短片** 在 Java 背屏按 C 开始或结束[最长 30 秒的无声录像](docs/GUIDE.md#本地短片)。按 H 切换转向防抖，用 J/K 设置起止方向，M 加中间点，U 撤销，T 切换整段时长，P 预览，N 自动运镜录制。最多 8 个点，28–70 mm 镜头支持[连续变焦](docs/GUIDE.md#防抖与关键帧运镜)。录制就绪后开始计时，运镜时显示分段进度。原片为 1080p、60 FPS 的本地 MJPEG AVI。

**[MIRA C 电影机](docs/GUIDE.md#mira-c-电影机)**　单独合成，背屏默认录像，F 切换照片，B 选择遮幅。运镜支持平滑、逐段匀速和关键帧停靠。MIRA 01、02 继续支持 C 键录像。新机身需要配套客户端、Paper 插件与资源包。

**[本地媒体缓存](docs/GUIDE.md#本地媒体缓存)** dev.75 在背屏按 F6 打开相册，点击「缓存」查看用量、调整容量或清理派生文件。默认上限 512 MiB。

**[录像中心与作品展厅](docs/GUIDE.md#录像中心与作品展厅)** dev.74 支持背屏 F7 修改本机片名、录像中心改名、按游戏名署名和重复播放缓存。用 `/minemories video library` 查看自己的录像并选片，用 `/minemories video gallery` 在墙贴上公开轮播照片和短片。配套模组按解码耗时调档，首次放映可复用相同画面。

**[上传与放映](docs/GUIDE.md#上传流量)** dev.61 支持按延迟调速和短片续传。dev.62 增加 360p 放映、变化区域压缩和循环缓存。dev.63 新增[可选 720p 放映](docs/GUIDE.md#放映画质与缓存)，默认关闭。上传前 Ctrl+Y 切换副本尺寸，上传时 Ctrl+Y 暂停或继续，Ctrl+Shift+Y 取消。

**[墙面放映与权限](docs/GUIDE.md#墙面放映)** dev.56 起 Java 模组支持 60 FPS 放映。联机录制和放映分别授权，默认仅 OP。背屏 Y 选短片，Shift+Y 确认上传放映副本。附近的 Java 模组玩家无需权限即可同步观看，其他客户端保留墙贴封面。

**MIRA 01** 可原机升级为 **MIRA 02**，保留编号和快门次数。查看[机身升级、充电与换卡](docs/GUIDE.md#机身升级充电与换卡)。两款机身均支持[沉浸取景和半按快门](docs/GUIDE.md#沉浸取景与半按快门)。输入 `/minemories` 打开摄影中心，或手持相机执行 `/minemories camera`。使用三脚架无线合影，按需打印、放大，签名后放进可转赠的相册。参见[互通服指南与配方](docs/GUIDE.md#摄影中心)。

**[无框墙贴与放大查看](docs/GUIDE.md#无框墙贴与放大查看)**（开发版）：主手持单张照片，墙贴默认按真彩归档比例适配，`/minemories size` 查看推荐范围，`/minemories size auto` 恢复自动，`/minemories size max` 按比例放到最大（横幅 16∶9 为 16×9 格，方图为 16×16 格），`/minemories size 8 6` 指定可用墙面范围，潜行右键实墙左下角张贴，空手潜行右键取回。`/minemories view` 查看母图；摄影中心也有尺寸和分区放大菜单。新张贴且有真彩底库的作品支持同版模组按需取图，用世界内动态纹理替换低清预览；不需要配置外部图床。从 dev.71 升级请同步更新 Paper 和 Java 模组，CE 内容包无变化。

## 怎么选安装包

|使用场景|安装方式|可用能力|
|---|---|---|
|服务器|安装 CraftEngine 26.11、此分支的 Paper JAR 和 [CE 内容包](docs/GUIDE.md#craftengine)|数码相机、地图、服务端场景渲染、可选 Discord 发布|
|玩家希望拍下真实视角|按加载器选 **一个** Fabric、Forge 或 NeoForge 客户端 JAR 放入 `mods/`；Fabric 还需 Fabric API|预览、标题、本地 DNG 和 PNG、Instax 编辑器及可放大的实体相机照片|
|玩家不装模组|服务器保留 Paper 代拍，由 CraftEngine 分发合并后的资源包|用已加载的场景近似成像，不含客户端光影或编辑界面。经 Geyser 接入的 Bedrock 客户端需另行验证|

**历史预发布下载：[Review 1 · 预发布](https://github.com/GoldenCarrotMCS/Minemories/releases/tag/v2.2.0-review.1)**。服务端请配套安装同一版本的 Paper JAR 与 CraftEngine 内容包；本版尚未实机联调。

上游下载：[Hangar（Paper）](https://hangar.papermc.io/Becerritoo/Minemories) · [Modrinth](https://modrinth.com/project/minemories) · [GitHub Releases（含资源包和校验和）](https://github.com/Becerritoo/Minemories/releases)。下载前核对游戏版本、加载器及插件版本。

## 第一次拍照

1. 管理员首次启动后检查 `plugins/Minemories/config.yml`。可仅打印，也可配置 DiscordSRV 或备用 webhook。运行 `/minemories reload`，再用 `/minemories status` 查看状态。服务器托管的照片通过现有 Minecraft 连接传输，无需额外开放端口。
2. 在工作台合成相机即可拍摄。用器材面板充电、换卡，用金锭在铁砧维修。
3. 安装同版 Java 模组后，第一人称打开背屏，点击右上红色快门拍照。无模组时按住右键瞄准，松开右键代拍，潜行再松开可取消。
4. 1×1 Instax 照片可改名、交易、复制或装框。有放大源图的照片可在制图台拼成 2×2、3×3 或 4×4 壁画。同步更新 Paper 和 Java 模组后，有真彩归档的照片可自动加载高清相纸，主手持照片用 `/minemories view` 查看实际分辨率。详见[高清相纸与墙贴](docs/GUIDE.md#无框墙贴与放大查看)。

## 项目结构与维护

**第一次接手？** 先读 [工作规范](AGENTS.md) 和 [开发交接报告](docs/开发交接报告.md)。上面的 R 键拨盘和全帧长焦属于第五阶段开发分支；公开的 Review 1 请使用[对应版本说明](https://github.com/GoldenCarrotMCS/Minemories/blob/v2.2.0-review.1/docs/GUIDE.md)。

|要了解的部分|入口|
|---|---|
|成像算法、地图色板和协议|[common](common/)，客户端与 Paper 共用|
|Java 取景、回放、本地 RAW和上传|[client-common](client-common/) 共用源码；[Fabric](fabric/)、[Forge](forge/)、[NeoForge](neoforge/) 负责加载器适配|
|合成、物品身份、工作室、代拍和照片存储|[Paper 插件](paper/) · [拍摄时序](docs/ARCHITECTURE.md#从快门到地图)|
|物品外观、家具和打包|[CraftEngine 模板](craftengine/) · [资源包](resource-pack/) · [云端工作流](.github/workflows/)|

## 文档与构建

- [文档索引](docs/README.md) · [安装与配置](docs/GUIDE.md#安装与配置) · [配方与拍摄](docs/GUIDE.md#数码相机) · [命令和权限](docs/GUIDE.md#命令和权限)
- [项目架构与数据流](docs/ARCHITECTURE.md) · [二进制协议](docs/PROTOCOL.md) · [信任边界与备份](docs/SECURITY.md)
- [开发与贡献](CONTRIBUTING.md) · [版本策略](VERSIONING.md) · [中文更新日志](CHANGELOG.zh-CN.md)
- [P0–P3 审查报告](docs/AUDIT.md) · [本地化清单与验证记录](docs/LOCALIZATION.md)

本 Fork 仅通过 [GitHub Actions → CI](https://github.com/GoldenCarrotMCS/Minemories/actions/workflows/ci.yml) 云端构建，无需本地安装 JDK。推送到 `main` 或提交 PR 时自动运行，也可在该页面选择 **Run workflow** 手动构建。成功后在运行详情的 **Artifacts** 下载 `minemories-<提交 SHA>`，内含四个 JAR、CraftEngine 内容包和独立资源包 ZIP。详见[云端构建说明](CONTRIBUTING.md#云端构建)。

Minemories 由 **Becerritoo** 开发，采用 [MIT License](LICENSE)。
