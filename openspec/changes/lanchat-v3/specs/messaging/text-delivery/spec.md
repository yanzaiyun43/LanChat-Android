# Messaging / Text Delivery（文本接收与投递）

- 上下文：`messaging`
- 聚合根：`Message`
- 保护的不变量：I11（正文不可变）、I12（消息号幂等）

## Requirement R11：接收文本消息

一条完整的 `TEXT` 帧必须产出一条不可变消息，并按到达顺序进入时间线。

### Scenario R11-S1 正常接收 [P0]

- Given 房间已加入，发送者显示名为「小红」，消息号为 `m1`
- When 收到 `TEXT(m1, "晚上一起吃饭")`
- Then 时间线追加一条消息，正文与原文一致
- And 发送者快照为 `(peerId, "小红")`
- And 发出 `MessageReceived(m1)` 与 `MessageAppended(m1)`

### Scenario R11-S2 重复消息不重复入时间线 [P0]

- Given 已接收到消息 `m1`
- When 再次收到 `TEXT(m1, 相同正文)`
- Then 时间线条目数不变
- And 不发出第二条 `MessageAppended`

### Scenario R11-S3 超长或空正文被拒 [P1]

- Given 消息正文为空，或长度超过 8000 字符
- When 处理该 `TEXT` 帧
- Then 不创建消息，记一条拒绝日志
- And 不产生 `MessageReceived`

## Requirement R12：投递状态的语义边界

投递状态只能表示「房主已接收」，不得暗示对方已读。

### Scenario R12-S1 房主接收后置为 HostReceived [P1]

- Given 客户端发出消息 `m2`，状态为 `Pending`
- When 房主回以该消息的确认
- Then 状态变为 `HostReceived`
- And 发出状态变更投影给界面

### Scenario R12-S2 不出现已读语义 [P1]

- Given 任意消息
- When 读取其 `DeliveryState`
- Then 取值只可能是 `Pending` / `HostReceived` / `Failed(reason)` 之一
- And 不存在 `Read` / `Seen` 之类的取值
- And 界面文案不得出现「已读」

## 禁止项

- 不得修改已入时间线的消息正文
- 不得在消息上下文里持有 `Peer` 对象（只允许 `PeerId` 与显示名快照）
- 不得依赖到达顺序之外的时间戳排序（时钟可能回拨）
