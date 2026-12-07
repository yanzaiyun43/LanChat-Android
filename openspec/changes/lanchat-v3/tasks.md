# Tasks：LanChat v3

> 顺序：Domain → Repository → AppService → API。每个任务都挂 Requirement / Scenario，验收即「对应测试通过」。

## 阶段 A：共享内核（wire-core / security）

| # | 任务 | 验收引用 |
|---|---|---|
| A1 | `FrameHeader` 值对象 + `FrameType` 枚举 + 魔数/版本常量 | R13-S1, R14-S1 |
| A2 | `FrameCodec.encode`（含 CRC32 计算、长度校验） | R13-S1 |
| A3 | `FrameCodec.decode`：`Frame / NeedMore / Corrupt` 三态，半帧缓冲；未知类型按长度跳过 | R13-S2, R13-S5 |
| A4 | 重同步：CRC 错或 reserved 非 0 时丢弃 1 字节并找下一个 magic | R13-S3, R13-S4 |
| A5 | 版本协商与 `Rejection(UnsupportedVersion)` | R14-S2 |
| A6 | `RoomKey` 值对象 + PBKDF2 派生 + AES-GCM 封装（不暴露密钥字节）；空口令降级提示 | R15-S1, R15-S2, R15-S3, R15-S4 |
| A7 | 16 组 golden vectors（编码字节序列固定断言） | R13-S1 |

## 阶段 B：会话上下文（sessioning）

| # | 任务 | 验收引用 |
|---|---|---|
| B1 | 值对象：`RoomId`、`PeerId`、`Nickname`、`RoomRole`、`RoomState`、`PeerState`、`StreamId` | R1-S1 |
| B2 | `Room` 聚合 + 工厂 `openAsHost/joinAsGuest`，内置 I1/I4 | R1-S1, R1-S2 |
| B3 | `CanAdmitPeer` Specification（房间态、名册、人数、版本、密钥） | R2-S1, R2-S2, R2-S3, R2-S4 |
| B4 | `Room.admit/remove`，名册为 `Set<PeerId>`，人数上限 `maxPeers`，离开后名额释放 | R2-S2, R3-S1, R3-S2 |
| B5 | `Peer` 聚合 + 状态机 `Handshaking→Ready→Closing→Closed`，禁止回退 | R4-S1, R4-S4, R5-S1 |
| B6 | `Clock` 端口（单调）+ `ProbeLiveness(now)`：3 周期判死 | R4-S1, R4-S2 |
| B7 | 流号分配器：控制流/文本流预留，传输流单调递增不复用 | R5-S1, R5-S2, R4-S3 |
| B8 | `RoomRepository` / `PeerRepository` 内存实现 | B2 全部 |
| B9 | `LivenessMonitor` 领域服务（周期驱动，不持有线程细节） | R4-S1 |

## 阶段 C：传输上下文（transferring）

| # | 任务 | 验收引用 |
|---|---|---|
| C1 | 值对象：`TransferId`、`ChunkIndex`、`ChunkSize`、`Digest`、`VerifiedPrefix`、`TransferState` | R6-S1 |
| C2 | `Transfer.propose`：切分、算整文件摘要、校验总分片数 | R6-S1 |
| C3 | `SubmitChunk`：摘要校验 → 落盘 → 记断点 → 推进前缀（严格顺序），乱序不推进 | R6-S1, R6-S2, R9-S1, R9-S3 |
| C4 | 位图 + 前缀推进（均摊 O(1)），重复分片幂等 | R6-S3, R6-S4 |
| C5 | `IsChunkAcceptable` / `IsTransferComplete` 两个 Specification | R6-S4, R7-S1, R7-S2 |
| C6 | 完成判定：全片 + 整文件摘要一致，否则 `Abort(DigestMismatch)` | R7-S1, R7-S3 |
| C7 | 缺片检测：8 周期无新片 → `GapDetected` → `planResend()` | R8-S1, R8-S2 |
| C8 | `CheckpointStore` 端口 + `.ckpt` 格式（仅存前缀），失败可返错 | R9-S1, R9-S2 |
| C9 | 恢复：从连续前缀续传；断点超前则回退；无断点从 0 开始 | R10-S1, R10-S2, R10-S3 |
| C10 | `TransferRepository` 内存实现 + `listUnfinished` | R10-S1 |

## 阶段 D：消息上下文（messaging）

| # | 任务 | 验收引用 |
|---|---|---|
| D1 | 值对象：`MessageId`、`Sender`、`DeliveryState` | R11-S1 |
| D2 | `Message.accept`：正文非空、长度上限、发送者快照 | R11-S1, R11-S3 |
| D3 | 幂等：`seenIds` LRU(4096)，重复不发第二条 | R11-S2 |
| D4 | `TimelineRepository` 端口 + 内存实现 | R11-S1 |
| D5 | 投递状态只到 `HostReceived`，禁止「已读」字样 | R12-S1, R12-S2 |

## 阶段 E：应用层与适配

| # | 任务 | 验收引用 |
|---|---|---|
| E1 | 事件总线（单线程有序）+ `DeadLetter` 环形 64 | R11-S2（顺序） |
| E2 | 各聚合 actor（命令串行化），保证单聚合事务 | 全部 R |
| E3 | `FrameRouter`（应用层）按 type/streamId 分发 | A5, B2 |
| E4 | `TcpFrameChannel`：收发、背压 32 帧、队满丢文件流保文本 | G5（时序断言） |
| E5 | `UdpRoomDirectory`：通告/扫描，失败可降级 | `RoomDescriptor` 契约 |
| E6 | `SqliteTimeline` | R11-S1 |
| E7 | `ForegroundSessionService` + 通知 | `RoomStateChanged` |

## 阶段 F：界面（Compose）

| # | 任务 | 验收引用 |
|---|---|---|
| F1 | `ChatViewModel` + `UiState`（消息、名册、传输进度） | R11-S1, R12 |
| F2 | 消息列表（`LazyColumn`，稳定 key） | R11-S1 |
| F3 | 连接面板（开房/加入/扫描/口令） | R1-S1, R2-S1 |
| F4 | 传输进度与断点提示（节流 200ms） | R8-S1, R9-S1 |
| F5 | 权限适配：应用私有目录为主，导出走 SAF | 非目标之外的存储改造 |

## 阶段 G：工程与交付

| # | 任务 | 验收引用 |
|---|---|---|
| G1 | Kotlin DSL + version catalog + `:app`/`:core` 双模块 | 构建通过 |
| G2 | `:core` 纯 JVM 测试（JUnit 5），不进 Android 依赖 | `:core:test` 全绿 |
| G3 | CI 增加 `:core:test`，失败不构建 APK | CI 绿 |
| G4 | 版本号改由 `git describe` + 属性回退（无 `.git` 也能构建） | 构建通过 |
| G5 | README / 迁移说明 / 协议文档更新 | 文档评审 |
| G6 | 移除 v2 Java 源码，保留 `v2.1` 标签备查 | 目录检查 |

## 依赖顺序

```
A → B → C → D → E → F → G
        ↘ E3 依赖 A、B
```

C 与 D 可并行（互不依赖，均只依赖 B 的 `FrameChannel`）。
