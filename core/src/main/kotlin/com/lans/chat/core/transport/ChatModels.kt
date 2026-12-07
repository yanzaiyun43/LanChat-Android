package com.lans.chat.core.transport

import com.lans.chat.core.domain.MessageId
import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.PeerId
import java.nio.ByteBuffer

/** 界面用的一条消息：显示名已经解析好，不携带领域对象。 */
data class ChatMessage(
    val id: MessageId,
    val sender: String,
    val text: String,
    val at: Long,
    val mine: Boolean,
)

/** 名册里的一位对端。 */
data class PeerInfo(
    val id: PeerId,
    val name: String,
)

/** 文件大小的可读形式，界面与系统消息共用。 */
fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024))
}

enum class SessionState {
    IDLE,
    CONNECTING,
    CONNECTED,
    CLOSED,
}

/** 会话建立失败的原因，界面据此给出可读提示。 */
class SessionFailed(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * `TEXT` 帧的载荷。
 *
 * 布局：`[idLen:1][id][nameLen:1][name][text...]`
 * 发送者名字必须进载荷：房主转发时对端看不到原始连接，只能靠载荷里的快照。
 * 注：design.md 原写「messageId 16 字节」，实现改为长度前缀，文档已同步修正。
 */
data class TextMessage(
    val id: MessageId,
    val senderName: Nickname,
    val text: String,
)

object TextPayload {

    private const val MAX_ID_BYTES = 64
    private const val MAX_NAME_BYTES = 96

    fun encode(message: TextMessage): ByteArray {
        val id = message.id.value.toByteArray(Charsets.UTF_8)
        val name = message.senderName.value.toByteArray(Charsets.UTF_8)
        val text = message.text.toByteArray(Charsets.UTF_8)
        require(id.size <= MAX_ID_BYTES) { "消息号过长" }
        require(name.size <= MAX_NAME_BYTES) { "昵称过长" }
        val buffer = ByteBuffer.allocate(1 + id.size + 1 + name.size + text.size)
        buffer.put(id.size.toByte())
        buffer.put(id)
        buffer.put(name.size.toByte())
        buffer.put(name)
        buffer.put(text)
        return buffer.array()
    }

    fun decode(payload: ByteArray): TextMessage? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val idLength = buffer.get().toInt() and 0xFF
        if (idLength == 0 || idLength > MAX_ID_BYTES) return null
        val id = ByteArray(idLength).also { buffer.get(it) }
        val nameLength = buffer.get().toInt() and 0xFF
        if (nameLength == 0 || nameLength > MAX_NAME_BYTES) return null
        val name = ByteArray(nameLength).also { buffer.get(it) }
        val text = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val senderName = Nickname.ofOrNull(String(name, Charsets.UTF_8)) ?: return null
        TextMessage(
            id = MessageId(String(id, Charsets.UTF_8)),
            senderName = senderName,
            text = String(text, Charsets.UTF_8),
        )
    }.getOrNull()
}
