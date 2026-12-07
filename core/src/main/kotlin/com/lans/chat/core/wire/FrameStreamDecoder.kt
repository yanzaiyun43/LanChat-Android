package com.lans.chat.core.wire

/**
 * 面向连接的增量解码器：喂入任意切分的字节流，逐帧取出。
 *
 * 关键行为：CRC 失败或魔数不符时只丢弃 1 字节并重新扫描，因此**一段垃圾字节不会
 * 让后续合法帧永远解不出来**（G1 / R13-S3 / R13-S4）。代价是极端情况下每字节一次
 * 扫描，但缓冲区很小且只在损坏时触发。
 */
class FrameStreamDecoder {

    private var buffer = ByteArray(0)

    val bufferedBytes: Int get() = buffer.size

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "范围越界" }
        if (length == 0) return
        val grown = ByteArray(buffer.size + length)
        buffer.copyInto(grown)
        bytes.copyInto(grown, buffer.size, offset, offset + length)
        buffer = grown
    }

    /**
     * 取出下一帧。
     *
     * - [DecodeResult.Frame]：已从缓冲区消费
     * - [DecodeResult.Corrupt]：已丢弃 [DecodeResult.Corrupt.skipped] 字节，调用方应再次调用
     * - [DecodeResult.NeedMore] / [DecodeResult.VersionMismatch]：缓冲区保持不变
     */
    fun next(): DecodeResult {
        val result = FrameCodec.decode(buffer)
        when (result) {
            is DecodeResult.Frame -> drop(result.consumed)
            is DecodeResult.Corrupt -> drop(result.skipped)
            else -> Unit
        }
        return result
    }

    fun reset() {
        buffer = ByteArray(0)
    }

    private fun drop(count: Int) {
        if (count <= 0) return
        buffer = if (count >= buffer.size) ByteArray(0) else buffer.copyOfRange(count, buffer.size)
    }
}
