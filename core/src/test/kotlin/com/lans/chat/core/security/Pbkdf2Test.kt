package com.lans.chat.core.security

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** PBKDF2 必须与标准实现逐字节一致，否则换实现就会解不开老数据。 */
class Pbkdf2Test {

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `单次迭代向量一致`() {
        val actual = Pbkdf2.derive("password".toByteArray(), "salt".toByteArray(), 1, 32)
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex(actual),
        )
    }

    @Test
    fun `4096 次迭代向量一致`() {
        val actual = Pbkdf2.derive("password".toByteArray(), "salt".toByteArray(), 4096, 32)
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            hex(actual),
        )
    }

    @Test
    fun `跨块长度（64 字节）向量一致`() {
        val actual = Pbkdf2.derive("password".toByteArray(), "salt".toByteArray(), 1, 64)
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b" +
                "4dbf3a2f3dad3377264bb7b8e8330d4efc7451418617dabef683735361cdc18c",
            hex(actual),
        )
    }
}
