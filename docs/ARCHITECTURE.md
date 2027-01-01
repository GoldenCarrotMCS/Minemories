# Minemories 项目架构与开发导航

## dev.71 数码拍摄路径

兼容拍摄在后台按窗口实际尺寸执行 PhotoCrop。估算可用堆时预留 128 MiB，每像素按 48 字节计。原生裁切超过预算时，尝试以该画幅 HD 的 2 倍、5/3 倍、4/3 倍和原档边长输出，保留原有 HD 上限以内的像素。缩小按源像素覆盖面积加权。景深回退在原有 41×25 射线外，对选焦位置加采 9×9 条射线。

默认自然档先保存源 PNG，再在原生 RGBA 上逐行执行 NaturalFinish。其他成像参数通过 PhotoLab 在光学、曝光和滤镜之后调用相同算法。只在自然 AUTO 生成场景曲线，限制锐化幅度和局部亮度极值。该步骤不写回线性曝光数据。

以下历史阶段涉及的装卷、负片产出和暗房交互在 dev.70 停用。保留旧表、旧物品 ID 和协议枚举以读取旧档。新拍摄固定使用可调 ISO 的中性配置。`CameraStore.reserveDigital` 在同一事务校验机身修订号，登记快门和可选机身消耗，不操作旧卷。旧片取回沿用原子兑换，旧工作台转入照片打印。

`CaptureManager` 将原始帧和处理后的成片分别传到回放。`PhotoStorage` 从前者写入 Linear DNG，从后者写入 PNG。同名组共用后缀。仅保存本地写入成功后通过协议 6 的 `LOCAL_SAVE` 发送单次凭证。服务器校验持有者、相机和修订号后结算。打印和发布走原成片提交路径。两条路径均不传 DNG。

[开发交接报告](开发交接报告.md) · [文档索引](README.md) · [协议 6](PROTOCOL.md) · [配置与操作](GUIDE.md) · [审查记录](AUDIT.md)

本文对应 `2.2.0-review.1.dev.32`。**Paper 是实体物品和地图的权威端，三个客户端模组互为替代品。Paper 端依赖 CraftEngine 26.11：`craftengine/` 定义外观模板，`craftEnginePack` 将其与 `resource-pack/assets` 合并成 CE 内容包，由 CE 托管分发。** 无模组也能由 Paper 代拍；没有 Paper 时，模组仍可本地截图或向个人目的地发送。服务器不会运行三个加载器，模组也不需要直接访问 SQLite。

## 仓库与构建边界

```mermaid
flowchart TB
  subgraph Build[构建时]
    Common[common：协议 / 光学与胶片 / 色板 / 旧相册]
    Client[client-common：界面 / Mixin / 编码 / 队列]
    Common -->|项目依赖并嵌入| F[Fabric]
    Common -->|直接编译源码| G[Forge]
    Common -->|直接编译源码| N[NeoForge]
    Common -->|合入输出| P[Paper]
    Client -->|共享源码和测试| F
    Client -->|共享源码| G
    Client -->|共享源码| N
    R[resource-pack] -->|全部资源| G
    R -->|全部资源| N
    R -->|pack.mcmeta 与选定器材| F
    R --> Z[独立资源包 ZIP]
    R -->|assets| CE[CraftEngine 内容包 ZIP]
    T[craftengine：包描述 / 物品 / 家具] --> CE
  end
```

`settings.gradle` 只包含五个子项目。根 `build.gradle` 统一组名 `dev.becerritoo.minemories`、版本、Java 25 工具链、UTF-8 和 JUnit Platform。`client-common` **不是**第六个子项目，不存在 `:client-common:test`。Java 源码按 `src/main/java` 和 `src/test/java` 组织，资源在 `src/main/resources`，包名在组名之后追加 `common`、`client`、`paper` 或加载器名。

