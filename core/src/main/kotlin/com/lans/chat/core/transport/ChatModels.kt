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
    val kind: MessageKind = MessageKind.TEXT,
    /** 仅 [MessageKind.FILE] 有值；`id` 与传输号一致，用来查进度。 */
    val file: FileRef? = null,
    /**
     * 墙上时钟（epoch 毫秒），界面显示「14:03」与历史落盘用它。
     *
     * 不能复用 [at]：那是单调时钟，只适合算间隔、算心跳超时，
     * 换算成具体时刻会得到假时间。0 表示未知（旧数据）。
     */
    val wallAt: Long = 0L,
)

enum class MessageKind {
    TEXT,
    FILE,

    /** 有人加入 / 离开 / 掉线这类事件，界面居中显示，不是气泡。 */
    SYSTEM,
}

/** 一条送达回执：谁确认收到了哪条消息。 */
data class Receipt(
    val messageId: String,
    val by: String,
)

/**
 * 回执载荷：`[idLen:1][id][nameLen:1][name]`。
 *
 * 带名字是为了群聊里能显示「已送达 N 人」，而不是只知道「有人收到了」。
 */
object ReceiptPayload {

    private const val MAX_ID_BYTES = 64
    private const val MAX_NAME_BYTES = 96

    fun encode(receipt: Receipt): ByteArray {
        val id = receipt.messageId.toByteArray(Charsets.UTF_8)
        val name = receipt.by.toByteArray(Charsets.UTF_8)
        require(id.size in 1..MAX_ID_BYTES) { "消息号长度非法" }
        require(name.size <= MAX_NAME_BYTES) { "昵称过长" }
        return ByteBuffer.allocate(2 + id.size + name.size).apply {
            put(id.size.toByte())
            put(id)
            put(name.size.toByte())
            put(name)
        }.array()
    }

    fun decode(payload: ByteArray): Receipt? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        if (buffer.remaining() < 1) return null
        val idLength = buffer.get().toInt() and 0xFF
        if (idLength == 0 || idLength > MAX_ID_BYTES || buffer.remaining() < idLength + 1) return null
        val id = ByteArray(idLength).also { buffer.get(it) }
        val nameLength = buffer.get().toInt() and 0xFF
        if (nameLength > MAX_NAME_BYTES || buffer.remaining() != nameLength) return null
        val name = ByteArray(nameLength).also { buffer.get(it) }
        Receipt(String(id, Charsets.UTF_8), String(name, Charsets.UTF_8))
    }.getOrNull()
}

/**
 * 消息里引用的一份文件。
 *
 * [path] 只有接收方在落盘完成后才有值；发送方发完就删了临时文件，不保留路径。
 */
data class FileRef(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val path: String? = null,
)

enum class TransferStatus { RUNNING, DONE, FAILED }

/**
 * 一次文件传输的进度，按传输号索引。
 *
 * 房主群发时同一传输号对应多个对端，[doneBytes] 是各对端已发字节之和，
 * 所以 [totalBytes] = 文件大小 × 对端数。
 */
data class TransferProgress(
    val id: String,
    val name: String,
    val totalBytes: Long,
    val doneBytes: Long,
    val incoming: Boolean,
    val status: TransferStatus = TransferStatus.RUNNING,
) {
    /** 0f..1f，用于进度条。 */
    val fraction: Float
        get() = when {
            totalBytes <= 0L -> 0f
            else -> (doneBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
        }
}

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
