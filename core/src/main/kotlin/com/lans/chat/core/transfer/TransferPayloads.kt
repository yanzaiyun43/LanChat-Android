package com.lans.chat.core.transfer

import com.lans.chat.core.domain.Digest
import com.lans.chat.core.domain.TransferId
import java.nio.ByteBuffer

/** 提议一次传输。 */
data class FileOffer(
    val transferId: TransferId,
    val fileName: String,
    val totalBytes: Long,
    val chunkSize: Int,
    val totalChunks: Int,
    val digest: Digest,
)

/** 接受提议并告知从哪一片开始（断点续传的握手）。 */
data class FileAccept(
    val transferId: TransferId,
    val fromChunk: Int,
)

/** 一个分片：序号 + 该片自己的摘要 + 数据。 */
class FileChunkPayload(
    val transferId: TransferId,
    val index: Int,
    val digest: Digest,
    val data: ByteArray,
)

enum class AbortCode(val wire: Int) {
    DIGEST_MISMATCH(1),
    INSUFFICIENT_SPACE(2),
    CANCELLED(3),
    IO_ERROR(4),
    ;

    companion object {
        fun fromWire(value: Int): AbortCode? = entries.firstOrNull { it.wire == value }
    }
}

data class FileAbort(
    val transferId: TransferId,
    val code: AbortCode,
)

/**
 * 缺片反饱：接收方告诉发方「这几片没收到」。
 *
 * 空列表意味着「全收到了」，与不发 NACK 等价，但保留这个形态让两边的分支对称。
 */
data class FileAck(
    val transferId: TransferId,
    val missing: List<Int>,
)

/**
 * 文件传输的载荷编解码。
 *
 * 布局统一为「传输号（1 字节长度 + UTF-8）在前」，便于按传输号分发到对应的会话。
 * 解码失败返回 null，由调用方丢弃该帧——单帧坏了不该让整条连接崩掉。
 */
object TransferPayloads {

    private const val MAX_ID_BYTES = 64
    private const val MAX_NAME_BYTES = 200

    /** 单次 NACK 最多列这么多缺片，避免恶意帧把载荷堆大。 */
    private const val MAX_NACK = 4096

    fun encodeOffer(offer: FileOffer): ByteArray {
        val id = offer.transferId.value.toByteArray(Charsets.UTF_8)
        val name = offer.fileName.toByteArray(Charsets.UTF_8)
        require(id.size <= MAX_ID_BYTES) { "传输号过长" }
        require(name.size <= MAX_NAME_BYTES) { "文件名过长" }
        val digest = offer.digest.rawBytes()
        val buffer = ByteBuffer.allocate(1 + id.size + 1 + name.size + 8 + 4 + 4 + digest.size)
        buffer.put(id.size.toByte())
        buffer.put(id)
        buffer.put(name.size.toByte())
        buffer.put(name)
        buffer.putLong(offer.totalBytes)
        buffer.putInt(offer.chunkSize)
        buffer.putInt(offer.totalChunks)
        buffer.put(digest)
        return buffer.array()
    }

