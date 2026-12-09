package com.lans.chat.core.transfer

import com.lans.chat.core.application.ChunkIngestService
import com.lans.chat.core.application.ResumePolicy
import com.lans.chat.core.domain.Clock
import com.lans.chat.core.domain.Digest
import com.lans.chat.core.domain.IsTransferComplete
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.Rejection
import com.lans.chat.core.domain.SystemMonotonicClock
import com.lans.chat.core.domain.Transfer
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.domain.TransferState
import com.lans.chat.core.transport.PeerConnection
import com.lans.chat.core.transport.TransferProgress
import com.lans.chat.core.transport.TransferStatus
import com.lans.chat.core.wire.FrameType
import com.lans.chat.core.wire.StreamIds
import com.lans.chat.core.wire.WireFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 接收侧：处理 `FILE_OFFER / FILE_CHUNK / FILE_ABORT`。
 *
 * 一个连接挂一个管理器，管理器内部按传输号维护多个并发传输。
 * 落盘与断点的顺序由 [ChunkIngestService] 保证，这里只负责协议交互与完成判定。
 */
class InboundTransferManager(
    private val peerId: PeerId,
    private val receiveDir: File,
    private val scope: CoroutineScope,
    private val clock: Clock = SystemMonotonicClock,
    private val onNotice: (String) -> Unit = {},
    private val onCompleted: (TransferId, File, Long) -> Unit = { _, _, _ -> },
    /** 每收到一片就推一次进度，供界面渲染进度条。 */
    private val onProgress: (TransferProgress) -> Unit = {},
) : PeerConnection.Listener {

    private val checkpointStore = FsCheckpointStore(receiveDir)
    private val sessions = ConcurrentHashMap<TransferId, Inbound>()

    private class Inbound(
        val transfer: Transfer,
        val sink: FileChunkSink,
        val ingest: ChunkIngestService,
        val fileName: String,
        val id: TransferId,
        val totalBytes: Long,
        val receivedBytes: AtomicLong,
    ) {
        /** 已请求补发的轮数。 */
        var nackRounds: Int = 0

        /** 尾速检测定时器；每收到一片就重置。 */
        var quietJob: Job? = null
    }

    init {
        if (!receiveDir.exists()) receiveDir.mkdirs()
    }

    override fun onFrame(connection: PeerConnection, frame: WireFrame) {
        when (frame.typeCode) {
            FrameType.FILE_OFFER.code -> onOffer(connection, frame)
            FrameType.FILE_CHUNK.code -> onChunk(connection, frame)
            FrameType.FILE_ABORT.code -> onAbort(connection, frame)
            else -> Unit
        }
    }

    override fun onClosed(connection: PeerConnection, cause: Throwable?) {
        // 连接断了，保留 .part 与断点，下次同名传输可续
        sessions.values.forEach {
            it.sink.close()
            publish(it, TransferStatus.FAILED)
        }
        sessions.clear()
    }

    private fun onOffer(connection: PeerConnection, frame: WireFrame) {
        val payload = connection.openPayload(frame) ?: return
        val offer = TransferPayloads.decodeOffer(payload) ?: return

        val partFile = File(receiveDir, "${offer.transferId.value}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val checkpoint = checkpointStore.load(offer.transferId) ?: 0
        val start = ResumePolicy.safeStartChunk(checkpoint, existingBytes, offer.chunkSize)

        val proposed = Transfer.propose(
            peerId = peerId,
            fileName = offer.fileName,
            totalBytes = offer.totalBytes,
            chunkSize = offer.chunkSize,
            expectedDigest = offer.digest,
            id = offer.transferId,
        )
        if (proposed !is Outcome.Ok) {
            sendAbort(connection, offer.transferId, AbortCode.IO_ERROR)
            return
        }
        val transfer = proposed.value
        val accepted = transfer.accept(start, clock.now())
        if (accepted !is Outcome.Ok) {
            sendAbort(connection, offer.transferId, AbortCode.IO_ERROR)
            return
        }

        val sink = runCatching { FileChunkSink(partFile, offer.chunkSize, start) }.getOrNull()
        if (sink == null) {
            sendAbort(connection, offer.transferId, AbortCode.IO_ERROR)
            return
        }

        sessions[offer.transferId] = Inbound(
            transfer = transfer,
            sink = sink,
            ingest = ChunkIngestService(sink, checkpointStore),
            fileName = offer.fileName,
            id = offer.transferId,
            totalBytes = offer.totalBytes,
            receivedBytes = AtomicLong(start.toLong() * offer.chunkSize),
        )
        publish(sessions.getValue(offer.transferId))

        scope.launch {
            runCatching {
                connection.sendSealed(
                    FrameType.FILE_ACCEPT,
                    StreamIds.CONTROL,
                    TransferPayloads.encodeAccept(FileAccept(offer.transferId, start)),
                )
            }
        }
        onNotice(
            if (start > 0) "继续接收 ${offer.fileName}（从第 $start 片续传）"
            else "开始接收 ${offer.fileName}（共 ${offer.totalChunks} 片）"
        )
    }

    private fun onChunk(connection: PeerConnection, frame: WireFrame) {
        val payload = connection.openPayload(frame) ?: return
        val chunk = TransferPayloads.decodeChunk(payload) ?: return
        val inbound = sessions[chunk.transferId] ?: return

        val result = inbound.ingest.submit(
            transfer = inbound.transfer,
            index = chunk.index,
            data = chunk.data,
            declaredDigest = chunk.digest,
            now = clock.now(),
        )

        if (result is Outcome.Rejected) {
            if (result.reason == Rejection.CHUNK_DIGEST_MISMATCH) {
                onNotice("分片 ${chunk.index} 校验失败，已丢弃")
            }
            return
        }

        inbound.receivedBytes.addAndGet(chunk.data.size.toLong())
        publish(inbound)

        if (!IsTransferComplete.holds(inbound.transfer)) {
            scheduleMissingCheck(connection, inbound)
            return
        }
        inbound.quietJob?.cancel()

        val partFile = File(receiveDir, "${chunk.transferId.value}.part")
        val assembled = Digest.ofSha256(partFile)
        val done = inbound.transfer.complete(assembled, clock.now())

        if (done is Outcome.Ok && inbound.transfer.state == TransferState.COMPLETED) {
            inbound.sink.close()
            val target = uniqueTarget(File(receiveDir, inbound.fileName))
            val size = partFile.length()
            if (!partFile.renameTo(target)) {
                sendAbort(connection, chunk.transferId, AbortCode.IO_ERROR)
                return
            }
            checkpointStore.clear(chunk.transferId)
            sessions.remove(chunk.transferId)
            publish(inbound, TransferStatus.DONE)
            scope.launch {
                runCatching {
                    connection.sendSealed(
                        FrameType.FILE_DONE,
                        StreamIds.CONTROL,
                        TransferPayloads.encodeDone(chunk.transferId),
                    )
                }
            }
            onNotice("「${inbound.fileName}」接收完成")
            onCompleted(chunk.transferId, target, size)
        } else {
            inbound.sink.close()
            sessions.remove(chunk.transferId)
            publish(inbound, TransferStatus.FAILED)
            sendAbort(connection, chunk.transferId, AbortCode.DIGEST_MISMATCH)
            onNotice("「${inbound.fileName}」整文件校验失败，已中止")
        }
    }

    private fun onAbort(connection: PeerConnection, frame: WireFrame) {
        val payload = connection.openPayload(frame) ?: return
        val abort = TransferPayloads.decodeAbort(payload) ?: return
        sessions.remove(abort.transferId)?.let {
            it.sink.close()
            publish(it, TransferStatus.FAILED)
            onNotice("传输被对方中止（${abort.code}）")
        }
    }

    /**
     * 缺口检测不能只看「帧数凑够没」：真丢了一片时，那个帧永远等不到。
     * 改用尾速检测——安静超过 [NACK_IDLE_MS] 且仍不完整，才判定丢片并发 NACK。
     */
    private fun scheduleMissingCheck(connection: PeerConnection, inbound: Inbound) {
        inbound.quietJob?.cancel()
        inbound.quietJob = scope.launch {
            delay(NACK_IDLE_MS)
            requestMissingChunks(connection, inbound)
        }
    }

    private suspend fun requestMissingChunks(connection: PeerConnection, inbound: Inbound) {
        if (inbound.nackRounds >= MAX_NACK_ROUNDS) return
        if (IsTransferComplete.holds(inbound.transfer)) return

        val missing = inbound.transfer.missingIndices()
        if (missing.isEmpty()) return

        inbound.nackRounds++
        onNotice("缺 ${missing.size} 片，已请求补发（第 ${inbound.nackRounds} 次）")
        runCatching {
            connection.sendSealed(
                FrameType.FILE_ACK,
                StreamIds.CONTROL,
                TransferPayloads.encodeAck(FileAck(inbound.id, missing)),
            )
        }
    }

    /** 已经落盘的字节数不超过总大小：重复分片不会把进度推过 100%。 */
    private fun publish(inbound: Inbound, status: TransferStatus = TransferStatus.RUNNING) {
        // 终态就不再需要缺口检测了，否则补发请求可能在完成后才姗姗来迟
        if (status != TransferStatus.RUNNING) inbound.quietJob?.cancel()
        val done = inbound.receivedBytes.get().coerceAtMost(inbound.totalBytes)
        onProgress(
            TransferProgress(
                id = inbound.id.value,
                name = inbound.fileName,
                totalBytes = inbound.totalBytes,
                doneBytes = if (status == TransferStatus.DONE) inbound.totalBytes else done,
                incoming = true,
                status = status,
            )
        )
    }

    private fun sendAbort(connection: PeerConnection, transferId: TransferId, code: AbortCode) {
        scope.launch {
            runCatching {
                connection.sendSealed(
                    FrameType.FILE_ABORT,
                    StreamIds.CONTROL,
                    TransferPayloads.encodeAbort(FileAbort(transferId, code)),
                )
            }
        }
    }

    private fun uniqueTarget(target: File): File {
        if (!target.exists()) return target
        val name = target.name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        val dir = target.parentFile
        for (index in 1 until 1000) {
            val candidate = File(dir, "$base($index)$ext")
            if (!candidate.exists()) return candidate
        }
        return target
    }

    private companion object {
        /** 最多请求几次补发；再补不齐就走整文件校验失败。 */
        const val MAX_NACK_ROUNDS = 3

        /** 多久没有新片才算丢片；太短会在慢速链路上误判成丢包。 */
        const val NACK_IDLE_MS = 800L
    }
}
