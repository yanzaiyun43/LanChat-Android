package com.lans.chat.core.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 局域网发现：报文往返 + 真实 UDP 应答。 */
class DiscoveryTest {

    private lateinit var scope: CoroutineScope
    private val loopback = InetAddress.getByName("127.0.0.1")

    @BeforeEach
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @AfterEach
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `探测与应答的报文往返`() {
        val roomId = ByteArray(16) { 3 }
        val probe = DiscoveryProtocol.encodeProbe(roomId)
        val decodedProbe = DiscoveryProtocol.decodeProbe(probe, probe.size)
        assertTrue(decodedProbe != null && decodedProbe.contentEquals(roomId))

        val reply = DiscoveryProtocol.encodeReply(roomId, 9876, 3, "小明的房间")
        val decoded = DiscoveryProtocol.decodeReply(reply, reply.size)
        requireNotNull(decoded)
        assertTrue(decoded.roomId.contentEquals(roomId))
        assertEquals(9876, decoded.port)
        assertEquals(3, decoded.peerCount)
        assertEquals("小明的房间", decoded.nickname)
    }

    @Test
    fun `畸形报文一律丢弃`() {
        assertNull(DiscoveryProtocol.decodeProbe(ByteArray(0), 0))
        assertNull(DiscoveryProtocol.decodeProbe(ByteArray(20), 20))
        // 版本号不对
        val wrongVersion = DiscoveryProtocol.encodeProbe(ByteArray(16)).also { it[4] = 9 }
        assertNull(DiscoveryProtocol.decodeProbe(wrongVersion, wrongVersion.size))
        // 昵称声明长度与实际不符
        val reply = DiscoveryProtocol.encodeReply(ByteArray(16), 1, 1, "ab")
        assertNull(DiscoveryProtocol.decodeReply(reply, reply.size - 1))
    }

    @Test
    fun `同口令的房主会应答`() = runBlocking {
        val roomId = ByteArray(16) { 7 }
        val responder = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "房主",
            peerCount = { 2 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = false,
        ).start()

        try {
            val rooms = scan(roomId, responder.boundPort)
            assertEquals(1, rooms.size, "应当只发现一个房间：$rooms")
            val room = rooms.single()
            assertEquals("127.0.0.1", room.hostAddress)
            assertEquals(9876, room.port, "应答里的端口应是聊天端口，而不是发现端口")
            assertEquals("房主", room.nickname)
            assertEquals(2, room.peerCount)
        } finally {
            responder.stop()
        }
    }

    @Test
    fun `不同口令的房间不应答`() = runBlocking {
        val responder = DiscoveryResponder(
            roomId = ByteArray(16) { 1 },
            port = 9876,
            nickname = "别人的房间",
            peerCount = { 1 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = false,
        ).start()

        try {
            val rooms = scan(ByteArray(16) { 2 }, responder.boundPort)
            assertTrue(rooms.isEmpty(), "口令不同不应当被列出：$rooms")
        } finally {
            responder.stop()
        }
    }

    @Test
    fun `垃圾包不影响后续正常探测`() = runBlocking {
        val roomId = ByteArray(16) { 5 }
        val responder = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "房主",
            peerCount = { 0 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = false,
        ).start()

        try {
            DatagramSocket().use { socket ->
                val garbage = byteArrayOf(1, 2, 3)
                socket.send(DatagramPacket(garbage, garbage.size, loopback, responder.boundPort))
            }
            val rooms = scan(roomId, responder.boundPort)
            assertEquals(1, rooms.size, "垃圾包不应让应答器退出")
        } finally {
            responder.stop()
        }
    }

    /**
     * 发到回环地址。
     *
     * 应答器现在按网卡绑定源地址（热点场景必须如此），回环上的应答器
     * 只在 useAllInterfaces = false 时出现；这里的用例都走兜底 socket。
     */
    private suspend fun scan(roomId: ByteArray, port: Int) = discoverRooms(
        roomId = roomId,
        timeoutMs = 1_000,
        port = port,
        targets = listOf(loopback),
    )
}
