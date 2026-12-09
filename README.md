# LanChat v3

局域网多人聊天 App（Android）。Kotlin + Compose，自研二进制协议，文本与文件都走端到端加密，不依赖任何服务器。

> v3 与 v2.x **不互通**（协议断代）。升级需卸载重装一次。

## 功能

- **自动发现**：同一 Wi-Fi 下自动扫到同口令的房间，点一下就连（也可手动填 IP）
- **多人聊天**：一台开房（房主），其他人加入；房主负责转发
- **口令即房间**：双方填相同口令即可互通，不用记房间号；口令同时决定加密密钥
- **加密**：AES-256-GCM；密钥由 PBKDF2-HMAC-SHA256（12 万次 + 房间盐）派生
- **文件传输**：分片发送，每片自带 SHA-256，整文件另有摘要
- **断点续传**：中断后重发同一文件，从「连续已校验前缀」继续，不会写出中间有洞的文件
- **缺片补发**：链路丢片时接收方显式回传缺片清单，发送方只补那几片，不重发整个文件
- **送达回执**：对端收到即确认，发送方可看到「已送达 / 已送达 N 人」
- **断线重连**：连接断了自动退避重试（1/2/4/8/16 秒），最多 5 次
- **历史记录**：按房间保存在本地，重新进入会载入；气泡上方按时间分组
- **后台提醒**：应用在后台时收到消息会发一条汇总通知
- **心跳保活**：3 个周期无入站即判离线；前台服务 + Wi-Fi 高性能锁防休眠
- **动效**：整页进出、消息入场、页签滑块、胶囊增删统一用弹簧与三档时长，参数集中在 `app/.../ui/motion/Motion.kt`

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
| FILE_OFFER / ACCEPT / CHUNK / ACK / DONE / ABORT | 0x30–0x35 | 文件传输；ACK 兼作缺片反送 |
| RECEIPT | 0x50 | 送达回执，房主按时间线反查后转发 |
| BYE | 0x40 | 离开 |

局域网发现走单独的 UDP 9877：探测只用「口令派生出的房间标识」，
房主只应答匹配的探测，扫到的都是真能进的房间。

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

## 发布

推送 tag 即发布：`git tag v3.0.0 && git push origin v3.0.0`。

CI 会先跑 core 测试，再构建 `assembleRelease`、用正式密钥签名，并核对证书**不是** debug 证书后才挂到 GitHub Release。
签名材料放在仓库 secrets 里：`LANCHAT_KEYSTORE`（keystore 的 base64）、`LANCHAT_STORE_PASSWORD`、`LANCHAT_KEY_ALIAS`、`LANCHAT_KEY_PASSWORD`。
缺任何一项，CI 直接失败——宁可不发，也不发一个装不上的未签名包。

> 换签名密钥等于是换一个 App：Android 只允许同应用名用同一签名升级，
> 换了就必须卸载重装。密钥丢了同理。

## 使用

1. 双方在同一 Wi-Fi 下
2. 房主填昵称与口令，点「开启房间」，界面顶部显示本机 IP（如 `192.168.1.5:9876`）
3. 其他人填昵称、相同口令，点「扫描」挑一个房间，或手填房主 IP 后连接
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
core/   纯 JVM：协议 / 领域 / 应用服务 / 会话 / 文件传输 / 局域网发现 / 历史存储（118 个测试）
app/    Android：Compose 界面、ViewModel、前台服务、通知、适配
docs/   领域建模与评审文档
openspec/ 变更集：需求、验收场景、实现任务
```

## 测试

```bash
./gradlew :core:test      # 118 个用例
```

包含 12 个真实 socket / UDP 的集成用例：双向文本、口令错误、房间满、心跳超时、送达回执、断线重连、完整文件传输、断点续传、断点超前回退、进度回调、链路丢片后的补发、局域网发现应答。

## 已知限制

- **客户端之间互相不可见**：消息由房主转发，客户端只认识房主，不在同一房间也能看到彼此的前提不存在
- **与 v2.x 不互通**：版本不同会明确拒绝，不会静默乱码
- **回执的语义是「对端已收到」**，不是「已读」
- **前台服务受系统限制**：Android 14+ 的 dataSync 类型有每日累计时长上限
- **不申请存储权限**：收到的文件在应用私有目录，可用系统应用打开，但不自动进相册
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
