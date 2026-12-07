# Wire Core / Frame Codec（共享内核：分帧与重同步）

- 上下文：`wire-core`（共享内核）
- 类型：`FrameCodec`（无聚合，纯函数 + 内部缓冲）
- 保护的不变量：单帧损坏不得导致后续帧不可解析（G1）

## Requirement R13：分帧与重同步

编解码器必须能从任意字节流中解出合法帧，并在数据损坏后自行重新对齐，而不是让连接作废。

### Scenario R13-S1 完整帧往返 [P0]

- Given 一个 `TEXT` 帧，streamId = 1，payload 为 32 字节
- When 调用 `encode` 再 `decode`
- Then 解出的 type、streamId、payload 与原文一致
- And 头部固定为 18 字节，magic 为 `0x4C 0x43`，version 为 3

### Scenario R13-S2 半帧返回 NeedMore [P0]

- Given 缓冲区只有某个帧的前 10 字节
- When 调用 `decode`
- Then 返回 `NeedMore(requiredBytes)` 且不消费缓冲区
- And 缓冲区补齐后能解出该帧

### Scenario R13-S3 CRC 不符则丢弃该帧并继续 [P0]

- Given 缓冲区中第一帧的 payload 被篡改一字节
- When 调用 `decode`
- Then 返回 `Corrupt(offset)`，不产生任何业务事件
- And 从下一字节继续扫描，能解出后续合法帧

### Scenario R13-S4 垃圾字节后仍能重同步 [P0]

- Given 序列为「1KB 随机垃圾 + 一帧 `PING` + 一帧 `TEXT`」
- When 连续调用 `decode`
- Then 依次解出 `PING` 与 `TEXT` 两帧
- And 不抛出异常、不要求重建连接

### Scenario R13-S5 未知类型被跳过 [P1]

- Given 一帧的类型号为 0x7F（本版本未定义），长度合法
- When 调用 `decode`
- Then 按长度跳过该帧
- And 后续帧正常解出

## Requirement R14：魔数与版本

解码必须先验魔数，再验版本；两者失败都要给出可区分的拒绝原因。

### Scenario R14-S1 魔数不符 [P0]

- Given 输入以 `0x00 0x00` 开头
- When 调用 `decode`
- Then 返回 `Corrupt`，并向后扫描下一个 magic
- And 不会把该段当作帧处理

### Scenario R14-S2 版本不受支持 [P0]

- Given 首帧为合法魔数、version = 2
- When 服务端处理该帧
- Then 返回 `Rejection(UnsupportedVersion, 支持范围 = [3,3])`
- And 连接随后关闭，不进行任何业务处理

## 禁止项

- 不得在解码失败时抛出异常给上层（必须返回三态）
- 不得让解码依赖业务类型（未知类型按长度跳过）
- 不得在 `wire/` 变更时不更新 golden vectors
