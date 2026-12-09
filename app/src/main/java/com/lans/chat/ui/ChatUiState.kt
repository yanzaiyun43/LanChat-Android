package com.lans.chat.ui

import com.lans.chat.core.discovery.DiscoveryProtocol.DiscoveredRoom
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.PeerInfo
import com.lans.chat.core.transport.TransferProgress

/** 界面所处的三个阶段；[IDLE] 与另外两个各自对应一个整页。 */
enum class ChatMode { IDLE, HOSTING, JOINED }

const val DEFAULT_PORT = 9876

/** 成员条上的一位：界面只认这些字段，不碰领域对象。 */
data class MemberUi(
    val id: String,
    val name: String,
    val isHost: Boolean,
    val isSelf: Boolean,
)

/**
 * 界面唯一的数据来源。
 *
 * 刻意不含 `HostSession` / `Room` 之类：界面换布局时不该被领域模型牵制。
 */
data class ChatUiState(
    val mode: ChatMode = ChatMode.IDLE,
    val connected: Boolean = false,
    val localIp: String = "",
    val port: Int = DEFAULT_PORT,
    /** 加入时填的房主地址，会话页顶部显示。 */
    val hostAddress: String = "",
    val selfName: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val peers: List<PeerInfo> = emptyList(),
    /** 传输号 → 进度，文件卡片据此画进度条。 */
    val transfers: Map<String, TransferProgress> = emptyMap(),
    /** 消息号 → 确认收到的昵称集合，用于显示「已送达 N 人」。 */
    val receipts: Map<String, Set<String>> = emptyMap(),
    val notice: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
    val usingDefaultPassphrase: Boolean = false,
    val maxPeers: Int = 4,
    /** 断线后正在自动重连（界面显示进度条，输入栏禁用）。 */
    val reconnecting: Boolean = false,
    /** 正在扫描局域网。 */
    val scanning: Boolean = false,
    /** 扫到的可加入房间。 */
    val rooms: List<DiscoveredRoom> = emptyList(),
) {
    val inChat: Boolean get() = mode != ChatMode.IDLE

    /** 顶栏主标题：终端窗口式的抬头，只描述「现在是什么会话」。 */
    val headerTitle: String
        get() = when (mode) {
            ChatMode.IDLE -> "lanchat ~ connect"
            ChatMode.HOSTING -> "lanchat ~ host"
            ChatMode.JOINED -> "lanchat ~ join"
        }

    /** 顶栏副标题：这里只放「现在是什么状态」，不放操作。 */
    val subtitle: String
        get() = when (mode) {
            ChatMode.IDLE -> "同一 Wi-Fi 下直连，不经过服务器"
            ChatMode.HOSTING -> "$localIp:$port · ${peers.size + 1} peers"
            ChatMode.JOINED -> "host $hostAddress · ${if (connected) "connected" else "offline"}"
        }

    /**
     * 成员条：自己永远在第一位，房主带标记。
     *
     * 客户端不认识其他客户端（消息由房主转发），所以「已加入」时只能列出
     * 「我」和「房主」——这不是漏了谁，是协议本来的样子。
     */
    val members: List<MemberUi>
        get() {
            if (mode == ChatMode.IDLE) return emptyList()
            val list = mutableListOf(
                MemberUi(
                    id = "self",
                    name = selfName.ifBlank { "我" },
                    isHost = mode == ChatMode.HOSTING,
                    isSelf = true,
                )
            )
            if (mode == ChatMode.JOINED) {
                list += MemberUi(id = "host", name = "房主", isHost = true, isSelf = false)
            }
            peers.filter { it.name != selfName }
                .forEach { list += MemberUi(it.id.value.toString(), it.name, false, false) }
            return list
        }
}
