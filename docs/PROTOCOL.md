# Minemories 二进制协议 6

**简体中文** | [English](PROTOCOL.en.md) | [Español](PROTOCOL.es.md) · [架构与时序](ARCHITECTURE.md)

插件消息通道为 `minemories:control`。以 `common` 中的 `Protocol` 为准，三个客户端加载器使用相同的业务消息。所有整数采用网络字节序（大端），`bool` 占 1 字节，`f32` 为单精度浮点。`string` 是 `i32` 字节数加 UTF-8 内容，单串最长 16 KiB；完整消息最多 32 KiB。字节数组中的每个地图像素是色板索引，不是 RGB 三元组。

## 1 · 申请上传票据（客户端 → Paper）

`encodeRequest` 用于普通截图。短格式不带拍摄令牌，默认请求发布到 Discord，是否接受取决于服务器配置。

```text
u8 protocolVersion = 6
u8 opcode = 1
i64 requestId
```

`encodeCameraRequest` 用于实体相机。`captureToken` 来自消息 6，`publishToDiscord` 区分服务器发布与只提交打印。两种形式都由 `decodeRequest` 读取。

```text
u8 protocolVersion = 6
u8 opcode = 1
i64 requestId
string captureToken
bool publishToDiscord
```

## 2 · 授权响应（Paper → 客户端）

`encodeResponse` / `decodeResponse`。用 `requestId` 对应请求。拒绝时消息在 `message` 后结束；允许时 `token` 是上传票据，不是拍摄令牌。过期时间为 Unix 纪元毫秒，宽高以像素计。

```text
u8 protocolVersion = 6
u8 opcode = 2
i64 requestId
bool accepted
string message

if accepted:
  string token
  i64 expiresAtEpochMillis
  i32 maxBytes
  i32 targetBytes
  i32 maxWidth
  i32 maxHeight
  f32 jpegQuality
  i32 cooldownSeconds
  i32 maxCaptionCharacters
  bool coordinatesAllowed
  string serverName
```

## 3 · 开始传输（客户端 → Paper）

`encodeUploadBegin` / `decodeUploadBegin`。此时 Paper 消费票据。`totalBytes` 仅表示 JPEG 字节数；`chunkCount` 按 JPEG 与壁画总长度向上取整。标题按 Unicode 码点限制。`includeCoordinates` 只表示是否请求显示位置，实际位置来自 Paper。

```text
u8 protocolVersion = 6
u8 opcode = 3
i64 requestId
string token
i32 totalBytes
i32 chunkCount
string caption
bool includeCoordinates
i32 instaxLength
u8 instaxPixels[instaxLength]
i32 muralBytes
```

普通截图的两个地图长度均为 0。当前客户端为实体相机附上 16,384 个 128×128 相纸索引，并声明无边框 512×512 母图为 262,144 字节。相纸就在起始包内，**不计入后续分片**。Paper 在授权、传输和处理阶段分别执行状态、额度、大小及像素检查。

## 4 · 数据分片（客户端 → Paper）

`encodeUploadChunk` / `decodeUploadChunk`。先拼接 JPEG 与壁画索引，再从索引 0 开始依次传输，每片最多 24 KiB。除尾片外均为整片，累计长度必须等于 `totalBytes + muralBytes`。

```text
u8 protocolVersion = 6
u8 opcode = 4
i64 requestId
i32 chunkIndex
i32 chunkLength
u8 data[chunkLength]
```

## 5 · 传输结果（Paper → 客户端）

`encodeUploadResult` / `decodeUploadResult`。`success` 与 `message` 是处理结果，不是独立的地图交付回执。

```text
u8 protocolVersion = 6
u8 opcode = 5
i64 requestId
bool success
string message
```

## 6 · 激活相机（Paper → 客户端）

协议 6 的字段布局不变。默认 `captureToken` 仍为 24 字节随机数的无填充 Base64URL；启用效果时使用 `lab1.<镜片枚举>.<半档EV>.<冷暖>.<颗粒>.<暗角0或1>.<原随机串>`。非默认镜头或曝光模式时，在原随机串前插入 `o1.<焦距>.<模式>.<光圈档>.<快门档>.<ISO档>.`，已有 `lab1` 解析器仍能读取前五项。使用负片时，在可选光学段之后、随机串之前插入 `f1.<DAYLIGHT|PORTRAIT|MONO>.`。无该段时按原即时相纸处理。非默认拍摄设置在可选胶片段之后、随机串之前追加 `s1.<OFF|MATRIX|CENTER|SPOT>.<色温K>.<AFC|AFS|MF>.<距离分米>.`。距离 0 表示无穷远，AF-C 按拍摄画面重新测距。缺省为关闭测光、5500 K、AF-C。胶卷身份与交付物只取自服务器扣片时的登记记录。实体相册使用容器交互，不占用旧相册操作码。客户端只将前缀用作暗房初值，不识别时按自然色处理，回传时不得剥离或改写。服务端按完整令牌查找会话，不信任客户端自报的拍摄参数，也不通过调色信息授权。旧客户端不会应用新效果。

