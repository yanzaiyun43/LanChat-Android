package com.lans.chat.core.security

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 对应 openspec/changes/lanchat-v3/specs/security/room-key/spec.md 的 R15。 */
class RoomKeyTest {

    private val roomId = ByteArray(16) { (it * 7).toByte() }

    /** 测试用低迭代次数：只验证算法路径，生产默认值另测。 */
    private fun key(passphrase: String, room: ByteArray = roomId) =
        RoomKey.derive(passphrase.toCharArray(), room, iterations = 1_000)

    @Test
    fun `R15-S1 同口令同房间派生结果一致`() {
        val a = key("1234")
        val b = key("1234")

        val sealed = a.seal("hello".toByteArray())
        assertContentEquals("hello".toByteArray(), b.open(sealed))
    }

    @Test
    fun `R15-S1 不同房间标识派生不同密钥`() {
        val a = key("1234", roomId)
        val b = key("1234", ByteArray(16) { (it * 7 + 1).toByte() })

        val sealed = a.seal("hello".toByteArray())
        assertThrows<AuthenticationFailed> { b.open(sealed) }
    }

    @Test
    fun `R15-S2 口令不一致时解密失败且不返回明文`() {
        val sender = key("1234")
        val receiver = key("4321")

        val sealed = sender.seal("机密内容".toByteArray())

        val error = assertThrows<AuthenticationFailed> { receiver.open(sealed) }
        assertTrue(error.message?.contains("认证失败") == true)
    }

    @Test
    fun `R15-S3 密文被篡改则解密失败`() {
        val key = key("1234")
        val sealed = key.seal("hello".toByteArray())

        // 翻掉最后一个字节（属于 GCM tag）
        val tampered = sealed.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex] + 1).toByte()

        assertThrows<AuthenticationFailed> { key.open(tampered) }
    }

    @Test
    fun `R15-S3 密文截断则解密失败`() {
        val key = key("1234")
        val sealed = key.seal("hello".toByteArray())

        assertThrows<AuthenticationFailed> { key.open(sealed.copyOf(sealed.size - 4)) }
        assertThrows<AuthenticationFailed> { key.open(ByteArray(8)) }
    }

    @Test
    fun `不同 nonce 使同一明文产生不同密文`() {
        val key = key("1234")
        val first = key.seal("same".toByteArray())
        val second = key.seal("same".toByteArray())

        assertFalse(first.contentEquals(second), "随机 nonce 必须让密文不同")
        assertContentEquals("same".toByteArray(), key.open(second))
    }

    @Test
    fun `toString 不泄漏密钥`() {
        val key = key("1234")
        val text = key.toString()
        assertEquals("RoomKey(<redacted>)", text)

        val rawHex = key.rawBytesForTest().joinToString("") { "%02x".format(it) }
        assertFalse(text.contains(rawHex.take(8)), "toString 不得包含密钥片段")
    }

    @Test
    fun `生产默认迭代次数为 12 万`() {
        assertEquals(120_000, RoomKey.ITERATIONS)
    }
}
