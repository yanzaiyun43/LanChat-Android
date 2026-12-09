package com.lans.chat.core.transport

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 回执载荷的往返与畸形输入。 */
class ReceiptPayloadTest {

    @Test
    fun `往返保留消息号与昵称`() {
        val decoded = ReceiptPayload.decode(ReceiptPayload.encode(Receipt("m-一些中文-id", "小红")))
        requireNotNull(decoded)
        assertEquals("m-一些中文-id", decoded.messageId)
        assertEquals("小红", decoded.by)
    }

    @Test
    fun `昵称可以为空`() {
        val decoded = ReceiptPayload.decode(ReceiptPayload.encode(Receipt("m-1", "")))
        requireNotNull(decoded)
        assertEquals("", decoded.by)
    }

    @Test
    fun `畸形载荷返回 null`() {
        assertNull(ReceiptPayload.decode(ByteArray(0)))
        // 消息号长度为 0
        assertNull(ReceiptPayload.decode(byteArrayOf(0, 1, 65)))
        // 声明 2 字节消息号但只剩 1 字节
        assertNull(ReceiptPayload.decode(byteArrayOf(3, 65, 0)))
        // 尾部多出来的字节
        assertNull(ReceiptPayload.decode(ReceiptPayload.encode(Receipt("m", "x")) + byteArrayOf(9)))
    }

    @Test
    fun `消息号过长时拒绝编码`() {
        val long = "x".repeat(65)
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            ReceiptPayload.encode(Receipt(long, "y"))
        }
    }
}