`encodeCameraTrigger` / `decodeCameraTrigger`。客户端收到后启动预览。剩余耐久和曝光反映激活时状态；签发票据不扣曝光，正式结算发生在起始包通过检查、并发和冷却限制并复核主手之后。

```text
u8 protocolVersion = 6
u8 opcode = 6
string captureToken
i32 remainingDurability
i32 remainingExposures
```

## 7、8 · 旧版相册传输（保留）

下列简写省略共同的 `u8 protocolVersion` 头。当前 Paper 不再发送相册，地图就是照片载体；编解码器和 `AlbumReceiver` 仍保留。

```text
opcode 7: i64 transferId, i32 totalBytes, i32 chunkCount
opcode 8: i64 transferId, i32 chunkIndex, i32 chunkLength, u8 data[chunkLength]
```

## 9 · 请求快门（客户端 → Paper）

```text
u8 protocolVersion = 6
u8 opcode = 9
```

`encodeCameraShutter` / `decodeCameraShutter`。消息没有额外字段，Paper 按已有瞄准记录处理。成功的实体相机客户端链路通常依次为 **9 → 6 → 1 → 2 → 3 → 4（多次）→ 5**；松开使用键可由 Paper 事件直接触发，服务端代拍不走客户端图片上传。

上传不携带客户端声明的玩家 UUID、玩家名、世界名或坐标值。协议变更须同步检查 `ProtocolTest`、三种加载器和 Paper，遵循[版本策略](../VERSIONING.md)。

## 10 · 镜头取景范围（Paper → 客户端）

可选提示，三个无符号字节 `6, 10, mm`，mm 为 24、28、35、40、50、55、70、85、100、135 或 200。举机时发给监听控制通道的玩家，本版客户端按焦距调整完整渲染视场。旧客户端不识别的焦段可能回退至 35 mm。拍摄以消息 6 中的实际快门参数为准。此消息不授权拍摄，不用于识别基岩玩家。

## 11 · 电子取景器状态（Paper → 客户端）

举机时跟在消息 10 后发送。头部 `6, 11`，其后依次为 `string` 拍摄参数、三个 `int`（总余片、剩余耐久、最大耐久）。参数使用消息 6 的配置编码，但随机串位置固定为 `view`，无设置时整个字符串为 `view`。接收端检查参数往返一致性、数值范围和包尾；解析失败保留焦距提示。此包不含拍摄凭证，不创建会话、扣片或授权。离开取景时清除状态。

## 12–15 · 取景拨盘（协议 6 可选扩展）

以下均为完整字节序列，不允许尾随数据。旧的快门、状态与上传布局不变。客户端收到 11、13 后才提供取景调参。

- `6, 12, id, step` 客户端 → Paper。id 只接受 `Protocol.Dial` 的 16 个机背参数编号，step 为有符号的 −1 或 +1。必须正在编辑、主手举机、权限有效且相机身份和修订与举机时一致。服务端按背包和胶卷约束调整，成功后回传 11、13，不接受客户端构造的拍摄参数。
- `6, 13, scene, delay` Paper → 客户端。场景 0–5：自定义、自动、风景、人像、运动、夜景；定时 0、3 或 10 秒。
- `6, 14` 客户端 → Paper。请求打开机背，复用原有持机和权限检查。
- `6, 15, editing` 客户端 → Paper。1 打开、0 关闭本次举机拨盘。编辑时松手取消，不阻止显式快门 9。开关不刷新举机有效时间，也不扣片。

## 16 · 照片查看分片（Paper → 客户端）

`u8 6, u8 16, i32 mapId, u8 count, u8 index, byte[16384] pixels`。每包 16392 字节。`count` 只取 1（128×128 旧照）或 16（512×512 母图），按整图行优先的连续字节分片，不是制图台方形拼块。仅从服务端复核的主手单格照片读取，不接收客户端指定的地图编号。每个连接同一时刻只组装一张照片，从索引 0 起顺序接收；错序、编号或数量不符、长度或色板无效时丢弃，断线清空。不改变既有消息布局，旧模组可用摄影中心的分区放大。

## 17 / 18 · 按需墙照（协议 6 可选扩展，dev.16）

