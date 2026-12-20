# 更新日志

## [2.2.0-review.1.dev.14]

开发分支，未发布。将取景测光的读回生命周期抽为可测试的纯状态，明确只允许一次在途读回，退出取景后使旧回调失效，并在失败后保留退避重试。AF-S/AF-C 取景对焦也改用生产中的可测试焦点快照，覆盖首次合焦锁定和连续丢失回退。预览边界文档明确省略颗粒、暗角与 Optics.applyLensEffects，仍不是完整 GPU 后处理。

## [2.2.0-review.1.dev.13]

开发分支，未发布。取景器的 160×96 低频采样现在通过 PhotoProfile 复用曝光、白平衡、镜片和胶片曲线，在轻量路径中省略颗粒与暗角，HUD 冷暖提示直接由同一组白平衡增益导出。过期测光回调会被丢弃，读取失败会在短暂退避后重试。扩展了取景预览和 Paper 底库测试，覆盖 128、512、1024 三档缩略图、小源图不放大以及 manifest 的 SHA-256 修订。该路径仍是低频预览，不是完整 GPU 后处理，视觉效果仍需 Minecraft 26.3 实机验证。

## [2.2.0-review.1.dev.9]

开发分支，未发布。即使 GPU 深度缓冲释放本身失败，回调也会恢复读取状态并通知拍摄回退路径，避免单次资源异常悬挂后续拍摄。

## [2.2.0-review.1.dev.8]

开发分支，未发布。修正连续自动对焦在短暂射线未命中时保留上一有效距离，避免取景提示瞬间跳到无穷远。

[西班牙语原文及发布数据源](CHANGELOG.md) · [语义化版本](VERSIONING.md)。本页记录各版本当时的功能，不代表早期行为仍在当前版本沿用。

## [2.2.0-review.1.dev.7]

开发分支，未发布。修复 GPU 深度异步缓冲在提交失败时的释放和相机方向快照，并让深度选择测试直接覆盖生产重载。Phase 7 增加低频稳定的 AF-C、AF-S 合焦锁定、取景曝光与白平衡提示层，取景失败后可重新建立测光资源，照片查看器支持 1×/2×/4×/8× 局部检查。取景提示只存在于 HUD，不写入正式成片。

## [2.2.0-review.1.dev.6]

开发分支，未发布。Phase 6D 修正客户端 GPU 深度读取，直接复制 Minecraft 26.3 `RenderTarget` 的深度附件，明确拒绝未知格式和异常值，并保留同一快门时刻采集的稀疏射线作为回退。正式成片深度最多使用 480 像素宽的采样，以深度断层保护和前景优先重建替代最近邻放大。`Optics.focus` 预计算环形方向和六叶片权重，减少逐像素三角函数计算。没有宣称未经实机测量的 FPS 或画质提升。

## [2.2.0-review.1.dev.5]

开发分支，未发布。景深改用按输出分辨率归一化的弥散圈模型，增加多级环形采样、前景与背景的边缘保护，以及六叶片光圈核和适度高光能量保留。为非 35 mm 镜头加入轻微且确定性的畸变与离轴色差采样。没有引入 CUDA/OptiX，不改变协议，也没有在缺少实测数据时声称性能提升。

## [2.2.0-review.1.dev.4]

开发分支，未发布。增加可选的客户端深度路径，从同一次拍摄的 `RenderTarget` 获取深度，将深度缩减到 41×25 后异步回读，并使用同帧投影矩阵还原视空间距离。设备或格式不可用时保留稀疏射线采样，不逐帧同步回读完整 GPU 深度缓冲，也不在没有实测数据时声称性能提升。

## [2.2.0-review.1.dev.3]

开发分支，未发布。统一客户端稀疏深度与 Paper 渲染器的深度语义，均表示相机轴向的正距离。地形和实体遮挡比较使用同一语义，灯光位置从轴向深度还原为实际射线距离，天空和无效深度保留无穷远回退。增加最小光学断言。尚未实现 Phase 6B 的 GPU 深度路径。

## [2.2.0-review.1.dev.2]

