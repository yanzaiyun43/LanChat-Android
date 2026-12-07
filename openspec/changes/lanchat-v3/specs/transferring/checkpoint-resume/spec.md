# Transferring / Checkpoint Resume（断点续传）

- 上下文：`transferring`
- 聚合根：`Transfer`
- 保护的不变量：I8（前缀单调）、I9（先落盘后记断点）

## Requirement R9：断点记录

断点必须在数据成功落盘之后才记录，且只能记录「连续已校验前缀」。

### Scenario R9-S1 落盘成功才记录断点 [P0]

- Given 传输前缀为 10
- When 提交序号 10 的分片，摘要匹配且落盘成功
- Then 断点被写为 11
- And 写入顺序为「数据 → 断点 → 计数」

### Scenario R9-S2 落盘失败时断点不动 [P0]

- Given 传输前缀为 10，断点存储被配置为写入失败
- When 提交序号 10 的分片，摘要匹配但落盘失败
- Then `verifiedPrefix` 仍为 10
- And 不发出 `CheckpointSaved`
- And 传输状态保持 `Receiving`（可重试同一分片）

### Scenario R9-S3 乱序收片不推进断点 [P0]

- Given 前缀为 0
- When 只收到序号 5、6、7 的分片
- Then 断点为 0
- And 已校验位图记录 5、6、7

## Requirement R10：断点恢复

重新发起同一传输时，必须从断点继续，且断点不得超前于真实数据。

### Scenario R10-S1 从连续前缀续传 [P0]

- Given 同一 `transferId` 上次中断时断点为 42
- When 再次发起同一文件（同名同大小）
- Then 接收方回复 `FILE_ACCEPT(fromChunk = 42)`
- And 发送方从序号 42 开始发送
- And 不重复发送 0–41 的分片

### Scenario R10-S2 断点超前于数据时回退 [P1]

- Given 断点文件记录为 50，但数据文件实际只有 48 片的长度
- When 载入断点
- Then 恢复起点回退到 48（较少的一方）
- And 记一条「断点回退」日志

### Scenario R10-S3 无断点时从头开始 [P1]

- Given 不存在该 `transferId` 的断点文件
- When 发起传输
- Then 接收方回复 `FILE_ACCEPT(fromChunk = 0)`

## 禁止项

- 不得用「已收片数」代替连续前缀
- 不得在 `.part` 文件未落盘时就写 `.ckpt`
- 不得在恢复时信任断点大于数据文件的长度