dev.73 扩展协议 6 的墙贴请求。原 36 字节请求不变。分块请求在其末尾追加一个字节，按 4×4 行优先编号 0–15，longEdge 固定 960。服务端复核可见性与访问权，从墙贴已授权的中心裁切取对应分区，沿用 18 号分片、单块 512 KiB 限额和实例修订检查。上传票据的相机字节上限可单独配置为 500–4096 KiB。

新贴墙 `TextDisplay` 的文字根样式 `insertion` 为 `minemories:wall/1/<墙贴UUID>/<作品UUID>/<宽>/<高>`，dev.72 起尺寸为 1–64 个四分之一格。标记格式和协议号保持不变。旧模组忽略任一边超过 16 个单位的标记，沿用实体文字预览。实体同步负责位置、朝向、缩放和跟踪生命周期。标记只用于发现与缓存，不是授权。旧墙贴无标记，旧模组不请求，消息 1–16 不变。

- 客户端 → Paper：`u8 6, u8 17, i64 requestId, UUID wall (2 × i64), i16 longEdge, i64 knownRevision`，共 36 字节。dev.29 以投影尺寸选 128、512、1024 或 1920，按长边 1920、短边 1080 封顶。保留旧版每格 512 像素的封顶档，旧服拒绝较高档时客户端回退。未缓存时修订填 0。权限、世界、追踪、朝向、视线、范围和作品一律由服务端判断，不接受指定资源路径或原片 ID。
- Paper → 客户端：`u8 6, u8 18, i64 requestId, i64 revision, i32 total, i32 offset, byte[] data`。修订取原片 SHA-256 前 64 位，零映射为 1。`total=0` 时不带图片，非零修订仅准复用本次请求的匹配缓存，零修订表示不可用。否则 `total` ≤ 512 KiB，按连续字节偏移开始于 0，片长为 `min(24576,total-offset)`。不拼接跨请求、错序或混合修订数据。客户端在解码前限制 JPEG 长短边及请求尺寸。

## 19 / 20 · 二维相机背屏（协议 6 可选扩展，dev.20）

- `REAR_CONTROL` 客户端 → Paper：`u8 6, u8 19, i32 session, u8 slot, u8 action`。快捷栏槽位 0–8。动作依次为 0 OPEN、1 CLOSE、2 STEP、3 SHOOT、4 REFRESH、5 PANEL。仅 STEP 后附完整的四字节消息 12（单步 ±1），总长 12，其余总长 8。
- `REAR_STATE` Paper → 客户端：`u8 6, u8 20, i32 session`，随后依次嵌入完整消息 13 和 11（含头）。固定 `view` 不是授权。客户端仅接受当前主手、3 秒内待打开的序号或当前背屏会话的确认。旧消息 10/11/13 不覆盖背屏。
- 序号只关联界面。Paper 按玩家绑定槽位、签名相机 ID 与修订，拒绝过期、换机、非当前主手、活动物品、容器或倒计时中的操作。打开和调参限频，OPEN/STEP/REFRESH 成功返回 20 并续期，空闲约 30 秒请求复核，保留 AF-S 锁距；客户端 58 秒未获确认收起，服务端有效期 60 秒。CLOSE 仅清匹配会话；PANEL 和 SHOOT 各消费会话，分别进入器材面板或原有快门流程，不受刚调参的限频影响。拍摄仍须通过胶卷、耐久、权限和原有授权流程。旧版举机协议不变。

### 21 · 背屏操作反馈（协议 6 可选扩展，dev.28）

dev.30 保持消息布局不变。第一人称主手相机的自动打开与普通使用键共用 OPEN。Paper 拒绝 OPEN 时按情况回复 UNAVAILABLE、EXPIRED 或 BUSY。匹配的拒绝或状态均可确认本次连接支持背屏。等待 OPEN 和确认支持后的第一人称主手相机忽略旧消息 10、11、13。换槽或中断时发送匹配的 CLOSE，迟到的回复不能打开界面。未确认支持时，通道缺失超过 20 个游戏刻或 OPEN 超过 3 秒未响应，才允许下一次独立按键使用旧取景。

Paper → 客户端，固定 7 字节。`u8 6, u8 21, i32 session, u8 hint`。提示枚举依次为 NO_LENS、NO_FILTER、OFFHAND、FIXED_ISO、BUSY、RESUME、READY、SHOOTING、SNEAK、UNAVAILABLE、EXPIRED。未知提示或不匹配的会话不生效。

OPEN 的首条状态后发送 READY。支持确认的客户端在 PANEL 后等待菜单替换背屏，在 SHOOT 后等待 SHOOTING 才释放 GUI。拒绝时保留背屏，4 秒超时收起且不自动重发。旧 Paper 不发送 READY，沿用发出请求后退出的流程。SHOOTING 先于倒计时或消息 6，仅表示请求获准，不替代拍摄令牌。器材面板明确选择返回时发送 RESUME，客户端仍须重新申请 OPEN。拨盘持续每 50 ms 恢复一档，客户端和 Paper 分别允许短时累积 5 档和 8 档，独立于打开限频。

