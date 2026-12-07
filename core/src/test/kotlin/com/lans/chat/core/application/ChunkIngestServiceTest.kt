package com.lans.chat.core.application

import com.lans.chat.core.domain.Digest
import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.Rejection
import com.lans.chat.core.domain.Transfer
import com.lans.chat.core.domain.TransferState
import com.lans.chat.core.value
import com.lans.chat.core.rejection
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 对应 R6-S2、R9、R10-S2：落盘顺序与恢复起点的安全边界。 */
class ChunkIngestServiceTest {

    /** 记录调用顺序，用来证明「数据 → 断点 → 计数」。 */
    private class Recorder {
        val calls = mutableListOf<String>()
    }

    private fun newTransfer(chunks: Int = 10): Transfer =
        Transfer.propose(
            peerId = PeerId(1),
            fileName = "video.mp4",
            totalBytes = chunks.toLong() * 1024,
            chunkSize = 1024,
            expectedDigest = Digest.randomSha256(),
        ).value()

    private fun chunk(seed: Int) = ByteArray(1024) { (seed + it).toByte() }

    @Test
    fun `R9-S1 顺序固定为 落盘 - 断点 - 计数`() {
        val recorder = Recorder()
        val service = ChunkIngestService(
            sink = { index, _ -> recorder.calls += "sink:$index"; true },
            checkpoints = { _, prefix -> recorder.calls += "checkpoint:${prefix.value}"; true },
        )
        val transfer = newTransfer()
        transfer.accept(0, 0).value()
        val data = chunk(1)

        val outcome = service.submit(transfer, 0, data, Digest.ofSha256(data), now = 1)

        assertEquals(listOf("sink:0", "checkpoint:1"), recorder.calls)
        assertEquals(1, outcome.value().value)
        assertEquals(1, transfer.verifiedPrefix.value)
    }

    @Test
    fun `R9-S2 落盘失败则断点与计数都不动`() {
        val recorder = Recorder()
        val service = ChunkIngestService(
            sink = { index, _ -> recorder.calls += "sink:$index"; false },
            checkpoints = { _, prefix -> recorder.calls += "checkpoint:${prefix.value}"; true },
        )
        val transfer = newTransfer()
        transfer.accept(0, 0).value()
        val data = chunk(2)

        val outcome = service.submit(transfer, 0, data, Digest.ofSha256(data), now = 1)

        assertEquals(Rejection.CHECKPOINT_WRITE_FAILED, outcome.rejection())
        assertEquals(listOf("sink:0"), recorder.calls, "落盘失败后不应写断点")
        assertEquals(0, transfer.verifiedPrefix.value)
        assertEquals(TransferState.RECEIVING, transfer.state)
    }

    @Test
    fun `R9-S2 断点写入失败则不计数`() {
        val recorder = Recorder()
        val service = ChunkIngestService(
            sink = { index, _ -> recorder.calls += "sink:$index"; true },
            checkpoints = { _, prefix -> recorder.calls += "checkpoint:${prefix.value}"; false },
        )
        val transfer = newTransfer()
        transfer.accept(0, 0).value()
        val data = chunk(3)

        val outcome = service.submit(transfer, 0, data, Digest.ofSha256(data), now = 1)

        assertEquals(Rejection.CHECKPOINT_WRITE_FAILED, outcome.rejection())
        assertEquals(0, transfer.verifiedPrefix.value, "断点没写成，就不能计数")
    }

    @Test
    fun `R9-S3 乱序收片不推进前缀`() {
        val service = ChunkIngestService(sink = { _, _ -> true }, checkpoints = { _, _ -> true })
        val transfer = newTransfer()
        transfer.accept(0, 0).value()

        listOf(5, 6, 7).forEach { index ->
            val data = chunk(index)
            service.submit(transfer, index, data, Digest.ofSha256(data), now = 1).value()
        }

        assertEquals(0, transfer.verifiedPrefix.value)
        assertEquals(3, transfer.verifiedCount)
    }

    @Test
    fun `R6-S2 摘要不匹配则丢弃且前缀不动`() {
        val recorder = Recorder()
        val service = ChunkIngestService(
            sink = { index, _ -> recorder.calls += "sink:$index"; true },
            checkpoints = { _, _ -> true },
        )
        val transfer = newTransfer()
        transfer.accept(0, 0).value()
        val data = chunk(4)
        val wrongDigest = Digest.ofSha256(chunk(99))

        val outcome = service.submit(transfer, 0, data, wrongDigest, now = 1)

        assertEquals(Rejection.CHUNK_DIGEST_MISMATCH, outcome.rejection())
        assertEquals(emptyList(), recorder.calls, "摘要不符时不应落盘")
        assertEquals(0, transfer.verifiedPrefix.value)
    }

    @Test
    fun `R6-S3 重复分片不重复落盘`() {
        val recorder = Recorder()
        val service = ChunkIngestService(
            sink = { index, _ -> recorder.calls += "sink:$index"; true },
            checkpoints = { _, prefix -> recorder.calls += "checkpoint:${prefix.value}"; true },
        )
        val transfer = newTransfer()
        transfer.accept(0, 0).value()
        val data = chunk(5)
        service.submit(transfer, 0, data, Digest.ofSha256(data), 1).value()

        val again = service.submit(transfer, 0, data, Digest.ofSha256(data), 2)

        assertEquals(Rejection.CHUNK_ALREADY_VERIFIED, again.rejection())
        assertEquals(listOf("sink:0", "checkpoint:1"), recorder.calls)
    }

    // ---------- R10-S2 恢复起点 ----------

    @Test
    fun `R10-S2 断点超前于数据时回退到数据长度`() {
        val start = ResumePolicy.safeStartChunk(
            checkpointChunks = 50,
            dataBytesOnDisk = 48L * 1024,
            chunkSize = 1024,
        )
        assertEquals(48, start)
    }

    @Test
    fun `R10-S2 数据完整时以断点为准`() {
        val start = ResumePolicy.safeStartChunk(
            checkpointChunks = 42,
            dataBytesOnDisk = 100L * 1024,
            chunkSize = 1024,
        )
        assertEquals(42, start)
    }

    @Test
    fun `R10-S2 数据不足一片时从零开始`() {
        assertTrue(ResumePolicy.safeStartChunk(10, 512, 1024) == 0)
    }
}
