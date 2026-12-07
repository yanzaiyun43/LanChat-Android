# LanChat v3

局域网多人聊天 App（Android）。Kotlin + Compose，自研二进制协议，文本与文件都走端到端加密，不依赖任何服务器。

> v3 与 v2.x **不互通**（协议断代）。升级需卸载重装一次。

## 功能

- **多人聊天**：一台开房（房主），其他人填 IP 加入；房主负责转发
- **口令即房间**：双方填相同口令即可互通，不用记房间号；口令同时决定加密密钥
- **加密**：AES-256-GCM；密钥由 PBKDF2-HMAC-SHA256（12 万次 + 房间盐）派生
- **文件传输**：分片发送，每片自带 SHA-256，整文件另有摘要
- **断点续传**：中断后重发同一文件，从「连续已校验前缀」继续，不会写出中间有洞的文件
- **心跳保活**：3 个周期无入站即判离线；前台服务保活，锁屏不掉线

## 协议速览

18 字节帧头：`magic(2) | version(1) | type(1) | flags(1) | reserved(1) | streamId(4) | len(4) | crc32(4)`

- 帧头损坏只丢弃 1 字节并重新扫描魔数，不会让整条连接报废
- 文本与文件分属不同流（文本流 1，传输流 2 起），大文件不阻塞聊天
- 加密字段为 `nonce(12) ‖ ciphertext ‖ tag(16)`

| 类型 | 值 | 说明 |
|---|---|---|
| HELLO / WELCOME / REJECT | 0x01–0x03 | 握手（HELLO 明文，WELCOME 密文） |
| PING / PONG | 0x10 / 0x11 | 心跳 |
| TEXT / SYSTEM | 0x20 / 0x21 | 文本与系统通知（密文） |
| FILE_OFFER / ACCEPT / CHUNK / ACK / DONE / ABORT | 0x30–0x35 | 文件传输 |
| BYE | 0x40 | 离开 |

完整字段定义见 `openspec/changes/lanchat-v3/design.md`。

## 构建

要求：JDK 17、Gradle 9.9.3（wrapper 自带）、**Android SDK Platform 37.1**、Build Tools 37.0.0。

```bash
sdkmanager "platforms;android-37.1" "build-tools;37.0.0"

./gradlew :core:test      # 纯 JVM 测试，不需要 Android SDK
./gradlew assembleDebug   # 产出 app/build/outputs/apk/debug/app-debug.apk
```

> AGP 9 起 Kotlin 已内置，**不要**再加 `org.jetbrains.kotlin.android` 插件。
> `compileSdkMinor = 1` 是必需的：2026 年的 androidx 要求 SDK ≥ 37.1。

## 使用

1. 双方在同一 Wi-Fi 下
2. 房主填昵称与口令，点「开启房间」，界面顶部显示本机 IP（如 `192.168.1.5:9876`）
3. 其他人填昵称、相同口令、房主 IP，点「连接」
4. 发文字或点「文件」选文件；接收的文件在应用目录 `received/` 下

口令留空会使用内置口令，界面会红字提示「同网段任何设备都能加入」。

## 权限

| 权限 | 用途 |
|---|---|
| `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | 局域网通信与显示本机 IP |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` | 聊天期间保活 |
| `POST_NOTIFICATIONS` | 显示「正在聊天」通知（拒绝也能聊天） |

不需要任何存储权限：接收目录是应用私有目录，发送用系统文件选择器。

## 模块

```
core/   纯 JVM：协议 / 领域 / 应用服务 / 会话 / 文件传输（94 个测试）
app/    Android：Compose 界面、ViewModel、前台服务、适配
docs/   领域建模与评审文档
openspec/ 变更集：需求、验收场景、实现任务
```

## 测试

```bash
./gradlew :core:test      # 94 个用例
```

包含 7 个真实 socket 的集成用例：双向文本、口令错误、房间满、心跳超时、完整文件传输、断点续传、断点超前回退。

## 已知限制

- **没有自动发现**：需要手动输入房主 IP（UDP 广播发现尚未实现）
- **与 v2.x 不互通**：版本不同会明确拒绝，不会静默乱码
- **投递语义只到「房主已接收」**：没有端到端回执，界面不显示「已读」
- **前台服务受系统限制**：Android 14+ 的 dataSync 类型有每日累计时长上限
- **未在真机验证**：代码与自动化测试通过，但尚未在两台手机上实测

## 文档

| 内容 | 位置 |
|---|---|
| 为什么这样分层 | `docs/ddd/01-范围与发现.md`、`02-子域与上下文.md` |
| 不变量与聚合 | `docs/ddd/03-聚合与交互.md` |
| 评审记录与评分 | `docs/ddd/04-评审与就绪.md` |
| 实现闸门自检 | `docs/ddd/05-实现闸门.md` |
| 从 v2 迁移 | `docs/MIGRATION-v3.md` |
| 验收场景 | `openspec/changes/lanchat-v3/specs/**/spec.md` |

## 许可证

MIT License，完整条款见 [LICENSE](LICENSE)。
