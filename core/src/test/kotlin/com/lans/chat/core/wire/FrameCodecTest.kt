package com.lans.chat.core.wire

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 对应 openspec/changes/lanchat-v3/specs/wire-core/frame-codec/spec.md 的 R13 / R14。 */
class FrameCodecTest {

    private fun ping() = WireFrame(FrameType.PING.code, StreamIds.CONTROL, false, ByteArray(0))

    private fun text(body: String) = WireFrame(
        FrameType.TEXT.code,
        StreamIds.TEXT,
        true,
        body.toByteArray(Charsets.UTF_8),
    )

    // ---------- R13 分帧与重同步 ----------

    @Test
    fun `R13-S1 完整帧往返且头部固定 18 字节`() {
        val payload = ByteArray(32) { it.toByte() }
        val frame = WireFrame(FrameType.TEXT.code, StreamIds.TEXT, true, payload)

        val bytes = FrameCodec.encode(frame)

        assertEquals(FrameCodec.HEADER_SIZE + payload.size, bytes.size)
        assertEquals(0x4C.toByte(), bytes[0])
        assertEquals(0x43.toByte(), bytes[1])
        assertEquals(FrameCodec.VERSION.toByte(), bytes[2])

        val decoded = assertIs<DecodeResult.Frame>(FrameCodec.decode(bytes))
        assertEquals(frame, decoded.frame)
        assertEquals(bytes.size, decoded.consumed)
    }

    @Test
    fun `R13-S2 半帧返回 NeedMore 且不丢弃缓冲`() {
        val bytes = FrameCodec.encode(text("hello"))
        val decoder = FrameStreamDecoder()
        decoder.feed(bytes, 0, 10)

        val first = decoder.next()
        assertIs<DecodeResult.NeedMore>(first)
        assertEquals(FrameCodec.HEADER_SIZE - 10, first.required)
        assertEquals(10, decoder.bufferedBytes)

        decoder.feed(bytes, 10, bytes.size - 10)
        val second = assertIs<DecodeResult.Frame>(decoder.next())
        assertContentEquals("hello".toByteArray(), second.frame.payload)
        assertEquals(0, decoder.bufferedBytes)
    }

    @Test
    fun `R13-S3 CRC 不符只丢弃坏帧，后续帧仍可解出`() {
        val bad = FrameCodec.encode(text("hello")).copyOf()
        bad[FrameCodec.HEADER_SIZE] = (bad[FrameCodec.HEADER_SIZE] + 1).toByte()
        val good = FrameCodec.encode(ping())

        val decoder = FrameStreamDecoder()
        decoder.feed(bad + good)

        var corruptCount = 0
        var frame: WireFrame? = null
        var guard = 0
        while (frame == null && guard++ < 64) {
            when (val result = decoder.next()) {
                is DecodeResult.Corrupt -> corruptCount++
                is DecodeResult.Frame -> frame = result.frame
                is DecodeResult.NeedMore, is DecodeResult.VersionMismatch -> break
            }
        }

        assertTrue(corruptCount > 0, "损坏帧必须被识别为 Corrupt")
        assertEquals(ping(), frame, "坏帧之后的合法帧必须能解出")
    }

    @Test
    fun `R13-S4 1KB 垃圾字节之后仍能重同步`() {
        val garbage = ByteArray(1024) { (it % 256).toByte() }
        val first = FrameCodec.encode(ping())
        val second = FrameCodec.encode(text("after-garbage"))

        val decoder = FrameStreamDecoder()
        decoder.feed(garbage + first + second)

        val frames = mutableListOf<WireFrame>()
        var corruptCount = 0
        var guard = 0
        while (frames.size < 2 && guard++ < 4096) {
            when (val result = decoder.next()) {
                is DecodeResult.Corrupt -> corruptCount++
                is DecodeResult.Frame -> frames += result.frame
                is DecodeResult.NeedMore -> break
                is DecodeResult.VersionMismatch -> break
            }
        }

        assertEquals(2, frames.size, "垃圾字节之后的两帧都必须解出")
        assertEquals(FrameType.PING.code, frames[0].typeCode)
        assertContentEquals("after-garbage".toByteArray(), frames[1].payload)
        assertTrue(corruptCount >= 1024, "垃圾字节应逐字节丢弃，实际 $corruptCount")
    }

    @Test
    fun `R13-S5 未知类型按长度跳过且不报错`() {
        val unknown = WireFrame(typeCode = 0x7F, streamId = 9, encrypted = false, payload = "ok".toByteArray())
        val decoder = FrameStreamDecoder()
        decoder.feed(FrameCodec.encode(unknown) + FrameCodec.encode(ping()))

        val first = assertIs<DecodeResult.Frame>(decoder.next())
        assertEquals(0x7F, first.frame.typeCode)
        assertEquals(null, first.frame.type, "未知类型不应映射成已知枚举")

        val second = assertIs<DecodeResult.Frame>(decoder.next())
        assertEquals(FrameType.PING.code, second.frame.typeCode)
    }

    // ---------- R14 魔数与版本 ----------

    @Test
    fun `R14-S1 魔数不符时跳过并找回后续帧`() {
        val decoder = FrameStreamDecoder()
        decoder.feed(byteArrayOf(0x00, 0x00) + FrameCodec.encode(ping()))

        val corrupt = assertIs<DecodeResult.Corrupt>(decoder.next())
        assertEquals(CorruptReason.BadMagic, corrupt.reason)

        var frame: WireFrame? = null
        repeat(16) {
            val result = decoder.next()
            if (result is DecodeResult.Frame) frame = result.frame
        }
        assertEquals(ping(), frame)
    }

    @Test
    fun `R14-S2 版本不受支持返回 VersionMismatch`() {
        val bytes = FrameCodec.encode(ping()).copyOf()
        bytes[2] = 2

        val result = assertIs<DecodeResult.VersionMismatch>(FrameCodec.decode(bytes))
        assertEquals(2, result.actual)
        assertEquals(3, result.supported)
    }

    // ---------- 其他边界 ----------

    @Test
    fun `保留位非零视为损坏`() {
        val bytes = FrameCodec.encode(ping()).copyOf()
        bytes[5] = 1
        val result = assertIs<DecodeResult.Corrupt>(FrameCodec.decode(bytes))
        assertEquals(CorruptReason.BadReserved, result.reason)
    }

    @Test
    fun `长度超过上限被视为损坏`() {
        val bytes = FrameCodec.encode(ping()).copyOf()
        val tooLarge = FrameCodec.MAX_PAYLOAD + 1
        bytes[10] = (tooLarge ushr 24).toByte()
        bytes[11] = (tooLarge ushr 16).toByte()
        bytes[12] = (tooLarge ushr 8).toByte()
        bytes[13] = tooLarge.toByte()

        val result = assertIs<DecodeResult.Corrupt>(FrameCodec.decode(bytes))
        assertEquals(CorruptReason.PayloadTooLarge, result.reason)
    }

    @Test
    fun `编码时拒绝非法流号与超长 payload`() {
        assertThrows<IllegalArgumentException> {
            FrameCodec.encode(WireFrame(FrameType.TEXT.code, -1, false, ByteArray(0)))
        }
        assertThrows<IllegalArgumentException> {
            FrameCodec.encode(
                WireFrame(FrameType.FILE_CHUNK.code, 2, true, ByteArray(FrameCodec.MAX_PAYLOAD + 1))
            )
        }
    }
}