### dev.21 背屏快门关联

dev.32 起，客户端在发出 SHOOT 前登记等待状态。若消息 6 先于 SHOOTING 到达，仅当前手持相机、等待中且未超时的匹配背屏可以据此关闭并采帧。后续 SHOOTING 不再重复处理。Paper 收到会话缺失、序号或槽位不匹配的 SHOOT 时向请求序号回复 EXPIRED，保留其他会话。消息格式未变。

消息 6、19、20 布局不变。Paper 在背屏发起的随机令牌末尾附加 `.rear` 与十进制 session，包含定时拍摄；客户端只有本次申请匹配时才启用本地画幅、选点和多帧。后缀不授予权限，消息 1 必须原样送回完整令牌，Paper 仍按原会话只授权一次。其他入口和无后缀的令牌按原窗口拍摄。仅授权相机允许竖向交换 JPEG 宽高限制，硬字节和总像素限制不变。

## 22 · 真彩相纸（协议 6 可选扩展，dev.31）

客户端 → Paper，固定 42 字节。`u8 6, u8 22, i64 requestId, i32 mapId, UUID frame (2 × i64), i32 palette, i64 knownRevision`。地图编号非负，全零 UUID 表示本人的主手或副手，否则为展示框实体。`palette` 为 128×128 地图色板字节的 `Arrays.hashCode`，仅检查显影和分区状态。Paper 核对权限、实际地图及登记记录，展示框另查同世界、跟踪、正面、视线和 32 格距离。每片复核权限和展示对象。

响应复用消息 18，修订包含原片修订和拼块位置。单张按 124∶112 居中裁切后加相纸边框，拼块只发数据库登记的区域，最大 1024×1024。没有归档、底图过小或色板不匹配时回退。旧服忽略消息 22，消息 16 的色板查看功能继续可用。

## 23 · 机身状态（协议 6 可选扩展，dev.46）

`BODY_STATE` 从 Paper 发往客户端，在打开背屏的消息 20 后发送。固定 10 字节，按大端序排列为 `u8 6, u8 23, i32 session, u8 model, u8 charge, u8 used, u8 enabled`。型号 0 为 MIRA 01（48 格电量、24 个卡位），1 为 MIRA 02（96 格电量、64 个卡位）。`used` 表示已用卡位，`enabled` 只接受 0 或 1。只更新当前主手对应的同一背屏会话。未收到时沿用原背屏，服务端独立校验每次曝光。

### dev.74 录像题名与放映复用

协议 6 保留 61 给 LOCAL_SAVE。客户端用 62 NAMES 声明支持片名。服务端在 READY 之前以传输编号回送 62，客户端才发送 63 UPLOAD_TITLE，使用对应传输编号。64 RENAME 使用成片编号，经过与命令相同的权限与限速检查。两种片名载荷均为 1–72 字节 UTF-8，最多 24 个 UTF-16 单元。服务端自行取得作者，客户端不提交作者或文件路径。支持片名的目录使用 65 NAMED_SHELF，每张 JPEG 后追加片名、作者两个 writeUTF 字段，旧端继续使用 59。五张 4700 字节封面与最大长度的片名署名仍能放入 24 KiB。

服务器按 UUID 保留 .mmv、.360 和 .720，另写 .mmv.name 保存题名与署名。上传时同步建立去重的 JPEG 引用表，每路最多暂存约 16 MiB，超出后改为首次播放时构建。服务端按最近使用顺序保留约 64 MiB 压缩帧和最多 100 张封面，过大副本正常读盘。每次加载核对各档文件标识、修改时间和大小。改名沿用原帧，删除时清理缓存。重启后按需重建。单场活动放映、上传与客户端解码的内存另计。

### dev.75 本地媒体缓存

继续使用消息 17、18 和相纸请求，未新增协议。模组先查当前世界的纹理，再异步查磁盘，最多等待约 150 ms 后按未命中请求。磁盘命中只提供 knownRevision，未收到相同请求编号、非零且匹配的修订回复时，禁止解码展示该磁盘副本。服务器返回新图时以新图为准。磁盘键按账号、服务器、资源、尺寸与分块位置隔离，相纸额外包含地图编号和色板摘要。本机媒体键包括路径、文件标识、大小、修改时间和输出档位。

缓存带版本、键摘要、长度约束和 CRC32C，读写异常沿用原路径。CRC32C 用于发现意外损坏，缓存文件并未加密。清理或修改容量后旧任务不能重新写入。服务器发送的放映帧不写入该目录。
