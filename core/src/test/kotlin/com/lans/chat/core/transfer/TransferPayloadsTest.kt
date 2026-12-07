package com.lans.chat.core.transfer

import com.lans.chat.core.domain.Digest
import com.lans.chat.core.domain.TransferId
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 传输载荷的往返与畸形输入。 */
class TransferPayloadsTest {

    private val id = TransferId("t-001")
    private val digest = Digest.ofSha256("hello".toByteArray())

    @Test
    fun `OFFER 往返`() {
        val offer = FileOffer(id, "movie.mkv", 1024L, 512, 2, digest)
        val decoded = TransferPayloads.decodeOffer(TransferPayloads.encodeOffer(offer))

        requireNotNull(decoded)
        assertEquals(id, decoded.transferId)
        assertEquals("movie.mkv", decoded.fileName)
        assertEquals(1024L, decoded.totalBytes)
        assertEquals(512, decoded.chunkSize)
        assertEquals(2, decoded.totalChunks)
        assertEquals(digest, decoded.digest)
    }

    @Test
    fun `ACCEPT 往返`() {
        val decoded = TransferPayloads.decodeAccept(
            TransferPayloads.encodeAccept(FileAccept(id, 42))
        )
        requireNotNull(decoded)
        assertEquals(id, decoded.transferId)
        assertEquals(42, decoded.fromChunk)
    }

    @Test
    fun `CHUNK 往返保留数据与摘要`() {
        val data = ByteArray(1024) { (it % 251).toByte() }
        val chunk = FileChunkPayload(id, 7, Digest.ofSha256(data), data)

        val decoded = TransferPayloads.decodeChunk(TransferPayloads.encodeChunk(chunk))

        requireNotNull(decoded)
        assertEquals(7, decoded.index)
        assertEquals(id, decoded.transferId)
        assertContentEquals(data, decoded.data)
        assertEquals(chunk.digest, decoded.digest)
    }

    @Test
    fun `DONE 与 ABORT 往返`() {
        assertEquals(id, TransferPayloads.decodeDone(TransferPayloads.encodeDone(id)))

        val abort = FileAbort(id, AbortCode.DIGEST_MISMATCH)
        val decoded = TransferPayloads.decodeAbort(TransferPayloads.encodeAbort(abort))
        requireNotNull(decoded)
        assertEquals(AbortCode.DIGEST_MISMATCH, decoded.code)
    }

    @Test
    fun `畸形载荷一律返回 null`() {
        assertNull(TransferPayloads.decodeOffer(ByteArray(0)))
        assertNull(TransferPayloads.decodeOffer(ByteArray(3)))
        assertNull(TransferPayloads.decodeChunk(ByteArray(5)))
        assertNull(TransferPayloads.decodeAccept(byteArrayOf(99.toByte(), 1, 2)))
        assertNull(TransferPayloads.decodeAbort(byteArrayOf(1, 'x'.code.toByte(), 77)))
    }
}
