package com.lans.chat.core.transfer

import com.lans.chat.core.domain.Digest
import com.lans.chat.core.domain.Transfer
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.transport.PeerConnection
import com.lans.chat.core.wire.FrameType
import com.lans.chat.core.wire.StreamIds
import com.lans.chat.core.wire.WireFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 发送侧：提议 → 等接受 → 逐片发送 → 等完成。
 *
 * 接受消息里的 `fromChunk` 就是断点位置：对方已经收过的分片不会再发一遍。
 */
class OutboundFileSender(
    private val connection: PeerConnection,
    private val scope: CoroutineScope,
    private val chunkSize: Int = Transfer.DEFAULT_CHUNK_SIZE,
    private val timeoutMs: Long = 60_000,
) : PeerConnection.Listener {

    data class Result(val startChunk: Int, val chunksSent: Int)

    private val accepts = ConcurrentHashMap<String, CompletableDeferred<FileAccept>>()
    private val completions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val failures = ConcurrentHashMap<String, CompletableDeferred<AbortCode>>()

    /** 进行中的传输；对方发 NACK 时从这里取文件与分片参数，只补缺的那几片。 */
    private val active = ConcurrentHashMap<String, ResendSlot>()

    private class ResendSlot(
        val file: File,
        val chunkSize: Int,
        val transferId: TransferId,
        val totalChunks: Int,
    ) {
        val rounds = AtomicInteger(0)
    }

    suspend fun send(
        file: File,
        fileName: String = file.name,
        transferId: TransferId = TransferId.random(),
        onProgress: ((Long) -> Unit)? = null,
    ): Result {
        require(file.isFile) { "不是文件：${file.path}" }
        require(chunkSize in 1..Transfer.MAX_CHUNK_SIZE) { "分片大小非法" }

        val totalBytes = file.length()
        val totalChunks = ((totalBytes + chunkSize - 1) / chunkSize).toInt()
        val digest = Digest.ofSha256(file)

        val acceptSlot = CompletableDeferred<FileAccept>()
        val doneSlot = CompletableDeferred<Unit>()
        val abortSlot = CompletableDeferred<AbortCode>()
        accepts[transferId.value] = acceptSlot
        completions[transferId.value] = doneSlot
        failures[transferId.value] = abortSlot

        try {
            connection.sendSealed(
                FrameType.FILE_OFFER,
                StreamIds.CONTROL,
                TransferPayloads.encodeOffer(
                    FileOffer(transferId, fileName, totalBytes, chunkSize, totalChunks, digest)
                ),
            )

            val accepted = withTimeout(timeoutMs) { acceptSlot.await() }
            val start = accepted.fromChunk.coerceIn(0, totalChunks)

            // 对方要先把所有片都见过才会判缺口，所以主循环跑完前不会有 NACK，
            // 补发与主循环写帧不会交错
            active[transferId.value] = ResendSlot(file, chunkSize, transferId, totalChunks)

            var sent = 0
            // 续传时从断点起算，进度条直接从断点位置开始，而不是从 0 跳到中间
            var sentBytes = start.toLong() * chunkSize
            onProgress?.invoke(sentBytes)
            FileInputStream(file).use { input ->
                skipFully(input, start.toLong() * chunkSize)
                val buffer = ByteArray(chunkSize)
                for (index in start until totalChunks) {
                    val read = readFully(input, buffer)
                    if (read <= 0) break
                    val data = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                    connection.sendSealed(
                        FrameType.FILE_CHUNK,
                        StreamIds.CONTROL,
                        TransferPayloads.encodeChunk(
                            FileChunkPayload(transferId, index, Digest.ofSha256(data), data)
                        ),
                    )
                    sent++
                    sentBytes += data.size
                    onProgress?.invoke(sentBytes)
                }
            }

            withTimeout(timeoutMs) { doneSlot.await() }
            return Result(start, sent)
        } finally {
            accepts.remove(transferId.value)
            completions.remove(transferId.value)
            failures.remove(transferId.value)
            active.remove(transferId.value)
        }
    }

    /**
     * 对方列出缺片 → 只补发那几片，不重发整个文件。
     *
     * 轮数有上限：补了还被判缺，多半不是丢包而是对端落盘有问题，
     * 再补就是死循环，不如让它走整文件校验失败的路子。
     */
    private fun onAck(ack: FileAck) {
        if (ack.missing.isEmpty()) return
        val slot = active[ack.transferId.value] ?: return
        if (slot.rounds.incrementAndGet() > MAX_RESEND_ROUNDS) return
        scope.launch {
            runCatching { resend(slot, ack.missing) }
        }
    }

    private suspend fun resend(slot: ResendSlot, indices: List<Int>) {
        RandomAccessFile(slot.file, "r").use { input ->
            indices.forEach { index ->
                if (index < 0 || index >= slot.totalChunks) return@forEach
                input.seek(index.toLong() * slot.chunkSize)
                val buffer = ByteArray(slot.chunkSize)
                val read = readFully(input, buffer)
                if (read <= 0) return@forEach
                val data = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                connection.sendSealed(
                    FrameType.FILE_CHUNK,
                    StreamIds.CONTROL,
                    TransferPayloads.encodeChunk(
                        FileChunkPayload(slot.transferId, index, Digest.ofSha256(data), data)
                    ),
                )
            }
        }
    }

    override fun onFrame(connection: PeerConnection, frame: WireFrame) {
        when (frame.typeCode) {
            FrameType.FILE_ACCEPT.code -> {
                val payload = connection.openPayload(frame) ?: return
                val accept = TransferPayloads.decodeAccept(payload) ?: return
                accepts[accept.transferId.value]?.complete(accept)
            }
            FrameType.FILE_ACK.code -> {
                val payload = connection.openPayload(frame) ?: return
                val ack = TransferPayloads.decodeAck(payload) ?: return
                onAck(ack)
            }
            FrameType.FILE_DONE.code -> {
                val payload = connection.openPayload(frame) ?: return
                val id = TransferPayloads.decodeDone(payload) ?: return
                completions[id.value]?.complete(Unit)
            }
            FrameType.FILE_ABORT.code -> {
                val payload = connection.openPayload(frame) ?: return
                val abort = TransferPayloads.decodeAbort(payload) ?: return
                failures[abort.transferId.value]?.complete(abort.code)
                accepts[abort.transferId.value]?.completeExceptionally(
                    IllegalStateException("传输被对方中止：${abort.code}")
                )
            }
            else -> Unit
        }
    }

    private fun readFully(input: FileInputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }

    private fun readFully(input: RandomAccessFile, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }

    private fun skipFully(input: FileInputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) break
            remaining -= skipped
        }
    }

    private companion object {
        /** 最多补发几轮；再补不齐就走整文件校验失败，不再重试。 */
        const val MAX_RESEND_ROUNDS = 3
    }
}