开发分支，未发布。添加自定义宽高的无框照片墙贴、摄影中心尺寸菜单和展览台收录。Java 模组可全屏查看母图，无模组可在手中分区查看。Paper 按镜头视野筛选需要复制的区块快照。墙贴需同步更新 CE 内容包中的像素字体。

## [2.2.0-review.1.dev.1]

开发分支，未发布。Java 主手持机按 R 打开机背，第一人称举机按 R 调参；拨盘打开时松手不拍。机背和取景器共用场景预设。长焦改为全帧投影，Paper 以 496×448 采样并独立生成壁画母图，单张地图仍为 128×128。

## [2.2.0-review.1] - 2026-12-19

**Golden Carrot 金胡萝卜摄影社 · 首个公开预览版**。面向 Minecraft Java 26.3、Java 25，协议 6。尚未实机联调，不是稳定版。

- 生存合成相机、镜头、滤镜、胶卷和工作室器材；支持 24–200 mm 镜头选择、对焦、测光、白平衡和曝光控制。
- Java 模组提供全屏电子取景器、直方图、高光预警和数码暗房。Paper 工作室支持实体布光、闪光回电、连拍、长曝光、双重曝光和 HDR 模拟。
- 加入底片冲洗、相纸显影、作品档案、翻页相册与展览台。三脚架合影须先邀请好友并由对方同意，手持拍摄不受该过滤限制。
- 加强相机身份校验、曝光结算和壁画交付恢复。工作室及固定机位照片不自动发布到 Discord。

### 安装与反馈

1. 升级前停服，备份世界及插件目录，特别是 `cameras.db`、WAL 和 `security.yml`。服务端需要 **CraftEngine 26.11**、本版 Paper JAR 和同版 `craftengine` ZIP；将 ZIP 解压至 `plugins/CraftEngine/resources/`。独立 `resource-pack` ZIP 不能替代 CE 包。
2. Java 玩家按加载器选装 Fabric、Forge 或 NeoForge 中的一个同版 JAR。Geyser 玩家使用 CE 配套扩展和原版菜单；工作室使用服务端简化渲染，不是客户端光影截图。
3. 执行 `/ce reload all` 和 `/minemories status` 检查资源与服务。输入 `/minemories` 打开摄影中心，`/minemories studio` 进入工作室，`/minemories consent` 处理合影邀请。

