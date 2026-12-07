package com.lans.chat.core.wire

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * 金标向量：帧的字节布局一旦改变，这组测试必须失败。
 *
 * 期望值由独立实现（Python zlib.crc32）算出，不是用被测代码反向生成，
 * 否则只能证明「自己和自己一致」。
 */
class GoldenVectorsTest {

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun fromHex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private data class Vector(
        val name: String,
        val frame: WireFrame,
        val expectedHex: String,
    )

    private val vectors = listOf(
        Vector(
            "PING 控制流空载荷",
            WireFrame(0x10, 0, false, ByteArray(0)),
            "4c43031000000000000000000000a2bdd054",
        ),
        Vector(
            "TEXT 文本流加密标记",
            WireFrame(0x20, 1, true, "hi".toByteArray()),
            "4c43032001000000000100000002b9b8bc0f6869",
        ),
        Vector(
            "FILE_CHUNK 传输流",
            WireFrame(0x32, 2, true, byteArrayOf(1, 2, 3)),
            "4c43033201000000000200000003abedc19e010203",
        ),
        Vector(
            "未知类型 0x7F",
            WireFrame(0x7F, 9, false, "ok".toByteArray()),
            "4c43037f000000000009000000029e47aba86f6b",
        ),
        Vector(
            "BYE 控制流空载荷",
            WireFrame(0x40, 0, false, ByteArray(0)),
            "4c43034000000000000000000000da030d70",
        ),
    )

    @Test
    fun `编码结果与金标向量逐字节一致`() {
        vectors.forEach { vector ->
            assertEquals(
                vector.expectedHex,
                hex(FrameCodec.encode(vector.frame)),
                "向量不符：${vector.name}",
            )
        }
    }

    @Test
    fun `金标向量可被解码还原`() {
        vectors.forEach { vector ->
            val decoded = assertIs<DecodeResult.Frame>(
                FrameCodec.decode(fromHex(vector.expectedHex)),
                "向量解不出：${vector.name}",
            )
            assertEquals(vector.frame.typeCode, decoded.frame.typeCode, vector.name)
            assertEquals(vector.frame.streamId, decoded.frame.streamId, vector.name)
            assertEquals(vector.frame.encrypted, decoded.frame.encrypted, vector.name)
            assertContentEquals(vector.frame.payload, decoded.frame.payload, vector.name)
        }
    }
}
