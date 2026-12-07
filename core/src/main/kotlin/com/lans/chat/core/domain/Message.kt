package com.lans.chat.core.domain

sealed interface DeliveryState {
    data object Pending : DeliveryState

    /** 语义上界：房主已接收。**没有**「已读」（ADR-05）。 */
    data object HostReceived : DeliveryState

    data class Failed(val reason: String) : DeliveryState
}

/**
 * 消息聚合（BC3 消息）。
 *
 * 不变量：I11 正文与发送者快照一经接受不可修改；I12 相同消息号不产生第二条。
 * I12 的判重需要跨消息状态，由 [com.lans.chat.core.application.MessageTimeline] 保证。
 */
class Message private constructor(
    val id: MessageId,
    /**
     * 发送者编号。房主侧由连接直接得出；客户端侧消息由房主转发，并不知道其他对端的编号，
     * 所以允许为 null。展示一律用 [senderName] 快照。
     */
    val senderId: PeerId?,
    val senderName: Nickname,
    val text: String,
    val receivedAt: Long,
) {
    var delivery: DeliveryState = DeliveryState.Pending
        private set

    fun markHostReceived(now: Long): Outcome<Unit> {
        if (delivery == DeliveryState.HostReceived) return rejected(Rejection.TRANSFER_ALREADY_FINISHED)
        delivery = DeliveryState.HostReceived
        return ok(Unit, MessageHostReceived(id, now))
    }

    fun markFailed(reason: String) {
        delivery = DeliveryState.Failed(reason)
    }

    companion object {
        const val MAX_TEXT_LENGTH = 8000

        fun accept(
            id: MessageId,
            senderId: PeerId?,
            senderName: Nickname,
            text: String,
            now: Long,
        ): Outcome<Message> {
            if (text.isBlank()) return rejected(Rejection.MESSAGE_EMPTY)
            if (text.length > MAX_TEXT_LENGTH) return rejected(Rejection.MESSAGE_TOO_LONG)
            val message = Message(id, senderId, senderName, text, now)
            return ok(message, MessageAccepted(id, senderId, now))
        }
    }
}
