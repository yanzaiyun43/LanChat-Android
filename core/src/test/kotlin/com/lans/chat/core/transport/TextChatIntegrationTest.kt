package com.lans.chat.core.transport

import com.lans.chat.core.application.MessageTimeline
import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.Room
import com.lans.chat.core.domain.RoomId
import com.lans.chat.core.security.RoomKey
import com.lans.chat.core.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import java.net.ServerSocket
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 端到端测试：真实 socket、真实握手、真实加密。
 *
 * 这里不 mock 任何东西——两个会话跑在 127.0.0.1 上，能覆盖握手、加密、心跳、准入四条主线。
 */
class TextChatIntegrationTest {

    private lateinit var scope: CoroutineScope
    private lateinit var receiveDir: java.io.File

    @BeforeEach
    fun setUp() {
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        receiveDir = java.nio.file.Files.createTempDirectory("lanchat-rx").toFile()
    }

    @AfterEach
    fun tearDown() {
        scope.cancel()
        receiveDir.deleteRecursively()
    }

    private fun hostRoom(roomId: RoomId, maxPeers: Int = 4): Room =
        Room.openAsHost(roomId, Nickname("房主"), maxPeers, sessionKeyId = "key-1", now = 0).value()

    private fun keyFor(roomId: RoomId, passphrase: String = "1234"): RoomKey =
        RoomKey.derive(passphrase.toCharArray(), roomId.wireBytes(), iterations = 1_000)

