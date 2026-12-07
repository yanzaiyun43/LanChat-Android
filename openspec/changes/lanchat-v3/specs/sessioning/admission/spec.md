# Sessioning / Admission（准入）

- 上下文：`sessioning`
- 聚合根：`Room`
- 保护的不变量：I1（角色唯一且不可切换）、I2（关闭后不再准入）、I3（PeerId 唯一、人数上限）、I4（密钥本房间内恒定）

## Requirement R1：房主开启房间

房主必须能在没有活动房间时开启一个房间；已有活动房间时不得重复开启。

### Scenario R1-S1 开启房间成功 [P0]

- Given 当前没有活动房间，昵称为「小明」，口令为「1234」
- When 房主执行 `OpenRoom("小明", "1234")`
- Then 房间角色为 `Host`，状态为 `Hosting`
- And 房间密钥在本次房间生命周期内固定
- And 发出 `RoomOpened(roomId, nickname, port, protoVersion)`

### Scenario R1-S2 重复开房被拒 [P0]

- Given 已存在一个 `Hosting` 状态的房间
- When 再次执行 `OpenRoom`
- Then 命令被拒绝，原房间状态不变
- And 不产生任何 `RoomOpened` 事件

## Requirement R2：准入对端

房间必须只在满足全部准入条件时接受新对端，并分配唯一 `PeerId`。

### Scenario R2-S1 空房间接受第一个对端 [P0]

- Given 房间为 `Hosting`，名册为空
- When 收到握手的第 3 版 `HELLO`，昵称「小红」
- Then 名册新增一个 `PeerId`
- And 发出 `PeerAdmitted(roomId, peerId, nickname)`

### Scenario R2-S2 人数已满拒绝准入 [P0]

- Given 房间 `maxPeers = 4`，名册已有 4 人
- When 第 5 个对端握手
- Then 返回 `Rejection(RoomFull)`
- And 名册保持不变

### Scenario R2-S3 房间已关闭拒绝准入 [P1]

- Given 房间状态为 `Closed`
- When 任何对端握手
- Then 返回 `Rejection(RoomClosed)`
- And 不产生 `PeerAdmitted`

### Scenario R2-S4 协议版本不受支持时拒绝准入 [P0]

- Given 对端 `HELLO` 中声明的版本区间与房间版本区间无交集
- When 房主处理该 `HELLO`
- Then 返回 `Rejection(UnsupportedVersion)`
- And 不产生 `PeerAdmitted`

## Requirement R3：移除对端

房主必须能主动移除对端；对端离开后其 `PeerId` 必须释放回名册容量。

### Scenario R3-S1 房主踢出对端 [P1]

- Given 名册中有 `PeerId = 3`
- When 房主执行 `RemovePeer(3, Kicked)`
- Then 名册中不再包含 3
- And 发出 `PeerKicked(peerId = 3, reason = Kicked)`
- And 该对端随后收到 `PeerClosed(cause = Kicked)`

### Scenario R3-S2 对端离开后名额释放 [P0]

- Given 房间 `maxPeers = 2`，名册已满
- When 其中一个对端执行 `LeaveRoom`
- Then 名册减少一人
- And 新对端可以再次通过准入（R2-S1）

## 禁止项

- 不得在准入判定里读取或修改 `Peer` 聚合的状态（那是 `liveness` 的职责）
- 不得为「谁被准入」另建一个会话对象；准入结果就是名册里的一条 `PeerId`
