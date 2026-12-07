package com.lans.chat.core.domain

import java.security.MessageDigest as MessageDigestFactory
import java.security.SecureRandom
import java.util.UUID

/** 房间标识：同一口令在不同房间派生不同密钥，靠它做 salt 的一部分。 */
@JvmInline
value class RoomId(val value: String) {
    init {
        require(value.isNotBlank()) { "房间标识不能为空" }
    }

    fun bytes(): ByteArray = value.toByteArray(Charsets.UTF_8)

    companion object {
        fun random(): RoomId = RoomId(UUID.randomUUID().toString())
    }
}

/** 房主分配的对端编号，同一房间内唯一（I3）。 */
@JvmInline
value class PeerId(val value: Int) {
    init {
        require(value in 1..65535) { "对端编号必须在 1..65535：$value" }
    }
}

@JvmInline
value class MessageId(val value: String) {
    init {
        require(value.isNotBlank()) { "消息号不能为空" }
    }

    companion object {
        fun random(): MessageId = MessageId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class TransferId(val value: String) {
    init {
        require(value.isNotBlank()) { "传输号不能为空" }
    }

    companion object {
        fun random(): TransferId = TransferId(UUID.randomUUID().toString())
    }
}

/** 昵称：去空白后非空且不超过 24 字符，超限直接构造失败而不是截断。 */
@JvmInline
value class Nickname(val value: String) {
    init {
        require(value.isNotBlank()) { "昵称不能为空" }
        require(value.length <= MAX_LENGTH) { "昵称过长：${value.length} > $MAX_LENGTH" }
    }

    companion object {
        const val MAX_LENGTH = 24

        fun ofOrNull(raw: String): Nickname? {
            val trimmed = raw.trim()
            return if (trimmed.isNotEmpty() && trimmed.length <= MAX_LENGTH) Nickname(trimmed) else null
        }
    }
}

/** 分片序号，从 0 开始。 */
@JvmInline
value class ChunkIndex(val value: Int) {
    init {
        require(value >= 0) { "分片序号不能为负：$value" }
    }
}

/**
 * 连续已校验前缀（I8）。
 *
 * 只提供前进的语义：`advanceTo` 传入更小的值会被忽略，从类型层面杜绝「前缀回退」。
 */
@JvmInline
value class VerifiedPrefix(val value: Int) {
    init {
        require(value >= 0) { "前缀不能为负：$value" }
    }

    fun advanceTo(next: Int): VerifiedPrefix = if (next <= value) this else VerifiedPrefix(next)

    override fun toString(): String = "VerifiedPrefix($value)"
}

/** 摘要值：算法 + 字节，比较只能用 [matches]，避免误用引用相等。 */
class Digest private constructor(
    val algorithm: String,
    private val bytes: ByteArray,
) {
    fun matches(other: Digest): Boolean =
        algorithm == other.algorithm && bytes.contentEquals(other.bytes)

    fun hex(): String = bytes.joinToString("") { "%02x".format(it) }

    /** 线上传输用的原始字节副本。 */
    fun rawBytes(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is Digest && matches(other)

    override fun hashCode(): Int = 31 * algorithm.hashCode() + bytes.contentHashCode()

    override fun toString(): String = "$algorithm:${hex().take(16)}…"

    companion object {
        const val SHA_256 = "SHA-256"
        const val LENGTH = 32

        fun ofSha256(data: ByteArray): Digest {
            val md = MessageDigestFactory.getInstance(SHA_256)
            return Digest(SHA_256, md.digest(data))
        }

        fun ofSha256(bytes: ByteArray, offset: Int, length: Int): Digest {
            val md = MessageDigestFactory.getInstance(SHA_256)
            md.update(bytes, offset, length)
            return Digest(SHA_256, md.digest())
        }

        /** 流式计算文件摘要，不把整个文件读进内存。 */
        fun ofSha256(file: java.io.File): Digest {
            val md = MessageDigestFactory.getInstance(SHA_256)
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    md.update(buffer, 0, read)
                }
            }
            return Digest(SHA_256, md.digest())
        }

        fun fromRawBytes(algorithm: String, bytes: ByteArray): Digest {
            require(bytes.size == LENGTH) { "摘要长度应为 $LENGTH，实际 ${bytes.size}" }
            return Digest(algorithm, bytes.copyOf())
        }

        fun fromHex(algorithm: String, hex: String): Digest {
            require(hex.length % 2 == 0) { "十六进制摘要长度必须为偶数" }
            val raw = ByteArray(hex.length / 2) {
                hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
            }
            return Digest(algorithm, raw)
        }

        internal fun ofRaw(algorithm: String, bytes: ByteArray): Digest = Digest(algorithm, bytes.copyOf())

        private val random = SecureRandom()

        fun randomSha256(): Digest = Digest(SHA_256, ByteArray(LENGTH).also { random.nextBytes(it) })
    }
}
