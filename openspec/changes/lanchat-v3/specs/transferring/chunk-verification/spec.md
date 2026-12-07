# Transferring / Chunk Verification（分片校验）

- 上下文：`transferring`
- 聚合根：`Transfer`
- 保护的不变量：I8（前缀单调且等于连续已校验分片数）、I9（先落盘后记断点）、I10（完成充要条件）

## Requirement R6：接受分片

分片必须在其摘要匹配且已成功落盘后才计入「已校验」，并且只推进连续前缀。

### Scenario R6-S1 顺序收片推进前缀 [P0]

- Given 传输处于 `Receiving`，总分片 100，前缀为 0
- When 依次提交序号 0、1、2 的分片，摘要均匹配且落盘成功
- Then `verifiedPrefix = 3`
- And 每片发出 `ChunkVerified(transferId, index)`
- And 每片发出 `CheckpointSaved(transferId, prefix)`

### Scenario R6-S2 摘要不匹配时丢弃且前缀不动 [P0]

- Given 传输前缀为 2
- When 提交序号 2 的分片，但其摘要与声明不符
- Then 该分片不被计入
- And `verifiedPrefix` 仍为 2
- And 不发出 `ChunkVerified`

### Scenario R6-S3 重复分片幂等 [P0]

- Given 序号 5 的分片已校验
- When 再次提交序号 5 的同一分片
- Then 只返回确认，不重复写入
- And `verifiedPrefix` 不变
- And 不重复发出 `ChunkVerified`

### Scenario R6-S4 越界或非法分片被拒 [P1]

- Given 传输总分片为 100
- When 提交序号 100 或 -1 的分片
- Then 该命令被拒绝，传输状态不变

## Requirement R7：完成判定

传输只有在全部分片已校验且整文件摘要与提议一致时才允许进入 `Completed`。

### Scenario R7-S1 全部校验且整文件摘要一致则完成 [P0]

- Given 100 个分片全部已校验
- And 重组后整文件摘要与 `FILE_OFFER` 声明一致
- When 执行完成判定
- Then 状态变为 `Completed`
- And 发出 `TransferCompleted(transferId, fileName, digest)`

### Scenario R7-S2 缺一片不产生完成态 [P0]

- Given 100 个分片中 99 个已校验，缺序号 42
- When 执行完成判定
- Then 状态仍为 `Receiving`
- And 不产生 `TransferCompleted`

### Scenario R7-S3 整文件摘要不一致则中止 [P0]

- Given 全部分片已校验，但整文件摘要与声明不符
- When 执行完成判定
- Then 状态变为 `Aborted(cause = DigestMismatch)`
- And 发出 `TransferAborted(transferId, DigestMismatch)`
- And 不产生 `TransferCompleted`

## Requirement R8：缺片检测与补发

接收方必须在长时间没有新分片时识别缺口并请求补发，补发成功后前缀能越过缺口。

### Scenario R8-S1 超时无新片生成补发清单 [P1]

- Given 传输处于 `Receiving`，已收 60 片，缺 12、37、58
- And 连续 8 个心跳周期（约 4s）没有新分片
- When 执行缺口检测
- Then 发出 `GapDetected(transferId, missing = [12, 37, 58])`
- And 补发清单按序号升序排列

### Scenario R8-S2 补发后前缀越过缺口 [P0]

- Given 前缀为 12（缺 12）
- When 收到补发的 12、37、58
- Then `verifiedPrefix` 前进到 38（连续到 37 为止）
- And 发出 `ChunksResent` 后不再重复请求同一批分片

## 禁止项

- 不得把「已收到多少片」当作续传起点（必须用连续前缀）
- 不得在摘要校验通过之前写断点
- 不得在完成判定中读取文件系统（重组摘要由端口在提交时提供）
