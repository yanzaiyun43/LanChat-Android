package com.lans.chat.core.wire

import java.util.zip.CRC32

/** 解码失败的原因，用于日志与监控，不用于业务分支（业务只关心能否跳过）。 */
enum class CorruptReason {
    BadMagic,
    BadReserved,
    PayloadTooLarge,
    CrcMismatch,
}

sealed interface DecodeResult {
    /** 解出一帧；[consumed] 为应从缓冲区丢弃的字节数。 */
    data class Frame(val frame: WireFrame, val consumed: Int) : DecodeResult

    /** 数据不足，需要再补 [required] 字节；缓冲区不应丢弃任何内容。 */
    data class NeedMore(val required: Int) : DecodeResult

    /** 解析失败，应丢弃 [skipped] 字节后重试（重同步）。 */
    data class Corrupt(val skipped: Int, val reason: CorruptReason) : DecodeResult

    /** 版本不受支持：调用方应回 Rejection(UnsupportedVersion) 并关闭连接。 */
    data class VersionMismatch(val actual: Int, val supported: Int) : DecodeResult
}

/**
 * v3 帧编解码。
 *
 * 帧信封 18 字节：magic(2) version(1) type(1) flags(1) reserved(1) streamId(4) len(4) crc32(4)。
 * CRC 覆盖 [2,14) 与 payload，因此头部损坏也能被发现。
 *
 * 解码永不抛异常：损坏返回 [DecodeResult.Corrupt]，不足返回 [DecodeResult.NeedMore]。
 */
object FrameCodec {
    const val MAGIC_0: Int = 0x4C
    const val MAGIC_1: Int = 0x43
    const val VERSION: Int = 3
    const val HEADER_SIZE: Int = 18
    const val FLAG_ENCRYPTED: Int = 0x01

    /** 单帧上限 1 MiB：分片 64 KiB 留足余量，同时挡住恶意超长帧。 */
    const val MAX_PAYLOAD: Int = 1 shl 20

    fun encode(frame: WireFrame): ByteArray {
        require(frame.typeCode in 0..0xFF) { "帧类型必须落在 0..255" }
        require(frame.streamId >= 0) { "流号不能为负" }
        require(frame.payload.size <= MAX_PAYLOAD) {
            "payload 超过上限：${frame.payload.size} > $MAX_PAYLOAD"
        }

        val payloadSize = frame.payload.size
        val out = ByteArray(HEADER_SIZE + payloadSize)
        out[0] = MAGIC_0.toByte()
        out[1] = MAGIC_1.toByte()
        out[2] = VERSION.toByte()
        out[3] = frame.typeCode.toByte()
        out[4] = (if (frame.encrypted) FLAG_ENCRYPTED else 0).toByte()
        out[5] = 0
        putInt(out, 6, frame.streamId)
        putInt(out, 10, payloadSize)
        frame.payload.copyInto(out, HEADER_SIZE)

        // CRC 覆盖 [2,14) 与 payload 两段，不覆盖 magic（用于重同步），也不覆盖 CRC 字段自身
        putInt(out, 14, crc32(out, 2, 12, out, HEADER_SIZE, payloadSize))
        return out
    }

    fun decode(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): DecodeResult {
        if (length < HEADER_SIZE) {
            return DecodeResult.NeedMore(HEADER_SIZE - length)
        }
        if (u8(buffer, offset) != MAGIC_0 || u8(buffer, offset + 1) != MAGIC_1) {
            return DecodeResult.Corrupt(1, CorruptReason.BadMagic)
        }
        if (u8(buffer, offset + 5) != 0) {
            return DecodeResult.Corrupt(1, CorruptReason.BadReserved)
        }
        val version = u8(buffer, offset + 2)
        if (version != VERSION) {
            return DecodeResult.VersionMismatch(version, VERSION)
        }

        val payloadLength = getInt(buffer, offset + 10)
        if (payloadLength < 0 || payloadLength > MAX_PAYLOAD) {
            return DecodeResult.Corrupt(1, CorruptReason.PayloadTooLarge)
        }
        if (length < HEADER_SIZE + payloadLength) {
            return DecodeResult.NeedMore(HEADER_SIZE + payloadLength - length)
        }

        val expectedCrc = getInt(buffer, offset + 14)
        val actualCrc = crc32(buffer, offset + 2, 12, buffer, offset + HEADER_SIZE, payloadLength)
        if (expectedCrc != actualCrc) {
            return DecodeResult.Corrupt(1, CorruptReason.CrcMismatch)
        }

        val typeCode = u8(buffer, offset + 3)
        val streamId = getInt(buffer, offset + 6)
        val encrypted = (u8(buffer, offset + 4) and FLAG_ENCRYPTED) != 0
        val payload = buffer.copyOfRange(offset + HEADER_SIZE, offset + HEADER_SIZE + payloadLength)
        return DecodeResult.Frame(
            frame = WireFrame(typeCode, streamId, encrypted, payload),
            consumed = HEADER_SIZE + payloadLength,
        )
    }

    private fun u8(buf: ByteArray, index: Int): Int = buf[index].toInt() and 0xFF

    private fun putInt(buf: ByteArray, index: Int, value: Int) {
        buf[index] = (value ushr 24).toByte()
        buf[index + 1] = (value ushr 16).toByte()
        buf[index + 2] = (value ushr 8).toByte()
        buf[index + 3] = value.toByte()
    }

    private fun getInt(buf: ByteArray, index: Int): Int =
        (u8(buf, index) shl 24) or
            (u8(buf, index + 1) shl 16) or
            (u8(buf, index + 2) shl 8) or
            u8(buf, index + 3)

    /**
     * 分两段计算：头部 [off1, off1+len1) 与载荷 [off2, off2+len2)。
     * 不能用一个连续区间——那会把夹在中间的 CRC 字段自身也算进去。
     */
    private fun crc32(
        first: ByteArray,
        off1: Int,
        len1: Int,
        second: ByteArray,
        off2: Int,
        len2: Int,
    ): Int {
        val crc = CRC32()
        crc.update(first, off1, len1)
        if (len2 > 0) crc.update(second, off2, len2)
        return crc.value.toInt()
    }
}
