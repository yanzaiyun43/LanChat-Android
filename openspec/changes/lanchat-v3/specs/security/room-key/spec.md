# Security / Room Key（房间密钥）

- 上下文：`security`（共享内核）
- 类型：`RoomKey` 值对象
- 保护的不变量：I4（密钥在本房间内恒定）、口令不一致必须明确失败（G6）

## Requirement R15：口令派生与 AEAD 校验

同一口令与同一房间标识必须派生出同一密钥；不同口令必须解密失败，且失败原因不得泄漏密钥信息。

### Scenario R15-S1 确定性派生 [P0]

- Given 口令「1234」，房间标识固定为 16 字节 R
- When 两次派生密钥
- Then 两次得到的 `RoomKey` 相等
- And `RoomKey` 的字符串表示不包含任何密钥字节

### Scenario R15-S2 不同口令解密失败 [P0]

- Given 发送方用口令「1234」加密
- When 接收方用口令「4321」解密
- Then 解密抛出 `AuthenticationFailed`
- And 上层将其映射为 `Rejection(PassphraseMismatch)`
- And 不返回任何明文

### Scenario R15-S3 密文被篡改则解密失败 [P0]

- Given 一段合法密文
- When 翻转密文中任意一个字节后解密
- Then 解密失败
- And 不返回部分明文（AEAD 不留部分结果）

### Scenario R15-S4 空口令使用内置默认并可见 [P1]

- Given 用户未输入口令
- When 开启房间
- Then 使用内置默认口令派生密钥
- And 界面明确提示「未设口令，同网段任何设备可加入」

## 禁止项

- 不得把密钥字节暴露给任何上下文（只能作为不透明句柄使用）
- 不得使用 AES-CBC 之类的无认证模式
- 不得在日志、异常消息、`toString` 中出现口令与密钥
