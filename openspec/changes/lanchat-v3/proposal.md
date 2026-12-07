# Proposal：LanChat v3 重写

## Why

现有实现把协议、连接、文件传输与界面压在一个 1229 行的 Activity 里。历史提交里已经出现过两次同类事故：`d024571` 因发送路径加密格式不一致导致流永久错位；转发的分片可能早于 `FILE_START` 到达，而接收端对无会话的分片直接丢弃且不补发，最终表现为「进度卡在 99%，文件永远缺一块」。

根因不是代码写得不干净，而是**职责没有边界**：准入（谁可以进来）与存活（这条连接还活着吗）混在同一组字段里；分片计数与数据落盘没有固定顺序；帧之间没有分界，一处错位就全盘失守。

## What

按三个限界上下文与两个共享内核切分，并一次性断代到 v3 协议：

| 能力 | 上下文 | 覆盖 |
|---|---|---|
| `admission` 准入 | sessioning | 开房、准入、移除 |
| `liveness` 存活 | sessioning | 心跳判定、流号分配 |
| `chunk-verification` 分片校验 | transferring | 收片、完成判定、补发 |
| `checkpoint-resume` 断点续传 | transferring | 断点记录、恢复 |
| `text-delivery` 文本接收 | messaging | 接收、幂等、时间线 |
| `frame-codec` 帧编解码 | wire-core | 分帧、重同步、版本 |
| `room-key` 房间密钥 | security | 口令派生、AEAD 校验 |

本轮只把 **Core 全量 Scenario 化**（sessioning、transferring、messaging 的 P0 全写），共享内核写最小充分集（frame-codec、room-key）。界面、发现、存储适配按 Generic 处理，不写 Scenario，只在 `design.md` 声明适配点。

## Impact

### 受影响的聚合

| 聚合 | 变化 |
|---|---|
| `Room` | 新建；承载角色、房间状态、准入名册（对应不变量 I1–I4） |
| `Peer` | 新建；承载对端状态机、心跳时间、流号（对应 I5–I7） |
| `Transfer` | 新建；承载分片表、连续前缀、摘要（对应 I8–I10） |
| `Message` | 新建；正文不可变、消息号幂等（对应 I11–I12） |

### 受影响的代码

- 移除：`app/src/main/java/com/lans/chat/` 下全部 Java 文件（保留在 git 标签 `v2.1`）
- 新增：`core/` 纯 JVM 模块（协议、领域、应用服务）；`app/` 改为 Compose 适配层
- 构建：Groovy → Kotlin DSL，引入 version catalog，双模块
- CI：新增 `./gradlew :core:test`，失败即不构建 APK

### 兼容性

v3 与 v2.x **不互通**（见非目标 N2）。v2.x 客户端首帧无法通过魔数与版本校验，服务端返回 `Rejection(UnsupportedVersion)`；界面提示「对方版本过旧，请升级到 v3」。

## Goals

| 目标 | 成功标准 | 对应不变量 |
|---|---|---|
| 帧损坏不致命 | 注入 1KB 垃圾字节后，仍能解出后续全部合法帧 | I5 区域外的 G1 |
| 缺片不出完成态 | 人为丢 1 片，`Completed` 事件出现次数 = 0 | I10 |
| 断点安全 | 乱序收片后重启，恢复起点 ≤ 连续前缀 | I8 |
| 失联可判定 | 3 个心跳周期内产出 `PeerTimedOut` | I6 |
| 传输不阻塞文本 | 20MB 传输期间文本 P95 延迟 < 200ms（真机验收，本轮只做单元级时序断言） | G5 |

## 术语校验

所有 Scenario 用词均取自 `docs/ddd/02-子域与上下文.md` 的词汇表。本轮新增并回写词汇表的词：

| 新词 | 原因 | 回写位置 |
|---|---|---|
| 连续已校验前缀 | 原表只有「断点 Checkpoint」，未区分「已收片数」 | 词汇表 `Checkpoint` 行已含此定义 |
| 拒绝 Rejection | 原表已有，用于握手失败 | 词汇表已含 |

无表外业务名词。

## 变更集可合流性

单一 Apply 单元：全部 Scenario 由 `core` 模块的测试与 `app` 的适配层共同满足，无需分阶段分批合并。

## 校验

| 检查项 | 结果 |
|---|---|
| 目录为 `specs/<context>/<capability>/spec.md` | ✅ 7 个能力，均为 2 层，无扁平 `specs/domain-model/` |
| Requirement 粒度 | ✅ 15 条，每条最多 5 个 Scenario（R13 为 5，其余 ≤4） |
| Scenario 纯净 | ✅ 无 SQL / HTTP / ORM / 缓存 / DAO 字样（脚本扫描） |
| P0 覆盖 | ✅ 32 个 P0，全部挂到 `tasks.md` 的验收引用 |
| 任务引用一致 | ✅ 无悬空引用，无未挂任务的场景 |
| 术语在词汇表 | ✅ 第 5 节已校验，无表外业务名词 |
| 跨聚合范式 | ✅ `design.md` 3.4 给出补偿表，Scenario 不跨聚合根 |
| 单次 Apply 可合流 | ✅ 见上节 |