[安装、配方与操作指南](https://github.com/GoldenCarrotMCS/Minemories/blob/v2.2.0-review.1/docs/GUIDE.md)

## [2.2.0-beta.1] - 2026-11-04

- Paper、Fabric、Forge 和 NeoForge 初步支持 Minecraft Java 26.3。
- 转用 Java 25、Gradle 9.6、Fabric Loom 1.17、Forge 66.1.5、NeoForge 26.3.0.101。
- 客户端适配新的界面、屏幕和 HUD 提取流程，改从 `GameRenderer` 管理的帧缓冲截图，望远镜遮罩接入新 `Hud`。
- Fabric 按 `serverbound` 与 `clientbound` 分向注册载荷。资源包格式更新为 97.1。
- 保持 Minemories 协议 6 和插件持久化格式不变。

## [2.1.0] - 2026-11-03

- 为 Minecraft 1.21.11 增加 Forge 61.2.4 和 NeoForge 21.11.48 客户端；三端共享截图、队列、Instax 编辑与协议。Fabric 迁至 Mojang 官方映射。
- 三端可选 `minemories:control` 通道，可连接无插件服务器并自动发现 Paper。修正 Forge 与 Paper/原版握手，增加分片发送后备调度。
- 三端集成资源与元数据，为 1.21.11 设置 `min_format` 和 `max_format`。增加授权、准备与传输中断诊断。
- 发布、CI、文档及产物覆盖全部三个加载器。

## [2.1.0-beta.2] - 2026-11-03

- 修复 Forge 与 Paper/原版的网络协商；加入后备发送机制，分片不再完全依赖 tick 事件。
- 三端集成资源和元数据；资源包增加 1.21.11 的最小、最大格式声明。
- 增加授权、图片准备与传输中断的客户端诊断。

## [2.1.0-beta.1] - 2026-11-01

- Minecraft 1.21.11 新增 Forge 61.2.4、NeoForge 21.11.48 客户端，三端共用捕获、队列、Instax 编辑和协议。Fabric 转至 Mojang 官方映射。
- 三端通过可选的 `minemories:control` 兼容无插件服务器并自动检测 Paper；同步扩展发布、CI、文档和构建产物。

## [2.0.1] - 2026-11-01

- Fabric 拍摄会话默认留出 15 分钟预览和编辑。`camera.capture-session-seconds` 可设为 60 秒至 2 小时；玩家断线时撤销待用会话。

## [2.0.0] - 2026-10-29

- Fabric 与 Paper 同步到协议 6；清理并限制标题长度后将其用作照片名称。
- Fabric 生成并量化无边框 512×512 母图，后台准备 256、384、512 三档正方形放大图。
- 恰好用 4、9、16 张纸分别放大为 2×2、3×3、4×4 连续壁画。拼块按行列编号，继承标题，没有原片装饰边框。
- 1×1 原片可加空地图登记独立副本，各自可放大，最后一张原片消耗后才清理共享源图。相同登记号的完全相同副本不产生额外放大次数。

## [1.0.0] - 2026-10-29

- 首次为 Minecraft 1.21.11 提供 Fabric 和 Paper。支持 F2、隐藏 HUD、预览、标题、可选坐标与本地副本。
- 上传票据绑定 Paper 会话。限制消息体、宽高、像素、并发、冷却与全服配额，校验并重新编码图片。通过 webhook 发布并禁用提及。可选集成 AuthMe、FastLogin、DiscordSRV，支持按频道 ID 使用机器人投递、持久 UUID 封禁和管理命令。
- 可合成相机及胶卷，在玩家间转交相册。SQLite 保存缩略图，Fabric 提供相册查看器；HMAC 身份与原子修订号用于识别过期副本。
- 相机初始耐久 64，可用金锭在铁砧维修，支持耐久、经验修补、快门声、闪光、正常及损坏模型与资源包。四张空地图参与合成 12 次曝光的胶卷。
- `AUTO` 在 Fabric 真实画面和无模组 Paper 透视渲染之间选择。代拍限距离、仅使用已加载区块，单任务队列处理，可自动发往 Discord。
- 持久 Instax 地图能在铁砧改名。由 Fabric 逐步缩放、抖动、映射到地图色板并传输 16 KiB 索引，减少 Paper 处理。单图采用线性颜色空间 Lanczos、适度锐化和双向抖动；照片区域 124×112，保留无模组的 128×128 像素地图方案。
- Fabric 可对照原图和精确预览，直接打开实时编辑器；提供柔和、均衡、锐利预设，双三次/Lanczos 滤镜及锐度、对比度、饱和度、抖动选项。本地保存设置，入队时固定参数。
- 持续瞄准使用原版望远镜姿势，第三人称可见；Fabric 左键快门，无缩放和遮罩，松开使用键也可拍摄，潜行取消。旧相机自动迁移至望远镜基础物品，保留身份和磨损。
- Fabric 与 Paper 使用协议 5。Fabric 生成 256×256 放大源图，制图台使用一张照片和四张纸生成四张地图，拼成 2×2 壁画，各块可独立按原版机制复制。

[2.1.0]: https://github.com/Becerritoo/Minemories/releases/tag/v2.1.0
[2.2.0-review.1]: https://github.com/GoldenCarrotMCS/Minemories/releases/tag/v2.2.0-review.1
[2.2.0-beta.1]: https://github.com/Becerritoo/Minemories/compare/v2.1.0...v2.2.0-beta.1
[2.0.1]: https://github.com/Becerritoo/Minemories/releases/tag/v2.0.1
[2.1.0-beta.2]: https://github.com/Becerritoo/Minemories/compare/v2.1.0-beta.1...v2.1.0-beta.2
[2.1.0-beta.1]: https://github.com/Becerritoo/Minemories/compare/v2.0.1...v2.1.0-beta.1
[2.0.0]: https://github.com/Becerritoo/Minemories/releases/tag/v2.0.0
[1.0.0]: https://github.com/Becerritoo/Minemories/releases/tag/v1.0.0