|路径|职责、依赖与产物|
|---|---|
|`common/`|纯 Java 库。`Optics`、`CaptureSettings`、`FilmStock`、`PhotoProfile` 共享成像规则；`Protocol` 定义协议常量、消息 record 与编解码；`MapPaletteCodec` 负责色板量化、校验和缩放；`AlbumArchive` 保留旧相册格式。|
|`client-common/`|依赖 Minecraft 客户端、Mixin、Gson、原生图像接口和 Java ImageIO。`client.mixin` 接入输入/绘制，`client.net` 管理载荷与队列，`client` 放配置、编辑器和图像处理。|
|`fabric/`|Fabric Loom 1.17.21、Loader 0.20.1、Fabric API 0.165.2+26.3。`fabric.mod.json` 声明客户端入口及 Mixin；`include` 嵌入 common。自带 `camera`、`camera_broken`、`film_roll` 三套资源，其余按 `processResources` 的匹配规则引入。|
|`forge/`|ForgeGradle `[7.0.17,8)`、Forge 66.1.5、eventbus-validator 7.0.6。`mods.toml` 声明环境，JAR 清单指定 Mixin 配置。|
|`neoforge/`|ModDevGradle 2.0.148、NeoForge 26.3.0.101，`neoforge.mods.toml` 声明依赖和 Mixin。|
|`paper/`|Paper API `26.3.build.240-stable` 为编译期依赖。CraftEngine Core/Bukkit 26.11 为 `compileOnly`，运行时由服务器安装。另用 Bukkit/Paper、JDBC、JDK HTTP 和图像库。可选集成通过反射接入。`sqlite-jdbc:3.49.1.0` 仅在测试运行时声明。|
|`craftengine/`|`pack.yml` 声明包，`configuration/items.yml` 和 `configuration/furniture.yml` 定义模板与家具。根构建脚本将这些文件放在 ZIP 的 `minemories/` 下，素材位于 `minemories/resourcepack/assets/`。独立资源 ZIP 没有这些注册配置。|
|`resource-pack/`|格式 97.1；相机、损坏相机、胶卷、四款滤镜、六支定焦镜头、一支变焦镜头、机背图标、三脚架、暗房、无线快门、底片、相册、棚灯、反光板、闪光灯和展览台的物品定义、模型和贴图。与 Fabric 内置资源同名。|
|`tools/`|`TextureResizer.java` 是独立的 32×32 最近邻纹理转换工具，不是构建步骤。|
|`gradle/`、`gradlew`、`gradle.properties`|Gradle 9.6.0 Wrapper、版本和缓存参数。构建脚本为 Groovy DSL，运行代码为 Java。|
|`.github/workflows/`|`ci.yml` 监听 main 推送、PR 和手动运行；`release.yml` 根据标签发布，Review 复用同 SHA 的成功主线 CI 产物。Modrinth、Hangar 发布工作流限定上游库，后者使用 Hangar 插件 0.1.4。|
|`docs/` 和根文档|安装、开发、协议、安全、审查、版本与贡献约定。`LICENSE` 为原作者 MIT 许可。|