    @Test
    fun `断线后重新连回同一端口并能继续发消息`() = runBlocking {
        val roomId = RoomId.random()
        val key = keyFor(roomId)
        val port = ServerSocket(0).use { it.localPort }

        var host = HostSession(
            port = port,
            room = hostRoom(roomId),
            key = key,
            nickname = Nickname("房主"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        ).start()

        val guest = GuestSession(
            hostAddress = "127.0.0.1",
            port = port,
            roomId = roomId,
            key = key,
            nickname = Nickname("小红"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        )

        try {
            guest.connect()
            assertEquals(SessionState.CONNECTED, guest.state.value)

            // 房主下网关机：客户端应感知到连接关闭
            host.stop()
            withTimeout(5_000) { guest.state.first { it == SessionState.CLOSED } }

            // 重启到同一端口（端口可能刚释放，重试几次）
            host = startHostWithRetry(port, roomId, key)

            guest.reconnect()
            assertEquals(SessionState.CONNECTED, guest.state.value)

            // 重连后仍能双向收发
            assertTrue(guest.sendText("重连后第一条"))
            val saw = withTimeout(5_000) {
                host.messages.first { list -> list.any { it.text == "重连后第一条" } }
            }
            assertTrue(saw.any { it.text == "重连后第一条" })
        } finally {
            guest.close()
            host.stop()
        }
    }

    private suspend fun startHostWithRetry(port: Int, roomId: RoomId, key: RoomKey): HostSession {
        var lastError: Exception? = null
        repeat(20) {
            try {
                return HostSession(
                    port = port,
                    room = hostRoom(roomId),
                    key = key,
                    nickname = Nickname("房主"),
                    timeline = MessageTimeline(),
                    receiveDir = receiveDir,
                    scope = scope,
                ).start()
            } catch (e: Exception) {
                lastError = e
                delay(50)
            }
        }
        throw lastError ?: IllegalStateException("无法在该端口重新开房")
    }

    @Test
    fun `双方都能收到对方发来的送达回执`() = runBlocking {
        val roomId = RoomId.random()
        val key = keyFor(roomId)
        val host = HostSession(
            port = 0,
            room = hostRoom(roomId),
            key = key,
            nickname = Nickname("房主"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        ).start()

        val guest = GuestSession(
            hostAddress = "127.0.0.1",
            port = host.boundPort,
            roomId = roomId,
            key = key,
            nickname = Nickname("小红"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        )

        try {
            guest.connect()

            // 客户端发 → 房主确认 → 客户端看到回执
            assertTrue(guest.sendText("你好"))
            val guestMsg = withTimeout(5_000) {
                guest.messages.first { list -> list.any { it.mine } }
            }.last { it.mine }
            val guestReceipt = withTimeout(5_000) {
                guest.receipts.first { map -> map[guestMsg.id.value]?.contains("房主") == true }
            }
            assertEquals(setOf("房主"), guestReceipt[guestMsg.id.value])

            // 房主发 → 客户端确认 → 房主看到回执
            assertTrue(host.sendText("收到"))
            val hostMsg = withTimeout(5_000) {
                host.messages.first { list -> list.any { it.mine } }
            }.last { it.mine }
            val hostReceipt = withTimeout(5_000) {
                host.receipts.first { map -> map[hostMsg.id.value]?.contains("小红") == true }
            }
            assertEquals(setOf("小红"), hostReceipt[hostMsg.id.value])
        } finally {
            guest.close()
            host.stop()
        }
    }

    @Test
    fun `端到端文本收发`() = runBlocking {
        val roomId = RoomId.random()
        val key = keyFor(roomId)
        val host = HostSession(
            port = 0,
            room = hostRoom(roomId),
            key = key,
            nickname = Nickname("房主"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        ).start()

        val guest = GuestSession(
            hostAddress = "127.0.0.1",
            port = host.boundPort,
            roomId = roomId,
            key = key,
            nickname = Nickname("小红"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        )

        try {
            guest.connect()
            assertEquals(SessionState.CONNECTED, guest.state.value)

            // 客户端 → 房主
            assertTrue(guest.sendText("你好"))
            // 消息流里现在也有系统行（「小红 加入了聊天」），按文本取，不能直接取 last
            val hostSaw = withTimeout(5_000) {
                host.messages.first { list -> list.any { it.text == "你好" } }
            }.first { it.text == "你好" }
            assertEquals("你好", hostSaw.text)
            assertEquals("小红", hostSaw.sender)
            assertEquals(false, hostSaw.mine)

            // 房主 → 客户端
            assertTrue(host.sendText("收到"))
            val guestSaw = withTimeout(5_000) {
                guest.messages.first { list -> list.any { it.text == "收到" } }
            }.first { it.text == "收到" }
            assertEquals("收到", guestSaw.text)
            assertEquals("房主", guestSaw.sender)
        } finally {
            guest.close()
            host.stop()
        }
    }

    @Test
    fun `口令不一致时握手失败`() = runBlocking {
        val roomId = RoomId.random()
        val host = HostSession(
            port = 0,
            room = hostRoom(roomId),
            key = keyFor(roomId, "1234"),
            nickname = Nickname("房主"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        ).start()

        val intruder = GuestSession(
            hostAddress = "127.0.0.1",
            port = host.boundPort,
            roomId = roomId,
            key = keyFor(roomId, "9999"),
            nickname = Nickname("陌生人"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        )

        try {
            val error = assertFailsWith<SessionFailed> { intruder.connect() }
            assertTrue(
                error.message?.contains("口令") == true,
                "错误信息应指向口令问题，实际：${error.message}",
            )
            assertEquals(SessionState.CLOSED, intruder.state.value)
        } finally {
            intruder.close()
            host.stop()
        }
    }

    @Test
    fun `房间满员时拒绝新对端`() = runBlocking {
        val roomId = RoomId.random()
        val key = keyFor(roomId)
        val host = HostSession(
            port = 0,
            room = hostRoom(roomId, maxPeers = 1),
            key = key,
            nickname = Nickname("房主"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
        ).start()

        val first = GuestSession("127.0.0.1", host.boundPort, roomId, key, Nickname("小红"), MessageTimeline(), receiveDir, scope)
        val second = GuestSession("127.0.0.1", host.boundPort, roomId, key, Nickname("小刚"), MessageTimeline(), receiveDir, scope)

        try {
            first.connect()
            val error = assertFailsWith<SessionFailed> { second.connect() }
            assertTrue(error.message?.contains("房间已满") == true, "实际：${error.message}")
            assertEquals(1, host.peers.value.size)
        } finally {
            first.close()
            second.close()
            host.stop()
        }
    }

    @Test
    fun `心跳超时后房主移除对端`() = runBlocking {
        val roomId = RoomId.random()
        val key = keyFor(roomId)
        val host = HostSession(
            port = 0,
            room = hostRoom(roomId),
            key = key,
            nickname = Nickname("房主"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
            heartbeatIntervalMs = 150,
        ).start()

        // 故意把心跳间隔拉长，让客户端不发 PING，模拟拔网线
        val silentGuest = GuestSession(
            hostAddress = "127.0.0.1",
            port = host.boundPort,
            roomId = roomId,
            key = key,
            nickname = Nickname("掉线者"),
            timeline = MessageTimeline(),
            receiveDir = receiveDir,
            scope = scope,
            heartbeatIntervalMs = 60_000,
        )

        try {
            silentGuest.connect()
            assertEquals(1, host.peers.value.size)

            withTimeout(5_000) { host.peers.first { it.isEmpty() } }
            withTimeout(5_000) { silentGuest.state.first { it == SessionState.CLOSED } }
        } finally {
            silentGuest.close()
            host.stop()
        }
    }
}
