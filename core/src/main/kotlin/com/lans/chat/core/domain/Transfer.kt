package com.lans.chat.core.domain

import java.util.BitSet

enum class TransferState {
    OFFERED,
    RECEIVING,
    COMPLETED,
    ABORTED,
}

/**
 * 接收侧的一次文件传输（BC2 传输）。
 *
 * 不变量：
 * - I8 `verifiedPrefix` 单调不减，且恒等于「从 0 开始连续已校验的分片数」
 * - I10 进入 `Completed` 的充要条件是：全部分片已校验 **且** 整文件摘要与提议一致
 *
 * 注意：本聚合不碰磁盘。落盘顺序（数据 → 断点 → 计数）由应用层的
 * [com.lans.chat.core.application.ChunkIngestService] 保证，聚合只接受「已确认落盘」的事实。
 */
class Transfer private constructor(
    val id: TransferId,
    val peerId: PeerId,
    val fileName: String,
    val totalBytes: Long,
    val chunkSize: Int,
    val totalChunks: Int,
    val expectedDigest: Digest,
    initialState: TransferState,
) {
    var state: TransferState = initialState
        private set

    private val verified = BitSet(totalChunks)
    private var prefix = VerifiedPrefix(0)

    val verifiedPrefix: VerifiedPrefix get() = prefix
    val verifiedCount: Int get() = verified.cardinality()

    fun accept(fromChunk: Int, now: Long): Outcome<Unit> {
        if (state != TransferState.OFFERED) {
            return rejected(
                if (state == TransferState.RECEIVING) Rejection.TRANSFER_NOT_OFFERED
                else Rejection.TRANSFER_ALREADY_FINISHED,
            )
        }
        if (fromChunk !in 0..totalChunks) return rejected(Rejection.CHUNK_OUT_OF_RANGE)

        for (index in 0 until fromChunk) verified.set(index)
        prefix = VerifiedPrefix(fromChunk)
        state = TransferState.RECEIVING
        return ok(Unit, TransferAccepted(id, fromChunk, now))
    }

    /**
     * 标记某片已校验。调用方必须确保该片**已经落盘**且摘要匹配。
     *
     * 重复标记返回拒绝，不产生重复事件（幂等，R6-S3）。
     */
    fun markVerified(index: Int, now: Long): Outcome<VerifiedPrefix> {
        if (state != TransferState.RECEIVING) return rejected(Rejection.TRANSFER_NOT_RECEIVING)
        if (index !in 0 until totalChunks) return rejected(Rejection.CHUNK_OUT_OF_RANGE)
        if (verified.get(index)) return rejected(Rejection.CHUNK_ALREADY_VERIFIED)

        verified.set(index)
        var next = prefix.value
        while (next < totalChunks && verified.get(next)) next++
        prefix = prefix.advanceTo(next)

        return ok(prefix, ChunkVerified(id, index, prefix.value, now))
    }

    fun missingIndices(): List<Int> = (0 until totalChunks).filterNot { verified.get(it) }

    fun isVerified(index: Int): Boolean = index in 0 until totalChunks && verified.get(index)

    /**
     * 预演：若现在标记 [index]（假设已落盘且摘要匹配），前缀会变成多少？
     *
     * 不改变任何状态，供 [com.lans.chat.core.application.ChunkIngestService]
     * 做到「先落断点、后计数」。
     */
    fun prefixAfterVerifying(index: Int): Int {
        if (index !in 0 until totalChunks) return prefix.value
        if (verified.get(index)) return prefix.value
        var next = prefix.value
        while (next < totalChunks && (next == index || verified.get(next))) next++
        return next
    }

    /** 缺口清单，升序（R8-S1）。 */
    fun planResend(now: Long): Outcome<List<Int>> {
        if (state != TransferState.RECEIVING) return rejected(Rejection.TRANSFER_NOT_RECEIVING)
        val missing = missingIndices()
        if (missing.isEmpty()) return rejected(Rejection.TRANSFER_ALREADY_FINISHED)
        return ok(missing, GapDetected(id, missing, now))
    }

    fun complete(assembled: Digest, now: Long): Outcome<Unit> {
        if (state != TransferState.RECEIVING) return rejected(Rejection.TRANSFER_NOT_RECEIVING)
        if (missingIndices().isNotEmpty()) return rejected(Rejection.TRANSFER_INCOMPLETE)

        if (!expectedDigest.matches(assembled)) {
            state = TransferState.ABORTED
            return ok(Unit, TransferAborted(id, AbortReason.DIGEST_MISMATCH, now))
        }

        state = TransferState.COMPLETED
        return ok(Unit, TransferCompleted(id, fileName, expectedDigest, now))
    }

    fun abort(reason: AbortReason, now: Long): Outcome<Unit> {
        if (state == TransferState.COMPLETED || state == TransferState.ABORTED) {
            return rejected(Rejection.TRANSFER_ALREADY_FINISHED)
        }
        state = TransferState.ABORTED
        return ok(Unit, TransferAborted(id, reason, now))
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 64 * 1024
        const val MAX_CHUNK_SIZE = 1024 * 1024

        fun propose(
            peerId: PeerId,
            fileName: String,
            totalBytes: Long,
            chunkSize: Int = DEFAULT_CHUNK_SIZE,
            expectedDigest: Digest,
            id: TransferId = TransferId.random(),
        ): Outcome<Transfer> {
            if (fileName.isBlank()) return rejected(Rejection.INVALID_FILE)
            if (totalBytes <= 0) return rejected(Rejection.INVALID_FILE)
            if (chunkSize !in 1..MAX_CHUNK_SIZE) return rejected(Rejection.INVALID_CHUNK_SIZE)

            val totalChunks = ((totalBytes + chunkSize - 1) / chunkSize).toInt()
            if (totalChunks < 1) return rejected(Rejection.INVALID_FILE)

            return ok(
                Transfer(
                    id = id,
                    peerId = peerId,
                    fileName = fileName,
                    totalBytes = totalBytes,
                    chunkSize = chunkSize,
                    totalChunks = totalChunks,
                    expectedDigest = expectedDigest,
                    initialState = TransferState.OFFERED,
                )
            )
        }
    }
}