    fun decodeOffer(payload: ByteArray): FileOffer? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val id = readString(buffer, MAX_ID_BYTES) ?: return null
        val name = readString(buffer, MAX_NAME_BYTES) ?: return null
        val totalBytes = buffer.getLong()
        val chunkSize = buffer.getInt()
        val totalChunks = buffer.getInt()
        val digest = ByteArray(Digest.LENGTH).also { buffer.get(it) }
        if (buffer.hasRemaining()) return null
        FileOffer(
            transferId = TransferId(id),
            fileName = name,
            totalBytes = totalBytes,
            chunkSize = chunkSize,
            totalChunks = totalChunks,
            digest = Digest.fromRawBytes(Digest.SHA_256, digest),
        )
    }.getOrNull()

    fun encodeAccept(accept: FileAccept): ByteArray {
        val id = accept.transferId.value.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(1 + id.size + 4).apply {
            put(id.size.toByte())
            put(id)
            putInt(accept.fromChunk)
        }.array()
    }

    fun decodeAccept(payload: ByteArray): FileAccept? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val id = readString(buffer, MAX_ID_BYTES) ?: return null
        FileAccept(TransferId(id), buffer.getInt())
    }.getOrNull()

    fun encodeChunk(chunk: FileChunkPayload): ByteArray {
        val id = chunk.transferId.value.toByteArray(Charsets.UTF_8)
        val digest = chunk.digest.rawBytes()
        return ByteBuffer.allocate(1 + id.size + 4 + digest.size + chunk.data.size).apply {
            put(id.size.toByte())
            put(id)
            putInt(chunk.index)
            put(digest)
            put(chunk.data)
        }.array()
    }

    fun decodeChunk(payload: ByteArray): FileChunkPayload? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val id = readString(buffer, MAX_ID_BYTES) ?: return null
        val index = buffer.getInt()
        val digest = ByteArray(Digest.LENGTH).also { buffer.get(it) }
        val data = ByteArray(buffer.remaining()).also { buffer.get(it) }
        FileChunkPayload(
            transferId = TransferId(id),
            index = index,
            digest = Digest.fromRawBytes(Digest.SHA_256, digest),
            data = data,
        )
    }.getOrNull()

    fun encodeDone(transferId: TransferId): ByteArray = encodeId(transferId)

    fun decodeDone(payload: ByteArray): TransferId? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        readString(buffer, MAX_ID_BYTES)?.let(::TransferId)
    }.getOrNull()

    fun encodeAbort(abort: FileAbort): ByteArray {
        val id = abort.transferId.value.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(1 + id.size + 1).apply {
            put(id.size.toByte())
            put(id)
            put(abort.code.wire.toByte())
        }.array()
    }

    fun decodeAbort(payload: ByteArray): FileAbort? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val id = readString(buffer, MAX_ID_BYTES) ?: return null
        val code = AbortCode.fromWire(buffer.get().toInt() and 0xFF) ?: return null
        FileAbort(TransferId(id), code)
    }.getOrNull()

    /** 缺片反饱：`[idLen][id][count:2][index:4 × count]`。 */
    fun encodeAck(ack: FileAck): ByteArray {
        val id = ack.transferId.value.toByteArray(Charsets.UTF_8)
        require(id.size <= MAX_ID_BYTES) { "传输号过长" }
        require(ack.missing.size <= MAX_NACK) { "缺片过多" }
        val buffer = ByteBuffer.allocate(1 + id.size + 2 + ack.missing.size * 4)
        buffer.put(id.size.toByte())
        buffer.put(id)
        buffer.putShort(ack.missing.size.toShort())
        ack.missing.forEach { buffer.putInt(it) }
        return buffer.array()
    }

    fun decodeAck(payload: ByteArray): FileAck? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val id = readString(buffer, MAX_ID_BYTES) ?: return null
        if (buffer.remaining() < 2) return null
        val count = buffer.short.toInt() and 0xFFFF
        if (count > MAX_NACK || buffer.remaining() < count * 4) return null
        val missing = ArrayList<Int>(count)
        repeat(count) { missing += buffer.getInt() }
        if (buffer.hasRemaining()) return null
        FileAck(TransferId(id), missing)
    }.getOrNull()

    private fun encodeId(transferId: TransferId): ByteArray {
        val id = transferId.value.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(1 + id.size).apply {
            put(id.size.toByte())
            put(id)
        }.array()
    }

    private fun readString(buffer: ByteBuffer, max: Int): String? {
        if (buffer.remaining() < 1) return null
        val length = buffer.get().toInt() and 0xFF
        if (length == 0 || length > max || buffer.remaining() < length) return null
        val bytes = ByteArray(length).also { buffer.get(it) }
        return String(bytes, Charsets.UTF_8)
    }
}
