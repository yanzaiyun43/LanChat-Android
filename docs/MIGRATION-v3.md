# v3 迁移与交接说明

> 分支：`refactor/kotlin-v3`（基线 `main` / 标签 `v2.1`）
> 状态：**核心域已落地并通过测试；传输、存储、界面三个适配层未接入**。详见 `docs/ddd/05-实现闸门.md`。

## 1. 环境要求

| 项 | 版本 | 说明 |
|---|---|---|
| JDK | 17 | AGP 9 要求 |
| Gradle | 9.9.3 | 已写在 wrapper 里，`./gradlew` 会自动下载 |
| Android SDK Platform | **37.1** | 2026 年的 androidx 要求 `coreSdk ≥ 37.1`，37.0 不够 |
| Build Tools | 37.0.0 | 一般由 AGP 自动解析 |
| AGP | 9.5.3 | 从 AGP 9 起 Kotlin 内置，**不要**再加 `org.jetbrains.kotlin.android` 插件 |

安装 SDK 组件：

```bash
sdkmanager "platforms;android-37.1" "build-tools;37.0.0"
```

## 2. 构建与测试

```bash
./gradlew :core:test          # 纯 JVM 测试，不需要 Android SDK
./gradlew assembleDebug       # 需要 SDK，产出 app/build/outputs/apk/debug/app-debug.apk
```

- `:core` 是纯 JVM 模块，测试可直接在命令行跑，不依赖模拟器。
- 本机验证时 GitHub / Google 直连不稳定，用了 `https://mirrors.cloud.tencent.com/gradle/` 与 `https://mirrors.cloud.tencent.com/AndroidSDK/` 下载 Gradle 与 SDK；仓库里的 `distributionUrl` 仍是官方地址，CI 与他人无影响。
- `local.properties`（`sdk.dir`）已被 gitignore，Android Studio 会自己生成。

## 3. 目录结构

```
app/                          Android 适配层 + Compose 外壳
  src/main/java/com/lans/chat/MainActivity.kt   目前只有骨架页
core/                         纯 JVM：协议 + 领域 + 应用
  src/main/kotlin/com/lans/chat/core/
    wire/                    帧编解码、类型号、流号（共享内核）
    security/                RoomKey、PBKDF2
    domain/                  Room / Peer / Transfer / Message / Specification / 事件
    application/             RoomRegistry、ChunkIngestService、MessageTimeline
  src/test/kotlin/           76 个测试
docs/ddd/                    阶段 1–9 的设计与评审文档
openspec/changes/lanchat-v3/ 变更集：proposal / design / specs / tasks
```

## 4. 与 v2 的差异

| 方面 | v2.1 | v3 |
|---|---|---|
| 语言 / 界面 | Java + XML 布局，单 Activity 1229 行 | Kotlin + Compose，按上下文分层 |
| 协议 | 裸 `type` 字节 + `writeUTF`，无帧边界 | 18 字节帧头 + CRC32 + 版本号 + `streamId` 多路复用 |
| 加密 | AES-256-CBC，无完整性校验；单轮 SHA-256 派生 | AES-256-GCM；PBKDF2-SHA256 12 万次 + 房间盐 |
| 断点续传 | 记录「已收片数」 | 记录「连续已校验前缀」，先落盘后记断点 |
| 心跳 | 墙钟 + socket 超时兜底 | 单调时钟，3 个周期判死（可注入测试） |
| 存储权限 | `MANAGE_EXTERNAL_STORAGE` + 硬编码 `/storage/emulated/0` | 已移除该权限；接收目录走应用私有目录，导出用 SAF |
| 版本号 | `git describe` 直接用，v2 分支上会报成 v2.x | 只接受 `3.x` 标签，否则回退 `3.0.0-dev` |
| 构建 | Groovy + 每次构建跑 `git` 命令，无 `.git` 就崩 | Kotlin DSL + version catalog，无 `.git` 也能构建 |

## 5. 已知的坑（都踩过了）

1. **AGP 9 禁止 `kotlin.android` 插件**：直接报 `Failed to apply plugin`，删掉即可，Kotlin 由 AGP 内置。
2. **`compileSdk = 37` 不够**：`androidx.core:1.19.0`、`compose.ui:1.13.1` 要求 37.1，必须加 `compileSdkMinor = 1` 并安装 `platforms;android-37.1`。
3. **PBKDF2 的 API 限制**：`SecretKeyFactory("PBKDF2WithHmacSHA256")` 在 Android 上要 API 26，本项目 minSdk 24，所以 `Pbkdf2` 是手写实现，并用标准向量测试。
4. **CRC 容易算错**：帧头的 CRC 字段夹在中间，用一个连续区间去算会把 CRC 自己算进去。`FrameCodec` 分两段更新，金标向量会立刻抓出这类错误。
5. **`git describe` 会撒谎**：在基于 v2.1 的分支上，它返回 `v2.1-6-g...`。版本号逻辑已加 3.x 前缀校验。
6. **本机直连 GitHub 不通**：`github.com:443` 在蜂窝网络下被中断，克隆走了镜像；**推送需要你在本地或代理环境执行**，我这边只做了本地提交。

## 6. 提交记录

| 提交 | 内容 |
|---|---|
| `222ff07` | 构建迁移到 AGP 9 + Kotlin DSL，拆出 `:core`，移除 v2 Java 源码 |
| `473b286` | 帧编解码、重同步、AES-GCM 密钥（23 个测试） |
| `f88056a` | 四个聚合与不变量、应用服务（76 个测试） |
| 本次 | 闸门文档、迁移文档、版本号修正 |

## 7. 还没做的事（按优先级）

1. **`TcpFrameChannel` + `FrameRouter`**：把 `Peer`/`Room` 接到真实 Socket 上。验收：本机两个 socket 互发 100 条文本。
2. **`FsCheckpointStore` + `FileSink`**：接上 `ChunkIngestService`。验收：20MB 文件中途中断再续传，最终 SHA-256 一致。
3. **Compose 界面**：连接面板、消息列表（`LazyColumn` + 稳定 key）、传输进度。验收：两台真机互发消息，锁屏 5 分钟不掉线。
4. `UdpRoomDirectory`（局域网发现）、`ForegroundSessionService`（前台服务）。

前 3 项完成才算「UI→应用→领域→存储」纵切打通。

## 8. 回滚

当前分支的改动只在 `refactor/kotlin-v3` 上，`main` 与 `v2.1` 未受任何影响：

```bash
git checkout main           # 回到 v2 实现
git checkout v2.1           # 回到已发布的 v2.1
git branch -D refactor/kotlin-v3   # 彻底丢弃本次重写
```

v2 的 Java 源码没有删除，只是从工作区移除，全部保留在 `v2.1` 标签里。

## 9. 设计依据

改动不是随手重构，每条关键决定都能追到文档：

| 想了解 | 看 |
|---|---|
| 为什么要拆成三个上下文 | `docs/ddd/02-子域与上下文.md`（含 8 条 ADR） |
| 12 条不变量的定义 | `docs/ddd/03-聚合与交互.md` |
| 当初评了多少分、修了哪些问题 | `docs/ddd/04-评审与就绪.md` |
| 代码是否真的落地 | `docs/ddd/05-实现闸门.md` |
| 协议字段与流号规划 | `openspec/changes/lanchat-v3/design.md` |
| 每条需求的验收场景 | `openspec/changes/lanchat-v3/specs/**/spec.md` |
