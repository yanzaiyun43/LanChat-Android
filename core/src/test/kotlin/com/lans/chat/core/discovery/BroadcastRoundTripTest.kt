package com.lans.chat.core.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

/**
 * 真实网卡上的广播往返。
 *
 * 这是唯一能证明「逐网卡绑定」这条路走通的用例：它不指定目标地址，
 * 完全依赖 [BroadcastSend.routes] 枚举到的真实网卡去发广播。
 * 容器与 CI 里可能没有可用网卡，那种情况下直接跳过而不是判失败。
 */
class BroadcastRoundTripTest {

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
    fun `通过真实网卡广播能被应答器收到`() = runBlocking {
        val routes = BroadcastSend.routes()
        if (routes.isEmpty()) {
            println("跳过：当前环境没有可用网卡（routes 为空）")
            return@runBlocking
        }
        println("可用网卡：" + routes.joinToString { it.toString() })

        val roomId = ByteArray(16) { 11 }
        val responder = DiscoveryResponder(
            roomId = roomId,
            port = 9876,
            nickname = "真实网卡房主",
            peerCount = { 2 },
            scope = scope,
            bindPort = 0,
            useAllInterfaces = true,
        ).start()

        try {
            // 不给 targets，走真实网卡广播
            val rooms = discoverRooms(
                roomId = roomId,
                timeoutMs = 2_000,
                port = responder.boundPort,
            )
            println("广播扫到：" + rooms.joinToString { "${it.hostAddress}:${it.port} ${it.nickname}" })
            assertTrue(
                rooms.isNotEmpty(),
                "在 ${routes.size} 块真实网卡上广播后没有收到应答，" +
                    "说明新机型的广播路径仍未打通：$routes",
            )
        } finally {
            responder.stop()
        }
    }
}
