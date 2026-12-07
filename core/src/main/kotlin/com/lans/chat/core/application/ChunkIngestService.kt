package com.lans.chat.core.application

import com.lans.chat.core.domain.Digest
import com.lans.chat.core.domain.IsChunkAcceptable
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.Rejection
import com.lans.chat.core.domain.Transfer
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.domain.VerifiedPrefix
import com.lans.chat.core.domain.ok
import com.lans.chat.core.domain.rejected

/** 分片落盘端口。返回 false 表示写入失败，不得抛异常穿透聚合。 */
fun interface ChunkSink {
    fun write(index: Int, data: ByteArray): Boolean
}

/** 断点端口：只存「连续已校验前缀」，不存分片表。 */
fun interface CheckpointStore {
    fun save(transferId: TransferId, prefix: VerifiedPrefix): Boolean
}

/**
 * 接收分片的编排：把「数据 → 断点 → 计数」这个顺序固定死（I9）。
 *
 * 顺序错了会出现两种事故：
 * - 先计数后落盘：断电后断点超前于真实数据，续传出来的文件中间有洞
 * - 落盘后不写断点就计数：重启后从头再来，已经收的数据视为无效
 */
class ChunkIngestService(
    private val sink: ChunkSink,
    private val checkpoints: CheckpointStore,
) {

    fun submit(
        transfer: Transfer,
        index: Int,
        data: ByteArray,
        declaredDigest: Digest,
        now: Long,
    ): Outcome<VerifiedPrefix> {
        IsChunkAcceptable.reject(transfer, index)?.let { return rejected(it) }

        val actualDigest = Digest.ofSha256(data)
        if (!declaredDigest.matches(actualDigest)) {
            return rejected(Rejection.CHUNK_DIGEST_MISMATCH)
        }

        // 1) 先落盘
        if (!sink.write(index, data)) {
            return rejected(Rejection.CHECKPOINT_WRITE_FAILED)
        }

        // 2) 再算新前缀并落断点——此时还没改变聚合状态
        val nextPrefix = VerifiedPrefix(transfer.prefixAfterVerifying(index))
        if (!checkpoints.save(transfer.id, nextPrefix)) {
            return rejected(Rejection.CHECKPOINT_WRITE_FAILED)
        }

        // 3) 最后才让聚合计数
        return transfer.markVerified(index, now)
    }
}

/**
 * 恢复起点：取「断点」与「数据文件实际长度」的较小值（R10-S2）。
 *
 * 断点大于数据长度只可能来自异常断电或文件被截断，此时信任较小的一方。
 */
object ResumePolicy {
    fun safeStartChunk(checkpointChunks: Int, dataBytesOnDisk: Long, chunkSize: Int): Int {
        require(chunkSize > 0) { "分片大小必须为正" }
        require(checkpointChunks >= 0) { "断点不能为负" }
        val byData = (dataBytesOnDisk / chunkSize).toInt()
        return minOf(checkpointChunks, byData)
    }
}
