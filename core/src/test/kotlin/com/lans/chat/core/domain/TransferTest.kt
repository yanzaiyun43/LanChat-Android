package com.lans.chat.core.domain

import com.lans.chat.core.events
import com.lans.chat.core.rejection
import com.lans.chat.core.value
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 对应 specs/transferring/chunk-verification/spec.md 的 R6–R8，以及 R10-S1。 */
class TransferTest {

    private val expected = Digest.randomSha256()

    private fun transfer(totalChunks: Int = 100, digest: Digest = expected): Transfer =
        Transfer.propose(
            peerId = PeerId(1),
            fileName = "movie.mkv",
            totalBytes = totalChunks.toLong() * 1024,
            chunkSize = 1024,
            expectedDigest = digest,
        ).value()

    private fun markAll(
        transfer: Transfer,
        from: Int = 0,
        to: Int = transfer.totalChunks,
        skip: Set<Int> = emptySet(),
    ) {
        for (index in from until to) {
            if (index in skip) continue
            transfer.markVerified(index, 0).value()
        }
    }

    // ---------- R6 接受分片 ----------

    @Test
    fun `R6-S1 顺序收片推进前缀`() {
        val transfer = transfer()
        transfer.accept(0, 0).value()

        transfer.markVerified(0, 1).value()
        transfer.markVerified(1, 2).value()
        val outcome = transfer.markVerified(2, 3)

        assertEquals(3, outcome.value().value)
        assertEquals(3, transfer.verifiedPrefix.value)
        val event = assertIs<ChunkVerified>(outcome.events().single())
        assertEquals(2, event.index)
        assertEquals(3, event.prefix)
    }

    @Test
    fun `R6-S3 重复分片幂等_不重复发事件`() {
        val transfer = transfer()
        transfer.accept(0, 0).value()
        transfer.markVerified(5, 1).value()

        val again = transfer.markVerified(5, 2)

        assertEquals(Rejection.CHUNK_ALREADY_VERIFIED, again.rejection())
        assertEquals(1, transfer.verifiedCount)
    }

    @Test
    fun `R6-S4 越界分片被拒`() {
        val transfer = transfer()
        transfer.accept(0, 0).value()

        assertEquals(Rejection.CHUNK_OUT_OF_RANGE, transfer.markVerified(100, 1).rejection())
        assertEquals(Rejection.CHUNK_OUT_OF_RANGE, transfer.markVerified(-1, 1).rejection())
    }

    // ---------- R7 完成判定 ----------

    @Test
    fun `R7-S1 全部校验且整文件摘要一致才完成`() {
        val transfer = transfer(totalChunks = 20)
        transfer.accept(0, 0).value()
        markAll(transfer)

        val outcome = transfer.complete(expected, now = 99)

        assertEquals(TransferState.COMPLETED, transfer.state)
        val done = assertIs<TransferCompleted>(outcome.events().single())
        assertEquals("movie.mkv", done.fileName)
        assertTrue(done.digest.matches(expected))
    }

    @Test
    fun `R7-S2 缺一片不产生完成态`() {
        val transfer = transfer(totalChunks = 20)
        transfer.accept(0, 0).value()
        markAll(transfer, skip = setOf(7))

        val outcome = transfer.complete(expected, now = 1)

        assertEquals(Rejection.TRANSFER_INCOMPLETE, outcome.rejection())
        assertEquals(TransferState.RECEIVING, transfer.state)
        assertEquals(listOf(7), transfer.missingIndices())
    }

    @Test
    fun `R7-S3 整文件摘要不一致则中止`() {
        val transfer = transfer(totalChunks = 20)
        transfer.accept(0, 0).value()
        markAll(transfer)

        val outcome = transfer.complete(Digest.randomSha256(), now = 5)

        assertEquals(TransferState.ABORTED, transfer.state)
        val aborted = assertIs<TransferAborted>(outcome.events().single())
        assertEquals(AbortReason.DIGEST_MISMATCH, aborted.reason)
    }

    @Test
    fun `完成后再提交分片被拒`() {
        val transfer = transfer(totalChunks = 5)
        transfer.accept(0, 0).value()
        markAll(transfer)
        transfer.complete(expected, 0).value()

        assertEquals(Rejection.TRANSFER_NOT_RECEIVING, transfer.markVerified(0, 0).rejection())
    }

    // ---------- R8 缺片补发 ----------

    @Test
    fun `R8-S1 缺片清单升序且带事件`() {
        val transfer = transfer(totalChunks = 100)
        transfer.accept(0, 0).value()
        markAll(transfer, skip = setOf(12, 37, 58))
        assertEquals(12, transfer.verifiedPrefix.value)

        val outcome = transfer.planResend(now = 10)

        assertEquals(listOf(12, 37, 58), outcome.value())
        val gap = assertIs<GapDetected>(outcome.events().single())
        assertEquals(listOf(12, 37, 58), gap.missing)
    }

    @Test
    fun `R8-S2 补发缺口后前缀越过`() {
        val transfer = transfer(totalChunks = 100)
        transfer.accept(0, 0).value()
        // 只收到 0..37，其中 12 与 37 缺失
        markAll(transfer, to = 38, skip = setOf(12, 37))
        assertEquals(12, transfer.verifiedPrefix.value)

        assertEquals(37, transfer.prefixAfterVerifying(12), "补上 12 后停在缺失的 37")

        transfer.markVerified(12, 0).value()
        assertEquals(37, transfer.verifiedPrefix.value)

        transfer.markVerified(37, 0).value()
        assertEquals(38, transfer.verifiedPrefix.value, "37 补齐后前缀越过缺口")
    }

    // ---------- R10 断点 ----------

    @Test
    fun `R10-S1 从断点续传时前缀直接推进`() {
        val transfer = transfer(totalChunks = 100)
        transfer.accept(fromChunk = 42, now = 0).value()

        assertEquals(42, transfer.verifiedPrefix.value)
        assertEquals(42, transfer.verifiedCount)
        assertEquals(58, transfer.missingIndices().size)
    }

    @Test
    fun `R10-S3 无断点时从头开始`() {
        val transfer = transfer(totalChunks = 10)
        val outcome = transfer.accept(fromChunk = 0, now = 0)

        assertIs<TransferAccepted>(outcome.events().single())
        assertEquals(0, transfer.verifiedPrefix.value)
    }

    @Test
    fun `断点超出总分片数被拒`() {
        val transfer = transfer(totalChunks = 10)
        assertEquals(Rejection.CHUNK_OUT_OF_RANGE, transfer.accept(11, 0).rejection())
    }

    // ---------- 状态机 ----------

    @Test
    fun `未接受的传输不能提交分片`() {
        val transfer = transfer()
        assertEquals(Rejection.TRANSFER_NOT_RECEIVING, transfer.markVerified(0, 0).rejection())
    }

    @Test
    fun `中止后不能再次完成`() {
        val transfer = transfer(totalChunks = 3)
        transfer.accept(0, 0).value()
        transfer.abort(AbortReason.CANCELLED, 1).value()

        assertEquals(Rejection.TRANSFER_NOT_RECEIVING, transfer.complete(expected, 2).rejection())
    }
}
