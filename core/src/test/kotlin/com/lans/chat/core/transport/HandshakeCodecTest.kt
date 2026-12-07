package com.lans.chat.core.transport

import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.RoomId
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 握手载荷的往返与畸形输入。 */
class HandshakeCodecTest {

    @Test
    fun `HELLO 往返`() {
        val roomId = RoomId("room-001").wireBytes()
        val hello = Hello(PROTOCOL_VERSION, PROTOCOL_VERSION, roomId, Nickname("小明"))

        val decoded = HandshakeCodec.decodeHello(HandshakeCodec.encodeHello(hello))

        requireNotNull(decoded)
        assertEquals(3, decoded.versionMin)
        assertEquals(3, decoded.versionMax)
        assertContentEquals(roomId, decoded.roomId)
        assertEquals("小明", decoded.nickname.value)
    }

    @Test
    fun `WELCOME 往返`() {
        val welcome = Welcome(PeerId(7), Nickname("小红"))
        val decoded = HandshakeCodec.decodeWelcome(HandshakeCodec.encodeWelcome(welcome))

        requireNotNull(decoded)
        assertEquals(PeerId(7), decoded.peerId)
        assertEquals("小红", decoded.nickname.value)
    }

    @Test
    fun `REJECT 往返`() {
        val reject = Reject(RejectionCode.ROOM_FULL, "房间已满")
        val decoded = HandshakeCodec.decodeReject(HandshakeCodec.encodeReject(reject))

        requireNotNull(decoded)
        assertEquals(RejectionCode.ROOM_FULL, decoded.code)
        assertEquals("房间已满", decoded.reason)
    }

    @Test
    fun `房间标识固定 16 字节且确定`() {
        val a = RoomId("room-001").wireBytes()
        val b = RoomId("room-001").wireBytes()

        assertEquals(ROOM_ID_BYTES, a.size)
        assertContentEquals(a, b)
        assertTrue(!a.contentEquals(RoomId("room-002").wireBytes()))
    }

    @Test
    fun `畸形 HELLO 返回 null 而不抛异常`() {
        assertNull(HandshakeCodec.decodeHello(ByteArray(0)))
        assertNull(HandshakeCodec.decodeHello(ByteArray(5)))
        assertNull(HandshakeCodec.decodeHello(ByteArray(18) { 0 }))
    }

    @Test
    fun `HELLO 尾部多余字节被视为畸形`() {
        val roomId = RoomId("room-001").wireBytes()
        val payload = HandshakeCodec.encodeHello(Hello(3, 3, roomId, Nickname("小明"))) + byteArrayOf(0)

        assertNull(HandshakeCodec.decodeHello(payload))
    }

    @Test
    fun `未知拒绝码返回 null`() {
        val payload = byteArrayOf(99, 2, 'x'.code.toByte(), 'y'.code.toByte())
        assertNull(HandshakeCodec.decodeReject(payload))
    }
}
