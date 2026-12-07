package com.lans.chat.core.domain

import com.lans.chat.core.application.MessageTimeline
import com.lans.chat.core.events
import com.lans.chat.core.rejection
import com.lans.chat.core.value
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 对应 specs/messaging/text-delivery/spec.md 的 R11–R12。 */
class MessageTest {

    private val sender = PeerId(3)
    private val senderName = Nickname("小红")

    private fun accept(text: String = "晚上一起吃饭", id: String = "m1"): Message =
        Message.accept(MessageId(id), sender, senderName, text, now = 100).value()

    // ---------- R11 接收 ----------

    @Test
    fun `R11-S1 正常接收并快照发送者`() {
        val outcome = Message.accept(MessageId("m1"), sender, senderName, "晚上一起吃饭", now = 100)
        val message = outcome.value()

        assertEquals("晚上一起吃饭", message.text)
        assertEquals(sender, message.senderId)
        assertEquals(senderName, message.senderName)
        assertEquals(100, message.receivedAt)
        assertEquals(DeliveryState.Pending, message.delivery)

        val event = assertIs<MessageAccepted>(outcome.events().single())
        assertEquals(MessageId("m1"), event.messageId)
    }

    @Test
    fun `R11-S2 重复消息不进入时间线`() {
        val timeline = MessageTimeline()
        val first = accept()
        val duplicate = accept()

        assertTrue(timeline.append(first))
        assertEquals(false, timeline.append(duplicate))
        assertEquals(1, timeline.size)
        assertEquals(1, timeline.recent(10).size)
    }

    @Test
    fun `R11-S3 空正文被拒`() {
        val outcome = Message.accept(MessageId("m2"), sender, senderName, "   ", now = 0)
        assertEquals(Rejection.MESSAGE_EMPTY, outcome.rejection())
    }

    @Test
    fun `R11-S3 超长正文被拒`() {
        val text = "啊".repeat(Message.MAX_TEXT_LENGTH + 1)
        val outcome = Message.accept(MessageId("m3"), sender, senderName, text, now = 0)
        assertEquals(Rejection.MESSAGE_TOO_LONG, outcome.rejection())
    }

    @Test
    fun `正文恰好等于上限时允许`() {
        val text = "啊".repeat(Message.MAX_TEXT_LENGTH)
        val message = Message.accept(MessageId("m4"), sender, senderName, text, now = 0).value()
        assertEquals(Message.MAX_TEXT_LENGTH, message.text.length)
    }

    @Test
    fun `时间线只保留最近的容量`() {
        val timeline = MessageTimeline(capacity = 2)
        repeat(3) { index ->
            val message = Message.accept(
                MessageId("m$index"), sender, senderName, "第 $index 条", now = index.toLong(),
            ).value()
            timeline.append(message)
        }

        assertEquals(3, timeline.size)
        assertEquals("第 1 条", timeline.recent(2).first().text)
    }

    // ---------- R12 投递状态 ----------

    @Test
    fun `R12-S1 房主接收后置为 HostReceived`() {
        val message = accept()
        val outcome = message.markHostReceived(now = 200)

        assertEquals(DeliveryState.HostReceived, message.delivery)
        val event = assertIs<MessageHostReceived>(outcome.events().single())
        assertEquals(MessageId("m1"), event.messageId)
    }

    @Test
    fun `R12-S1 重复标记被拒`() {
        val message = accept()
        message.markHostReceived(0).value()

        assertEquals(Rejection.TRANSFER_ALREADY_FINISHED, message.markHostReceived(1).rejection())
    }

    @Test
    fun `R12-S2 投递状态只有三种_没有已读`() {
        val state: DeliveryState = DeliveryState.Pending

        // 若有人新增「已读」取值，下面这段 when 会因不穷尽而编译失败
        val label = when (state) {
            DeliveryState.Pending -> "pending"
            DeliveryState.HostReceived -> "host-received"
            is DeliveryState.Failed -> "failed:${state.reason}"
        }

        assertEquals("pending", label)
    }
}
