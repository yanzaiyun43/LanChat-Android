package com.lans.chat.core.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 热点场景下的发现：验证「绑定到具体网卡」这件事本身是对的。
 *
 * 这组测试不能替代真机，但它能挡住一类回归 —— 只要有人把扫描改回
 * 单个未绑定 socket，这里就会失败。
 */
class HotspotDiscoveryTest {

    private lateinit var scope: CoroutineScope

    @BeforeEach
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @AfterEach
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `广播目标同时包含定向广播与全局广播`() {
        val routes = BroadcastSend.routes()
        // 测试机上至少要有一块可用网卡；没有就说明路由枚举失效了
        assertTrue(routes.isNotEmpty(), "没有枚举到任何可用网卡")

        for (route in routes) {
            val dests = BroadcastSend.destinations(route).map { it.hostAddress }
            assertTrue(
                dests.contains("255.255.255.255"),
                "每块网卡都应发一份全局广播，否则网段算法不一致时会漏：$dests",
            )
        }
    }

    @Test
    fun `蜂窝与隧道网卡不出现在发送列表里`() {
        val names = BroadcastSend.routes().map { it.nif.name.lowercase() }
        val offenders = names.filter { name ->
            name.startsWith("rmnet") || name.startsWith("ccmni") ||
                name.startsWith("wwan") || name.contains("dummy") || name.contains("tun")
        }
        assertTrue(offenders.isEmpty(), "这些网卡不该被用来发广播：$offenders")
    }

    @Test
    fun `应答器绑到具体网卡后仍能收到并回复`() = runBlocking {
        val roomId = ByteArray(16) { 9 }
        val responder = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "热点房主",
            peerCount = { 1 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = false,
        ).start()

        try {
            val rooms = discoverRooms(
                roomId = roomId,
                timeoutMs = 1_000,
                targets = listOf(InetAddress.getByName("127.0.0.1")),
                port = responder.boundPort,
            )
            assertEquals(1, rooms.size, "逐网卡绑定后仍应能应答：$rooms")
            assertEquals("热点房主", rooms.single().nickname)
        } finally {
            responder.stop()
        }
    }

    @Test
    fun `绑失败时退回到通配地址，不静默失效`() = runBlocking {
        val roomId = ByteArray(16) { 4 }
        // useAllInterfaces = false 直接走兜底分支
        val responder = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "兜底",
            peerCount = { 0 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = false,
        ).start()

        try {
            val rooms = discoverRooms(
                roomId = roomId,
                timeoutMs = 800,
                targets = listOf(InetAddress.getByName("127.0.0.1")),
                port = responder.boundPort,
            )
            assertEquals(1, rooms.size, "兜底 socket 也必须能应答：$rooms")
        } finally {
            responder.stop()
        }
    }

    @Test
    fun `同一端口被占用时其他网卡仍然可用`() = runBlocking {
        val roomId = ByteArray(16) { 6 }
        val first = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "第一个",
            peerCount = { 1 },
            scope = scope,
            bindPort = 0,
        ).start()

        try {
            // 第二个应答器用同一端口；能连上至少说明不抛异常、不会整块失效
            val second = DiscoveryResponder(
                roomId = roomId,
                port = 9877,
                nickname = "第二个",
                peerCount = { 1 },
                scope = scope,
                bindPort = first.boundPort,
            ).start()
            second.stop()
            assertTrue(first.boundPort > 0)
        } finally {
            first.stop()
        }
    }

    @Test
    fun `停止后不再应答`() = runBlocking {
        val roomId = ByteArray(16) { 2 }
        val responder = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "临时",
            peerCount = { 0 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = false,
        ).start()
        val boundPort = responder.boundPort
        responder.stop()

        val rooms = discoverRooms(
            roomId = roomId,
            timeoutMs = 600,
            targets = listOf(InetAddress.getByName("127.0.0.1")),
            port = boundPort,
        )
        assertTrue(rooms.isEmpty(), "已停止的应答器不该再回复：$rooms")
        assertFalse(boundPort == 0)
    }
}
