# Design：LanChat v3

## 1. 分层与模块映射

| 层 | 内容 | 模块 |
|---|---|---|
| 领域层 | 聚合（Room/Peer/Transfer/Message）、值对象、Specification、领域事件、领域服务（LivenessMonitor/ResendPlanner） | `:core` |
| 应用层 | 用例编排、`FrameRouter`、事件总线、事务边界（每聚合一个 actor） | `:core` |
| 端口（接口） | `FrameChannel`、`CheckpointStore`、`TimelineRepository`、`Clock`、`FileSink`、`RoomDirectory` | `:core` |
| 基础设施 | TCP 收发、文件读写、SQLite、UDP 扫描、通知、前台服务 | `:app` |
| 表现层 | Compose 界面、ViewModel 投影 | `:app` |

依赖方向：`app → core`，`core` 不依赖任何 Android API（纯 JVM，可用 JUnit 直接测）。

## 2. 上下文集成模式（落地）

| 集成点 | 模式 | 实现方式 |
|---|---|---|
| 界面 → 领域 | ACL | `ViewModel` 只订阅集成事件，映射为不可变 `UiState`；不 import 任何领域包 |
| Messaging → Sessioning | Customer-Supplier | 消息上下文只依赖 `FrameChannel.send(StreamId.Text, ByteArray)` |
| Transferring → Sessioning | Customer-Supplier | 传输向 `FrameChannel` 申请专用流号，`StreamId.Transfer(id)` |
| Sessioning → Discovery | OHS | 会话发布 `RoomDescriptor`（只读快照），发现适配器轮询/订阅，不反向依赖 |
| 共享内核 → 全部 | Shared Kernel | `wire/` 与 `security/` 包，改动需 golden vectors 同步 |

## 3. 事务与一致性（Outbox / 幂等 / 单聚合事务）

### 3.1 单聚合事务

每个聚合根一个 actor（`Channel<Command>` + 单协程消费）：

| Actor | 命令 | 并发模型 |
|---|---|---|
| `RoomActor` | `OpenRoom/CloseRoom/JoinRoom/AdmitPeer/RemovePeer` | 单协程串行，命令不跨聚合 |
| `PeerActor`（每对端一个） | `RegisterInbound/ProbeLiveness/AllocateStream/Close` | 单协程串行，心跳不会碰 Room |
| `TransferActor`（每传输一个） | `Accept/SubmitChunk/PlanResend/Complete/Abort` | 单协程串行，分片按序处理 |
| `MessageActor` | `Accept` | 单协程串行，写入时间线 |

「1 事务 = 1 聚合」在实现上等于「1 条命令只在一个 actor 内完成」。

### 3.2 Outbox（内存版）

聚合处理命令时不直接发事件，而是把事件放进自己的 `pendingEvents`；命令返回后由 actor 循环提交到**单线程有序总线**：

1. 提交顺序 = 产生顺序（保证 `MessageReceived` 先于 `MessageAppended`）
2. 跨聚合订阅者异步执行，失败记入 `DeadLetter`（环形 64 条）并继续
3. 总线不持久化：进程被杀时事件丢失，恢复靠「启动时从仓储重建快照」，不重放事件

### 3.3 幂等

| 位置 | 幂等键 | 实现 |
|---|---|---|
| 文本 | `(roomId, messageId)` | `MessageActor` 内 `seenIds` 集合（上限 4096，LRU） |
| 分片 | `(transferId, chunkIndex)` | `Transfer.verifiedBits` 位图，已置位即只回 ACK |
| 文件提议 | `transferId` | 同 ID 且参数一致复用；参数不一致 `Rejection(Conflict)` |

### 3.4 跨聚合补偿

| 场景 | 补偿 |
|---|---|
| `PeerAdmitted` 后 Peer 创建失败 | `RoomActor.RemovePeer(ResourceExhausted)`，并向对端回 `Rejection(RoomFull)` |
| `PeerClosed` 后传输未终止 | 标记 `Zombie`，由 `ResendPlanner` 巡检时清理并记日志 |
| `TransferCompleted` 后历史写入失败 | 只影响历史展示，不回滚传输 |

## 4. 线协议 v3

### 4.1 帧信封（共享内核，18 字节定长头）

| 偏移 | 长度 | 字段 | 说明 |
|---|---|---|---|
| 0 | 2 | magic | `0x4C 0x43`（"LC"），用于重同步 |
| 2 | 1 | version | 当前 `3` |
| 3 | 1 | type | 见 4.2 |
| 4 | 1 | flags | bit0 置位表示 payload 为 AEAD 密文 |
| 5 | 1 | reserved | 必须为 0，非 0 视为格式错误 |
| 6 | 4 | streamId | 大端 |
| 10 | 4 | payloadLen | 大端，上限 1 MiB |
| 14 | 4 | crc32 | 对 `[2,14)` + payload 计算 |

