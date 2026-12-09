package com.lans.chat.core.wire

/**
 * 帧类型号。数值一旦发布不得复用（见 openspec/changes/lanchat-v3/design.md 4.2）。
 *
 * 类型号是跨上下文共享的线协议常量，payload 的字段布局归各自上下文。
 */
enum class FrameType(val code: Int) {
    HELLO(0x01),
    WELCOME(0x02),
    REJECT(0x03),

    PING(0x10),
    PONG(0x11),

    TEXT(0x20),
    SYSTEM(0x21),

    FILE_OFFER(0x30),
    FILE_ACCEPT(0x31),
    FILE_CHUNK(0x32),
    /** 反向确认：接收方列出缺片，让发方只补缺的那几片。 */
    FILE_ACK(0x33),
    FILE_DONE(0x34),
    FILE_ABORT(0x35),

    /** 投递回执：对端收到文本后回传，房主转发给原发送者。 */
    RECEIPT(0x50),

    BYE(0x40),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** 未知类型返回 null：按长度跳过即可，不能因此断连（R13-S5）。 */
        fun fromCode(code: Int): FrameType? = byCode[code]
    }
}

/** 流号规划：0 控制流、1 文本流、2 起为传输流，且传输流号不复用。 */
object StreamIds {
    const val CONTROL = 0
    const val TEXT = 1
    const val TRANSFER_MIN = 2
}
