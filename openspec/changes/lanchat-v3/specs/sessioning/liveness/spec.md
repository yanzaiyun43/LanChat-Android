# Sessioning / Liveness（存活判定与流号）

- 上下文：`sessioning`
- 聚合根：`Peer`
- 保护的不变量：I5（状态单向推进）、I6（3 周期判死）、I7（流号不复用）

## Requirement R4：心跳存活判定

对端的存活必须由「连续未收到任何入站帧」判定，而不是由 socket 超时兜底。

### Scenario R4-S1 三个周期无入站则判死 [P0]

- Given 对端处于 `Ready`，心跳周期为 500ms，最后入站时间记为 T0
- And 时钟推进到 T0 + 1500ms，期间无任何入站帧
- When 执行 `ProbeLiveness(now)`
- Then 对端状态变为 `Closed(cause = TimedOut)`
- And 发出 `PeerTimedOut(peerId, silentForMs = 1500)`
- And 发出 `PeerClosed(peerId, cause = TimedOut)`

### Scenario R4-S2 周期性入站使对端存活 [P0]

- Given 对端处于 `Ready`
- And 每 400ms 收到一个 `PING`，时钟推进 2000ms
- When 执行 `ProbeLiveness(now)`
- Then 对端状态仍为 `Ready`
- And 不产生 `PeerTimedOut`

### Scenario R4-S3 判死后释放其全部流号 [P1]

- Given 对端持有传输流号 2 与 3
- When 该对端被判定为 `TimedOut`
- Then 流号 2 与 3 标记为已回收
- And 后续新传输不会复用 2 与 3（I7）

### Scenario R4-S4 状态不可回退 [P1]

- Given 对端状态为 `Closed`
- When 收到该对端的迟到帧
- Then 状态不发生任何变化
- And 不产生 `PeerJoined`

## Requirement R5：流号分配

每条流必须在同一对端上唯一，且对端关闭前不得复用。

### Scenario R5-S1 并发申请同一对端的流号 [P0]

- Given 对端 `PeerId = 1`，已分配传输流 2
- When 同时发起两次传输
- Then 两次分配到不同流号（3 与 4）
- And 不会出现同一个流号被两条流使用

### Scenario R5-S2 文本流与控制流为保留号 [P0]

- Given 对端刚进入 `Ready`
- When 申请任意传输流号
- Then 分配结果不会等于 0（控制流）或 1（文本流）

## 禁止项

- 不得用墙钟计算静默时长；必须注入 `Clock`（单调）
- 不得在心跳路径上修改 `Room` 的名册（跨聚合要事件）
- 不得用布尔标志表示状态（`isAlive`、`isOnline` 均禁止）
