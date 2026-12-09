package com.lans.chat.core.storage

import com.lans.chat.core.domain.MessageId
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.FileRef
import com.lans.chat.core.transport.MessageKind
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 聊天记录落盘：一个房间一个文件，一行一条。
 *
 * 为什么是「管道符 + URL 编码」而不是 JSON：这样在纯 JVM 里就能测，
 * 不依赖 Android 的 `org.json` 空壳；而 URL 编码本来就会把 `|` 和换行转义掉，
 * 所以「消息里带换行会不会把一行拆坏」这种经典坑天然不存在。
 *
 * 每行首列是格式版本，将来改布局时老文件还能识别。
 */
class MessageStore(
    private val dir: File,
    private val maxLines: Int = 1000,
    private val keepLines: Int = 500,
) {

    private val fieldCount = 11

    fun fileFor(roomKey: String): File =
        File(dir, roomKey.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".log")

    /** 读取历史；坏行直接跳过，不会让整份记录打不开。 */
    fun load(roomKey: String): List<ChatMessage> {
        val file = fileFor(roomKey)
        if (!file.isFile) return emptyList()
        return runCatching {
            file.readLines()
                .mapNotNull { decode(it) }
                .takeLast(keepLines)
        }.getOrDefault(emptyList())
    }

    /** 追加新消息；超过上限就重写成最近的 [keepLines] 行。 */
    fun append(roomKey: String, messages: List<ChatMessage>) {
        if (messages.isEmpty()) return
        val file = fileFor(roomKey)
        runCatching {
            dir.mkdirs()
            file.appendText(buildString {
                messages.forEach { message ->
                    append(encode(message))
                    append('\n')
                }
            })
            trim(file)
        }
    }

    private fun trim(file: File) {
        val lines = file.readLines()
        if (lines.size <= maxLines) return
        file.writeText(lines.takeLast(keepLines).joinToString("\n", postfix = "\n"))
    }

    private fun encode(message: ChatMessage): String {
        val file = message.file
        return listOf(
            VERSION,
            enc(message.id.value),
            enc(message.sender),
            enc(message.text),
            if (message.mine) "1" else "0",
            message.kind.name,
            message.wallAt.toString(),
            enc(file?.id ?: NULL),
            enc(file?.name ?: NULL),
            (file?.sizeBytes ?: 0L).toString(),
            enc(file?.path ?: NULL),
        ).joinToString("|")
    }

    private fun decode(line: String): ChatMessage? = runCatching {
        if (line.isBlank()) return null
        val parts = line.split('|')
        if (parts.size != fieldCount) return null
        if (parts[0] != VERSION) return null

        val fileId = dec(parts[7])
        val file = if (fileId == NULL) {
            null
        } else {
            FileRef(
                id = fileId,
                name = dec(parts[8]),
                sizeBytes = parts[9].toLongOrNull() ?: 0L,
                path = dec(parts[10]).takeIf { it != NULL },
            )
        }

        ChatMessage(
            id = MessageId(dec(parts[1])),
            sender = dec(parts[2]),
            text = dec(parts[3]),
            at = 0L,
            mine = parts[4] == "1",
            kind = runCatching { MessageKind.valueOf(parts[5]) }.getOrDefault(MessageKind.TEXT),
            file = file,
            wallAt = parts[6].toLongOrNull() ?: 0L,
        )
    }.getOrNull()

    private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun dec(value: String): String = runCatching {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    }.getOrDefault(value)

    private companion object {
        const val VERSION = "1"

        /** 空值哨兵：URL 编码后不会出现裸的短横。 */
        const val NULL = "-"
    }
}