- **重同步**：解析失败（magic 不符 / reserved 非 0 / 长度越界 / CRC 不符）时，丢弃 1 字节后重新扫描下一个 magic，不关闭连接。
- **半帧**：缓冲区数据不足时返回 `NeedMore`，不发任何事件。
- **未知 type**：跳过该帧（长度已知），记日志，不报错（向前兼容）。

### 4.2 帧类型

| 值 | 名称 | 归属上下文 | payload 语义（加密与否） |
|---|---|---|---|
| 0x01 | `HELLO` | sessioning | `版本下限(1B) + 版本上限(1B) + 房间标识(16B) + 昵称长度(1B) + 昵称(UTF-8)`，明文 |
| 0x02 | `WELCOME` | sessioning | `peerId(2B) + nickname(UTF)`，密文 |
| 0x03 | `REJECT` | sessioning | `code(1B) + 原因(UTF)`，明文 |
| 0x10 | `PING` | sessioning | 空 |
| 0x11 | `PONG` | sessioning | 空 |
| 0x20 | `TEXT` | messaging | `消息号长度(1B) + 消息号(UTF-8) + 昵称长度(1B) + 昵称(UTF-8) + 正文(UTF-8)`，密文 |
| 0x21 | `SYSTEM` | sessioning | 通知正文(UTF)，密文 |
| 0x30 | `FILE_OFFER` | transferring | `transferId(16B) + 文件名 + 字节数(8B) + 分片大小(4B) + 总分片(4B) + 整文件摘要(32B)`，密文 |
| 0x31 | `FILE_ACCEPT` | transferring | `transferId(16B) + 起始分片(4B)`，密文 |
| 0x32 | `FILE_CHUNK` | transferring | `transferId(16B) + 分片序号(4B) + 分片摘要(32B) + 数据`，密文 |
| 0x33 | `FILE_ACK` | transferring | `transferId(16B) + 分片序号(4B)`，密文 |
| 0x34 | `FILE_DONE` | transferring | `transferId(16B)`，密文 |
| 0x35 | `FILE_ABORT` | transferring | `transferId(16B) + 原因(1B)`，密文 |
| 0x40 | `BYE` | sessioning | 空 |

### 4.3 流号规划

| 范围 | 用途 |
|---|---|
| 0 | 控制流：`HELLO/WELCOME/REJECT/PING/PONG/BYE/SYSTEM` |
| 1 | 文本流：`TEXT` |
| 2–65535 | 传输流：每个 `Transfer` 独占一个流号，完成后回收但**不复用**（I7） |

文本与文件分属不同流，因此大文件传输不会排在文本前面——这是 G5 的结构性保证，不依赖调度策略。

### 4.4 加密

- 派生：`PBKDF2-HMAC-SHA256(口令, salt = roomId ‖ "lanchat-v3", 120000 次, 32 字节)`
- 加密：`AES-256-GCM`，每条消息随机 12 字节 nonce，`payload = nonce ‖ ciphertext ‖ tag`
- 口令为空 → 使用内置默认口令并**在界面明确提示「未设口令，任何同网段设备可加入」**
- 口令变更 = 关闭房间重开（ADR-06），不做 rekey

### 4.5 握手序列

```
Guest                          Host
  |-- HELLO(ver, roomId, name) -->|
  |                               |  校验版本 → 校验房间 → 尝试解密 WELCOME
  |<-- WELCOME(peerId, name) -----|  密文；密钥错则对端解密失败
  |<-- REJECT(code, reason) ------|  roomFull / roomClosed / badVersion
```

密钥错误不单独设「口令错误」帧：对端解不开 `WELCOME` 即可判定，统一映射为 `Rejection(PassphraseMismatch)` 提示。

## 5. 适配点（Generic，不写 Scenario）

| 适配点 | 责任 | 失败表现 |
|---|---|---|
| `TcpFrameChannel` | 收发、拆帧、背压（每对端队列 32 帧） | 队列满时只丢文件流并标需补发，文本优先 |
| `FsCheckpointStore` | 断点文件读写（`.part` + `.ckpt`） | 写失败向上返回，聚合不改前缀 |
| `SqliteTimeline` | 消息历史 | 读失败重试 1 次后降级为空时间线 |
| `UdpRoomDirectory` | 通告与扫描 | 失败只影响可发现性，手动输 IP 可用 |
| `ForegroundSessionService` | 前台服务与通知 | 被系统回收后重连恢复 |

## 6. 分层禁止项

- 领域层不得出现 `java.net.*`、`android.*`、`kotlinx.serialization` 之外的 IO 依赖
- 仓储接口不得出现 SQL、Cursor、DAO 字样
- 界面不得直接构造领域对象
- `wire/` 包变更必须同 PR 更新 golden vectors
