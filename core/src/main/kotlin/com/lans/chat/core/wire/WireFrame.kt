package com.lans.chat.core.wire

/**
 * 一帧的语义载体。
 *
 * [typeCode] 保留原始数值，未知类型不会被丢弃（按长度跳过后继续解析后续帧）。
 * [encrypted] 对应帧头的 flags 第 0 位，仅作提示：解密与否由上层决定。
 */
class WireFrame(
    val typeCode: Int,
    val streamId: Int,
    val encrypted: Boolean,
    val payload: ByteArray,
) {
    val type: FrameType? get() = FrameType.fromCode(typeCode)

    fun copy(
        typeCode: Int = this.typeCode,
        streamId: Int = this.streamId,
        encrypted: Boolean = this.encrypted,
        payload: ByteArray = this.payload,
    ) = WireFrame(typeCode, streamId, encrypted, payload)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WireFrame) return false
        return typeCode == other.typeCode &&
            streamId == other.streamId &&
            encrypted == other.encrypted &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = typeCode
        result = 31 * result + streamId
        result = 31 * result + encrypted.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    override fun toString(): String =
        "WireFrame(type=0x${typeCode.toString(16)}, stream=$streamId, enc=$encrypted, bytes=${payload.size})"
}