`release` 是 CI 在运行器上执行的 Gradle 汇总任务，依赖四个 `jar`、`resourcePack` 和 `craftEnginePack`，不是网络发布。输出见 `build/release/`。JUnit Jupiter BOM 5.11.4 与 Platform Launcher 1.11.4 用于测试；验证流程见[贡献指南](../CONTRIBUTING.md#云端构建)。

## 运行时协作

### Phase 7 取景路径

`CameraAimController` 以 100 ms 为最低采样间隔维护取景距离。AF-C 比较原始射线与低通追踪距离，未命中时不显示合焦，连续五次未命中才丢弃旧追踪距离。AF-S 与 MF 的目标距离取自服务端，当前测距只用于判断中心是否仍在焦点上。服务器快门仍会重新校验 AF-C 射线或复用 AF-S 锁定值。`ViewfinderMeter` 只对 160×96 缩略帧低频采样，读回生命周期只允许一次在途请求，退出取景会使旧回调失效，失败后保留退避重试。直方图和斑马区域提示仍由 HUD 绘制。简洁模式也保留测光；相机状态变化时不用旧样本。

`GameRendererMixin` 在 `render3dHud` 入口分流，避免手部或 HUD 清掉场景深度。相机令牌只在这里提交一次原始颜色和按需深度回读，跳过取景后处理；普通干净 F2 仍在帧末截图。非快门帧先从原画测光，再由 `GpuViewfinder` 采样主颜色和深度，按当前反向透视投影将深度转换为轴向距离的倒数。`viewfinder.fsh` 按薄透镜弥散圈做双环 12 点预览，拒绝深度断层和焦平面另一侧样本；专业模式将屈光度、弥散圈和局部亮度梯度联合用于峰值对焦，不给清空深度描边。输出写入同尺寸可复用 RGBA8 目标，成功后只复制颜色。退出、重载和关闭释放缓冲；尺寸改变时重建。管线不可用时保留原画和测光，提示降级。预览不逐帧回读全屏深度。

```mermaid
flowchart LR
  subgraph Client[玩家端：任选一种加载器]
    Loader[Fabric / Forge / NeoForge] --> Adapter[ClientPlatform]
    Input[按键及渲染 Mixin] --> Capture[CaptureManager]
    Input --> Aim[CameraAimController / Viewfinder]
    Capture --> UI[PreviewScreen 和 Instax 编辑器]
    UI --> Local[PhotoStorage → 本地 PNG]
    UI --> Queue[NetworkBridge 队列]
    Aim <--> Queue
    Queue <--> Encoder[ImageEncoder / InstaxEncoder]
    Queue <--> Adapter
    Queue --> Personal[PersonalWebhookClient]
  end
  subgraph Server[Paper]
    Plugin[MinemoriesPlugin] --> Ticket[TicketService]
    Plugin --> Upload[MinecraftUploadService]
    Plugin --> Camera[CameraService]
    Events[交互、合成、铁砧、制图台] --> Camera
    CE[CraftEngine 模板与家具事件] --> Items[CameraItems / Studio]
    Items <--> Camera
    Camera <--> Panel[CameraPanel / 机背与拨盘]
    Plugin --> Cmd[MinemoriesCommand]
    Cmd --> Camera
    Camera --> Render[ServerCaptureService / ServerSceneRenderer]
    Upload --> San[ImageSanitizer]
    Render --> San
    Upload --> Delivery[DiscordDelivery]
    Render --> Delivery
    Upload --> Camera
    Render --> Camera
    Camera --> DB[(CameraStore / SQLite)]
    Camera --> Map[MapView / StaticPhotoMapRenderer]
  end
  Adapter <-->|minemories:control| Plugin
  Delivery --> Discord[Discord]
  Personal --> Discord
```

### 启动、配置与退出

1. `plugin.yml` 指向 `MinemoriesPlugin.onEnable`。首次保存默认配置，加载 `BanStore`，注册收发通道、玩家事件及 `/minemories` 执行器与补全器，并登记已有在线玩家。
2. `reloadAll` 通过 `Settings.load` 生成候选快照并检查设置，忙时或配置无效时保留现有服务。首次加载成功或接受重载后，`reloadServices` 构造 DiscordSRV、AuthMe 桥接对象并检查配置。选择 DiscordSRV 机器人、未安装时的 webhook，或不发布。首次配置校验失败时不建立上传服务。
3. `refreshCraftEngineItems` 在 `CraftEngineReloadEvent` 后读取器材模板；CE 先于本插件就绪时，启动后下一 tick 也会尝试加载。配置有效且 `camera.enabled` 时，`CameraService` 先读取 `ItemSecurity`，再打开 `CameraStore` 初始化表和兼容列，建立命名空间键、注册配方、恢复地图，为在线玩家发现配方并迁移旧物品。注册监听器后按设置创建代拍服务。
4. 加载器入口分别为 Fabric `MinemoriesClient.onInitializeClient`、Forge `ForgeMinemories → ForgeClient.initialize`、NeoForge `NeoForgeMinemories`。都调用共享 `MinemoriesClient.initialize` 注入 `ClientPlatform` 并加载 `ClientConfig`。Fabric 用 `canSend`，Forge 用可选 `minemories:transport` 通道的远端状态，NeoForge 用 `NetworkRegistry.hasChannel`；业务载荷均为 `ControlPayload`。NeoForge 注册字符串 `1` 不是 `Protocol.VERSION`。
5. 玩家退出：Paper 清在线标记、票据、接收中的传输、瞄准和编辑会话；代拍队列轮到该玩家时检查在线状态。客户端重置快门和上传队列。`reloadAll` 先检查候选配置并拒绝在忙时重载，空闲且配置有效时才停服务、清票据并重启；`onDisable` 还清在线集合并注销通道。关闭服务会清理队列、监听器和配方，但不能据此认定已派发的后台任务全部终止。

## 从快门到地图

```mermaid
sequenceDiagram
  participant U as 玩家
  participant C as 客户端模组
  participant P as Paper 主线程
  participant W as 后台任务
  participant D as SQLite
  U->>P: 合成、装卷
  alt Java 第一人称背屏
    U->>C: 拿起相机或按右键
    C->>P: 申请打开 19 OPEN
    P->>D: 核对相机修订号和剩余曝光
    P->>C: 背屏状态 20 和就绪提示 21
    C->>P: 点击快门 19 SHOOT
    P->>C: 确认快门 21 SHOOTING
  else 兼容取景
    U->>P: 按住使用键瞄准
    P->>D: 核对相机修订号和剩余曝光
    opt 支持取景拨盘的客户端
      P->>C: 焦段 10、相机状态 11、场景与定时 13
      C->>P: 打开拨盘 15，单步调参 12
      P->>C: 校验后回传 11、13
      Note over C,P: 编辑中松手只收起，显式快门仍可拍摄
    end
    U->>P: 有效快门（左键消息 9 或非编辑状态松手）
  end
  alt 客户端取景
    P->>C: 激活 6，附拍摄令牌
    C->>C: 截帧、预览、编辑、排队
    C->>P: 票据请求 1
    P->>P: 票据绑定会话，不扣曝光
    P->>C: 票据与图片限制 2
    C->>C: 异步编码 JPEG、相纸和壁画
    C->>P: 起始消息 3
    P->>D: 校验并发、冷却及相机后 reserveShot 结算
    C->>P: 顺序分片 4
    P->>W: 重组完成，检查图片并重编码
    opt 有效壁画且启用地图
      W->>D: 写入三种放大尺寸
    end
  else Paper 代拍
    P->>P: 代拍排队、检查、限流
    P->>D: reserveDirect 经 reserveShot 结算
    P->>W: 已加载区块和实体快照
    W->>W: 射线、布光和景深，按模式合成，再冲洗
    opt 启用地图交付
      W->>D: 从冲洗画面生成并保存三档壁画
    end
  end
  opt 请求发布且存在目的地
    W->>W: 调用 DiscordDelivery
  end
  W->>P: 提交完成回调
  opt 允许打印且满足交付条件
    alt 即时相纸
      P->>D: 保存 mapId、色板像素和作品档案
      P->>U: 交付地图
    else 负片胶卷
      P->>D: 登记底片与档案，冲洗时才关联原片 mapId
      P->>U: 交付实体底片
    end
  end
  opt 客户端上传
    P->>C: 上传结果 5
  end
```

图示是成功主线，未画出所有拒绝和超时分支。**拍摄令牌**用于在编辑后找回相机及修订号；**上传票据**用于授权一次传输；`requestId` 关联网络响应；`photoId` 关联照片、原片副本与拼块；`mapId` 标识游戏地图。它们不能互换。

- **物品事件**：合成时用登记后的相机或胶卷替换模板，禁止 Shift 批量合成。物品持久数据容器（PDC）存身份、状态、修订号和签名。`onInteract` 处理装卸、瞄准；`fireShutter` 和 `onStopUsing` 消费同一个瞄准记录，`matches` 要求相机和修订号一致且瞄准不超过 60 秒。铁砧预览与取出分开，经验修补另有事件。
- **客户端取景**：tick 开头 `CameraAimController` 识别带相机模型的望远镜；Mixin 去掉缩放和遮罩。`KeyboardMixin` 也能从普通截图进入。`CaptureManager` 临时隐藏 HUD，在相机世界帧或普通截图帧尾恢复 HUD 并提交读回，临时 PNG 转为 `PhotoData`。`DarkroomScreen` 通过 `PhotoLab` 生成缩略图与直方图，确认后异步从原 PNG 冲洗整幅照片，再交给 `PreviewScreen` 和已有队列。无调色时不重编码。
- **机背与成像**：`CameraPanel` 管理玩家会话拨盘；`CameraService` 在定时结束时复核相机，再从副手 CE ID 和拨盘取得 `PhotoProfile`。客户端与 `ServerSceneRenderer` 共用它执行线性曝光、冷暖调整、镜片色调、暗角和颗粒。代拍在相纸合成前处理，客户端在 Instax 裁切和 JPEG 压缩前处理。
- **编码与发送**：`NetworkBridge` 只处理一张活动照片，按数量及原 PNG 总量 64 MiB 管理队列。授权后组合服务器与个人限制，以 `CompletableFuture` 异步准备。`ImageEncoder` 尝试调低 JPEG 质量及缩小尺寸；独立的 `InstaxEncoder` 生成带边框地图及无边框母图，可复用预览像素。每次发送循环至多四片，另有 100 ms 后备调度；等待授权 12 秒、传输结果 45 秒。个人目的地直接走 HTTPS，实体相机即使只向个人发布也可能需 Paper 打印。普通 F2 不携带相机令牌。
- **Paper 收图**：`issueTicket` 检查状态、权限、封禁、登录及适用的发布条件。`MinecraftUploadService.begin` 消费票据并检查传输声明、标题、并发名额和共享限流器。主线程按序组装；后台 `ImageSanitizer` 先读尺寸再完整解码，转 RGB 后重编码。`DiscordDelivery` 负责投递，游戏内物品和玩家反馈在主线程处理。不能把传输成功等同于一定拿到地图。
- **无模组代拍**：`ServerCaptureService` 同时只运行一个请求。主线程按机位、镜头和采样距离，用 `ViewCone` 排除完全不可见的区块，再取已加载区块快照与实体数据；后台 `ServerSceneRenderer` 以 496×448 画面、射线和深度近似场景。Phase 6A 统一客户端 `FocusPlane` 与 Paper 的深度为相机轴向正距离，地形和实体遮挡比较也使用该距离；布光时再按当前像素射线方向还原实际空间点。天空和无效深度保持无穷远回退。客户端在 `render3dHud` 入口从主 `RenderTarget` 直接异步复制深度纹理，正式成片按输出画幅生成最多 480×比例的高质量平面，对有效中心使用邻域探针，重建时以最近网格为锚点排除异层样本，CPU 回退仍为 41×25，设备、格式或回读失败时回退 `FocusPlane`。冲洗后两次减半生成单张相纸；交付地图时从中央 448×448 区域生成 512×512 母图并复用三档存储，旧片无母图时仍从 112×112 区域放大。每张代拍新增约 464 KiB 色板数据，渲染和存储成本高于 Review 1。仅发布时生成 Discord 分享图。CE 家具事件打开 `Studio` 原版容器菜单，资源转换交给 CE 的 Geyser 扩展。

## 存储与恢复

|位置 / 表|内容与生命周期|
|---|---|
|`plugins/Minemories/config.yml`、`bans.yml`、`security.yml`|服务器设置、UUID 封禁、签名密钥；密钥和数据库要同批备份。|
|`cameras.db` → `cameras`、`rolls`、`camera_card`|相机型号、电量、磨损、快门次数、胶卷和装载顺序。旧机增列时默认 MIRA 01 和 48 格电量。MIRA C 使用 `model=MIRA_02`、`cinema=1` 储存，读取时还原为 MIRA_C。旧版维护机身后仍保留独立标志。开启机身消耗时，`reserveShot` 在胶卷、修订号与磨损的同一事务内扣电并写入曝光索引。换卡只清该机身的索引。|
|`prints`|按 mapId 存 128×128 色板索引、photoId、网格与行列位置。启动时 `restorePrints` 查找地图并安装静态渲染器。地图名称由物品元数据承载。|
|`pending_tiles`|壁画拼块的待交付 mapId、玩家与标题；背包确认后删除，重新登录时核对未确认的交付。|
|`photo_renders`|按 photoId 与网格边长存 512、384、256 三档正方形。复制原片会创建新 mapId；放大将所选图切成 128×128 拼块。消耗最后一张登记原片时删除共享放大图。|
|`negatives`|逐张登记 128×128 色板像素、摄影师、标题和类型。暗房冲洗在同一事务写入 `prints` 并删除负片；重复底片不能再次兑现。|
|`album_pages`|相册物品的 UUID、页位、唯一 mapId 和序列化照片物品。转赠相册不修改照片归属；遗失相册将无法通过菜单取回。数据库与玩家背包不具备跨存储原子性，必须配套备份。|
|`shot_info`|作品 UUID 关联作者、时间、环境、拍摄参数与原片地图编号，不存精确坐标。首次写入与底片或即时相纸同一事务；冲洗时绑定原片地图，加印按作品 UUID 读取。|
|`photos`|保留旧相册结构；当前曝光和打印路径没有调用 `finishPhoto` 保存 JPEG 缩略图。不要据此清空旧表。|
|客户端 `config/minemories.json`、`screenshots/minemories/`|本地设置与可选原始 PNG，文件名依据本地时区和拍摄时间生成。个人 webhook 明文存放在本地配置。|

SQL 事务仅覆盖相应数据库操作，不包括玩家背包、世界存档、网络投递。不同动作的失败边界见[审查清单](AUDIT.md)。

## 代码组织与接口

- **适配器**：`ClientPlatform` 隔离配置目录、`serverAvailable()` 和 `sendToServer(byte[])`。`AuthMeBridge`、`DiscordSrvBridge` 隔离外部反射调用。未提供独立稳定的第三方插件 SDK。
- **策略与组合**：`DiscordDelivery.send` / `description` 提供机器人与 webhook 两种实现；入口负责装配，拍摄路径按模式和能力分支，不是每个加载器各写一套编码器。
- **事件与状态**：Bukkit 监听器、加载器事件及 Mixin 驱动状态；客户端以锁保护队列并回到游戏线程处理完成回调。Paper 主线程操作世界与背包，后台处理 CPU 和网络工作。`CameraStore` 使用同步方法、短连接及显式事务，不能假设所有 I/O 都异步。
- **数据边界**：常用 `final` 类、包内可见服务、Java `record` 快照、`Optional` 和结果对象；多个像素数组使用防御性复制。修改协议时须同步更新编码、解码、测试和说明；修改物品状态时须考虑旧签名和存档。

### 光学、取景与工作室

- **背屏快门（dev.32）**　`RearShutterMixin` 在鼠标事件分发前仅处理当前背屏红色快门的左键按下，命中后消费该事件。普通界面点击和回车键共用 `RearScreen.pressShutter`。客户端在发送前登记请求，匹配的拍摄令牌先到时可释放等待中的背屏。服务端仍校验相机、胶卷和会话。
- **真彩相纸与墙贴（dev.31）**　`PhotoMapMixin` 和 `PhotoFrameMixin` 只替换当前帧地图的纹理引用。`PrintPalette` 以 100 ms 间隔采样，色板改变后等待 700 ms 再申请，保留显影和临时分区查看。`WallPhotos` 将手持、展示框与墙贴合并到一个传输队列，共用 64 MiB 纹理缓存。地图按编号缓存，展示实例单独获准。客户端按屏幕投影的 1.25 倍选择墙贴档位，真彩纹理使用线性采样。`PhotoAssetStore` 在后台复核清单，按授权区域解码。`PhotoResize` 逐级缩小上传图和展示图，地图与真彩相纸共用边框布局。地图数据和色板母图继续保留。
- **背屏入口（dev.30）**　`CameraUseMixin` 在原版 `startUseItem` 预测望远镜动作之前识别第一人称主手相机。`RearOpening` 合并自动打开和普通使用键，按住期间不重复发送。换槽、进入其他界面或切到器材时取消待处理请求。确认背屏能力后保留至断线，超时只提示重试。Paper 按槽位、相机 ID、修订和有效期拦截与背屏冲突的普通右键，避免建立松手快门。
- **成片方向与尺寸（dev.29）**　打开背屏优先 UHD，手动档位写入客户端配置。单张和多帧分别按每像素 32 和 56 字节外加 128 MiB 估算可用堆。首次 GPU 取景通过 4×4 离屏色块检查截图方向。自动模式另在首帧与最近一秒的未调色取景缩略图比对 192 个采样点，旋转后明显更匹配才转正。颜色及 GPU 深度在配准前同步校正，射线回退保留屏幕坐标。暗房手动旋转同时处理 PNG、线性底片、深度和选焦点。普通 F2 保留原截图路径。
- **4320p 单张（dev.27）**：`Shot` 单张允许 4 倍边长，沿用画幅投影。发出背屏快门请求前及创建目标前检查 RGBA8、D32 和增强透明所需 RGBA32F 的纹理边长限制，按每像素 32 字节另加 128 MiB 估算 Java 堆余量，不代表实测可用显存。`StripReadback` 持有同一张渲染完成的颜色纹理，一次只提交一段，GPU 回调仅标记就绪。渲染线程检查拍摄归属后逐行翻转复制，复用至多 16 MiB 的颜色回读缓冲，完成后交给后台编码。取消及资源重载释放未交付图片和缓冲。深度附件、颜色目标及最终图片仍为全尺寸；未分块重绘世界。
- **四帧光照包围（dev.26）**：首帧按原版渲染，`BracketLight` 从同一份 `LightmapRenderState` 计算三张 16×16 RGBA16F 贴图。以原版截断和亮度修正后的通道值 D、截断前超出 1 的部分 E（限 0–1）生成 D/2、(D+E)/2 和 min(1,2D)。仅在后三帧的世界绘制中替换 `GameRenderer.lightmap` 与 `levelLightmap` 的返回值，不覆盖原版纹理。世界颜色仍从 RGBA8 读回。`Exposure` 将配准后的对照码值暂存于累积器，逐像素排除缺失或响应矛盾的样本；扩展减对照超过 2 个码值时，将差值的两倍加回首帧通道再转线性值。末帧仅用于响应接近双倍且未恢复高光的暗通道。不能消除所有帧间运动，第三方着色器可能绕过原版光照贴图。
- **首帧配准（dev.22）**：仅 `STACK`、`BRACKET` 经 `PhotoTarget.recordProjection` 保存送往投影缓冲的矩阵、视图旋转及相机位置。后台 `FrameAlignment` 从首帧像素和重建轴距反查当前帧，天空按无穷远处理。越界或轴距差大于 max(4 cm, 3%) 时排除；任一 RGB 通道超出原值至光照档响应范围 16 级以上也排除。每张后续帧至少 50% 有效才合成。降噪逐像素计数，首帧深度用于成片。缺 GPU 深度时不使用稀疏射线替代配准。仅保留首帧与当前帧的配准数据，不缓存整段序列。
- **独立采集（dev.21）**：`PhotoTarget` 包围 `GameRenderer.renderLevel`，仅待采样帧把 `mainRenderTarget()` 导向 RGBA8+D32 目标，裁切投影与画幅一致，跳过 3D HUD；finally 恢复投影、光照和目标。`Shot` 固定本次画幅、点位和模式。`Exposure` 一次一个在途读回，工作线程按实际时间梯形积分或逐通道极大、线性均值、光照包围融合；保存原始合成值用于 `LinearNegative`。慢门、光轨与双曝沿用末帧景深。不能由云端构建推断实机渲染正确。
- **拍摄读回（dev.53）** Minecraft 26.3 的 OpenGL 编码器复用读取帧缓冲。`GlReadBufferMixin` 在深度读取完成、解绑之前恢复颜色附件，避免后续截图、测光和短片从禁用的颜色缓冲读取。`PhotoTarget.SensorTarget` 为独立目标分配负数的深度版本，供 Iris 1.12.3 在窗口和快门之间切换深度纹理。单张和短片仅提示 RGB 全零的情况，保留原始内容。
- **兼容拍摄（dev.52）** `PhotoCaptureMode` 识别 FCL、Pojav 环境变量和 MobileGlues 库名。背屏和快门两处限制为 HD 单张。`PhotoTarget` 沿用窗口渲染，`CaptureManager` 在 3D HUD 前使用原版截图读取颜色，回调未完成时不重复提交。需要景深时按裁切投影采集同帧稀疏射线，跳过 GPU 深度回读。后台 `PhotoCrop` 裁切到所选画幅，按实际尺寸校验方向与编码。既有取景器及录像仍依赖 GPU。
- **本地短片（dev.47）** `RearScreen` 管理录制按键与拍照画幅恢复。`GpuViewfinder` 在显示后处理前复用世界颜色、深度和曝光参数，向独立的 1920×1080 目标绘制中央 16∶9，关闭峰值。`ClipCapture` 按单调时钟限速，轮换两个异步读回缓冲。`ClipWriter` 用三个可复用的 RGBA 帧槽在后台转换行序、编码 JPEG，并按时间戳补缺。`MjpegAvi` 流式写入同目录临时文件，补齐索引和文件头后改名。无新增网络消息或服务端记录。
- **录制时序（dev.51）** `ClipTimeline` 在写入器和帧槽就绪后开始计时，准备超时为 10 秒。停止时冻结总帧数并立即恢复拍照参数。`ClipCapture` 在渲染帧末轮询未完成的读回，最多等 500 毫秒，重载或关游戏时直接收尾。直到上一次写入结束才允许新录制。
- **短片运镜（dev.49–50）** `TurnSmoother` 在灵敏度与焦距换算后按帧间隔平滑转向，俯仰角触顶时舍弃越界输入。`CameraPan` 在背屏实例中保存起止点和最多六个中间点。用单调时钟采样，双点沿用五次缓动，多点逐段展开水平角，按等时长用单调三次 Hermite 曲线分别插值方向与焦距。预览直接运行，录制先等待写入器可接收画面，跳过回到起点前的世界帧，随后与 `ClipCapture` 共用起始时间，按所选时长限制总帧数。两者都从现有渲染入口调用玩家转向，沿用原版朝向同步。
- **自动变焦** 只有 `LensSpec` 的四个变焦档记录焦距。连续焦距用于相机投影，GPU 取景与短片共用投影时的焦距计算弥散圈、暗角，背屏同步更新景深提示。录制结束清除临时焦距。服务端器材、照片令牌与文件元数据仍使用原有离散档位。
- **机身（dev.46）** 机身状态按数据库登记与修订号核对，物品说明仅用于展示。背屏开启后通过独立消息 23 补充机身状态。两款机身共用 `camera` 和 `camera_broken` 物品标识。第二代使用自定义模型数据的首个字符串 `mira_02` 选择模型。Fabric 从公共资源包导入选择器和新增模型，Forge、NeoForge 和 CraftEngine 复用公共资源。
- **二维背屏（dev.20）**：`CameraAimController` 观察第一人称主手槽和物品，收到匹配的 `REAR_STATE` 才打开非暂停的 `RearScreen`。`RearLayout` 统一 GUI 命中和 GPU 归一化视口；`GpuViewfinder` 的第五组 vec4 将整幅世界画面映射到中央 LCD 或全屏。背屏隐藏原 HUD 与手部，不新增每帧 CPU 读回。拖动调用玩家转向，松手同步最终朝向。Paper 的 `RearSession` 和普通使用物品的松手快门分离；复用 `CameraPanel` 的拨盘与 `CameraService` 的相机校验、锁焦和定时。拍摄时先退出界面，随后由原消息 6 触发原始世界帧采集。见[协议](PROTOCOL.md)。
- **器材限制（dev.19）**：`LensSpec` 按现有焦段标识镜头。`CameraPanel` 校验背包、限制手动距离与光圈循环；`Optics.dial` 在 A 档配平前和 S 档求解时应用光圈上限，M 档不自动改快门。`CameraService` 限制 AF-S 锁距和 AF-C 射线值，0 仍表示无穷远。`Optics.focus` 和 `GpuViewfinder` 限制焦平面而保留实际物距，过近时 HUD 不报合焦、着色器不描峰值。正式散焦用预计算的六、七或九边形采样环；畸变、色边和可选暗角系数按镜头取值。协议 6 不变，既有令牌仍按原光圈档解码；没有新增物品、配方或数据库字段。
- `Optics` 统一管理焦距、曝光档位和景深；`CaptureSettings` 负责测光、白平衡与焦点设置。Phase 6A 用 `Optics.viewDistance` 统一客户端稀疏射线和 Paper 射线深度，避免把沿射线距离与相机轴向距离混用；`Optics.focus` 对天空、无效深度和没有可用邻域保持回退。Phase 6B 的 `GpuDepthPlane` 从主 `RenderTarget` 异步提交深度纹理回读，不在渲染线程等待 CPU 图像处理；颜色截图与深度回读由同一个 `PendingCapture` 配对。Phase 6C 在 `Optics.focus` 里按薄透镜弥散圈决定散焦半径，使用多级环形采样、前后景深度保护和按镜头预计算的光圈权重；`applyLensEffects` 只对非 35 mm 镜头做确定性的离轴畸变与色差取样。Phase 6D 以同帧 GPU 深度快照为正式成片路径，拒绝未知格式和异常样本，允许全天空保持无穷远，并用边缘感知重建保护前景轮廓。预计算采样方向和光圈权重只减少重复数学运算，不改变输出分辨率或光学效果。`CameraMixin` 直接调整 24–200 mm 投影视场，`PhotoLab` 和测光不再按焦距二次裁切。消息 10、11 下发焦距和取景状态，12–15 支持机背快捷键与电子拨盘。`ViewfinderMeter` 在 GUI 合成前读回 160×96 缩略图，`FocusPlane` 仅在需要虚化的快门采集 41×25 深度，冲洗线程不读取世界。
- `CameraPanel` 不保管装备，参数点击直接调整会话设置；装卸、拍摄等菜单动作延后到下一 tick，并在 `panelAction` 复核相机身份与修订。`CameraService` 沿用胶卷签名和装卸事务，新增背包槽位、题赠和机位生命周期。`ServerCaptureService` 在出队扣片前再次验证合影机位，`ServerSceneRenderer` 按固定机位取景并允许摄影师入镜。`GroupInvitations` 仅保留在线的一次性邀请，主线程在固定机位采样时消费名单，并在复制玩家外观前过滤其他玩家。合影和工作室不调用 Discord 发送。
- `StudioMode` 定义每次快门的帧数和间隔。`ServerCaptureService` 在出队时按帧预占全服额度，串行交替执行主线程场景快照与后台渲染，跨帧只保留小幅画面。连拍每张重新检查相机修订和胶卷；合成模式首次曝光扣片，后续检查更新后的修订。场景光源是位置、方向、光束范围和强度的值快照，不在渲染线程读取家具。先布光、处理景深与合成，再冲洗、加边框和量化。
- `craftengine/configuration/items.yml` 和 `resource-pack/assets/minemories` 是新器材定义与美术源；沿用 CE/Geyser 转换，不生成第二套 Bedrock 包。CI 覆盖档位、令牌、视场投影、拨盘、深度虚化和 CE 资源一致性。菜单操作、跨端显示与实机效果不在云端测试范围。

### 照片查看和无框张贴

- `PhotoViewer` 从主手单格照片查询母图。消息 16 经共享 `NetworkBridge` 交给 `PhotoViewerScreen`，退出释放纹理；原版菜单则通过临时、按玩家隔离的 `MapRenderer` 查看 4×4 选区，超时、退出和停服时移除。
- `PhotoWall` 以 `WallSize` 保存 1–64 个四分之一格的宽高。dev.72 支持按原图比例最大化到 16×16 格内。整片墙共用一次附近实体查询，按相同朝向、支撑平面和矩形重叠判断占用。未指定手动尺寸时，读取最多 1025 字节的底库清单，按长边每格约 256–512 像素估算范围，优先减少裁切并尝试缩小到可用支撑面。缺少清单时默认 1×1 格。模组近看按投影申请纹理，长短边上限为 1920 和 1080 像素，仍接受旧版封顶档。墙贴不创建地图或展示框：一个持久 `TextDisplay` 持有序列化物品、张贴者及墙面坐标，继续引用原 `mapId`，不消耗数据库原片。主线程轮转检查已加载墙贴的支撑，缺区块时等待。展览台兼读旧展示框。墙贴首选母图，旧照片取地图中央；文字显示用资源包内的像素字体。

- **Paper 高清底库（Phase 8 增量）**：模组相机上传经 ImageSanitizer 清洗后，由 PhotoAssetStore 在插件数据目录建立稳定照片 ID 目录。原图和 128、512、1024 缩略图通过临时文件原子替换，manifest 保存 SHA-256 修订。目录在首次归档时创建。自 dev.48 起，开启实体交付的 Paper 代拍在后台将已冲洗的 496×448 无框画面直接编码归档。相纸与地图按 `PhotoResize.centerCrop` 向内取整，共用 `PhotoResize.instax` 边框。归档出错时提示高清副本未保存，仍继续正常的基础交付；再次写入时检查原片长度及各档缩略图是否存在且非空。小源图保持原尺寸，普通 F2 截图没有照片 ID，因此不会进入摄影底库。


- **取景与快门（dev.18）**：`DepthProjection` 从世界帧投影矩阵提取两个不可变系数，两种 NDC 范围均按 `1 / 轴距 = 原始深度 × scale + offset` 计算，清除值 0 单独映射到无穷远。`GpuDepthPlane` 不再逐探针构造向量。35 mm AUTO + AF-C、F11、F16 不提交深度回读，也不生成射线平面。AF-C 中心无有效样本按无穷远处理；预览与正式散焦均拒绝跨焦平面或相对屈光度差大于 18% 的邻点。
- **背景散景（dev.25）**：`Optics.focus` 对焦平面之后、采样半径向上取整为 4–24 px 的像素使用 `BackgroundBlur`，其余保留原采样路径。`Aperture` 共享六、七、九叶光圈的水平弦；背景反查源点以保持奇数叶片方向。逐行缓存线性 RGB 和有效计数的前缀和，排除合焦及更近像素、天空和无效深度。先按最大跨度检查 18% 屈光度约束，深度混杂时按 8 像素块、单像素细分。只按实际有效样本数归一化，不叠加旧环形高光权重。最多缓存 49 行，不降采样。实机开销待测。
- **前景覆盖（dev.24）**：`Optics.focus` 先保留原有同表面采样。焦平面前、弥散半径超过半像素的点与有效后层同时存在时，`ForegroundBlur` 按各源点半径及光圈多边形计算覆盖。每行用前缀和读取已散焦的后层，差分累积前景向后层分摊的线性颜色与覆盖率，随后按可见后层占比柔化前景内缘。普通图用 sRGB 查表转换，线性底片直接用原始码值；不改 alpha、天空及无效深度。仅暂存最多 49 行前景工作数据，不另建全尺寸颜色层。Java 和 Paper 共用，GPU 取景仍为双环近似。单层深度无法重建被完全遮住的表面。
- **多帧暗房（dev.23）**：`Exposure.Result` 将合成数组作为只读 `LinearRgb` 使用，线性 1.0 对应 65535（包围为 12288）。`PhotoLab` 在原始数据上测光，按快门深度、镜头畸变及色差的顺序处理副本。A 从原片、B 从光学处理结果分别在线性域缩小；调参复用 B 的线性缓存，确认则重跑全尺寸处理。`PhotoProfile` 在线性空间应用曝光及白平衡，包围按像素峰值共用 RGB 高光压缩系数，转 sRGB 后处理镜片、胶片、暗角和颗粒。中性回放和冲洗均不覆盖线性 PNG/DNG 的数据。JSON 的 `developed` 记录选定参数，不修改 `profile` 或快门令牌。
- **单帧暗房（dev.48）** `PhotoLab` 从原始 PNG 计算测光补偿，按原始尺寸依次应用景深、手持微动、畸变与离轴色差。A 保留原片缩略图，B 从光学处理后的画面逐级缩小并复用，调参只重算冲洗。确认后从原 PNG 重走相同顺序，不将 B 放大。缩略图与成片的采样密度、颗粒和色边不保证逐像素一致。

- **共享成像参数**：`PhotoProfile.exposureGain`、红蓝增益及 `Optics.blurScale` 供正式冲洗和 GPU 参数上传共用。GPU 在 sRGB 解码后施加线性曝光，重新编码后应用白平衡和镜片、胶片曲线。`developPreview` 只处理测光缩略帧。颗粒、暗角、畸变及色差留给正式成片。预览不是逐像素成片保证，视觉与耗时需实机验证。

- **无框动态墙照（dev.16）**：`PhotoWall` 用现有 `TextDisplay` 分发实例标记和变换。`WallTransfers` 仅响应当前可查看实例；每玩家一个请求、每 4 tick 一次、每 tick 最多一个 24 KiB 图片分片，全服最多 8 个在途请求、每 tick 最多 4 个图片分片。`PhotoAssetStore.wallImage` 在后台验证清单、原片摘要，按墙贴比例和长边限制裁切，不放大；发送前再次核对实体与权限。仅游戏内分发，不接外部图床。
- **客户端**：`WallDisplayMixin` 在 `TextDisplayRenderer.submitInner` 复用实体姿态。`WallPhotos` 根据视锥、朝向、投影尺寸选择档位，单请求后台解码，渲染帧注册动态纹理，提交四边形成功才取消该实例文字。实例授权最多 30 秒，同世界同作品、同尺寸同档位和修订复用，按 RGBA 基础像素估算限 64 MiB / 128 槽，并非实测显存。断线、切换世界或资源重载失效；无磁盘缓存。
