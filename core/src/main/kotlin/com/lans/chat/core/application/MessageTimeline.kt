package com.lans.chat.core.application

import com.lans.chat.core.domain.Message
import com.lans.chat.core.domain.MessageId

/**
 * 时间线与消息号去重（I12 / R11-S2）。
 *
 * 去重集合是有界的：只保留最近 [capacity] 个消息号，避免长时间运行后无限增长。
 */
class MessageTimeline(private val capacity: Int = DEFAULT_CAPACITY) {

    private val seen = LinkedHashSet<MessageId>()
    private val messages = ArrayList<Message>()

    val size: Int get() = messages.size

    /** 返回 false 表示重复消息，未写入。 */
    fun append(message: Message): Boolean {
        if (!seen.add(message.id)) return false
        if (seen.size > capacity) {
            val eldest = seen.first()
            seen.remove(eldest)
        }
        messages += message
        return true
    }

    fun recent(limit: Int): List<Message> {
        if (limit <= 0) return emptyList()
        return messages.takeLast(limit)
    }

    fun contains(id: MessageId): Boolean = seen.contains(id)

    /** 按消息号回查（用于回执时反查原发送者）；当前容量上限有限，线性查找可接受。 */
    fun find(id: MessageId): Message? = messages.firstOrNull { it.id == id }

    companion object {
        const val DEFAULT_CAPACITY = 4096
    }
}
